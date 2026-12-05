package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class Commentaire : TModel<Commentaire>() {

    var publication = ModelField(Publication::class)
    var auteur      = ModelField(Utilisateur::class)
    var parent      = ModelField(Commentaire::class)   // vide si commentaire de premier niveau
    var texte       = TextField().default("")
    var creeLe      = TimeField()

    @TMignore var publication_ by publication
    @TMignore var auteur_      by auteur
    @TMignore var parent_      by parent
    @TMignore var texte_       by texte
    @TMignore var creeLe_      by creeLe

    companion object {
        val tms by lazy { Tms(Commentaire::class) }
    }
}