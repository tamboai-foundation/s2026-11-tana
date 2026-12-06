package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Conversation as ConversationModel
import ai.tambo.foundation.ngoma.models.Message as MessageModel
import ai.tambo.foundation.ngoma.models.Utilisateur
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import ai.tambo.tmodeler.field.advanced.*

class MessagingBridgeTm(private val account: AccountBridge) : MessagingBridge {

    // Utilisateur connecté (0 si personne)
    private val me: Int get() = account.user.value?.id ?: 0

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    override val conversations: StateFlow<List<Conversation>> = _conversations

    private val messageFlows = mutableMapOf<Long, MutableStateFlow<List<Message>>>()

    // Pas de champ dans les modèles pour ces informations : elles restent en mémoire
    private val unread = mutableMapOf<Long, Int>()
    private val pinned = mutableSetOf<Long>()
    private val muted = mutableSetOf<Long>()
    private val archived = mutableSetOf<Long>()
    private val reactions = mutableMapOf<Long, Map<String, Int>>()
    private val replies = mutableMapOf<Long, Long>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // À chaque connexion ou déconnexion, on recharge les conversations de l'utilisateur
        scope.launch { account.user.collect { reload() } }
    }

    private fun flowFor(conversationId: Long): MutableStateFlow<List<Message>> =
        messageFlows.getOrPut(conversationId) { MutableStateFlow(emptyList()) }

    private fun LocalDateTime.toMillis(): Long = toInstant(TimeZone.UTC).toEpochMilliseconds()
    private fun nowDate(): LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.UTC)

    private fun ui(id: Long, title: String) = Conversation(
        id = id,
        title = title,
        unread = unread[id] ?: 0,
        pinned = id in pinned,
        muted = id in muted,
        archived = id in archived,
    )

    private fun refreshConversation(id: Long) {
        _conversations.update { list -> list.map { if (it.id == id) ui(id, it.title) else it } }
    }

    private fun findMessage(id: Long): Message? =
        messageFlows.values.flatMap { it.value }.firstOrNull { it.id == id }

    // ---------- Lecture : seulement les conversations dont je suis participant ----------

    private fun reload() {
        val uid = me
        TGate.data {
            try {
                if (uid == 0) {
                    _conversations.value = emptyList()
                    messageFlows.values.forEach { it.value = emptyList() }
                } else {
                    val visible = ConversationModel.tms.all().filter { c ->
                        c.participants_.any { p -> p._id_ == uid.toLong() }
                    }
                    _conversations.value = visible.map { ui(it._id_, it.titre_) }
                    val ids = visible.map { it._id_ }.toSet()

                    val grouped = mutableMapOf<Long, MutableList<Message>>()
                    for (m in MessageModel.tms.all()) {
                        if (!m.conversation.available()) continue
                        val cid = m.conversation_._id_
                        if (cid !in ids) continue
                        grouped.getOrPut(cid) { mutableListOf() }.add(
                            Message(
                                id = m._id_,
                                conversationId = cid,
                                authorId = if (m.auteur.available()) m.auteur_._id_.toInt() else 0,
                                text = m.texte_,
                                time = m.envoyeLe_.toMillis(),
                                replyToId = replies[m._id_],
                                edited = m.modifie_,
                                reactions = reactions[m._id_] ?: emptyMap(),
                            )
                        )
                    }
                    for (id in ids) {
                        flowFor(id).value = (grouped[id] ?: emptyList()).sortedBy { it.time }
                    }
                    println("Chargé : ${visible.size} conversations, ${grouped.values.sumOf { it.size }} messages")
                }
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    override fun messages(conversationId: Long): StateFlow<List<Message>> = flowFor(conversationId)

    override fun lastMessage(conversationId: Long): Message? =
        flowFor(conversationId).value.lastOrNull()

    // ---------- Création ----------

    // Je suis participant ; si le titre est le nom d'un autre utilisateur, il devient participant aussi
    override fun createConversation(title: String): Long {
        val cleanTitle = title.trim()
        val uid = me
        val now = nowDate()
        val saved = CompletableDeferred<Long>()

        TGate.data {
            try {
                val m = ConversationModel()
                m.titre_ = cleanTitle
                m.creeLe_ = now
                val members = mutableListOf<Utilisateur>()
                Utilisateur.tms.get(uid.toLong())?.let { members.add(it) }
                Utilisateur.tms.all()
                    .firstOrNull { it.nom_ == cleanTitle && it._id_ != uid.toLong() }
                    ?.let { members.add(it) }
                m.participants_ = members
                m.save()
                saved.complete(m._id_)
            } catch (e: Throwable) {
                e.printStackTrace()
                saved.completeExceptionally(e)
            }
        }
        val savedId = try {
            runBlocking { saved.await() }
        } catch (e: Throwable) {
            println("Erreur création conversation : ${e.message}")
            -1L
        }
        _conversations.update { it + ui(savedId, cleanTitle) }
        flowFor(savedId)
        return savedId
    }

    override fun send(conversationId: Long, text: String, replyToId: Long?) {
        val cleanText = text.trim()
        val authorId = me
        if (cleanText.isEmpty() || authorId == 0) return
        val now = nowDate()
        val saved = CompletableDeferred<Long>()

        TGate.data {
            try {
                val m = MessageModel()
                ConversationModel.tms.get(conversationId)?.let { m.conversation_ = it }
                Utilisateur.tms.get(authorId.toLong())?.let { m.auteur_ = it }
                m.texte_ = cleanText
                m.envoyeLe_ = now
                m.modifie_ = false
                m.save()
                saved.complete(m._id_)
            } catch (e: Throwable) {
                e.printStackTrace()
                saved.completeExceptionally(e)
            }
        }
        val savedId = try {
            runBlocking { saved.await() }
        } catch (e: Throwable) {
            println("Erreur envoi message : ${e.message}")
            -1L
        }
        if (replyToId != null) replies[savedId] = replyToId
        val msg = Message(
            id = savedId,
            conversationId = conversationId,
            authorId = authorId,
            text = cleanText,
            time = now.toMillis(),
            replyToId = replyToId,
        )
        flowFor(conversationId).update { it + msg }
    }

    // ---------- Modification ----------

    // Règle métier : seul l'auteur modifie son message
    override fun edit(messageId: Long, text: String) {
        val msg = findMessage(messageId) ?: return
        if (msg.authorId != me) return
        val cleanText = text.trim()
        messageFlows.values.forEach { flow ->
            flow.update { list ->
                list.map { if (it.id == messageId) it.copy(text = cleanText, edited = true) else it }
            }
        }
        TGate.data {
            try {
                val found = MessageModel.tms.get(messageId)
                if (found != null) {
                    found.texte_ = cleanText
                    found.modifie_ = true
                    found.update()
                }
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    // Règle métier : seul l'auteur supprime son message
    override fun delete(messageId: Long) {
        val msg = findMessage(messageId) ?: return
        if (msg.authorId != me) return
        messageFlows.values.forEach { flow -> flow.update { list -> list.filterNot { it.id == messageId } } }
        reactions.remove(messageId)
        replies.remove(messageId)
        TGate.data {
            try {
                MessageModel.tms.get(messageId)?.delete()
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    // Pas de champ pour les réactions : en mémoire
    override fun react(messageId: Long, emoji: String) {
        val next = (reactions[messageId] ?: emptyMap()).toMutableMap()
        next[emoji] = (next[emoji] ?: 0) + 1
        reactions[messageId] = next
        messageFlows.values.forEach { flow ->
            flow.update { list -> list.map { if (it.id == messageId) it.copy(reactions = next) else it } }
        }
    }

    // ---------- État des conversations (en mémoire) ----------

    override fun markRead(conversationId: Long) {
        unread[conversationId] = 0
        refreshConversation(conversationId)
    }

    override fun setPinned(conversationId: Long, value: Boolean) {
        if (value) pinned += conversationId else pinned -= conversationId
        refreshConversation(conversationId)
    }

    override fun setMuted(conversationId: Long, value: Boolean) {
        if (value) muted += conversationId else muted -= conversationId
        refreshConversation(conversationId)
    }

    override fun setArchived(conversationId: Long, value: Boolean) {
        if (value) archived += conversationId else archived -= conversationId
        refreshConversation(conversationId)
    }
}