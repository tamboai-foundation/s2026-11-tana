package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class Like : TModel<Like>() {

    var utilisateur = ModelField(Utilisateur::class)
    var publication = ModelField(Publication::class)
    var creeLe      = TimeField()

    @TMignore var utilisateur_ by utilisateur
    @TMignore var publication_ by publication
    @TMignore var creeLe_      by creeLe

    companion object {
        val tms by lazy { Tms(Like::class) }
    }
}