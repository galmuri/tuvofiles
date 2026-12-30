package me.zhanghai.android.files.storage

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.gdrive.Authority
import me.zhanghai.android.files.provider.gdrive.createGoogleDriveRootPath
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.putArgs

@Parcelize
class GoogleDriveStorage(
    override val id: Long,
    override val customName: String?,
    val authority: Authority,
    val clientId: String,
    val clientSecret: String,
    val refreshToken: String,
    val email: String
) : Storage() {
    override val iconRes: Int
        @DrawableRes
        get() = R.drawable.computer_icon_white_24dp

    override fun getDefaultName(context: Context): String = "Google Drive"

    override val description: String
        get() = email

    override val path: Path
        get() = authority.createGoogleDriveRootPath()

    override fun createEditIntent(): Intent =
        EditGoogleDriveStorageActivity::class.createIntent()
            .putArgs(EditGoogleDriveStorageFragment.Args(this))
}
