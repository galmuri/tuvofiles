package me.zhanghai.android.files.remote

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.core.content.ContextCompat
import me.zhanghai.android.files.filelist.FileListActivity

/** Locks the remote servers again when the screen goes off or the app is closed. */
object RemoteRelock {
    private var activityCount = 0

    fun install(application: Application) {
        ContextCompat.registerReceiver(
            application, object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    RemoteGuard.lockAll()
                }
            }, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    ++activityCount
                    // Opened anew from the home screen, even if the process had stayed alive.
                    if (savedInstanceState == null && activity is FileListActivity &&
                        activity.isTaskRoot && activity.intent.action == Intent.ACTION_MAIN) {
                        RemoteGuard.lockAll()
                    }
                }

                override fun onActivityDestroyed(activity: Activity) {
                    --activityCount
                    if (activityCount == 0 && !activity.isChangingConfigurations) {
                        RemoteGuard.lockAll()
                    }
                }

                override fun onActivityStarted(activity: Activity) {}
                override fun onActivityResumed(activity: Activity) {}
                override fun onActivityPaused(activity: Activity) {}
                override fun onActivityStopped(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            }
        )
    }
}
