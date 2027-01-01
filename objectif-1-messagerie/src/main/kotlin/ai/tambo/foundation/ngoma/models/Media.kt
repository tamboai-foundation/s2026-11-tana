package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.ms.Tms

// Si User est dans un autre package, ajoutez son import ici.
class Media : TModel<Media>() {
    var chemin = TextField()
    var type = TextField()
    var nom = TextField()
    var proprietaire = ModelField(User::class)
    var date = TimeField()

    @TMignore var chemin_ by chemin
    @TMignore var type_ by type
    @TMignore var nom_ by nom
    @TMignore var proprietaire_ by proprietaire
    @TMignore var date_ by date

    companion object { val tms by lazy { Tms(Media::class) } }
}