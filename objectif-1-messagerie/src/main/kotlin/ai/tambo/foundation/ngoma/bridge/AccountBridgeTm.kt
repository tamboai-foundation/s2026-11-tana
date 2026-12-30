package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Session
import ai.tambo.foundation.ngoma.models.User as UserModel
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.security.MessageDigest

class AccountBridgeTm : AccountBridge {

    private val _user = MutableStateFlow<User?>(null)
    override val user: StateFlow<User?> = _user.asStateFlow()

    private val _users = MutableStateFlow<List<User>>(emptyList())
    override val users: StateFlow<List<User>> = _users.asStateFlow()

    // Transforme un modèle de la base (UserModel?) en objet pour les écrans (User?)
    private fun toUi(m: UserModel?): User? {
        val model = m ?: return null
        return User(
            id = model._id_.toInt(),
            name = model.name_,
            bio = model.bio_,
            joinedAt = model.joinedAt_,
        )
    }

    // Reçoit la liste déjà lue dans TGate.data
    private fun showUsers(list: List<UserModel>) {
        _users.update { list.mapNotNull(::toUi) }
    }

    // Mot de passe transformé (jamais en clair)
    private fun hashPassword(identifier: String, password: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$identifier:$password".toByteArray())
            .joinToString("") { "%02x".format(it) }

    // ---------- Session en base ----------

    // Supprime toutes les sessions, puis relit la table pour confirmer (TModeler ne transmet pas les erreurs SQL)
    context(TmsScope)
    private fun clearSessions() {
        Session.tms.all().forEach { it.delete() }
        check(Session.tms.all().isEmpty()) { "Une ancienne session n'a pas pu être supprimée" }
    }

    // Remplace les anciennes sessions par une seule, pour ce compte.
    // Un échec n'empêche pas la connexion : il faudra seulement se reconnecter au prochain démarrage.
    context(TmsScope)
    private fun openSession(user: UserModel) {
        try {
            clearSessions()
            val now = System.currentTimeMillis()
            val session = Session()
            session.user_ = user
            session.openedAt_ = now
            session.expiresAt_ = now + Session.DURATION_MS
            session.save()

            val saved = Session.tms.all().singleOrNull()
            check(
                saved != null && saved.user.available() && saved.user_._id_ == user._id_ &&
                    saved.openedAt_ == now && saved.expiresAt_ == now + Session.DURATION_MS
            ) { "La session n'a pas été enregistrée" }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // Déconnexion et suppression du compte : un échec est affiché dans la console, sans bloquer l'action
    context(TmsScope)
    private fun closeSession() {
        try {
            clearSessions()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // Au démarrage : reconnecte le compte si sa session est valide, sinon supprime la session.
    // L'expiration est vérifiée seulement ici.
    override suspend fun restoreSession(): User? {
        val deferred = CompletableDeferred<User?>()
        TGate.data {
            try {
                // Plusieurs sessions : on ne sait pas laquelle croire, donc aucune n'est valide
                val session = Session.tms.all().singleOrNull()
                val valid = session != null && session.expiresAt_ > System.currentTimeMillis() &&
                    session.user.available()
                val ui = if (valid) toUi(UserModel.tms.get(session!!.user_._id_)) else null
                if (ui != null) {
                    showUsers(UserModel.tms.all())
                    _user.update { ui }
                } else {
                    closeSession()
                }
                deferred.complete(ui)
            } catch (e: Throwable) {
                deferred.completeExceptionally(e)
            }
        }
        return deferred.await()
    }

    override suspend fun login(identifier: String, password: String): User {
        val deferred = CompletableDeferred<User>()
        val cleanIdentifier = identifier.trim()
        val hash = hashPassword(cleanIdentifier, password)

        TGate.data {
            try {
                val t = UserModel.tms.lambda
                val found = UserModel.tms.with(t).lazy()
                    .filter(t.identifier eq cleanIdentifier)
                    .build()
                    .firstOrNull()

                val ui = toUi(found)
                if (found != null && ui != null && found.passwordHash_ == hash) {
                    openSession(found)
                    _user.update { ui }
                    showUsers(UserModel.tms.all())
                    deferred.complete(ui)
                } else {
                    deferred.completeExceptionally(
                        IllegalArgumentException("Identifiant ou mot de passe incorrect")
                    )
                }
            } catch (e: Throwable) {
                deferred.completeExceptionally(e)
            }
        }
        return deferred.await()
    }

    override suspend fun register(name: String, identifier: String, password: String): User {
        val deferred = CompletableDeferred<User>()
        val cleanName = name.trim().ifBlank { "Moi" }
        val cleanIdentifier = identifier.trim()
        val hash = hashPassword(cleanIdentifier, password)

        TGate.data {
            try {
                val t = UserModel.tms.lambda
                val existing = UserModel.tms.with(t).lazy()
                    .filter(t.identifier eq cleanIdentifier)
                    .build()
                    .firstOrNull()

                if (existing != null) {
                    deferred.completeExceptionally(
                        IllegalStateException("Cet identifiant existe déjà")
                    )
                } else {
                    val m = UserModel()
                    m.name_ = cleanName
                    m.identifier_ = cleanIdentifier
                    m.passwordHash_ = hash
                    m.joinedAt_ = System.currentTimeMillis()
                    m.save()

                    val ui = toUi(m)
                    if (ui == null) {
                        deferred.completeExceptionally(
                            IllegalStateException("Impossible de convertir l'utilisateur créé")
                        )
                    } else {
                        openSession(m)
                        _user.update { ui }
                        showUsers(UserModel.tms.all())
                        deferred.complete(ui)
                    }
                }
            } catch (e: Throwable) {
                deferred.completeExceptionally(e)
            }
        }
        return deferred.await()
    }

    override suspend fun logout() {
        val done = CompletableDeferred<Unit>()
        TGate.data {
            try {
                closeSession()
            } finally {
                _user.update { null }
                done.complete(Unit)
            }
        }
        done.await()
    }

    override fun updateProfile(name: String, bio: String) {
        val currentUser = _user.value ?: return
        val updatedName = name.trim().ifBlank { currentUser.name }
        val updatedBio = bio.trim()

        TGate.data {
            val m = UserModel.tms.get(currentUser.id.toLong()) ?: return@data
            m.name_ = updatedName
            m.bio_ = updatedBio
            m.update()

            val ui = toUi(m) ?: return@data
            _user.update { ui }
            showUsers(UserModel.tms.all())
        }
    }

    override suspend fun deleteAccount() {
        val currentUser = _user.value ?: return
        val deferred = CompletableDeferred<Unit>()

        TGate.data {
            try {
                closeSession()
                val m = UserModel.tms.get(currentUser.id.toLong())
                m?.delete()
                showUsers(UserModel.tms.all())
                _user.update { null }
                deferred.complete(Unit)
            } catch (e: Throwable) {
                deferred.completeExceptionally(e)
            }
        }
        deferred.await()
    }
}