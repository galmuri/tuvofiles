package me.zhanghai.android.files.navigation

import android.os.Bundle
import android.view.View
import androidx.fragment.app.commit
import me.zhanghai.android.files.app.AppActivity

class RemoveBookmarkDirectoriesDialogActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        if (savedInstanceState == null) {
            supportFragmentManager.commit {
                add(
                    RemoveBookmarkDirectoriesDialogFragment(),
                    RemoveBookmarkDirectoriesDialogFragment::class.java.name
                )
            }
        }
    }
}
