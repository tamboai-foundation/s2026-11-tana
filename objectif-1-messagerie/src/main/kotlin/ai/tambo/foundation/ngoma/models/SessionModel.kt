package ai.tambo.foundation.ngoma.models

import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.ms.Tms

class SessionModel : TModel<SessionModel>() {

    var currentUser = ModelField(UserModel::class)

    @TMignore var currentUser_ by currentUser

    companion object {
        val tms by lazy { Tms(SessionModel::class) }
    }
}