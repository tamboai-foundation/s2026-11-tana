package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Utilisateur
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import java.security.MessageDigest

class AccountBridgeTm : AccountBridge {

    private val state = MutableStateFlow<User?>(null)
    override val user: StateFlow<User?> = state

    private val usersState = MutableStateFlow<List<User>>(emptyList())
    override val users: StateFlow<List<User>> = usersState

    // Modèle de la base (Utilisateur) -> objet pour les écrans (User)
    private fun toUi(m: Utilisateur) = User(
        id = m._id_.toInt(),
        name = m.nom_,
        bio = m.bio_,
        joinedAt = m.creeLe_.toInstant(TimeZone.UTC).toEpochMilliseconds(),
    )

    // Seuls les comptes actifs sont visibles
    private fun showUsers(list: List<Utilisateur>) {
        usersState.value = list.filter { it.actif_ }.map { toUi(it) }
    }

    // Le mot de passe n'est jamais gardé en clair : on stocke son empreinte
    private fun hashPassword(identifier: String, password: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$identifier:$password".toByteArray())
            .joinToString("") { "%02x".format(it) }

    override suspend fun restoreSession(): User? {
        val deferred = CompletableDeferred<User?>()
        TGate.data {
            try {
                showUsers(Utilisateur.tms.all())
                deferred.complete(state.value)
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
                val t = Utilisateur.tms.lambda
                val found = Utilisateur.tms.with(t).lazy()
                    .filter(t.identifiant eq cleanIdentifier)
                    .build()
                    .firstOrNull()

                if (found != null && found.actif_ && found.motDePasse_ == hash) {
                    val ui = toUi(found)
                    state.value = ui
                    showUsers(Utilisateur.tms.all())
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
                val t = Utilisateur.tms.lambda
                val existing = Utilisateur.tms.with(t).lazy()
                    .filter(t.identifiant eq cleanIdentifier)
                    .build()
                    .firstOrNull()

                if (existing != null) {
                    deferred.completeExceptionally(
                        IllegalStateException("Cet identifiant existe déjà")
                    )
                } else {
                    val m = Utilisateur()
                    m.nom_ = cleanName
                    m.identifiant_ = cleanIdentifier
                    m.motDePasse_ = hash
                    m.actif_ = true
                    m.creeLe_ = Clock.System.now().toLocalDateTime(TimeZone.UTC)
                    m.save()

                    val ui = toUi(m)
                    state.value = ui
                    showUsers(Utilisateur.tms.all())
                    deferred.complete(ui)
                }
            } catch (e: Throwable) {
                deferred.completeExceptionally(e)
            }
        }
        return deferred.await()
    }

    override suspend fun logout() {
        state.value = null
    }

    override fun updateProfile(name: String, bio: String) {
        val currentUser = state.value ?: return
        val updatedName = name.trim().ifBlank { currentUser.name }
        val updatedBio = bio.trim()

        TGate.data {
            val m = Utilisateur.tms.get(currentUser.id.toLong())
            if (m != null) {
                m.nom_ = updatedName
                m.bio_ = updatedBio
                m.update()
                state.value = toUi(m)
                showUsers(Utilisateur.tms.all())
            }
        }
    }

    // Suppression « douce » : le compte devient inactif (actif = false).
    // Ses messages et publications restent cohérents dans la base.
    override suspend fun deleteAccount() {
        val currentUser = state.value ?: return
        val deferred = CompletableDeferred<Unit>()

        TGate.data {
            try {
                val m = Utilisateur.tms.get(currentUser.id.toLong())
                if (m != null) {
                    m.actif_ = false
                    m.update()
                }
                showUsers(Utilisateur.tms.all())
                state.value = null
                deferred.complete(Unit)
            } catch (e: Throwable) {
                deferred.completeExceptionally(e)
            }
        }
        deferred.await()
    }
}