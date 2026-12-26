package com.wirelessalien.zipxtract.nativeui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import com.wirelessalien.zipxtract.App
import com.wirelessalien.zipxtract.lan.LanTask
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Transfer jobs outlive individual pages. Only visible windows request screen time. */
internal class TransferScreen(private val app: App) : Application.ActivityLifecycleCallbacks {
    private val started = mutableSetOf<Activity>()
    private val dialogs = mutableMapOf<Activity, MutableSet<Window>>()
    private val owned = mutableSetOf<Window>()
    private var watch: Job? = null

    private fun active(send: LanTask?, receive: LanTask?) =
        (send?.active == true && !send.cancelling) || (receive?.active == true && !receive.cancelling)

    private fun activeNow() = active(app.lan.sending.value, app.lan.receiving.value)

    override fun onActivityStarted(activity: Activity) {
        started.add(activity)
        update(activity, activeNow())
        if (watch == null) {
            watch = MainScope().launch {
                combine(app.lan.sending, app.lan.receiving, ::active)
                    .distinctUntilChanged()
                    .collect { keep -> started.forEach { update(it, keep) } }
            }
        }
    }

    override fun onActivityStopped(activity: Activity) {
        if (!started.remove(activity)) return
        update(activity, false)
        if (started.isEmpty()) {
            watch?.cancel()
            watch = null
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        onActivityStopped(activity)
        dialogs.remove(activity)
    }

    fun dialogStarted(owner: Activity, window: Window) {
        dialogs.getOrPut(owner) { mutableSetOf() }.add(window)
        update(window, owner in started && activeNow())
    }

    fun dialogStopped(owner: Activity, window: Window) {
        dialogs[owner]?.remove(window)
        update(window, false)
    }

    private fun update(owner: Activity, keep: Boolean) {
        update(owner.window, keep)
        dialogs[owner]?.forEach { update(it, keep) }
    }

    private fun update(window: Window, keep: Boolean) {
        // Do not release a pre-existing request from another feature, e.g. a player.
        if (keep && window.attributes.flags and FLAG_KEEP_SCREEN_ON == 0) {
            owned.add(window)
            window.addFlags(FLAG_KEEP_SCREEN_ON)
        } else if (!keep && owned.remove(window)) {
            window.clearFlags(FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
}
