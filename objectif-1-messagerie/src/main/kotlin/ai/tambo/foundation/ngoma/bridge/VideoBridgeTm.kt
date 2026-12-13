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

    // Règles d'auteur : vrai si l'utilisateur connecté est l'auteur de la publication / du commentaire
    context(TmsScope)
    private fun isPostAuthor(p: PostModel): Boolean =
        me != 0 && p.author.available() && p.author_._id_ == me.toLong()

    context(TmsScope)
    private fun isCommentAuthor(c: CommentModel): Boolean =
        me != 0 && c.author.available() && c.author_._id_ == me.toLong()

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
        // Refusé : personne de connecté, ou ni légende ni média
        if (authorId == 0 || (cleanCaption.isEmpty() && cleanPath.isEmpty())) {
            return Post(id = -1L, authorId = authorId, caption = "", mediaPath = "", time = now)
        }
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

    override fun editPost(postId: Long, caption: String) {
        val cleanCaption = caption.trim()
        var allowed = false
        runDb {
            val found = PostModel.tms.get(postId) ?: return@runDb
            if (!isPostAuthor(found)) return@runDb
            if (cleanCaption.isEmpty() && found.mediaPath_.isEmpty()) return@runDb   // ni légende ni média
            found.content_ = cleanCaption
            found.edited_ = true
            found.update()
            allowed = true
        }
        if (!allowed) return
        _posts.update { list ->
            list.map { if (it.id == postId) it.copy(caption = cleanCaption, edited = true) else it }
        }
    }

    // Supprime la publication ET ses commentaires et likes (cascade), seulement par son auteur
    override fun removePost(postId: Long) {
        var allowed = false
        runDb {
            val post = PostModel.tms.get(postId) ?: return@runDb
            if (!isPostAuthor(post)) return@runDb
            allowed = true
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
            post.delete()
        }
        if (!allowed) return
        _posts.update { list -> list.filterNot { it.id == postId } }
        commentFlows.remove(postId)
    }

    // Un seul like par utilisateur : c'est la base qui décide (bascule)
    override fun toggleLike(postId: Long) {
        val uid = me
        if (uid == 0) return
        var result: Set<Int>? = null
        runDb {
            val post = PostModel.tms.get(postId) ?: return@runDb
            val user = UserModel.tms.get(uid.toLong()) ?: return@runDb
            val mine = LikeModel.tms.all().filter {
                it.post.available() && it.user.available() &&
                        it.post_._id_ == postId && it.user_._id_ == uid.toLong()
            }
            if (mine.isEmpty()) {
                val lm = LikeModel()
                lm.post_ = post
                lm.user_ = user
                lm.save()
            } else {
                mine.forEach { it.delete() }          // supprime aussi d'éventuels doublons
            }
            result = LikeModel.tms.all()
                .filter { it.post.available() && it.user.available() && it.post_._id_ == postId }
                .map { it.user_._id_.toInt() }
                .toSet()
        }
        val likes = result ?: return
        _posts.update { list -> list.map { if (it.id == postId) it.copy(likes = likes) else it } }
    }

    // ---------- Commentaires ----------

    override fun addComment(postId: Long, text: String, parentId: Long?) {
        val cleanText = text.trim()
        val now = System.currentTimeMillis()
        val authorId = me
        if (cleanText.isEmpty() || authorId == 0) return   // contenu vide refusé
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
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return                 // contenu vide refusé
        var allowed = false
        runDb {
            val found = CommentModel.tms.get(commentId) ?: return@runDb
            if (!isCommentAuthor(found) || found.deleted_) return@runDb
            found.content_ = cleanText
            found.edited_ = true
            found.update()
            allowed = true
        }
        if (!allowed) return
        commentFlows.values.forEach { flow ->
            flow.update { list ->
                list.map { if (it.id == commentId) it.copy(text = cleanText, edited = true) else it }
            }
        }
    }

    override fun removeComment(commentId: Long) {
        var allowed = false
        runDb {
            val found = CommentModel.tms.get(commentId) ?: return@runDb
            if (!isCommentAuthor(found)) return@runDb
            found.deleted_ = true
            found.content_ = ""
            found.update()
            allowed = true
        }
        if (!allowed) return
        commentFlows.values.forEach { flow ->
            flow.update { list ->
                list.map { if (it.id == commentId) it.copy(deleted = true, text = "") else it }
            }
        }
    }

    override fun toggleCommentLike(commentId: Long) {
        val uid = me
        if (uid == 0) return
        var result: Set<Int>? = null
        runDb {
            val comment = CommentModel.tms.get(commentId) ?: return@runDb
            val user = UserModel.tms.get(uid.toLong()) ?: return@runDb
            val mine = CommentLikeModel.tms.all().filter {
                it.comment.available() && it.user.available() &&
                        it.comment_._id_ == commentId && it.user_._id_ == uid.toLong()
            }
            if (mine.isEmpty()) {
                val clm = CommentLikeModel()
                clm.comment_ = comment
                clm.user_ = user
                clm.save()
            } else {
                mine.forEach { it.delete() }
            }
            result = CommentLikeModel.tms.all()
                .filter { it.comment.available() && it.user.available() && it.comment_._id_ == commentId }
                .map { it.user_._id_.toInt() }
                .toSet()
        }
        val likes = result ?: return
        commentFlows.values.forEach { flow ->
            flow.update { list -> list.map { if (it.id == commentId) it.copy(likes = likes) else it } }
        }
    }
}
