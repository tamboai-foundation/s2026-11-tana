package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Commentaire
import ai.tambo.foundation.ngoma.models.Like
import ai.tambo.foundation.ngoma.models.Publication
import ai.tambo.foundation.ngoma.models.Utilisateur
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

class VideoBridgeTm(private val account: AccountBridge) : VideoBridge {

    // Utilisateur connecté (0 si personne)
    private val me: Int get() = account.user.value?.id ?: 0

    private val _posts = MutableStateFlow<List<Post>>(emptyList())
    override val posts: StateFlow<List<Post>> = _posts

    private val commentFlows = mutableMapOf<Long, MutableStateFlow<List<PostComment>>>()

    // Pas de champ dans les modèles pour ces deux informations : elles restent en mémoire
    private val commentLikes = mutableMapOf<Long, Set<Int>>()
    private val mediaPaths = mutableMapOf<Long, String>()

    init {
        loadFromDb()
    }

    private fun commentsFlowFor(postId: Long): MutableStateFlow<List<PostComment>> =
        commentFlows.getOrPut(postId) { MutableStateFlow(emptyList()) }

    private fun LocalDateTime.toMillis(): Long = toInstant(TimeZone.UTC).toEpochMilliseconds()
    private fun nowDate(): LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.UTC)

    private fun findComment(id: Long): PostComment? =
        commentFlows.values.flatMap { it.value }.firstOrNull { it.id == id }

    // ---------- Lecture au démarrage ----------

    private fun loadFromDb() {
        val done = CompletableDeferred<Unit>()
        TGate.data {
            try {
                // Likes des publications : publication -> utilisateurs
                val likesByPost = mutableMapOf<Long, MutableSet<Int>>()
                for (l in Like.tms.all()) {
                    if (!l.publication.available() || !l.utilisateur.available()) continue
                    likesByPost.getOrPut(l.publication_._id_) { mutableSetOf() }
                        .add(l.utilisateur_._id_.toInt())
                }

                val loaded = Publication.tms.all().map { p ->
                    Post(
                        id = p._id_,
                        authorId = if (p.auteur.available()) p.auteur_._id_.toInt() else 0,
                        caption = p.legende_,
                        mediaPath = "",
                        time = p.creeLe_.toMillis(),
                        likes = likesByPost[p._id_]?.toSet() ?: emptySet(),
                    )
                }.sortedByDescending { it.time }
                _posts.value = loaded

                val byPost = mutableMapOf<Long, MutableList<PostComment>>()
                for (c in Commentaire.tms.all()) {
                    if (!c.publication.available()) continue
                    val pid = c.publication_._id_
                    byPost.getOrPut(pid) { mutableListOf() }.add(
                        PostComment(
                            id = c._id_,
                            postId = pid,
                            authorId = if (c.auteur.available()) c.auteur_._id_.toInt() else 0,
                            text = c.texte_,
                            time = c.creeLe_.toMillis(),
                            parentId = if (c.parent.available()) c.parent_._id_ else null,
                        )
                    )
                }
                for ((pid, list) in byPost) {
                    commentsFlowFor(pid).value = list.sortedBy { it.time }
                }
                println("Chargé : ${loaded.size} publications, ${byPost.values.sumOf { it.size }} commentaires")
                done.complete(Unit)
            } catch (e: Throwable) {
                e.printStackTrace()
                done.completeExceptionally(e)
            }
        }
        try {
            runBlocking { done.await() }
        } catch (e: Throwable) {
            println("Erreur au chargement : ${e.message}")
        }
    }

    override fun comments(postId: Long): StateFlow<List<PostComment>> = commentsFlowFor(postId)

    // ---------- Publications ----------

    override fun publish(caption: String, mediaPath: String?): Post {
        val cleanCaption = caption.trim()
        val authorId = me
        val now = nowDate()
        val saved = CompletableDeferred<Long>()

        TGate.data {
            try {
                val m = Publication()
                Utilisateur.tms.get(authorId.toLong())?.let { m.auteur_ = it }
                m.legende_ = cleanCaption
                m.creeLe_ = now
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
            println("Erreur publication : ${e.message}")
            -1L
        }

        if (!mediaPath.isNullOrBlank()) mediaPaths[savedId] = mediaPath.trim()
        val post = Post(
            id = savedId,
            authorId = authorId,
            caption = cleanCaption,
            mediaPath = mediaPaths[savedId] ?: "",
            time = now.toMillis(),
        )
        _posts.update { listOf(post) + it }
        commentsFlowFor(savedId)
        return post
    }

    // Règle métier : seul l'auteur modifie sa publication
    override fun editPost(postId: Long, caption: String) {
        val post = _posts.value.firstOrNull { it.id == postId } ?: return
        if (post.authorId != me) return
        val cleanCaption = caption.trim()
        _posts.update { list ->
            list.map { if (it.id == postId) it.copy(caption = cleanCaption, edited = true) else it }
        }
        TGate.data {
            try {
                val found = Publication.tms.get(postId)
                if (found != null) {
                    found.legende_ = cleanCaption
                    found.update()
                }
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    // Règle métier : seul l'auteur supprime sa publication ; on supprime aussi ses commentaires et ses likes
    override fun removePost(postId: Long) {
        val post = _posts.value.firstOrNull { it.id == postId } ?: return
        if (post.authorId != me) return
        _posts.update { list -> list.filterNot { it.id == postId } }
        commentFlows.remove(postId)
        TGate.data {
            try {
                for (c in Commentaire.tms.all()) {
                    if (c.publication.available() && c.publication_._id_ == postId) c.delete()
                }
                for (l in Like.tms.all()) {
                    if (l.publication.available() && l.publication_._id_ == postId) l.delete()
                }
                Publication.tms.get(postId)?.delete()
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    // ---------- Likes ----------

    // Règle métier : un seul like par personne (le même appel ajoute ou retire)
    override fun toggleLike(postId: Long) {
        val uid = me
        if (uid == 0) return
        var added = false
        _posts.update { list ->
            list.map { p ->
                if (p.id != postId) p else {
                    val likes = p.likes.toMutableSet()
                    added = likes.add(uid)
                    if (!added) likes.remove(uid)
                    p.copy(likes = likes)
                }
            }
        }
        val shouldAdd = added
        TGate.data {
            try {
                val existing = Like.tms.all().firstOrNull { l ->
                    l.publication.available() && l.utilisateur.available() &&
                            l.publication_._id_ == postId && l.utilisateur_._id_ == uid.toLong()
                }
                if (shouldAdd && existing == null) {
                    val lm = Like()
                    Publication.tms.get(postId)?.let { lm.publication_ = it }
                    Utilisateur.tms.get(uid.toLong())?.let { lm.utilisateur_ = it }
                    lm.creeLe_ = nowDate()
                    lm.save()
                } else if (!shouldAdd && existing != null) {
                    existing.delete()
                }
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    // ---------- Commentaires ----------

    override fun addComment(postId: Long, text: String, parentId: Long?) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return
        val authorId = me
        val now = nowDate()
        val saved = CompletableDeferred<Long>()

        TGate.data {
            try {
                val m = Commentaire()
                Publication.tms.get(postId)?.let { m.publication_ = it }
                Utilisateur.tms.get(authorId.toLong())?.let { m.auteur_ = it }
                if (parentId != null) Commentaire.tms.get(parentId)?.let { m.parent_ = it }
                m.texte_ = cleanText
                m.creeLe_ = now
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
            println("Erreur commentaire : ${e.message}")
            -1L
        }

        val comment = PostComment(
            id = savedId,
            postId = postId,
            authorId = authorId,
            text = cleanText,
            time = now.toMillis(),
            parentId = parentId,
        )
        commentsFlowFor(postId).update { it + comment }
    }

    // Règle métier : seul l'auteur modifie son commentaire
    override fun editComment(commentId: Long, text: String) {
        val comment = findComment(commentId) ?: return
        if (comment.authorId != me) return
        val cleanText = text.trim()
        commentFlows.values.forEach { flow ->
            flow.update { list ->
                list.map { if (it.id == commentId) it.copy(text = cleanText, edited = true) else it }
            }
        }
        TGate.data {
            try {
                val found = Commentaire.tms.get(commentId)
                if (found != null) {
                    found.texte_ = cleanText
                    found.update()
                }
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    // Règle métier : seul l'auteur supprime son commentaire ; ses réponses sont supprimées avec lui
    override fun removeComment(commentId: Long) {
        val comment = findComment(commentId) ?: return
        if (comment.authorId != me) return
        commentFlows.values.forEach { flow ->
            flow.update { list -> list.filterNot { it.id == commentId || it.parentId == commentId } }
        }
        TGate.data {
            try {
                for (c in Commentaire.tms.all()) {
                    if (c.parent.available() && c.parent_._id_ == commentId) c.delete()
                }
                Commentaire.tms.get(commentId)?.delete()
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    // Pas de modèle pour les likes de commentaires : ils restent en mémoire
    override fun toggleCommentLike(commentId: Long) {
        val uid = me
        if (uid == 0) return
        val current = commentLikes[commentId] ?: emptySet()
        val likes = if (uid in current) current - uid else current + uid
        commentLikes[commentId] = likes
        commentFlows.values.forEach { flow ->
            flow.update { list -> list.map { if (it.id == commentId) it.copy(likes = likes) else it } }
        }
    }
}