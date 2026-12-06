package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Conversation as ConversationModel
import ai.tambo.foundation.ngoma.models.Message as MessageModel
import ai.tambo.foundation.ngoma.models.Utilisateur
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking   // CORRIGÉ : nouvel import
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * Vraie implémentation de la messagerie : conversations et messages enregistrés dans la base TModeler.
 * Les extras de l'interface (réponses, réactions, épingler, sourdine, archiver) restent en mémoire.
 */
class MessagingBridgeTm(private val account: AccountBridge) : MessagingBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val convs = MutableStateFlow<List<Conversation>>(emptyList())
    override val conversations: StateFlow<List<Conversation>> = convs

    private val perConversation = ConcurrentHashMap<Long, MutableStateFlow<List<Message>>>()
    private val lastMessages = ConcurrentHashMap<Long, Message>()

    // Extras gardés en mémoire (non enregistrés en base)
    private val replies = ConcurrentHashMap<Long, Long>()                 // message -> message cité
    private val reactions = ConcurrentHashMap<Long, Map<String, Int>>()   // message -> emoji -> nombre
    private val pinned = ConcurrentHashMap.newKeySet<Long>()
    private val muted = ConcurrentHashMap.newKeySet<Long>()
    private val archived = ConcurrentHashMap.newKeySet<Long>()

    init {
        // À chaque connexion ou déconnexion, on recharge les conversations de l'utilisateur.
        scope.launch {
            account.user.collect { TGate.data { refreshConversations() } }
        }
    }

    // ---------- Outils ----------

    private fun meId(): Long? = account.user.value?.id?.toLong()

    private fun nowLocal(): LocalDateTime =
        Instant.fromEpochMilliseconds(System.currentTimeMillis())
            .toLocalDateTime(TimeZone.currentSystemDefault())

    private fun millis(t: LocalDateTime): Long =
        t.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()

    private fun flow(id: Long): MutableStateFlow<List<Message>> =
        perConversation.getOrPut(id) { MutableStateFlow(emptyList()) }

    private fun touch() {
        convs.value = convs.value.toList()
    }

    context(TmsScope)
    private fun isAuthor(m: MessageModel, userId: Long): Boolean =
        m.auteur.available() && m.auteur_._id_.toLong() == userId

    context(TmsScope)
    private fun conversationIdOf(m: MessageModel): Long? =
        if (m.conversation.available()) m.conversation_._id_.toLong() else null

    // Traduit une ligne de la base (MessageModel) en objet compris par les écrans (Message).
    context(TmsScope)
    private fun toMessage(m: MessageModel, conversationId: Long): Message {
        val id = m._id_.toLong()
        return Message(
            id = id,
            conversationId = conversationId,
            authorId = if (m.auteur.available()) m.auteur_._id_.toInt() else 0,
            text = m.texte_,
            time = if (m.envoyeLe.exists()) millis(m.envoyeLe_) else 0L,
            replyToId = replies[id],
            edited = m.modifie_,
            deleted = false,
            reactions = reactions[id] ?: emptyMap(),
        )
    }

    // ---------- Chargement depuis la base ----------

    context(TmsScope)
    private fun refreshMessages(conversationId: Long) {
        val conv = ConversationModel.tms.get(conversationId) ?: return
        val list = MessageModel.tms
            .build { filter(it.conversation eq conv).order(-it._id).sub(200) }
            .reversed()                                   // du plus ancien au plus récent
            .map { toMessage(it, conversationId) }
        flow(conversationId).value = list
        val last = list.lastOrNull()
        if (last != null) lastMessages[conversationId] = last else lastMessages.remove(conversationId)
    }

    context(TmsScope)
    private fun refreshConversations() {
        val me = meId()
        if (me == null) {
            convs.value = emptyList()
            return
        }
        convs.value = ConversationModel.tms.all()
            .filter { c -> c.participants_.any { it._id_.toLong() == me } }   // seulement les siennes
            .map { c ->
                val id = c._id_.toLong()
                refreshMessages(id)
                Conversation(
                    id = id,
                    title = c.titre_,
                    unread = 0,
                    pinned = id in pinned,
                    muted = id in muted,
                    archived = id in archived,
                )
            }
    }

    // ---------- Contrat MessagingBridge ----------

    override fun messages(conversationId: Long): StateFlow<List<Message>> {
        val existing = perConversation[conversationId]
        if (existing != null) return existing
        val f = flow(conversationId)
        TGate.data { refreshMessages(conversationId) }
        return f
    }

    override fun lastMessage(conversationId: Long): Message? = lastMessages[conversationId]

    override fun send(conversationId: Long, text: String, replyToId: Long?) {
        val me = meId() ?: return
        if (text.isBlank()) return
        TGate.data {
            val conv = ConversationModel.tms.get(conversationId) ?: return@data
            val author = Utilisateur.tms.get(me) ?: return@data
            val m = MessageModel()
            m.conversation_ = conv
            m.auteur_ = author
            m.texte_ = text.trim()
            m.envoyeLe_ = nowLocal()
            m.modifie_ = false
            m.save()
            if (replyToId != null) {
                // On retrouve le message qui vient d'être enregistré pour lui associer sa réponse.
                MessageModel.tms
                    .build { filter(it.conversation eq conv).order(-it._id).sub(1) }
                    .firstOrNull()
                    ?.let { replies[it._id_.toLong()] = replyToId }
            }
            refreshMessages(conversationId)
            touch()
        }
    }

    override fun edit(messageId: Long, text: String) {
        val me = meId() ?: return
        if (text.isBlank()) return
        TGate.data {
            val m = MessageModel.tms.get(messageId) ?: return@data
            if (!isAuthor(m, me)) return@data                 // règle : seul l'auteur modifie
            val convId = conversationIdOf(m) ?: return@data
            m.texte_ = text.trim()
            m.modifie_ = true
            m.update()
            refreshMessages(convId)
            touch()
        }
    }

    override fun delete(messageId: Long) {
        val me = meId() ?: return
        TGate.data {
            val m = MessageModel.tms.get(messageId) ?: return@data
            if (!isAuthor(m, me)) return@data                 // règle : seul l'auteur supprime
            val convId = conversationIdOf(m) ?: return@data
            m.delete()
            replies.remove(messageId)
            reactions.remove(messageId)
            refreshMessages(convId)
            touch()
        }
    }

    override fun react(messageId: Long, emoji: String) {
        val current = reactions[messageId] ?: emptyMap()
        reactions[messageId] = current + (emoji to ((current[emoji] ?: 0) + 1))
        val convId = perConversation.entries
            .firstOrNull { e -> e.value.value.any { it.id == messageId } }?.key ?: return
        flow(convId).value = flow(convId).value.map {
            if (it.id == messageId) it.copy(reactions = reactions[messageId] ?: emptyMap()) else it
        }
    }

    override fun markRead(conversationId: Long) {
        // Rien à faire : sans serveur, aucun message n'est jamais « non lu ».
    }

    private fun setFlag(set: MutableSet<Long>, id: Long, value: Boolean) {
        if (value) set.add(id) else set.remove(id)
        convs.value = convs.value.map {
            if (it.id == id) it.copy(pinned = id in pinned, muted = id in muted, archived = id in archived) else it
        }
    }

    override fun setPinned(conversationId: Long, value: Boolean) = setFlag(pinned, conversationId, value)
    override fun setMuted(conversationId: Long, value: Boolean) = setFlag(muted, conversationId, value)
    override fun setArchived(conversationId: Long, value: Boolean) = setFlag(archived, conversationId, value)

    // CORRIGÉ : fonction réécrite (runBlocking + liste de participants construite à part)
    override fun createConversation(title: String): Long {
        val me = meId() ?: return -1L
        val name = title.trim()
        if (name.isEmpty()) return -1L
        // La fonction du contrat n'est pas « suspend » : runBlocking attend le résultat.
        return runBlocking {
            TGate.dataResult(-1L) {
                val creator = Utilisateur.tms.get(me) ?: return@dataResult -1L
                // Si le titre est le nom d'un autre utilisateur, il rejoint la conversation.
                val other = Utilisateur.tms
                    .build { filter(it.nom eq name).sub(1) }
                    .firstOrNull()
                // On prépare les participants dans une liste Kotlin ordinaire, puis on l'affecte d'un bloc.
                val members = mutableListOf(creator)
                if (other != null && other._id_.toLong() != me) members.add(other)

                val conv = ConversationModel()
                conv.titre_ = name
                conv.creeLe_ = nowLocal()
                conv.participants_ = members
                conv.save()
                val id = ConversationModel.tms.last()?._id_?.toLong() ?: -1L
                refreshConversations()
                id
            }
        }
    }
}