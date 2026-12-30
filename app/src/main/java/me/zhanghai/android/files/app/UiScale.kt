package me.zhanghai.android.files.app

import android.content.Context
import android.content.res.Configuration
import androidx.preference.PreferenceManager
import kotlin.math.roundToInt
import me.zhanghai.android.files.R

/**
 * Makes everything (dp and sp alike) larger on big screens, where the phone-sized layout looks
 * tiny. It works through the screen density the activity sees, so it must be applied in
 * attachBaseContext().
 */
object UiScale {
    private const val AUTO = "auto"
    /** A tablet of about 12 inches is around 800dp wide; a phone is below 450dp. */
    private const val AUTO_REFERENCE_WIDTH_DP = 600f
    private const val AUTO_MAX_PERCENT = 135

    fun wrap(base: Context): Context {
        val percent = percent(base)
        if (percent == 100) {
            return base
        }
        val configuration = Configuration(base.resources.configuration)
        configuration.densityDpi = (configuration.densityDpi * percent / 100f).roundToInt()
        return base.createConfigurationContext(configuration)
    }

    private fun percent(context: Context): Int {
        val value = try {
            PreferenceManager.getDefaultSharedPreferences(context.applicationContext ?: context)
                .getString(context.getString(R.string.pref_key_ui_scale), AUTO)
        } catch (e: Exception) {
            AUTO
        }
        if (value == null || value == AUTO) {
            val widthDp = context.resources.configuration.smallestScreenWidthDp
            if (widthDp <= 0) {
                return 100
            }
            val percent = (widthDp / AUTO_REFERENCE_WIDTH_DP * 100).coerceIn(
                100f, AUTO_MAX_PERCENT.toFloat()
            )
            return (percent / 5).roundToInt() * 5
        }
        return value.toIntOrNull()?.coerceIn(70, 250) ?: 100
    }
}
