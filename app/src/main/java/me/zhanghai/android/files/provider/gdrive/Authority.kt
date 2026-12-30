package me.zhanghai.android.files.provider.gdrive

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/** One GoogleDrive account. The host is "u" followed by the account's user ID. */
@Parcelize
data class Authority(val host: String) : Parcelable {
    override fun toString(): String = host
}
