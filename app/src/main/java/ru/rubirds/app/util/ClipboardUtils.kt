package ru.rubirds.app.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast

object ClipboardUtils {
    fun copyCoordinates(context: Context, rawText: String): Boolean {
        val text = rawText.trim()
        if (text.isBlank()) return false
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("Координаты", text))
        Toast.makeText(context, "Координаты скопированы", Toast.LENGTH_SHORT).show()
        return true
    }

    fun copyCoordinates(context: Context, lat: Double, lon: Double): Boolean =
        copyCoordinates(context, GeoUtils.formatGps(lat, lon))
}
