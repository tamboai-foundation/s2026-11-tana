package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Conversation as ConversationModel
import ai.tambo.foundation.ngoma.models.ConversationMember
import ai.tambo.foundation.ngoma.models.Message as MessageModel
import ai.tambo.foundation.ngoma.models.Reaction as ReactionModel
import ai.tambo.foundation.ngoma.models.User as UserModel
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap

class MessagingBridgeTm(private val account: AccountBridge) : MessagingBridge {

    // Utilisateur connecté (0 si personne)
    private val me: Int get() = account.user.value?.id ?: 0

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    override val conversations: StateFlow<List<Conversation>> = _conversations

    private val messageFlows = ConcurrentHashMap<Long, MutableStateFlow<List<Message>>>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // À chaque connexion ou déconnexion, on recharge les conversations de l'utilisateur
        scope.launch { account.user.collect { loadFromDb() } }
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

    // Compte les réactions d'un message par emoji (une ligne Reaction par personne et par emoji)
    context(TmsScope)
    private fun countReactions(msg: MessageModel): Map<String, Int> =
        ReactionModel.tms
            .build { filter(it.message eq msg).sub(1000) }
            .map { it.emoji_ }
            .groupingBy { it }
            .eachCount()

    // Lit la base et ne garde que les conversations dont l'utilisateur connecté est membre
    private fun loadFromDb() {
        val userId = me
        runDb {
            val user = if (userId == 0) null else UserModel.tms.get(userId.toLong())

            val myMemberships: Map<Long, ConversationMember> =
                if (user == null) emptyMap()
                else ConversationMember.tms
                    .build { filter(it.user eq user) }
                    .filter { it.conversation.available() }
                    .associateBy { it.conversation_._id_ }

            val convList = ConversationModel.tms.all()
                .filter { it._id_ in myMemberships.keys }
                .map { c ->
                    val mb = myMemberships[c._id_]
                    Conversation(
                        id = c._id_,
                        // PR 2 : le titre propre au membre, sinon celui de la conversation
                        title = mb?.title_?.takeIf { it.isNotEmpty() } ?: c.title_,
                        unread = mb?.unread_?.toInt() ?: 0,
                        pinned = mb?.pinned_ ?: false,
                        muted = mb?.muted_ ?: false,
                        archived = mb?.archived_ ?: false,
                    )
                }
            _conversations.value = convList
            val visible = convList.map { it.id }.toSet()

            // Toutes les réactions, regroupées par message puis par emoji
            val reactionsByMessage = mutableMapOf<Long, MutableMap<String, Int>>()
            for (r in ReactionModel.tms.all()) {
                if (!r.message.available()) continue
                val perEmoji = reactionsByMessage.getOrPut(r.message_._id_) { mutableMapOf() }
                perEmoji[r.emoji_] = (perEmoji[r.emoji_] ?: 0) + 1
            }

            val msgModels = MessageModel.tms.all()
            val grouped = mutableMapOf<Long, MutableList<Message>>()
            for (m in msgModels) {
                if (!m.conversation.available()) continue
                val cid = m.conversation_._id_
                if (cid !in visible) continue
                val authorId = if (m.sender.available()) m.sender_._id_.toInt() else 0
                grouped.getOrPut(cid) { mutableListOf() }.add(
                    Message(
                        id = m._id_,
                        conversationId = cid,
                        authorId = authorId,
                        text = m.content_,
                        time = m.createdAt_,
                        replyToId = if (m.replyTo.available()) m.replyTo_._id_ else null,
                        edited = m.edited_,
                        deleted = m.deleted_,
                        reactions = reactionsByMessage[m._id_] ?: emptyMap(),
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

    // PR 2 : enregistre l'appartenance d'un utilisateur à une conversation, avec le titre qu'il verra
    context(TmsScope)
    private fun addMember(conv: ConversationModel, user: UserModel, title: String) {
        val member = ConversationMember()
        member.conversation_ = conv
        member.user_ = user
        member.title_ = title
        member.save()
    }

    // Discussion directe : on cherche l'autre membre sans jamais deviner.
    // 1) identifiant ou username égal au titre ; 2) sinon nom égal au titre s'il est unique.
    context(TmsScope)
    private fun findDirectContact(title: String, creator: UserModel): UserModel? {
        val others = UserModel.tms.all().filter { it._id_ != creator._id_ }
        val byLogin = others.filter {
            it.identifier_ == title || (it.username_.isNotEmpty() && it.username_ == title)
        }
        if (byLogin.size == 1) return byLogin.first()
        if (byLogin.size > 1) return null
        val byName = others.filter { it.name_ == title }
        return if (byName.size == 1) byName.first() else null
    }

    // PR 2 : cherche une discussion directe (pas un groupe) qui existe déjà entre exactement ces deux utilisateurs
    context(TmsScope)
    private fun findDirectConversation(a: UserModel, b: UserModel): ConversationModel? {
        val mine = ConversationMember.tms
            .build { filter(it.user eq a).sub(500) }
            .filter { it.conversation.available() }
        for (mb in mine) {
            val conv = mb.conversation_
            if (conv.isGroup_) continue
            val memberIds = ConversationMember.tms
                .build { filter(it.conversation eq conv).sub(10) }
                .filter { it.user.available() }
                .map { it.user_._id_ }
                .toSet()
            if (memberIds == setOf(a._id_, b._id_)) return conv
        }
        return null
    }

    // PR 2 : titre par personne et pas de doublon pour une discussion directe
    override fun createConversation(title: String): Long {
        val cleanTitle = title.trim()
        val creatorId = me
        if (creatorId == 0 || cleanTitle.isEmpty()) return -1L
        var resultId = 0L
        var creatorTitle = cleanTitle
        var created = false
        runDb {
            val creator = UserModel.tms.get(creatorId.toLong()) ?: return@runDb
            val other = findDirectContact(cleanTitle, creator)

            if (other != null) {
                // Une discussion directe existe déjà entre ces deux personnes : on la réutilise
                val existing = findDirectConversation(creator, other)
                if (existing != null) {
                    resultId = existing._id_
                    return@runDb
                }
            }

            val conv = ConversationModel()
            conv.title_ = cleanTitle
            conv.isGroup_ = (other == null)          // pas d'autre membre trouvé : on la traite comme un groupe
            conv.save()
            resultId = conv._id_
            created = true

            if (other != null) {
                creatorTitle = other.name_
                addMember(conv, creator, other.name_)      // le créateur voit le nom de l'autre
                addMember(conv, other, creator.name_)      // l'autre voit le nom du créateur
            } else {
                addMember(conv, creator, cleanTitle)       // groupe : le titre saisi, créateur seul
            }
        }
        if (resultId == 0L) return -1L
        if (created) {
            _conversations.update { it + Conversation(id = resultId, title = creatorTitle) }
            flowFor(resultId)
        }
        return resultId
    }

    // Retrouve un message dans les listes en mémoire (pour vérifier son auteur)
    private fun findMessage(id: Long): Message? =
        messageFlows.values.flatMap { it.value }.firstOrNull { it.id == id }

    // PR 2 : l'envoi ajoute un message non lu pour chacun des autres membres de la conversation
    override fun send(conversationId: Long, text: String, replyToId: Long?) {
        val now = System.currentTimeMillis()
        val authorId = me
        // Règles : connecté, message non vide, et membre de la conversation
        if (authorId == 0 || text.isBlank()) return
        if (_conversations.value.none { it.id == conversationId }) return
        var savedId = 0L
        runDb {
            val conv = ConversationModel.tms.get(conversationId)
            val m = MessageModel()
            conv?.let { m.conversation_ = it }
            UserModel.tms.get(authorId.toLong())?.let { m.sender_ = it }
            m.content_ = text
            m.createdAt_ = now
            if (replyToId != null) MessageModel.tms.get(replyToId)?.let { m.replyTo_ = it }
            m.save()
            savedId = m._id_

            // Un message non lu de plus pour les autres membres (pas pour l'expéditeur)
            if (conv != null) {
                ConversationMember.tms
                    .build { filter(it.conversation eq conv).sub(50) }
                    .filter { it.user.available() && it.user_._id_ != authorId.toLong() }
                    .forEach { mb ->
                        mb.unread_ = mb.unread_ + 1
                        mb.update()
                    }
            }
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
        // Règle : seul l'auteur modifie son message, jamais un message supprimé, jamais un texte vide
        val msg = findMessage(messageId) ?: return
        if (msg.authorId != me || msg.deleted || text.isBlank()) return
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
        // Règle : seul l'auteur supprime son message
        val msg = findMessage(messageId) ?: return
        if (msg.authorId != me || msg.deleted) return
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

    // Réagir ajoute la réaction de l'utilisateur, ou la retire s'il avait déjà cet emoji
    override fun react(messageId: Long, emoji: String) {
        val userId = me
        if (userId == 0) return
        // Règle : on ne réagit que dans une conversation dont on est membre
        val target = findMessage(messageId) ?: return
        if (_conversations.value.none { it.id == target.conversationId }) return
        var counts: Map<String, Int> = emptyMap()
        runDb {
            val msg = MessageModel.tms.get(messageId) ?: return@runDb
            val user = UserModel.tms.get(userId.toLong()) ?: return@runDb
            val mine = ReactionModel.tms
                .build { filter((it.message eq msg) and (it.user eq user)) }
                .firstOrNull { it.emoji_ == emoji }
            if (mine != null) {
                mine.delete()
            } else {
                val r = ReactionModel()
                r.message_ = msg
                r.user_ = user
                r.emoji_ = emoji
                r.save()
            }
            counts = countReactions(msg)
        }
        messageFlows.values.forEach { flow ->
            flow.update { msgs ->
                msgs.map { if (it.id == messageId) it.copy(reactions = counts) else it }
            }
        }
    }

    // ---------- Réglages personnels d'une conversation ----------

    private fun patchConversation(
        id: Long,
        ui: (Conversation) -> Conversation,
        db: (ConversationMember) -> Unit,
    ) {
        _conversations.update { list -> list.map { if (it.id == id) ui(it) else it } }
        val userId = me
        if (userId == 0) return
        runDb {
            val conv = ConversationModel.tms.get(id) ?: return@runDb
            val user = UserModel.tms.get(userId.toLong()) ?: return@runDb
            val member = ConversationMember.tms
                .build { filter((it.conversation eq conv) and (it.user eq user)) }
                .firstOrNull()
            if (member != null) {
                db(member)
                member.update()
            }
        }
    }

    override fun markRead(conversationId: Long) =
        patchConversation(conversationId, { it.copy(unread = 0) }, { it.unread_ = 0 })

    // Épinglée et archivée s'excluent : épingler désarchive, archiver désépingle
    override fun setPinned(conversationId: Long, value: Boolean) =
        patchConversation(
            conversationId,
            { it.copy(pinned = value, archived = if (value) false else it.archived) },
            { it.pinned_ = value; if (value) it.archived_ = false },
        )

    override fun setMuted(conversationId: Long, value: Boolean) =
        patchConversation(conversationId, { it.copy(muted = value) }, { it.muted_ = value })

    override fun setArchived(conversationId: Long, value: Boolean) =
        patchConversation(
            conversationId,
            { it.copy(archived = value, pinned = if (value) false else it.pinned) },
            { it.archived_ = value; if (value) it.pinned_ = false },
        )
}