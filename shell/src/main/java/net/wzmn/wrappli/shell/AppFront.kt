package net.wzmn.wrappli.shell

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Whether one of the app's screens is in front. The WebView does not tell sites: a page left in the
 * background still says it has the focus, and sites then show no notification ([WebPush]).
 */
object AppFront {
    private var resumed = 0
    private var installed = false
    val now: Boolean get() = resumed > 0

    /** Before the first screen is resumed. */
    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { resumed++ }
            override fun onActivityPaused(a: Activity) { resumed-- }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}
