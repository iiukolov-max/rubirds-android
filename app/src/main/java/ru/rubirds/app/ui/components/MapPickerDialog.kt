package ru.rubirds.app.ui.components

import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import ru.rubirds.app.ui.theme.BirdBrand
import ru.rubirds.app.util.ClipboardUtils
import ru.rubirds.app.util.GeoUtils
import ru.rubirds.app.util.LatLon
import kotlin.math.abs

@Composable
fun CoordinatePickerDialog(
    initialLat: Double?,
    initialLon: Double?,
    fallbackLat: Double,
    fallbackLon: Double,
    title: String = "Место наблюдения",
    referencePoints: List<Pair<LatLon, String>> = emptyList(),
    trackPoints: List<LatLon> = emptyList(),
    onDismiss: () -> Unit,
    onPicked: (Double, Double) -> Unit,
) {
    // Fullscreen overlay inside MainActivity's window so WindowInsets (statusBars,
    // displayCutout, navigationBars) work identically on Android 11–16 and Xiaomi HyperOS.
    var pickedLat by rememberSaveable { mutableStateOf(initialLat) }
    var pickedLon by rememberSaveable { mutableStateOf(initialLon) }
    var cameraLat by rememberSaveable { mutableStateOf(initialLat ?: fallbackLat) }
    var cameraLon by rememberSaveable { mutableStateOf(initialLon ?: fallbackLon) }
    var initializedMap by remember { mutableStateOf(false) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    val hasPicked = pickedLat != null && pickedLon != null

    DisposableEffect(Unit) {
        onDispose {
            runCatching { mapViewRef?.onPause() }
            runCatching { mapViewRef?.onDetach() }
            mapViewRef = null
        }
    }

    FullscreenOverlay(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Block 1: Top header (content height + status bar & display cutout inset)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(2f),
                    color = BirdBrand.HeaderYellow,
                    tonalElevation = 2.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            "Укажите место наблюдения",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = BirdBrand.OnHeaderYellow,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (title.isNotBlank() && title != "Место наблюдения") {
                            Text(
                                title,
                                style = MaterialTheme.typography.bodySmall,
                                color = BirdBrand.OnHeaderYellow.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Divider(color = BirdBrand.DividerGray, thickness = 0.75.dp)

                // Block 2: Map area occupies remaining space and shrinks cleanly on smaller screens
                Box(
                    modifier = Modifier
                        .weight(1f, fill = true)
                        .fillMaxWidth()
                        .clipToBounds()
                        .zIndex(0f),
                ) {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds(),
                        factory = { ctx ->
                            MapView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                clipChildren = true
                                clipToPadding = true
                                setTileSource(TileSourceFactory.MAPNIK)
                                setMultiTouchControls(true)
                                zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                                controller.setZoom(
                                    if (initialLat != null || referencePoints.isNotEmpty() || trackPoints.isNotEmpty()) 13.0 else 9.0
                                )
                                controller.setCenter(GeoPoint(cameraLat, cameraLon))
                                addMapListener(object : MapListener {
                                    override fun onScroll(event: ScrollEvent?): Boolean {
                                        val c = mapCenter ?: return false
                                        val moved = abs(c.latitude - cameraLat) > 1e-6 || abs(c.longitude - cameraLon) > 1e-6
                                        if (initializedMap && moved) {
                                            cameraLat = c.latitude
                                            cameraLon = c.longitude
                                            pickedLat = c.latitude
                                            pickedLon = c.longitude
                                        }
                                        return false
                                    }

                                    override fun onZoom(event: ZoomEvent?): Boolean = false
                                })
                                post { initializedMap = true }
                                onResume()
                                mapViewRef = this
                            }
                        },
                        update = { mv ->
                            mv.overlays.clear()
                            if (trackPoints.size >= 2) {
                                val line = Polyline(mv).apply {
                                    setPoints(trackPoints.map { GeoPoint(it.lat, it.lon) })
                                    outlinePaint.color = android.graphics.Color.argb(180, 25, 118, 210)
                                    outlinePaint.strokeWidth = 6f
                                }
                                mv.overlays.add(line)
                            }
                            val refDot = android.graphics.drawable.GradientDrawable().apply {
                                shape = android.graphics.drawable.GradientDrawable.OVAL
                                setSize(22, 22)
                                setColor(android.graphics.Color.argb(180, 25, 118, 210))
                                setStroke(4, android.graphics.Color.WHITE)
                            }
                            referencePoints.forEach { (pt, label) ->
                                val sameAsInitial = initialLat != null && initialLon != null &&
                                    abs(pt.lat - initialLat) < 1e-6 && abs(pt.lon - initialLon) < 1e-6
                                if (!sameAsInitial) {
                                    val refMarker = Marker(mv).apply {
                                        position = GeoPoint(pt.lat, pt.lon)
                                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                        icon = refDot
                                        this.title = label
                                    }
                                    mv.overlays.add(refMarker)
                                }
                            }
                            mv.overlays.add(
                                MapEventsOverlay(object : MapEventsReceiver {
                                    override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                                        if (p != null) {
                                            initializedMap = true
                                            cameraLat = p.latitude
                                            cameraLon = p.longitude
                                            pickedLat = p.latitude
                                            pickedLon = p.longitude
                                            mv.controller.animateTo(p)
                                        }
                                        return true
                                    }

                                    override fun longPressHelper(p: GeoPoint?): Boolean {
                                        if (p != null) {
                                            initializedMap = true
                                            cameraLat = p.latitude
                                            cameraLon = p.longitude
                                            pickedLat = p.latitude
                                            pickedLon = p.longitude
                                            mv.controller.animateTo(p)
                                        }
                                        return true
                                    }
                                })
                            )
                            mv.invalidate()
                        },
                    )

                    // Clean fixed center crosshair with center dot (no hand pin cluttering the center)
                    val crossColor = if (hasPicked) BirdBrand.ActionGreen else Color(0xFF37474F)
                    Canvas(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(44.dp)
                            .zIndex(1f),
                    ) {
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val r = size.minDimension * 0.34f
                        drawCircle(color = Color.White.copy(alpha = 0.9f), radius = r + 2f, center = Offset(cx, cy), style = Stroke(width = 5f))
                        drawCircle(color = crossColor, radius = r, center = Offset(cx, cy), style = Stroke(width = 3f))
                        drawLine(color = Color.White.copy(alpha = 0.9f), start = Offset(cx - r - 9f, cy), end = Offset(cx - 5f, cy), strokeWidth = 5f)
                        drawLine(color = Color.White.copy(alpha = 0.9f), start = Offset(cx + 5f, cy), end = Offset(cx + r + 9f, cy), strokeWidth = 5f)
                        drawLine(color = Color.White.copy(alpha = 0.9f), start = Offset(cx, cy - r - 9f), end = Offset(cx, cy - 5f), strokeWidth = 5f)
                        drawLine(color = Color.White.copy(alpha = 0.9f), start = Offset(cx, cy + 5f), end = Offset(cx, cy + r + 9f), strokeWidth = 5f)
                        drawLine(color = crossColor, start = Offset(cx - r - 8f, cy), end = Offset(cx - 5f, cy), strokeWidth = 3f)
                        drawLine(color = crossColor, start = Offset(cx + 5f, cy), end = Offset(cx + r + 8f, cy), strokeWidth = 3f)
                        drawLine(color = crossColor, start = Offset(cx, cy - r - 8f), end = Offset(cx, cy - 5f), strokeWidth = 3f)
                        drawLine(color = crossColor, start = Offset(cx, cy + 5f), end = Offset(cx, cy + r + 8f), strokeWidth = 3f)
                        drawCircle(color = Color.White, radius = 5f, center = Offset(cx, cy))
                        drawCircle(color = crossColor, radius = 3.5f, center = Offset(cx, cy))
                    }
                }

                Divider(color = BirdBrand.DividerGray, thickness = 0.75.dp)

                // Block 3: Bottom panel always fully visible above system navigation bar
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(2f),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 3.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val pickerCtx = LocalContext.current
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                if (hasPicked) GeoUtils.formatGps(pickedLat!!, pickedLon!!) else "Сдвиньте карту или коснитесь точки",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (hasPicked) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (hasPicked) BirdBrand.ActionGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (hasPicked) {
                                IconButton(
                                    onClick = {
                                        val la = pickedLat
                                        val lo = pickedLon
                                        if (la != null && lo != null) {
                                            ClipboardUtils.copyCoordinates(pickerCtx, la, lo)
                                        }
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = "Скопировать координаты",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Отмена")
                            }
                            Button(
                                enabled = hasPicked,
                                onClick = {
                                    val la = pickedLat
                                    val lo = pickedLon
                                    if (la != null && lo != null) onPicked(la, lo)
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Выбрать")
                            }
                        }
                    }
                }
            }
        }
    }
}
