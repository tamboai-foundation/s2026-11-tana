package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.User as UserModel
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TGate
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

    // sécurité : ancien format (SHA-256 de « identifiant:mot de passe »), gardé seulement pour reconnaître
    // les comptes créés avant le passage à PBKDF2 ; il est réécrit au nouveau format à la première connexion
    private fun legacyHash(identifier: String, password: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$identifier:$password".toByteArray())
            .joinToString("") { "%02x".format(it) }

    // sécurité : vérifie un mot de passe contre l'empreinte enregistrée, nouveau format ou ancien
    private fun passwordMatches(identifier: String, password: String, stored: String): Boolean =
        if (PasswordHasher.isModern(stored)) {
            PasswordHasher.verify(password, stored)
        } else {
            MessageDigest.isEqual(stored.toByteArray(), legacyHash(identifier, password).toByteArray())
        }

    override suspend fun restoreSession(): User? {
        val deferred = CompletableDeferred<User?>()
        TGate.data {
            try {
                showUsers(UserModel.tms.all())
                deferred.complete(_user.value)
            } catch (e: Throwable) {
                deferred.completeExceptionally(e)
            }
        }
        return deferred.await()
    }

    override suspend fun login(identifier: String, password: String): User {
        val deferred = CompletableDeferred<User>()
        val cleanIdentifier = identifier.trim()

        TGate.data {
            try {
                val t = UserModel.tms.lambda
                val found = UserModel.tms.with(t).lazy()
                    .filter(t.identifier eq cleanIdentifier)
                    .build()
                    .firstOrNull()

                // sécurité : l'empreinte enregistrée contient son propre sel, on la vérifie ici
                val stored = found?.passwordHash_ ?: ""
                val ui = toUi(found)
                if (found != null && ui != null && passwordMatches(cleanIdentifier, password, stored)) {
                    // sécurité : un compte à l'ancien format est réécrit au nouveau, maintenant que le mot de passe est connu
                    if (!PasswordHasher.isModern(stored)) {
                        found.passwordHash_ = PasswordHasher.hash(password)
                        found.update()
                    }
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
        // sécurité : sel aléatoire neuf, calculé avant d'entrer dans la base
        val hash = PasswordHasher.hash(password)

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
        _user.update { null }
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