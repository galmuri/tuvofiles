package me.zhanghai.android.files.tabs

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * A lifecycle that is started only while its tab page is the current one. ViewPager2 keeps the
 * other pages started, so their back callbacks would otherwise stay active.
 */
class ResumedLifecycleOwner : LifecycleOwner {
    private val registry = LifecycleRegistry(this)

    override val lifecycle: Lifecycle
        get() = registry

    init {
        registry.currentState = Lifecycle.State.CREATED
    }

    fun setActive(active: Boolean) {
        if (registry.currentState != Lifecycle.State.DESTROYED) {
            registry.currentState =
                if (active) Lifecycle.State.RESUMED else Lifecycle.State.CREATED
        }
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}
