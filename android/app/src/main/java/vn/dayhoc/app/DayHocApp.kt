package vn.dayhoc.app

import android.app.Application
import vn.dayhoc.app.core.crash.CrashReports
import vn.dayhoc.app.core.push.PushNotifier

class DayHocApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        CrashReports.install(this)
        container = AppContainer(this)
        PushNotifier.createChannels(this)
    }
}
