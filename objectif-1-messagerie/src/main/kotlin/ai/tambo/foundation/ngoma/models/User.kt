package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms
import ai.tambo.tmodeler.field.common.IntField

class User : TModel<User>() {
    var username = TextField().default("")
    var name     = TextField().default("")
    var bio      = TextField().default("")

    @TMignore var username_ by username
    @TMignore var name_     by name
    @TMignore var bio_      by bio

    var identifier   = TextField().default("")
    var passwordHash = TextField().default("")
    var joinedAt     = IntField().default(0)

    @TMignore var identifier_   by identifier
    @TMignore var passwordHash_ by passwordHash
    @TMignore var joinedAt_     by joinedAt
    companion object { val tms by lazy { Tms(User::class) } }
}