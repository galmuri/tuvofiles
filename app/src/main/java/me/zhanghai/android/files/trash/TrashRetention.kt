package me.zhanghai.android.files.trash

/** How long deleted files stay in the trash. The order matches the preference values. */
enum class TrashRetention(val days: Int?) {
    FOREVER(null),
    DAYS_7(7),
    DAYS_30(30),
    DAYS_90(90)
}
