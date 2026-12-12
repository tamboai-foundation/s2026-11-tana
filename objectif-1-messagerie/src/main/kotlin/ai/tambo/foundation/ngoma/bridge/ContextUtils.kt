package ai.tambo.foundation.ngoma.bridge

import ai.tambo.tmodeler.scheduler.TmsScope

context(TmsScope)
fun currentTmsScope(): TmsScope = this@TmsScope