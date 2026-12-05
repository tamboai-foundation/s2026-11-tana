package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.field.advanced.BoolField
import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.field.media.ImageField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class Utilisateur : TModel<Utilisateur>() {

    var nom          = TextField().default("")
    var identifiant  = TextField().unique()           // téléphone ou e-mail
    var motDePasse   = TextField().default("")        // on y met l'empreinte (hash), pas le mot de passe
    var bio          = TextField().default("")
    var photo        = ImageField()
    var actif        = BoolField().default(true)
    var creeLe       = TimeField()

    @TMignore var nom_         by nom
    @TMignore var identifiant_ by identifiant
    @TMignore var motDePasse_  by motDePasse
    @TMignore var bio_         by bio
    @TMignore var photo_       by photo
    @TMignore var actif_       by actif
    @TMignore var creeLe_      by creeLe

    companion object {
        val tms by lazy { Tms(Utilisateur::class) }
    }
}