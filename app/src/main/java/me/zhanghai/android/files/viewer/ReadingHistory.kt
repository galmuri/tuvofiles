package me.zhanghai.android.files.viewer

import android.content.Context
import java.net.URI
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.remote.RemoteGuard
import org.json.JSONArray
import org.json.JSONObject

/**
 * One document the user has read: where, how far, and when they last had it open.
 *
 * @param done 1 when the user marked it as finished, -1 when marked as still being read, and 0 to
 *     go by how far it has been read
 */
class ReadingEntry(
    val uri: String,
    val name: String,
    val time: Long,
    val fraction: Float,
    val page: Int,
    val pageCount: Int,
    val done: Int = 0
) {
    val isDone: Boolean
        get() = done == 1 || (done == 0 && fraction >= ReadingHistory.FINISHED_FRACTION)

    /** "37% · 12/120쪽", or an empty text when nothing is known. */
    fun getDetail(context: Context): String {
        val parts = mutableListOf<String>()
        if (isDone) {
            parts.add(context.getString(R.string.reading_history_done_tag))
        } else if (fraction > 0f) {
            parts.add(
                context.getString(
                    R.string.reading_history_percent_format, Math.round(fraction * 100).coerceIn(1, 100)
                )
            )
        }
        if (page > 0 && pageCount > 0) {
            parts.add(context.getString(R.string.pdf_viewer_page_format, page, pageCount))
        }
        return parts.joinToString(" · ")
    }
}

/**
 * The documents (PDF, EPUB, text, HWP, HTML) that were read lately, newest first, so that the user can find
 * what they were reading and continue from where they stopped. The viewers write here as they are
 * left; the position itself is kept by the viewers' own stores.
 *
 * Documents on remote servers can be left out as a whole or server by server; what is left out is
 * neither listed nor does it keep a reading position.
 */
object ReadingHistory {
    /** From this far on a document counts as read to the end. */
    const val FINISHED_FRACTION = 0.95f

    private const val PREFERENCES = "reading_history"
    private const val KEY = "items"
    private const val KEY_REMOTE = "remote_enabled"
    private const val KEY_OFF_SERVERS = "off_servers"
    private const val KEY_EXPIRE_DAYS = "expire_days"
    private const val KEY_HOME = "home_shortcut"
    private const val KEY_PINNED = "pinned"

    /** How many documents can be kept at the top of the home screen. */
    const val MAX_PINNED = 5
    const val DEFAULT_EXPIRE_DAYS = 30
    private const val MAX_ENTRIES = 50

    /** The extensions that are recorded. */
    fun canRecord(fileName: String): Boolean {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return extension in setOf("pdf", "epub", "txt", "hwp", "hwpx", "html", "htm", "xhtml")
    }

    @Synchronized
    fun record(
        context: Context,
        path: Path,
        fraction: Float,
        page: Int = 0,
        pageCount: Int = 0
    ) {
        val name = path.fileName?.toString() ?: return
        if (!canRecord(name) || !mayRemember(context, path)) {
            return
        }
        expire(context)
        val uri = path.toUri().toString()
        val old = load(context)
        val done = old.firstOrNull { it.uri == uri }?.done ?: 0
        val entries = old.filterNot { it.uri == uri }.toMutableList()
        entries.add(
            0,
            ReadingEntry(
                uri, name, System.currentTimeMillis(), fraction.coerceIn(0f, 1f), page, pageCount, done
            )
        )
        val pinned = pinnedUris(context)
        save(context, entries.filterIndexed { index, it -> index < MAX_ENTRIES || it.uri in pinned })
    }

    private fun pinnedUris(context: Context): Set<String> =
        preferences(context).getStringSet(KEY_PINNED, emptySet()) ?: emptySet()

    fun isPinned(context: Context, uri: String): Boolean = uri in pinnedUris(context)

    /** A pinned document stays on the home screen and in the history until it is unpinned. */
    @Synchronized
    fun setPinned(context: Context, uri: String, pinned: Boolean): Boolean {
        val uris = pinnedUris(context).toMutableSet()
        if (pinned) {
            if (uri !in uris && uris.size >= MAX_PINNED) {
                return false
            }
            uris.add(uri)
        } else {
            uris.remove(uri)
        }
        preferences(context).edit().putStringSet(KEY_PINNED, uris).apply()
        return true
    }

    private fun serverKeyOf(path: Path): String? =
        try {
            RemoteGuard.getServerKey(path)
        } catch (e: Exception) {
            null
        }

    private fun serverKeyOfUri(uri: String): String? =
        try {
            serverKeyOf(Paths.get(URI.create(uri)))
        } catch (e: Exception) {
            null
        }

    /** False for a document on a remote server that is left out of the history. */
    fun mayRemember(context: Context, path: Path): Boolean {
        val key = serverKeyOf(path) ?: return true
        return isRemoteEnabled(context) && key !in offServers(context)
    }

    /** Whether documents on remote servers (FTP, cloud...) are put in the history at all. */
    fun isRemoteEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_REMOTE, true)

    /** Turning it off also removes the remote documents that are in the history already. */
    @Synchronized
    fun setRemoteEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(KEY_REMOTE, enabled).apply()
        if (!enabled) {
            forget(context) { true }
        }
    }

    private fun offServers(context: Context): Set<String> =
        preferences(context).getStringSet(KEY_OFF_SERVERS, emptySet()) ?: emptySet()

    fun isServerEnabled(context: Context, serverKey: String): Boolean =
        serverKey !in offServers(context)

    /** Turning a server off also removes what is in the history and positions for it already. */
    @Synchronized
    fun setServerEnabled(context: Context, serverKey: String, enabled: Boolean) {
        val servers = offServers(context).toMutableSet()
        if (enabled) servers.remove(serverKey) else servers.add(serverKey)
        preferences(context).edit().putStringSet(KEY_OFF_SERVERS, servers).apply()
        if (!enabled) {
            forget(context) { it == serverKey }
        }
    }

    /**
     * Removes the history entries, and the reading positions and progress that the viewers kept,
     * for the remote documents on the servers that [matches] accepts.
     */
    private fun forget(context: Context, matches: (String) -> Boolean) {
        val app = context.applicationContext
        val positions = app.getSharedPreferences("pdf_positions", Context.MODE_PRIVATE)
        val uris = load(context).map { it.uri }.toMutableSet()
        uris.addAll(positions.all.keys)
        val remoteUris = uris.filter { uri -> serverKeyOfUri(uri)?.let(matches) == true }
        forgetPositions(app, remoteUris)
        val removed = remoteUris.toSet()
        preferences(context).edit().putStringSet(KEY_PINNED, pinnedUris(context) - removed).apply()
        save(context, load(context).filterNot { it.uri in removed })
    }

    private fun forgetPositions(app: Context, uris: Collection<String>) {
        val positions = app.getSharedPreferences("pdf_positions", Context.MODE_PRIVATE)
        for (uri in uris) {
            val hash = uri.hashCode()
            positions.edit().remove(uri).apply()
            app.getSharedPreferences("pdf_viewstate", Context.MODE_PRIVATE).edit().remove(uri).apply()
            for (name in listOf("pdf_progress", "epub_viewer", "text_reading", "html_reading")) {
                app.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                    .remove("progress_$hash").remove("position_$hash").apply()
            }
        }
    }

    /** Whether the documents to continue are shown at the top of the home screen. */
    fun isHomeShortcutEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_HOME, true)

    fun setHomeShortcutEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(KEY_HOME, enabled).apply()
    }

    /** After how many days an entry is removed by itself; 0 for never. */
    fun getExpireDays(context: Context): Int =
        preferences(context).getInt(KEY_EXPIRE_DAYS, DEFAULT_EXPIRE_DAYS)

    @Synchronized
    fun setExpireDays(context: Context, days: Int) {
        preferences(context).edit().putInt(KEY_EXPIRE_DAYS, days).apply()
        expire(context)
    }

    /**
     * Removes the entries that have not been opened for the chosen number of days. For remote
     * documents the reading position goes too; those on this phone keep theirs, so that reading
     * still goes on from where it was.
     */
    @Synchronized
    fun expire(context: Context) {
        val days = getExpireDays(context)
        if (days <= 0) {
            return
        }
        val limit = System.currentTimeMillis() - days * 24L * 60 * 60 * 1000
        val all = load(context)
        val pinned = pinnedUris(context)
        val old = all.filter { it.time < limit && it.uri !in pinned }
        if (old.isEmpty()) {
            return
        }
        forgetPositions(
            context.applicationContext, old.map { it.uri }.filter { serverKeyOfUri(it) != null }
        )
        save(context, all.filter { it.time >= limit || it.uri in pinned })
    }

    @Synchronized
    fun load(context: Context): List<ReadingEntry> {
        val text = preferences(context).getString(KEY, null) ?: return emptyList()
        return try {
            val array = JSONArray(text)
            (0 until array.length()).map {
                val item = array.getJSONObject(it)
                ReadingEntry(
                    item.getString("u"), item.getString("n"), item.getLong("t"),
                    item.optDouble("f", 0.0).toFloat(), item.optInt("p", 0), item.optInt("c", 0),
                    item.optInt("d", 0)
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * What the home screen offers to go on with: the pinned documents, finished or not, and then
     * the newest unfinished ones, up to [limit] in all but at least one. Documents on a server
     * whose read lock is closed are left out.
     */
    fun getUnfinished(context: Context, limit: Int): List<Pair<ReadingEntry, Path>> {
        expire(context)
        val pinned = pinnedUris(context)
        val pinnedResult = mutableListOf<Pair<ReadingEntry, Path>>()
        val others = mutableListOf<Pair<ReadingEntry, Path>>()
        for (entry in load(context)) {
            val isPinned = entry.uri in pinned
            if (!isPinned && (entry.isDone || others.size >= limit)) {
                continue
            }
            val path = try {
                Paths.get(URI.create(entry.uri))
            } catch (e: Exception) {
                continue
            }
            val key = serverKeyOf(path)
            if (key != null && RemoteGuard.isReadLocked(key)) {
                continue
            }
            (if (isPinned) pinnedResult else others).add(entry to path)
        }
        return pinnedResult + others.take((limit - pinnedResult.size).coerceAtLeast(1))
    }

    @Synchronized
    fun setDone(context: Context, uri: String, done: Int) {
        save(
            context,
            load(context).map {
                if (it.uri == uri) {
                    ReadingEntry(it.uri, it.name, it.time, it.fraction, it.page, it.pageCount, done)
                } else {
                    it
                }
            }
        )
    }

    /** Puts an entry back, e.g. after it was removed by mistake. */
    @Synchronized
    fun restore(context: Context, entry: ReadingEntry) {
        val entries = load(context).filterNot { it.uri == entry.uri } + entry
        save(context, entries.sortedByDescending { it.time }.take(MAX_ENTRIES))
    }

    @Synchronized
    fun remove(context: Context, uri: String) {
        setPinned(context, uri, false)
        save(context, load(context).filterNot { it.uri == uri })
    }

    @Synchronized
    fun clear(context: Context) {
        preferences(context).edit().remove(KEY).remove(KEY_PINNED).apply()
    }

    private fun save(context: Context, entries: List<ReadingEntry>) {
        val array = JSONArray()
        for (entry in entries) {
            array.put(
                JSONObject().put("u", entry.uri).put("n", entry.name).put("t", entry.time)
                    .put("f", entry.fraction.toDouble()).put("p", entry.page).put("c", entry.pageCount)
                    .put("d", entry.done)
            )
        }
        preferences(context).edit().putString(KEY, array.toString()).apply()
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
