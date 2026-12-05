package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.field.media.ImageField
import ai.tambo.tmodeler.field.media.VideoField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class Publication : TModel<Publication>() {

    var auteur  = ModelField(Utilisateur::class)
    var legende = TextField().default("")
    var photo   = ImageField()      // facultatif
    var video   = VideoField()      // facultatif
    var creeLe  = TimeField()

    @TMignore var auteur_  by auteur
    @TMignore var legende_ by legende
    @TMignore var photo_   by photo
    @TMignore var video_   by video
    @TMignore var creeLe_  by creeLe

    companion object {
        val tms by lazy { Tms(Publication::class) }
    }
}