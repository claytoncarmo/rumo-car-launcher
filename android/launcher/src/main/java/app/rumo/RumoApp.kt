package app.rumo

import android.app.Application
import app.rumo.device.Storage

/** O processo do Rumo: prepara o que telas e serviços usam desde o começo. */
class RumoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Storage.init(this)
    }
}
