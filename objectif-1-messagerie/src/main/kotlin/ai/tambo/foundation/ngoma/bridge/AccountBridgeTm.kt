package ai.tambo.foundation.ngoma.bridge

import ai.tambo.foundation.ngoma.models.Utilisateur
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TmsScope
import ai.tambo.tmodeler.scheduler.TGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
// TGate, TmsScope et PasswordHasher : IntelliJ te proposera leur import (Alt + Entrée)

/** Vraie implémentation du compte : les données sont enregistrées dans la base TModeler. */
class AccountBridgeTm : AccountBridge {

    private val state = MutableStateFlow<User?>(null)       // l'utilisateur connecté
    override val user: StateFlow<User?> = state

    private val all = MutableStateFlow<List<User>>(emptyList())
    override val users: StateFlow<List<User>> = all

    // Traduit une ligne de la base (Utilisateur) en objet compris par les écrans (User).
    private fun toUser(u: Utilisateur): User = User(
        id = u._id_.toInt(),
        name = u.nom_,
        bio = u.bio_,
        joinedAt = if (u.creeLe.exists())
            u.creeLe_.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
        else 0L,
    )

    context(TmsScope)
    private fun findByIdentifier(identifier: String): Utilisateur? =
        Utilisateur.tms.build { filter(it.identifiant eq identifier) }.firstOrNull()

    context(TmsScope)
    private fun refreshUsers() {
        all.value = Utilisateur.tms
            .build { filter(it.actif eq true).order(-it._id).sub(200) }
            .map { toUser(it) }
    }

    override suspend fun restoreSession(): User? = state.value

    override suspend fun register(name: String, identifier: String, password: String): User {
        val id = identifier.trim()
        require(name.isNotBlank()) { "Le nom est obligatoire." }
        require(id.isNotBlank()) { "L'identifiant est obligatoire." }
        require(password.length >= 6) { "Le mot de passe doit contenir au moins 6 caractères." }

        val now = Instant.fromEpochMilliseconds(System.currentTimeMillis())
            .toLocalDateTime(TimeZone.currentSystemDefault())

        val created: User? = TGate.dataResult(null) {
            if (findByIdentifier(id) != null) {
                null                                   // identifiant déjà pris
            } else {
                val u = Utilisateur()
                u.nom_ = name.trim()
                u.identifiant_ = id
                u.motDePasse_ = PasswordHasher.hash(password)   // l'empreinte, jamais le mot de passe
                u.actif_ = true
                u.creeLe_ = now
                u.save()
                refreshUsers()
                findByIdentifier(id)?.let { toUser(it) }   // relu pour obtenir son numéro
            }
        }
        val result = created ?: throw IllegalArgumentException("Inscription impossible : identifiant déjà utilisé.")
        state.value = result
        return result
    }

    override suspend fun login(identifier: String, password: String): User {
        val id = identifier.trim()
        val found: User? = TGate.dataResult(null) {
            val u = findByIdentifier(id)
            if (u != null && u.actif_ && PasswordHasher.verify(password, u.motDePasse_)) {
                refreshUsers()
                toUser(u)
            } else null
        }
        val result = found ?: throw IllegalArgumentException("Identifiant ou mot de passe incorrect.")
        state.value = result
        return result
    }

    override suspend fun logout() {
        state.value = null
        all.value = emptyList()
    }

    override fun updateProfile(name: String, bio: String) {
        val me = state.value ?: return
        TGate.data {
            val u = Utilisateur.tms.get(me.id.toLong()) ?: return@data
            u.nom_ = name.trim().ifBlank { me.name }
            u.bio_ = bio.trim()
            u.update()
            state.value = toUser(u)
            refreshUsers()
        }
    }

    override suspend fun deleteAccount() {
        val me = state.value ?: return
        TGate.dataResult(Unit) {
            val u = Utilisateur.tms.get(me.id.toLong())
            if (u != null) {
                u.actif_ = false          // on désactive le compte au lieu de le supprimer
                u.update()
            }
        }
        logout()
    }
}