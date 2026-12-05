package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.field.advanced.ListField
import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class Conversation : TModel<Conversation>() {

    var titre         = TextField().default("")
    var participants  = ListField(Utilisateur::class)
    var creeLe        = TimeField()

    @TMignore var titre_        by titre
    @TMignore var participants_ by participants
    @TMignore var creeLe_       by creeLe

    companion object {
        val tms by lazy { Tms(Conversation::class) }
    }
}