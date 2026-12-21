package tachiyomi.core.common.preference

import android.content.SharedPreferences

// KTX edit(commit = true) discards the result. Imports must detect failed writes.
inline fun SharedPreferences.commitChecked(
    onFailure: () -> Exception = { IllegalStateException("Could not persist reader state") },
    write: SharedPreferences.Editor.() -> Unit,
) {
    val editor = edit()
    editor.write()
    if (!editor.commit()) throw onFailure()
}
