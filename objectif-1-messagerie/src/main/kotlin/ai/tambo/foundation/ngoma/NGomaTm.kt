package ai.tambo.foundation.ngoma

import ai.tambo.foundation.ngoma.models.Note
import ai.tambo.foundation.ngoma.models.Utilisateur
import ai.tambo.foundation.ngoma.models.Conversation
import ai.tambo.foundation.ngoma.models.Message
import ai.tambo.foundation.ngoma.models.Publication
import ai.tambo.foundation.ngoma.models.Like
import ai.tambo.foundation.ngoma.models.Commentaire
import ai.tambo.tmodeler.db.Tdb
import ai.tambo.tmodeler.extension.synchronization.core.TServerConfigBase
import ai.tambo.tmodeler.modeler.TModeler
import java.io.File

object NGomaTm {
    // Incrémenter pour repartir d'une base vide.
    const val DB_VERSION = 2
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
        Utilisateur.tms.commit()
        Conversation.tms.commit()
        Message.tms.commit()
        Publication.tms.commit()
        Like.tms.commit()
        Commentaire.tms.commit()
    }
}
