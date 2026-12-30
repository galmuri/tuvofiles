package me.zhanghai.android.files.storage

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.dropbox.Authority
import me.zhanghai.android.files.provider.dropbox.createDropboxRootPath
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.putArgs

@Parcelize
class DropboxStorage(
    override val id: Long,
    override val customName: String?,
    val authority: Authority,
    val appKey: String,
    val refreshToken: String,
    val email: String
) : Storage() {
    override val iconRes: Int
        @DrawableRes
        get() = R.drawable.computer_icon_white_24dp

    override fun getDefaultName(context: Context): String = "Dropbox"

    override val description: String
        get() = email

    override val path: Path
        get() = authority.createDropboxRootPath()

    override fun createEditIntent(): Intent =
        EditDropboxStorageActivity::class.createIntent()
            .putArgs(EditDropboxStorageFragment.Args(this))
}
