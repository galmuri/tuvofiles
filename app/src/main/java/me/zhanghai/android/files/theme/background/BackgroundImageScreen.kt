package me.zhanghai.android.files.theme.background

import me.zhanghai.android.files.theme.night.NightModeHelper
import me.zhanghai.android.files.app.application as appInstance

/**
 * A screen that shows the user's picture behind its content. The text color follows the brightness
 * of the picture.
 */
interface BackgroundImageScreen : NightModeHelper.NightModeOverride {
    // This is read while the activity is being attached, before getApplication() is available.
    override val nightModeOverride: Int?
        get() = BackgroundImage.getNightMode(appInstance)
}
