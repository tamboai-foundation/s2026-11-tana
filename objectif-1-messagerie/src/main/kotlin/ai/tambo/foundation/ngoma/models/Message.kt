package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.field.advanced.BoolField
import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class Message : TModel<Message>() {

    var conversation = ModelField(Conversation::class)
    var auteur       = ModelField(Utilisateur::class)
    var texte        = TextField().default("")
    var envoyeLe     = TimeField()
    var modifie      = BoolField().default(false)

    @TMignore var conversation_ by conversation
    @TMignore var auteur_       by auteur
    @TMignore var texte_        by texte
    @TMignore var envoyeLe_     by envoyeLe
    @TMignore var modifie_      by modifie

    companion object {
        val tms by lazy { Tms(Message::class) }
    }
}