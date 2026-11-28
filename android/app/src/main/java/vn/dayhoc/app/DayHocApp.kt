package vn.dayhoc.app

import android.app.Application
import vn.dayhoc.app.core.push.PushNotifier

class DayHocApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        PushNotifier.createChannels(this)
    }
}
