package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class CommentLike : TModel<CommentLike>() {
    var comment = ModelField(Comment::class)
    var user    = ModelField(User::class)

    @TMignore var comment_ by comment
    @TMignore var user_    by user

    companion object { val tms by lazy { Tms(CommentLike::class) } }
}