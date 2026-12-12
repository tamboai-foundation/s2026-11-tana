package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.field.common.IntField
import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms
import ai.tambo.tmodeler.field.advanced.BoolField

class Comment : TModel<Comment>() {
    var post      = ModelField(Post::class)
    var author    = ModelField(User::class)
    var content   = TextField().default("")
    var createdAt = IntField().default(0)

    @TMignore var post_      by post
    @TMignore var author_    by author
    @TMignore var content_   by content
    @TMignore var createdAt_ by createdAt

    var parent  = ModelField(Comment::class)     // relation vers le commentaire parent, vide si commentaire principal
    var edited  = BoolField().default(false)
    var deleted = BoolField().default(false)

    @TMignore var parent_  by parent
    @TMignore var edited_  by edited
    @TMignore var deleted_ by deleted

    companion object { val tms by lazy { Tms(Comment::class) } }
}