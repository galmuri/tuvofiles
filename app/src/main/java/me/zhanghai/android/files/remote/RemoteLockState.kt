package me.zhanghai.android.files.remote

/**
 * Which servers may be changed at the moment.
 *
 * A server is open to changes either because the user has unlocked it, or on one thread only,
 * because work running there was allowed when it was started.
 */
class RemoteLockState {
    private val unlocked = mutableSetOf<String>()

    private val granted = ThreadLocal<Set<String>>()

    fun isUnlocked(key: String): Boolean =
        synchronized(unlocked) { key in unlocked } || granted.get()?.contains(key) == true

    fun unlock(keys: Collection<String>) {
        synchronized(unlocked) { unlocked.addAll(keys) }
    }

    fun lock(key: String) {
        synchronized(unlocked) { unlocked.remove(key) }
    }

    fun lockAll() {
        synchronized(unlocked) { unlocked.clear() }
    }

    /** What work started now on this thread is allowed to change. */
    fun snapshot(): Set<String> =
        synchronized(unlocked) { unlocked.toSet() } + granted.get().orEmpty()

    fun <T> withGrant(grant: Set<String>, block: () -> T): T {
        val previous = granted.get()
        granted.set(previous.orEmpty() + grant)
        try {
            return block()
        } finally {
            // Threads are used again for other work.
            if (previous == null) {
                granted.remove()
            } else {
                granted.set(previous)
            }
        }
    }
}
