package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Comment as CommentModel
import ai.tambo.foundation.ngoma.models.CommentLike as CommentLikeModel
import ai.tambo.foundation.ngoma.models.Like as LikeModel
import ai.tambo.foundation.ngoma.models.Post as PostModel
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

class VideoBridgeTm(private val account: AccountBridge) : VideoBridge {

    // Utilisateur connecté (0 si personne)
    private val me: Int get() = account.user.value?.id ?: 0

    private val _posts = MutableStateFlow<List<Post>>(emptyList())
    override val posts: StateFlow<List<Post>> = _posts

    private val commentFlows = mutableMapOf<Long, MutableStateFlow<List<PostComment>>>()

    init {
        loadFromDb()
    }

    private fun commentsFlowFor(postId: Long): MutableStateFlow<List<PostComment>> =
        commentFlows.getOrPut(postId) { MutableStateFlow(emptyList()) }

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

    // Lit la base au démarrage et remplit les flux observés par les écrans
    private fun loadFromDb() {
        runDb {
            // Likes des publications : postId -> ensemble des utilisateurs
            val likesByPost = mutableMapOf<Long, MutableSet<Int>>()
            for (l in LikeModel.tms.all()) {
                if (!l.post.available() || !l.user.available()) continue
                likesByPost.getOrPut(l.post_._id_) { mutableSetOf() }.add(l.user_._id_.toInt())
            }

            val loadedPosts = PostModel.tms.all().map { p ->
                Post(
                    id = p._id_,
                    authorId = if (p.author.available()) p.author_._id_.toInt() else 0,
                    caption = p.content_,
                    mediaPath = p.mediaPath_,
                    time = p.createdAt_,
                    edited = p.edited_,
                    likes = likesByPost[p._id_]?.toSet() ?: emptySet(),
                )
            }.sortedByDescending { it.time }
            _posts.value = loadedPosts

            // Likes des commentaires
            val likesByComment = mutableMapOf<Long, MutableSet<Int>>()
            for (cl in CommentLikeModel.tms.all()) {
                if (!cl.comment.available() || !cl.user.available()) continue
                likesByComment.getOrPut(cl.comment_._id_) { mutableSetOf() }.add(cl.user_._id_.toInt())
            }

            val commentsByPost = mutableMapOf<Long, MutableList<PostComment>>()
            for (c in CommentModel.tms.all()) {
                if (!c.post.available()) continue
                val pid = c.post_._id_
                commentsByPost.getOrPut(pid) { mutableListOf() }.add(
                    PostComment(
                        id = c._id_,
                        postId = pid,
                        authorId = if (c.author.available()) c.author_._id_.toInt() else 0,
                        text = c.content_,
                        time = c.createdAt_,
                        parentId = if (c.parent.available()) c.parent_._id_ else null,   // F1-15 : relation
                        edited = c.edited_,
                        deleted = c.deleted_,
                        likes = likesByComment[c._id_]?.toSet() ?: emptySet(),
                    )
                )
            }
            for ((pid, list) in commentsByPost) {
                commentsFlowFor(pid).value = list.sortedBy { it.time }
            }
            println("Chargé : ${loadedPosts.size} publications")
        }
    }

    override fun comments(postId: Long): StateFlow<List<PostComment>> = commentsFlowFor(postId)

    // ---------- Publications ----------

    override fun publish(caption: String, mediaPath: String?): Post {
        val cleanCaption = caption.trim()
        val cleanPath = mediaPath?.trim().orEmpty()
        val now = System.currentTimeMillis()
        val authorId = me
        var savedId = 0L
        runDb {
            val m = PostModel()
            UserModel.tms.get(authorId.toLong())?.let { m.author_ = it }
            m.content_ = cleanCaption
            m.mediaPath_ = cleanPath
            m.createdAt_ = now
            m.save()
            savedId = m._id_
        }
        val post = Post(
            id = savedId,
            authorId = authorId,
            caption = cleanCaption,
            mediaPath = cleanPath,
            time = now,
        )
        _posts.update { listOf(post) + it }
        commentsFlowFor(savedId)
        return post
    }

    // Retrouve un commentaire dans les listes en mémoire (pour vérifier son auteur)
    private fun findComment(id: Long): PostComment? =
        commentFlows.values.flatMap { it.value }.firstOrNull { it.id == id }

    override fun editPost(postId: Long, caption: String) {
        // Règle : seul l'auteur modifie sa publication, légende non vide
        val target = _posts.value.firstOrNull { it.id == postId } ?: return
        if (target.authorId != me || caption.isBlank()) return
        val cleanCaption = caption.trim()
        _posts.update { list ->
            list.map { if (it.id == postId) it.copy(caption = cleanCaption, edited = true) else it }
        }
        runDb {
            val found = PostModel.tms.get(postId)
            if (found != null) {
                found.content_ = cleanCaption
                found.edited_ = true
                found.update()
            }
        }
    }

    // Supprime la publication ET ses commentaires et likes (cascade)
    override fun removePost(postId: Long) {
        // Règle : seul l'auteur supprime sa publication
        val target = _posts.value.firstOrNull { it.id == postId } ?: return
        if (target.authorId != me) return
        _posts.update { list -> list.filterNot { it.id == postId } }
        commentFlows.remove(postId)
        runDb {
            for (c in CommentModel.tms.all()) {
                if (!c.post.available() || c.post_._id_ != postId) continue
                for (cl in CommentLikeModel.tms.all()) {
                    if (cl.comment.available() && cl.comment_._id_ == c._id_) cl.delete()
                }
                c.delete()
            }
            for (l in LikeModel.tms.all()) {
                if (l.post.available() && l.post_._id_ == postId) l.delete()
            }
            PostModel.tms.get(postId)?.delete()
        }
    }

    override fun toggleLike(postId: Long) {
        val uid = me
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
        runDb {
            val existing = LikeModel.tms.all().firstOrNull { l ->
                l.post.available() && l.user.available() &&
                        l.post_._id_ == postId && l.user_._id_ == uid.toLong()
            }
            if (added && existing == null) {
                val lm = LikeModel()
                PostModel.tms.get(postId)?.let { lm.post_ = it }
                UserModel.tms.get(uid.toLong())?.let { lm.user_ = it }
                lm.save()
            } else if (!added && existing != null) {
                existing.delete()
            }
        }
    }

    // ---------- Commentaires ----------

    override fun addComment(postId: Long, text: String, parentId: Long?) {
        // Règles : connecté, commentaire non vide, pas de réponse à un commentaire supprimé
        if (me == 0 || text.isBlank()) return
        if (parentId != null && findComment(parentId)?.deleted == true) return
        val cleanText = text.trim()
        val now = System.currentTimeMillis()
        val authorId = me
        var savedId = 0L
        runDb {
            val m = CommentModel()
            PostModel.tms.get(postId)?.let { m.post_ = it }
            UserModel.tms.get(authorId.toLong())?.let { m.author_ = it }
            m.content_ = cleanText
            m.createdAt_ = now
            if (parentId != null) CommentModel.tms.get(parentId)?.let { m.parent_ = it }   // F1-15 : relation
            m.save()
            savedId = m._id_
        }
        val comment = PostComment(
            id = savedId,
            postId = postId,
            authorId = authorId,
            text = cleanText,
            time = now,
            parentId = parentId,
        )
        commentsFlowFor(postId).update { it + comment }
    }

    override fun editComment(commentId: Long, text: String) {
        // Règle : seul l'auteur modifie son commentaire, jamais un commentaire supprimé ni vide
        val target = findComment(commentId) ?: return
        if (target.authorId != me || target.deleted || text.isBlank()) return
        val cleanText = text.trim()
        commentFlows.values.forEach { flow ->
            flow.update { list ->
                list.map { if (it.id == commentId) it.copy(text = cleanText, edited = true) else it }
            }
        }
        runDb {
            val found = CommentModel.tms.get(commentId)
            if (found != null) {
                found.content_ = cleanText
                found.edited_ = true
                found.update()
            }
        }
    }

    override fun removeComment(commentId: Long) {
        // Règle : seul l'auteur supprime son commentaire
        val target = findComment(commentId) ?: return
        if (target.authorId != me || target.deleted) return
        commentFlows.values.forEach { flow ->
            flow.update { list ->
                list.map { if (it.id == commentId) it.copy(deleted = true, text = "") else it }
            }
        }
        runDb {
            val found = CommentModel.tms.get(commentId)
            if (found != null) {
                found.deleted_ = true
                found.content_ = ""
                found.update()
            }
        }
    }

    override fun toggleCommentLike(commentId: Long) {
        val uid = me
        var added = false
        commentFlows.values.forEach { flow ->
            flow.update { list ->
                list.map { c ->
                    if (c.id != commentId) c else {
                        val likes = c.likes.toMutableSet()
                        added = likes.add(uid)
                        if (!added) likes.remove(uid)
                        c.copy(likes = likes)
                    }
                }
            }
        }
        runDb {
            val existing = CommentLikeModel.tms.all().firstOrNull { cl ->
                cl.comment.available() && cl.user.available() &&
                        cl.comment_._id_ == commentId && cl.user_._id_ == uid.toLong()
            }
            if (added && existing == null) {
                val clm = CommentLikeModel()
                CommentModel.tms.get(commentId)?.let { clm.comment_ = it }
                UserModel.tms.get(uid.toLong())?.let { clm.user_ = it }
                clm.save()
            } else if (!added && existing != null) {
                existing.delete()
            }
        }
    }
}