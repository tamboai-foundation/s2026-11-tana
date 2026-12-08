package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.field.common.IntField
import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.advanced.BoolField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class Message : TModel<Message>() {
    var conversation = ModelField(Conversation::class)
    var sender       = ModelField(User::class)
    var content      = TextField().default("")
    var createdAt    = IntField().default(0)

    @TMignore var conversation_ by conversation
    @TMignore var sender_       by sender
    @TMignore var content_      by content
    @TMignore var createdAt_    by createdAt

    var replyTo = ModelField(Message::class)     // relation vers le message cité, vide si ce n'est pas une réponse
    var edited  = BoolField().default(false)
    var deleted = BoolField().default(false)

    @TMignore var replyTo_ by replyTo
    @TMignore var edited_  by edited
    @TMignore var deleted_ by deleted

    companion object { val tms by lazy { Tms(Message::class) } }
}