package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.field.common.IntField
import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms
import ai.tambo.tmodeler.field.advanced.BoolField

class Message : TModel<Message>() {
    var conversation = ModelField(Conversation::class)
    var sender       = ModelField(User::class)
    var content      = TextField().default("")
    var createdAt    = IntField().default(0)

    @TMignore var conversation_ by conversation
    @TMignore var sender_       by sender
    @TMignore var content_      by content
    @TMignore var createdAt_    by createdAt

    var replyToId = IntField().default(0)        // 0 = pas de réponse
    var edited    = BoolField().default(false)
    var deleted   = BoolField().default(false)
    var reactions = TextField().default("")

    @TMignore var replyToId_ by replyToId
    @TMignore var edited_    by edited
    @TMignore var deleted_   by deleted
    @TMignore var reactions_ by reactions

    companion object { val tms by lazy { Tms(Message::class) } }
}