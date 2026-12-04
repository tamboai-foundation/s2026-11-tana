package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.IntField
import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class UserModel : TModel<UserModel>() {

    var name = TextField().default("")
    var identifier = TextField().unique().notNull()
    var passwordHash = TextField().default("")   // le haché, jamais le mot de passe en clair
    var bio = TextField().default("")
    var joinedAt = IntField().default(0)         // millisecondes, comme dans les bridges

    @TMignore var name_ by name
    @TMignore var identifier_ by identifier
    @TMignore var passwordHash_ by passwordHash
    @TMignore var bio_ by bio
    @TMignore var joinedAt_ by joinedAt

    companion object {
        val tms by lazy { Tms(UserModel::class) }
    }
}