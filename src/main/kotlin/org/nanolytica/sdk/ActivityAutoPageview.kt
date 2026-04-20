package org.nanolytica.sdk

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Opt-in helper that fires a pageview on every Activity `onResume`. Install once
 * from `Application.onCreate`:
 *
 *     Nanolytica.init(this, "site-uuid", Nanolytica.Options(...))
 *     registerActivityLifecycleCallbacks(ActivityAutoPageview())
 */
class ActivityAutoPageview : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) {
        Nanolytica.pageview("/" + activity::class.java.simpleName)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
