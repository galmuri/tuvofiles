package me.zhanghai.android.files.remote

import android.content.Context
import androidx.fragment.app.Fragment
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import java.util.concurrent.atomic.AtomicInteger
import java8.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

/** Asks the user to unlock remote servers. */
object RemoteUnlock {
    private val nextId = AtomicInteger()

    private val requests = mutableMapOf<Int, CompletableDeferred<Boolean>>()

    suspend fun request(context: Context, keys: Set<String>, forRead: Boolean = false): Boolean {
        val id = nextId.incrementAndGet()
        val result = CompletableDeferred<Boolean>()
        requests[id] = result
        try {
            context.startActivity(RemoteUnlockActivity.createIntent(context, id, keys, forRead))
            return result.await()
        } finally {
            requests.remove(id)
        }
    }

    fun isRequested(id: Int): Boolean = id in requests

    fun complete(id: Int, isUnlocked: Boolean) {
        requests[id]?.complete(isUnlocked)
    }

    /** Runs [action] after the user has unlocked [keys]. Nothing is asked if there are none. */
    fun run(context: Context, owner: LifecycleOwner, keys: Set<String>, action: () -> Unit) =
        run(context, owner, keys, false, action)

    /** Runs [action] after the user has proved who they are, to open [keys]. */
    fun runRead(context: Context, owner: LifecycleOwner, keys: Set<String>, action: () -> Unit) =
        run(context, owner, keys, true, action)

    private fun run(
        context: Context,
        owner: LifecycleOwner,
        keys: Set<String>,
        forRead: Boolean,
        action: () -> Unit
    ) {
        if (keys.isEmpty()) {
            action()
            return
        }
        owner.lifecycleScope.launch {
            if (request(context, keys, forRead)) {
                // The screen may still be behind the one that asked.
                owner.lifecycle.withResumed { action() }
            }
        }
    }
}

/** Runs [action], which changes [paths], after unlocking their servers if needed. */
fun Fragment.runWithRemoteWrite(paths: Collection<Path>, action: () -> Unit) {
    RemoteUnlock.run(
        requireContext(), viewLifecycleOwner, RemoteGuard.getLockedKeys(paths), action
    )
}
