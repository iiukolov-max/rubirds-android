package ru.rubirds.app.util

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ClipboardUtilsTest {

    @Test
    fun copyCoordinates_formatsLatLonAndStoresInClipboard() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val ok = ClipboardUtils.copyCoordinates(ctx, 55.755812, 37.617635)
        assertTrue(ok)
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("55.755812, 37.617635", cm.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun copyCoordinates_rawTextTrimsAndRejectsBlank() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(ClipboardUtils.copyCoordinates(ctx, "   "))
        assertTrue(ClipboardUtils.copyCoordinates(ctx, "  55°45'21\"N 37°37'03\"E  "))
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("55°45'21\"N 37°37'03\"E", cm.primaryClip?.getItemAt(0)?.text?.toString())
    }
}
