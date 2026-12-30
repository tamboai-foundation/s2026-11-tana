package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.common.IntField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

/** Session du compte connecté sur cet appareil (une seule à la fois). Dates en millisecondes. */
class Session : TModel<Session>() {
    var user      = ModelField(User::class)
    var openedAt  = IntField().default(0)
    var expiresAt = IntField().default(0)

    @TMignore var user_      by user
    @TMignore var openedAt_  by openedAt
    @TMignore var expiresAt_ by expiresAt

    companion object {
        /** Durée d'une session : 30 jours. */
        const val DURATION_MS = 30L * 24 * 60 * 60 * 1000

        val tms by lazy { Tms(Session::class) }
    }
}
