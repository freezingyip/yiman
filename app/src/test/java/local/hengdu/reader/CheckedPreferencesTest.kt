package local.hengdu.reader

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifySequence
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.commitChecked
import java.io.IOException

class CheckedPreferencesTest {
    @Test
    fun `a failed commit cannot be counted as a successful migration`() {
        val prefs = mockk<SharedPreferences>()
        val editor = mockk<SharedPreferences.Editor>()
        every { prefs.edit() } returns editor
        every { editor.putBoolean("imported", true) } returns editor
        every { editor.commit() } returns false
        assertThrows(IllegalStateException::class.java) {
            prefs.commitChecked { putBoolean("imported", true) }
        }
        verifySequence {
            prefs.edit()
            editor.putBoolean("imported", true)
            editor.commit()
        }
    }

    @Test
    fun `a failed archive link write reports an IO error`() {
        val prefs = mockk<SharedPreferences>()
        val editor = mockk<SharedPreferences.Editor>()
        every { prefs.edit() } returns editor
        every { editor.putString("folder", "index") } returns editor
        every { editor.commit() } returns false
        assertThrows(IOException::class.java) {
            prefs.commitChecked(onFailure = { IOException("archive") }) { putString("folder", "index") }
        }
    }
}
