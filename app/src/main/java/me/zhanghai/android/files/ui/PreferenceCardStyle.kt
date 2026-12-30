package me.zhanghai.android.files.ui

import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup

/** Shows each category of preferences as a card. Must be called after the view is created. */
fun PreferenceFragmentCompat.applyCardStyle() {
    setDivider(null)
    setDividerHeight(0)
    removeIconSpace(preferenceScreen)
    listView.addItemDecoration(PreferenceCardDecoration(requireContext()))
}

private fun removeIconSpace(preference: Preference) {
    preference.isIconSpaceReserved = false
    if (preference is PreferenceGroup) {
        for (index in 0..<preference.preferenceCount) {
            removeIconSpace(preference.getPreference(index))
        }
    }
}
