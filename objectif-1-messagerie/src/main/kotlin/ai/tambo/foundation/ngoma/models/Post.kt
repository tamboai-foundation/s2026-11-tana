package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.field.common.IntField
import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms
import ai.tambo.tmodeler.field.advanced.BoolField

class Post : TModel<Post>() {
    var author    = ModelField(User::class)
    var content   = TextField().default("")
    var createdAt = IntField().default(0)

    @TMignore var author_    by author
    @TMignore var content_   by content
    @TMignore var createdAt_ by createdAt

    var mediaPath = TextField().default("")
    var edited    = BoolField().default(false)

    @TMignore var mediaPath_ by mediaPath
    @TMignore var edited_    by edited

    companion object { val tms by lazy { Tms(Post::class) } }
}