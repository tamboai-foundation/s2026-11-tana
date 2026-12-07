package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Commentaire
import ai.tambo.foundation.ngoma.models.Like
import ai.tambo.foundation.ngoma.models.Publication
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
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * Vraie implémentation des publications : publications, likes et commentaires enregistrés dans TModeler.
 * Le chemin du média, le drapeau « modifié » et les likes de commentaires restent en mémoire.
 */
class VideoBridgeTm(private val account: AccountBridge) : VideoBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val feed = MutableStateFlow<List<Post>>(emptyList())
    override val posts: StateFlow<List<Post>> = feed

    private val perPost = ConcurrentHashMap<Long, MutableStateFlow<List<PostComment>>>()

    // Gardés en mémoire (non enregistrés en base)
    private val mediaPaths = ConcurrentHashMap<Long, String>()          // publication -> chemin du média
    private val editedPosts = ConcurrentHashMap.newKeySet<Long>()
    private val editedComments = ConcurrentHashMap.newKeySet<Long>()
    private val commentLikes = ConcurrentHashMap<Long, Set<Int>>()      // commentaire -> utilisateurs

    init {
        // À chaque connexion ou déconnexion, on recharge le fil d'actualité.
        scope.launch {
            account.user.collect { TGate.data { refreshPosts() } }
        }
    }

    // ---------- Outils ----------

    private fun meId(): Long? = account.user.value?.id?.toLong()

    private fun nowLocal(): LocalDateTime =
        Instant.fromEpochMilliseconds(System.currentTimeMillis())
            .toLocalDateTime(TimeZone.currentSystemDefault())

    private fun millis(t: LocalDateTime): Long =
        t.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()

    private fun commentsFlow(postId: Long): MutableStateFlow<List<PostComment>> =
        perPost.getOrPut(postId) { MutableStateFlow(emptyList()) }

    // ---------- Traduction base -> écrans ----------

    context(TmsScope)
    private fun toPost(p: Publication): Post {
        val id = p._id_.toLong()
        val likers = Like.tms
            .build { filter(it.publication eq p).sub(1000) }
            .mapNotNull { if (it.utilisateur.available()) it.utilisateur_._id_.toInt() else null }
            .toSet()
        return Post(
            id = id,
            authorId = if (p.auteur.available()) p.auteur_._id_.toInt() else 0,
            caption = p.legende_,
            mediaPath = mediaPaths[id] ?: "",
            time = if (p.creeLe.exists()) millis(p.creeLe_) else 0L,
            edited = id in editedPosts,
            likes = likers,
        )
    }

    context(TmsScope)
    private fun toComment(c: Commentaire, postId: Long): PostComment {
        val id = c._id_.toLong()
        return PostComment(
            id = id,
            postId = postId,
            authorId = if (c.auteur.available()) c.auteur_._id_.toInt() else 0,
            text = c.texte_,
            time = if (c.creeLe.exists()) millis(c.creeLe_) else 0L,
            parentId = if (c.parent.available()) c.parent_._id_.toLong() else null,
            edited = id in editedComments,
            deleted = false,
            likes = commentLikes[id] ?: emptySet(),
        )
    }

    // ---------- Chargement depuis la base ----------

    context(TmsScope)
    private fun refreshPosts() {
        if (meId() == null) {
            feed.value = emptyList()
            return
        }
        feed.value = Publication.tms.all()
            .sortedByDescending { it._id_.toLong() }      // la plus récente en premier
            .take(200)
            .map { toPost(it) }
    }

    context(TmsScope)
    private fun refreshComments(postId: Long) {
        val pub = Publication.tms.get(postId) ?: return
        commentsFlow(postId).value = Commentaire.tms
            .build { filter(it.publication eq pub).order(-it._id).sub(500) }
            .reversed()                                   // du plus ancien au plus récent
            .map { toComment(it, postId) }
    }

    context(TmsScope)
    private fun isPostAuthor(p: Publication, userId: Long): Boolean =
        p.auteur.available() && p.auteur_._id_.toLong() == userId

    context(TmsScope)
    private fun isCommentAuthor(c: Commentaire, userId: Long): Boolean =
        c.auteur.available() && c.auteur_._id_.toLong() == userId

    // ---------- Contrat VideoBridge ----------

    override fun comments(postId: Long): StateFlow<List<PostComment>> {
        val existing = perPost[postId]
        if (existing != null) return existing
        val f = commentsFlow(postId)
        TGate.data { refreshComments(postId) }
        return f
    }

    override fun publish(caption: String, mediaPath: String?): Post {
        val me = meId()
        val text = caption.trim()
        val path = mediaPath.orEmpty()
        val empty = Post(-1L, 0, "", "", System.currentTimeMillis())
        // règle : une publication a une légende ou un média
        if (me == null || (text.isEmpty() && path.isBlank())) return empty
        // La fonction du contrat n'est pas « suspend » : runBlocking attend le résultat.
        val created: Post? = runBlocking {
            val result: Post? = TGate.dataResult(null) {
                val author = Utilisateur.tms.get(me) ?: return@dataResult null
                val p = Publication()
                p.auteur_ = author
                p.legende_ = text
                p.creeLe_ = nowLocal()
                p.save()
                val saved = Publication.tms.last() ?: return@dataResult null
                if (path.isNotBlank()) mediaPaths[saved._id_.toLong()] = path
                refreshPosts()
                toPost(saved)
            }
            result
        }
        return created ?: empty
    }

    override fun editPost(postId: Long, caption: String) {
        val me = meId() ?: return
        TGate.data {
            val p = Publication.tms.get(postId) ?: return@data
            if (!isPostAuthor(p, me)) return@data             // règle : seul l'auteur modifie
            p.legende_ = caption.trim()
            p.update()
            editedPosts.add(postId)
            refreshPosts()
        }
    }

    override fun removePost(postId: Long) {
        val me = meId() ?: return
        TGate.data {
            val p = Publication.tms.get(postId) ?: return@data
            if (!isPostAuthor(p, me)) return@data             // règle : seul l'auteur supprime
            Commentaire.tms.build { filter(it.publication eq p).sub(1000) }.forEach { it.delete() }
            Like.tms.build { filter(it.publication eq p).sub(1000) }.forEach { it.delete() }
            p.delete()
            mediaPaths.remove(postId)
            editedPosts.remove(postId)
            commentsFlow(postId).value = emptyList()
            refreshPosts()
        }
    }

    override fun toggleLike(postId: Long) {
        val me = meId() ?: return
        TGate.data {
            val pub = Publication.tms.get(postId) ?: return@data
            val user = Utilisateur.tms.get(me) ?: return@data
            val existing = Like.tms
                .build { filter((it.utilisateur eq user) and (it.publication eq pub)).sub(1) }
                .firstOrNull()
            if (existing != null) {
                existing.delete()                              // déjà aimé : on retire le like
            } else {
                val l = Like()
                l.utilisateur_ = user
                l.publication_ = pub
                l.creeLe_ = nowLocal()
                l.save()
            }
            refreshPosts()
        }
    }

    override fun addComment(postId: Long, text: String, parentId: Long?) {
        val me = meId() ?: return
        if (text.isBlank()) return
        TGate.data {
            val pub = Publication.tms.get(postId) ?: return@data
            val author = Utilisateur.tms.get(me) ?: return@data
            val c = Commentaire()
            c.publication_ = pub
            c.auteur_ = author
            c.texte_ = text.trim()
            c.creeLe_ = nowLocal()
            if (parentId != null) {
                val parent = Commentaire.tms.get(parentId)
                if (parent != null) c.parent_ = parent          // réponse à un commentaire
            }
            c.save()
            refreshComments(postId)
        }
    }

    override fun editComment(commentId: Long, text: String) {
        val me = meId() ?: return
        if (text.isBlank()) return
        TGate.data {
            val c = Commentaire.tms.get(commentId) ?: return@data
            if (!isCommentAuthor(c, me)) return@data          // règle : seul l'auteur modifie
            val postId = if (c.publication.available()) c.publication_._id_.toLong() else return@data
            c.texte_ = text.trim()
            c.update()
            editedComments.add(commentId)
            refreshComments(postId)
        }
    }

    override fun removeComment(commentId: Long) {
        val me = meId() ?: return
        TGate.data {
            val c = Commentaire.tms.get(commentId) ?: return@data
            if (!isCommentAuthor(c, me)) return@data          // règle : seul l'auteur supprime
            val postId = if (c.publication.available()) c.publication_._id_.toLong() else return@data
            // On supprime aussi les réponses, qui sinon pointeraient vers un commentaire disparu.
            Commentaire.tms.build { filter(it.parent eq c).sub(500) }.forEach { it.delete() }
            c.delete()
            commentLikes.remove(commentId)
            editedComments.remove(commentId)
            refreshComments(postId)
        }
    }

    override fun toggleCommentLike(commentId: Long) {
        val me = meId()?.toInt() ?: return
        val current = commentLikes[commentId] ?: emptySet()
        commentLikes[commentId] = if (me in current) current - me else current + me
        TGate.data {
            val c = Commentaire.tms.get(commentId) ?: return@data
            if (c.publication.available()) refreshComments(c.publication_._id_.toLong())
        }
    }
}