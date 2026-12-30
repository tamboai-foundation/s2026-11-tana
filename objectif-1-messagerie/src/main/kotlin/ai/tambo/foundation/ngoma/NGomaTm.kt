package ai.tambo.foundation.ngoma

import ai.tambo.foundation.ngoma.models.Note
import ai.tambo.foundation.ngoma.models.User
import ai.tambo.foundation.ngoma.models.Session
import ai.tambo.foundation.ngoma.models.Conversation
import ai.tambo.foundation.ngoma.models.ConversationMember
import ai.tambo.foundation.ngoma.models.Message
import ai.tambo.foundation.ngoma.models.Reaction
import ai.tambo.foundation.ngoma.models.Post
import ai.tambo.foundation.ngoma.models.Comment
import ai.tambo.foundation.ngoma.models.Like
import ai.tambo.foundation.ngoma.models.CommentLike
import ai.tambo.tmodeler.db.Tdb
import ai.tambo.tmodeler.extension.synchronization.core.TServerConfigBase
import ai.tambo.tmodeler.modeler.TModeler
import java.io.File

object NGomaTm {
    // Incrémenter pour repartir d'une base vide.
    const val DB_VERSION = 5   // PR 2 : était 4 (colonne title ajoutée à ConversationMember)

    fun start() {
        File("./data/").mkdirs()
        TModeler.start().connect(
            Tdb.Builder()
                .type(Tdb.Type.SQLITE)
                .dbDir("./data/")
                .dbName("ngoma-$DB_VERSION")
                .server(TServerConfigBase())
                .accept(Note().clazz().getPackage())
                .start()!!
        )
        Note.tms.commit()
        User.tms.commit()
        Session.tms.commit()
        Conversation.tms.commit()
        ConversationMember.tms.commit()
        Message.tms.commit()
        Reaction.tms.commit()
        Post.tms.commit()
        Comment.tms.commit()
        Like.tms.commit()
        CommentLike.tms.commit()
    }
}