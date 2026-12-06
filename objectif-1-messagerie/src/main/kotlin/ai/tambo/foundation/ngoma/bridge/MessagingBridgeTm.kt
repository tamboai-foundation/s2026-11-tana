package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Conversation as ConversationModel
import ai.tambo.foundation.ngoma.models.Message as MessageModel
import ai.tambo.foundation.ngoma.models.User as UserModel
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking



class MessagingBridgeTm(private val account: AccountBridge) : MessagingBridge {

    // Utilisateur connecté (0 si personne)
    private val me: Int get() = account.user.value?.id ?: 0

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    override val conversations: StateFlow<List<Conversation>> = _conversations

    private val messageFlows = mutableMapOf<Long, MutableStateFlow<List<Message>>>()

    init {
        loadFromDb()
    }

    private fun flowFor(conversationId: Long): MutableStateFlow<List<Message>> =
        messageFlows.getOrPut(conversationId) { MutableStateFlow(emptyList()) }

    // Exécute du code dans la base (TGate.data) et attend la fin
    private fun runDb(block: context(TmsScope) () -> Unit) {
        val done = CompletableDeferred<Unit>()
        TGate.data {
            try {
                block(currentTmsScope())
                done.complete(Unit)
            } catch (e: Throwable) {
                e.printStackTrace()          // pour voir les erreurs de base
                done.completeExceptionally(e)
            }
        }
        runCatching { runBlocking { done.await() } }
    }

    // Réactions stockées en texte : "👍:2,❤️:1"
    private fun parseReactions(raw: String): Map<String, Int> {
        if (raw.isBlank()) return emptyMap()
        return raw.split(",").mapNotNull { entry ->
            val parts = entry.split(":")
            if (parts.size == 2) parts[0] to (parts[1].toIntOrNull() ?: 1) else null
        }.toMap()
    }

    private fun formatReactions(map: Map<String, Int>): String =
        map.entries.joinToString(",") { "${it.key}:${it.value}" }

    // Lit la base au démarrage et remplit les flux observés par les écrans
    private fun loadFromDb() {
        runDb {
            val convList = ConversationModel.tms.all().map { c ->
                Conversation(
                    id = c._id_,
                    title = c.title_,
                    unread = c.unread_.toInt(),
                    pinned = c.pinned_,
                    muted = c.muted_,
                    archived = c.archived_,
                )
            }
            _conversations.value = convList

            val msgModels = MessageModel.tms.all()
            val grouped = mutableMapOf<Long, MutableList<Message>>()
            for (m in msgModels) {
                if (!m.conversation.available()) continue
                val cid = m.conversation_._id_
                val authorId = if (m.sender.available()) m.sender_._id_.toInt() else 0
                grouped.getOrPut(cid) { mutableListOf() }.add(
                    Message(
                        id = m._id_,
                        conversationId = cid,
                        authorId = authorId,
                        text = m.content_,
                        time = m.createdAt_,
                        replyToId = if (m.replyToId_ > 0) m.replyToId_ else null,
                        edited = m.edited_,
                        deleted = m.deleted_,
                        reactions = parseReactions(m.reactions_),
                    )
                )
            }
            for ((cid, list) in grouped) {
                flowFor(cid).value = list.sortedBy { it.time }
            }
            println("Chargé : ${convList.size} conversations, ${msgModels.size} messages")
        }
    }

    // ---------- Lecture ----------

    override fun messages(conversationId: Long): StateFlow<List<Message>> = flowFor(conversationId)

    override fun lastMessage(conversationId: Long): Message? =
        flowFor(conversationId).value.lastOrNull { !it.deleted }

    // ---------- Création ----------

    override fun createConversation(title: String): Long {
        val cleanTitle = title.trim()
        var savedId = 0L
        runDb {
            val m = ConversationModel()
            m.title_ = cleanTitle
            m.save()
            savedId = m._id_
        }
        _conversations.update { it + Conversation(id = savedId, title = cleanTitle) }
        flowFor(savedId)
        return savedId
    }

    override fun send(conversationId: Long, text: String, replyToId: Long?) {
        val now = System.currentTimeMillis()
        val authorId = me
        var savedId = 0L
        runDb {
            val m = MessageModel()
            ConversationModel.tms.get(conversationId)?.let { m.conversation_ = it }
            UserModel.tms.get(authorId.toLong())?.let { m.sender_ = it }
            m.content_ = text
            m.createdAt_ = now
            m.replyToId_ = replyToId ?: 0L
            m.save()
            savedId = m._id_
        }
        val msg = Message(
            id = savedId,
            conversationId = conversationId,
            authorId = authorId,
            text = text,
            time = now,
            replyToId = replyToId,
        )
        flowFor(conversationId).update { it + msg }
    }

    // ---------- Modification des messages ----------

    private fun patchMessage(id: Long, change: (MessageModel) -> Unit) {
        runDb {
            val found = MessageModel.tms.get(id)
            if (found != null) {
                change(found)
                found.update()
            }
        }
    }

    override fun edit(messageId: Long, text: String) {
        messageFlows.values.forEach { flow ->
            flow.update { msgs ->
                msgs.map { if (it.id == messageId) it.copy(text = text, edited = true) else it }
            }
        }
        patchMessage(messageId) {
            it.content_ = text
            it.edited_ = true
        }
    }

    override fun delete(messageId: Long) {
        messageFlows.values.forEach { flow ->
            flow.update { msgs ->
                msgs.map { if (it.id == messageId) it.copy(deleted = true, text = "") else it }
            }
        }
        patchMessage(messageId) {
            it.deleted_ = true
            it.content_ = ""
        }
    }

    override fun react(messageId: Long, emoji: String) {
        var updated = ""
        messageFlows.values.forEach { flow ->
            flow.update { msgs ->
                msgs.map { m ->
                    if (m.id != messageId) m else {
                        val next = m.reactions.toMutableMap()
                        next[emoji] = (next[emoji] ?: 0) + 1
                        updated = formatReactions(next)
                        m.copy(reactions = next)
                    }
                }
            }
        }
        patchMessage(messageId) { it.reactions_ = updated }
    }

    // ---------- Modification des conversations ----------

    private fun patchConversation(
        id: Long,
        ui: (Conversation) -> Conversation,
        db: (ConversationModel) -> Unit,
    ) {
        _conversations.update { list -> list.map { if (it.id == id) ui(it) else it } }
        runDb {
            val found = ConversationModel.tms.get(id)
            if (found != null) {
                db(found)
                found.update()
            }
        }
    }

    override fun markRead(conversationId: Long) =
        patchConversation(conversationId, { it.copy(unread = 0) }, { it.unread_ = 0 })

    override fun setPinned(conversationId: Long, value: Boolean) =
        patchConversation(conversationId, { it.copy(pinned = value) }, { it.pinned_ = value })

    override fun setMuted(conversationId: Long, value: Boolean) =
        patchConversation(conversationId, { it.copy(muted = value) }, { it.muted_ = value })

    override fun setArchived(conversationId: Long, value: Boolean) =
        patchConversation(conversationId, { it.copy(archived = value) }, { it.archived_ = value })
}