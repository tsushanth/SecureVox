package com.securevox.app.speed

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.util.concurrent.atomic.AtomicInteger

/**
 * Whether one of the app's screens is on screen. The speed probe must be measured while the phone treats the app as the thing the
 * user is using: a backgrounded process is moved to a smaller set of cores, and a probe that straddled that would read slow and be
 * remembered as the phone's speed. Registered once in [com.securevox.app.SecureVoxApp].
 */
object AppForeground {
    private val started = AtomicInteger(0)

    val isForeground: Boolean get() = started.get() > 0

    fun register(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { started.incrementAndGet() }
            override fun onActivityStopped(activity: Activity) { started.updateAndGet { (it - 1).coerceAtLeast(0) } }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
