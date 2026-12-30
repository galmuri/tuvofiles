package me.zhanghai.android.files.app

import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import me.zhanghai.android.files.viewer.ViewerFonts

/**
 * The font of the app screens: the one that comes with the app, or what the person chose in the
 * settings.
 * It is put on every text of the screen, again when the screen changes. The viewers keep their
 * own font choice, so they are left alone; so are texts that already use the monospace font.
 */
object AppFont {
    const val KEY = "app"

    /** The font of the system, as it was before the one of the app took its place. */
    val systemTypeface: Typeface = Typeface.DEFAULT

    private val handler = Handler(Looper.getMainLooper())

    private val familyNames = listOf(
        "sans-serif", "sans-serif-medium", "sans-serif-light", "sans-serif-thin",
        "sans-serif-black", "sans-serif-condensed", "sans-serif-condensed-light",
        "sans-serif-condensed-medium", "sans-serif-smallcaps", "arial", "helvetica", "tahoma",
        "verdana", "roboto", "google-sans", "google-sans-medium", "google-sans-text",
        "google-sans-text-medium", "sec", "sec-roboto-light", "roboto-regular"
    )

    /**
     * Replaces the default font of the whole app process, so that dialogs, drop-down lists, toasts
     * and everything else that is not part of an activity's own views use the chosen font too.
     *
     * This is the only place that goes through Typeface internals, which no public API replaces.
     * It is best effort and every step is guarded: if a newer Android has changed or closed
     * them, the normal font stays in those places and nothing else is affected, because each
     * screen's own texts get the font through install() below, which uses public API only.
     */
    fun installSystemWide(context: android.content.Context) {
        val base = try {
            ViewerFonts.typeface(context, KEY)
        } catch (e: Throwable) {
            null
        } ?: return
        val bold = Typeface.create(base, Typeface.BOLD)
        val italic = Typeface.create(base, Typeface.ITALIC)
        val boldItalic = Typeface.create(base, Typeface.BOLD_ITALIC)
        for ((name, value) in listOf("DEFAULT" to base, "DEFAULT_BOLD" to bold, "SANS_SERIF" to base)) {
            guarded {
                Typeface::class.java.getDeclaredField(name).apply { isAccessible = true }
                    .set(null, value)
            }
        }
        guarded {
            Typeface::class.java.getDeclaredField("sDefaults").apply { isAccessible = true }
                .set(null, arrayOf(base, bold, italic, boldItalic))
        }
        guarded {
            @Suppress("UNCHECKED_CAST")
            val map = Typeface::class.java.getDeclaredField("sSystemFontMap")
                .apply { isAccessible = true }.get(null) as? MutableMap<String, Typeface>
            if (map != null) {
                for (name in familyNames) {
                    map[name] = base
                }
            }
        }
        guarded {
            Typeface::class.java.getDeclaredMethod("setDefault", Typeface::class.java)
                .apply { isAccessible = true }.invoke(null, base)
        }
    }

    private inline fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (e: Throwable) {
            e.printStackTrace()
        }
    }

    fun install(activity: AppCompatActivity) {
        if (activity.javaClass.name.contains(".viewer.")) {
            return
        }
        val base = ViewerFonts.typeface(activity, KEY) ?: return
        val styled = HashMap<Int, Typeface>()
        fun styledFor(style: Int) = styled.getOrPut(style) { Typeface.create(base, style) }
        val ours = HashSet<Typeface>()
        // The rows of a list are made while it scrolls, which does not make the window lay out
        // again; each row is handed over when it is attached.
        val lists = java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<androidx.recyclerview.widget.RecyclerView, Boolean>()
        )
        fun walk(view: View) {
            if (view is androidx.recyclerview.widget.RecyclerView && lists.add(view)) {
                view.addOnChildAttachStateChangeListener(
                    object : androidx.recyclerview.widget.RecyclerView.OnChildAttachStateChangeListener {
                        override fun onChildViewAttachedToWindow(child: View) {
                            walk(child)
                        }

                        override fun onChildViewDetachedFromWindow(child: View) {}
                    }
                )
            }
            if (view is TextView) {
                val current = view.typeface
                if (current != null && (current in ours || current == Typeface.MONOSPACE)) {
                    return
                }
                val target = styledFor(if (current?.isBold == true) Typeface.BOLD else Typeface.NORMAL)
                ours += target
                view.typeface = target
            } else if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))
                }
            }
        }
        val decor = activity.window.decorView
        var pending = false
        val apply = Runnable {
            pending = false
            walk(decor)
        }
        decor.viewTreeObserver.addOnGlobalLayoutListener(
            ViewTreeObserver.OnGlobalLayoutListener {
                if (!pending) {
                    pending = true
                    handler.postDelayed(apply, 100)
                }
            }
        )
        walk(decor)
    }
}
