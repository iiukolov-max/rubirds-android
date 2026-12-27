@file:OptIn(ExperimentalMaterial3Api::class)

package ru.rubirds.app.ui.screens

import ru.rubirds.app.ui.viewmodel.LocalHybridKeys
import ru.rubirds.app.ui.viewmodel.isExcludedTaxonCode
import ru.rubirds.app.ui.viewmodel.speciesKey

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import ru.rubirds.app.BuildConfig
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import org.osmdroid.views.overlay.Polyline
import ru.rubirds.app.data.local.*
import ru.rubirds.app.data.remote.dto.NearbyHotspotDto
import ru.rubirds.app.data.remote.dto.NearbyObservationItemDto
import ru.rubirds.app.data.remote.dto.NearbySpeciesDto
import ru.rubirds.app.data.remote.dto.SquareBoxDto
import ru.rubirds.app.ui.components.BirdHeaderBar
import ru.rubirds.app.ui.components.GroupedCard
import ru.rubirds.app.ui.components.HairlineDivider
import ru.rubirds.app.ui.theme.BirdBrand
import ru.rubirds.app.ui.viewmodel.MapUiState
import ru.rubirds.app.ui.viewmodel.NearbyObservationsUiState
import ru.rubirds.app.ui.viewmodel.NearbyUiState
import ru.rubirds.app.util.LatLon
import ru.rubirds.app.util.TextNormalize
import java.util.Locale

private enum class NearbyDrawerMode { COLLAPSED, SPECIES, HOTSPOTS, DETAIL, CLUSTER }

@Composable
fun MapAndNearbyScreen(
    mapState: MapUiState,
    nearbyState: NearbyUiState,
    nearbyObsState: NearbyObservationsUiState = NearbyObservationsUiState(),
    species: List<TaxonEntity>,
    regions: List<RegionEntity> = emptyList(),
    defaultRegionCode: String = "",
    detectedRegionCode: String = "",
    frequentRegionCodes: List<String> = emptyList(),
    offlineMaps: List<OfflineMapRegionEntity>,
    activeCard: CardWithObservations?,
    currentGps: LatLon?,
    locate: () -> LatLon?,
    onRequestFreshLocation: ((LatLon?) -> Unit) -> Unit = { cb -> cb(locate()) },
    onBackHome: () -> Unit,
    onLoadMapBbox: (Double, Double, Double, Double, String, String?, String?, Boolean, String?) -> Unit,
    onToggleOnlyMine: (Boolean) -> Unit,
    onRefreshNearby: (Double?, Double?, Int, Int, Boolean, String?, Boolean, Boolean?) -> Unit,
    onLoadNearbyObs: (String, String, List<String>, Double, Double, Int, Int, Boolean, Boolean, String?, String?, String?, Double?, Double?, Double?, Double?) -> Unit = { _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _ -> },
    onLoadMoreNearbyObs: () -> Unit = {},
    onSetNearbyObsSort: (String) -> Unit = {},
    onClearNearbyObs: () -> Unit = {},
    onDownloadRegion: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRemoveOfflineRegion: (String) -> Unit,
    cacheSizeBytes: () -> Long,
    regionName: String = "",
) {
    val ctx = LocalContext.current
    var showOfflineDialog by remember { mutableStateOf(false) }
    var showSpeciesTargetPicker by remember { mutableStateOf(false) }
    var showRegionFilterPicker by remember { mutableStateOf(false) }
    var showPeriodMenu by remember { mutableStateOf(false) }
    var localRegionCode by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(defaultRegionCode.ifBlank { detectedRegionCode }) }
    var localRegionName by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(regionName) }
    val activeRegionName = localRegionName.ifBlank {
        regions.firstOrNull { it.code == localRegionCode }?.name ?: regionName
    }
    var drawerMode by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(NearbyDrawerMode.COLLAPSED) }
    var sheetHeightState by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(SheetHeightState.COLLAPSED) }
    var drawerReturnMode by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(NearbyDrawerMode.SPECIES) }
    var detailCenterLatLon by remember { mutableStateOf<LatLon?>(null) }
    var selectedCluster by remember { mutableStateOf<SelectedClusterInfo?>(null) }
    var clusterSheetLevel by remember { mutableStateOf<ClusterSheetLevel>(ClusterSheetLevel.SpeciesList) }
    var clusterAutoSkipped by remember { mutableStateOf(false) }
    var clusterBaseItems by remember { mutableStateOf<List<NearbyObservationItemDto>>(emptyList()) }
    var clusterBaseTotal by remember { mutableStateOf(0) }
    var clusterBaseHasMore by remember { mutableStateOf(false) }
    var clusterIsSpeciesSubquery by remember { mutableStateOf(false) }
    var lastZoomedClusterKey by remember { mutableStateOf<String?>(null) }
    var lastZoomedClusterCount by remember { mutableStateOf(0) }
    var savedMapLat by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Double?>(null) }
    var savedMapLon by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Double?>(null) }
    var savedMapZoom by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Double?>(null) }
    val clusterSpeciesListState = rememberLazyListState()
    val clusterObsListState = rememberLazyListState()
    val nearbySpeciesListState = rememberLazyListState()

    fun closeClusterSheet() {
        selectedCluster = null
        clusterSheetLevel = ClusterSheetLevel.SpeciesList
        clusterAutoSkipped = false
        clusterBaseItems = emptyList()
        clusterBaseTotal = 0
        clusterBaseHasMore = false
        clusterIsSpeciesSubquery = false
        detailCenterLatLon = null
        onClearNearbyObs()
        drawerMode = NearbyDrawerMode.COLLAPSED
        sheetHeightState = SheetHeightState.COLLAPSED
    }

    // Prevent stale CLUSTER drawerMode after Activity recreation when selectedCluster is null
    LaunchedEffect(drawerMode, selectedCluster) {
        if (drawerMode == NearbyDrawerMode.CLUSTER && selectedCluster == null) {
            drawerMode = NearbyDrawerMode.COLLAPSED
            sheetHeightState = SheetHeightState.COLLAPSED
        }
    }

    androidx.activity.compose.BackHandler(enabled = drawerMode != NearbyDrawerMode.COLLAPSED || selectedCluster != null) {
        when (drawerMode) {
            NearbyDrawerMode.CLUSTER -> {
                val prev = navigateClusterSheetBack(clusterSheetLevel)
                if (prev != null) {
                    clusterSheetLevel = prev
                } else {
                    closeClusterSheet()
                }
            }
            NearbyDrawerMode.DETAIL -> {
                onClearNearbyObs()
                detailCenterLatLon = null
                selectedCluster = null
                drawerMode = drawerReturnMode
                sheetHeightState = if (drawerReturnMode == NearbyDrawerMode.COLLAPSED) SheetHeightState.COLLAPSED else SheetHeightState.HALF
            }
            else -> {
                drawerMode = NearbyDrawerMode.COLLAPSED
                sheetHeightState = SheetHeightState.COLLAPSED
            }
        }
    }
    var selectedCode by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var goal by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<TargetGoalFilter?>(null) }
    val selectedTaxon = species.firstOrNull { selectedCode.isNotBlank() && speciesKey(it.code) == speciesKey(selectedCode) }
    val period = if (nearbyState.seasonMode) -1 else nearbyState.days
    val periods = linkedMapOf(
        1 to "Сегодня",
        3 to "3 дня",
        7 to "7 дней",
        14 to "14 дней",
        30 to "30 дней",
        90 to "90 дней",
        365 to "365 дней",
        -1 to "Сезон",
        0 to "Все даты",
    )
    val from = if (period > 0) java.time.LocalDate.now().minusDays(period.toLong()-1).toString() else null
    var hidden by remember { mutableStateOf<NearbySpeciesDto?>(null) }
    val isNearbySnapshotStale = nearbyState.stale ||
        (nearbyState.appliedOnlyMine != null && nearbyState.appliedOnlyMine != mapState.onlyMine) ||
        (nearbyState.appliedFilters != null && (
            nearbyState.appliedFilters.radiusKm != nearbyState.radiusKm ||
                nearbyState.appliedFilters.days != nearbyState.days ||
                nearbyState.appliedFilters.seasonMode != nearbyState.seasonMode
            ))
    val hybridKeys = LocalHybridKeys.current
    val hybridNamesLower = remember(species, hybridKeys) {
        buildHybridNameSet(species, hybridKeys)
    }
    val visible = remember(nearbyState.data, selectedCode, goal, hybridKeys) {
        filterNearbySpeciesExcludingHybrids(
            items = nearbyState.data?.species.orEmpty(),
            hybridKeys = hybridKeys,
            goal = goal,
            selectedCode = selectedCode,
        )
    }
    val filteredMapPoints = remember(mapState.data?.points, hybridNamesLower, selectedCode) {
        filterMapPointsExcludingHybrids(
            points = mapState.data?.points.orEmpty(),
            hybridNamesLower = hybridNamesLower,
            selectedCode = selectedCode,
        )
    }
    // R08: do not hide named hotspots when onlyMine=true and user has 0 personal observations there
    val places = remember(visible, nearbyState.data, mapState.onlyMine, selectedCode, goal) {
        val keepZeroHotspots = mapState.onlyMine && selectedCode.isBlank() && goal == null
        nearbyState.data?.hotspots.orEmpty().mapNotNull { hs ->
            val codes = hs.speciesCodes.mapTo(hashSetOf()) { speciesKey(it) }
            val rows = visible.filter { speciesKey(it.taxonCode) in codes }
            if (rows.isEmpty() && !keepZeroHotspots) null else hs to rows
        }.sortedWith(compareByDescending<Pair<NearbyHotspotDto,List<NearbySpeciesDto>>> { pair -> pair.second.count { it.isLifer } }
            .thenByDescending { pair -> pair.second.count { !it.isLifer && it.isRegionTarget } }
            .thenByDescending { pair -> pair.second.count { !it.isLifer && !it.isRegionTarget && it.isYearTarget } }
            .thenByDescending { pair -> pair.second.isNotEmpty() }
            .thenBy { it.first.distKm })
    }
    val filterTitle = when (goal) {
        TargetGoalFilter.LIFER -> "Лайферы"
        TargetGoalFilter.REGION -> "Нет в регионе"
        TargetGoalFilter.YEAR -> "Нет в году"
        null -> null
    } ?: selectedTaxon?.ru?.ifBlank { selectedTaxon.lat } ?: visible.firstOrNull()?.ru?.takeIf { selectedCode.isNotBlank() }
        ?: selectedCode.ifBlank { "Все виды" }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }

    var pendingOnlyMineConflictGoal by remember { mutableStateOf<TargetGoalFilter?>(null) }
    var pendingGoalConflictWithMine by remember { mutableStateOf<TargetGoalFilter?>(null) }
    val effectiveCenterLat = nearbyState.effectiveCenterLat
    val effectiveCenterLon = nearbyState.effectiveCenterLon

    var initialLocationApplied by remember { mutableStateOf(savedMapLat != null && savedMapLon != null) }
    LaunchedEffect(mapViewRef, effectiveCenterLat, effectiveCenterLon) {
        val map = mapViewRef ?: return@LaunchedEffect
        val lat = effectiveCenterLat ?: return@LaunchedEffect
        val lon = effectiveCenterLon ?: return@LaunchedEffect
        if (!initialLocationApplied) {
            map.controller.setCenter(GeoPoint(lat, lon))
            initialLocationApplied = true
        }
    }

    var previousRegion by remember { mutableStateOf(activeRegionName) }
    var previousOnlyMine by remember { mutableStateOf(mapState.onlyMine) }
    LaunchedEffect(currentGps, activeRegionName, mapState.onlyMine) {
        val regionChanged = previousRegion != activeRegionName
        val onlyMineChanged = previousOnlyMine != mapState.onlyMine
        if (regionChanged || onlyMineChanged) {
            previousRegion = activeRegionName
            previousOnlyMine = mapState.onlyMine
            if (activeRegionName.isBlank() && goal == TargetGoalFilter.REGION) goal = null
            onRefreshNearby(null, null, nearbyState.radiusKm, nearbyState.days, nearbyState.seasonMode, activeRegionName, mapState.onlyMine, null)
            return@LaunchedEffect
        }
        if (nearbyState.data == null && !nearbyState.loading && effectiveCenterLat == null) {
            onRefreshNearby(
                currentGps?.lat,
                currentGps?.lon,
                nearbyState.radiusKm,
                nearbyState.days,
                nearbyState.seasonMode,
                activeRegionName,
                mapState.onlyMine,
                false,
            )
            return@LaunchedEffect
        }
        // D5: in FOLLOW_GPS mode, refresh automatically only after a meaningful movement (>= 250m)
        if (currentGps != null &&
            nearbyState.centerMode == ru.rubirds.app.ui.viewmodel.SearchCenterMode.FOLLOW_GPS &&
            !nearbyState.loading
        ) {
            val prevGps = nearbyState.gpsLat?.let { la -> nearbyState.gpsLon?.let { LatLon(la, it) } }
            if (ru.rubirds.app.ui.viewmodel.shouldRefreshForGpsMove(prevGps, currentGps)) {
                onRefreshNearby(
                    currentGps.lat,
                    currentGps.lon,
                    nearbyState.radiusKm,
                    nearbyState.days,
                    nearbyState.seasonMode,
                    activeRegionName,
                    mapState.onlyMine,
                    false,
                )
            }
        }
    }

    DisposableEffect(mapViewRef, selectedCode, period, goal, mapState.onlyMine, activeRegionName, effectiveCenterLat, effectiveCenterLon, nearbyState.radiusKm) {
        val map = mapViewRef
        val refresh = Runnable {
            map?.boundingBox?.let { bb ->
                if (map.width > 0 && bb.latNorth > bb.latSouth) {
                    val center = map.mapCenter
                    savedMapLat = center.latitude
                    savedMapLon = center.longitude
                    savedMapZoom = map.zoomLevelDouble
                    onLoadMapBbox(bb.latSouth, bb.latNorth, bb.lonWest, bb.lonEast, selectedCode, from, goal?.name, period == -1, activeRegionName)
                }
            }
        }
        fun schedule(): Boolean {
            map?.removeCallbacks(refresh)
            map?.postDelayed(refresh, 400)
            return false
        }
        val listener = object : org.osmdroid.events.MapListener {
            override fun onScroll(event: org.osmdroid.events.ScrollEvent?) = schedule()
            override fun onZoom(event: org.osmdroid.events.ZoomEvent?) = schedule()
        }
        map?.addMapListener(listener)
        schedule()
        onDispose { map?.removeMapListener(listener); map?.removeCallbacks(refresh) }
    }

    // Keep cluster species groups in sync with loaded cluster observations & active filters
    val clusterSpeciesGroups = remember(clusterBaseItems, species, hybridKeys, selectedCode) {
        buildClusterSpeciesGroups(
            observations = clusterBaseItems,
            catalogSpecies = species,
            hybridKeys = hybridKeys,
            selectedTaxonCode = selectedCode,
        )
    }
    LaunchedEffect(nearbyObsState.items, nearbyObsState.total, nearbyObsState.hasMore, nearbyObsState.loading, nearbyObsState.error, drawerMode, clusterSheetLevel, clusterIsSpeciesSubquery) {
        if (drawerMode != NearbyDrawerMode.CLUSTER || clusterIsSpeciesSubquery) return@LaunchedEffect
        if (clusterSheetLevel == ClusterSheetLevel.SpeciesList || clusterSheetLevel == ClusterSheetLevel.AllObservations) {
            if (!nearbyObsState.loading && nearbyObsState.error.isBlank()) {
                clusterBaseItems = nearbyObsState.items
                clusterBaseTotal = nearbyObsState.total
                clusterBaseHasMore = nearbyObsState.hasMore
                val groups = buildClusterSpeciesGroups(nearbyObsState.items, species, hybridKeys, selectedCode)
                if (groups.isEmpty() && nearbyObsState.total == 0) {
                    closeClusterSheet()
                } else if (!clusterAutoSkipped && clusterSheetLevel == ClusterSheetLevel.SpeciesList && groups.size == 1 && !nearbyObsState.hasMore) {
                    clusterAutoSkipped = true
                    clusterSheetLevel = initialClusterSheetLevel(groups)
                }
            }
        }
    }

    fun loadClusterBaseQuery(cl: SelectedClusterInfo) {
        val qLat = effectiveCenterLat ?: cl.centerLat
        val qLon = effectiveCenterLon ?: cl.centerLon
        val b = cl.bounds
        clusterIsSpeciesSubquery = false
        onLoadNearbyObs(
            "Наблюдения в точке",
            "",
            emptyList(),
            qLat,
            qLon,
            nearbyState.radiusKm,
            nearbyState.days,
            nearbyState.seasonMode,
            mapState.onlyMine,
            selectedCode.ifBlank { null },
            if (mapState.onlyMine) null else goal?.name,
            activeRegionName.ifBlank { null },
            b?.s ?: cl.centerLat,
            b?.n ?: cl.centerLat,
            b?.w ?: cl.centerLon,
            b?.e ?: cl.centerLon,
        )
    }

    // Refresh open cluster sheet when filters change so counters and list never go stale
    var lastClusterFilterSig by remember { mutableStateOf("") }
    val currentClusterFilterSig = "$period|${nearbyState.radiusKm}|$selectedCode|${goal?.name}|${mapState.onlyMine}|$activeRegionName"
    LaunchedEffect(currentClusterFilterSig) {
        val changed = lastClusterFilterSig.isNotEmpty() && lastClusterFilterSig != currentClusterFilterSig
        lastClusterFilterSig = currentClusterFilterSig
        if (!changed) return@LaunchedEffect
        lastZoomedClusterKey = null
        val cl = selectedCluster ?: return@LaunchedEffect
        if (drawerMode != NearbyDrawerMode.CLUSTER) return@LaunchedEffect
        clusterAutoSkipped = false
        clusterSheetLevel = ClusterSheetLevel.SpeciesList
        loadClusterBaseQuery(cl)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        BirdHeaderBar(
            title = "Что рядом",
            backLabel = "Главная",
            onBack = onBackHome,
            actions = {
                TextButton(onClick = { showOfflineDialog = true }) {
                    Icon(Icons.Default.DownloadForOffline, contentDescription = null, tint = BirdBrand.OnHeaderYellow, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Офлайн-карты", color = BirdBrand.OnHeaderYellow, style = MaterialTheme.typography.labelLarge)
                }
            },
        )

        // Clean white top filter strip matching 01:56
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().zIndex(2f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box {
                    TextButton(onClick = { showPeriodMenu = true }) {
                        Text((periods[period] ?: "$period дней") + " ▾")
                    }
                    DropdownMenu(expanded = showPeriodMenu, onDismissRequest = { showPeriodMenu = false }) {
                        periods.forEach { (days, label) ->
                            DropdownMenuItem(text = { Text(if (days == -1) "Сезон ±20 дней за все годы" else label) }, onClick = {
                                onRefreshNearby(null, null, nearbyState.radiusKm, if (days < 0) 30 else days, days == -1, activeRegionName, mapState.onlyMine, null)
                                showPeriodMenu = false
                            })
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { showSpeciesTargetPicker = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            filterTitle,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (selectedCode.isNotBlank()) {
                            IconButton(
                                onClick = { selectedCode = "" },
                                modifier = Modifier.size(22.dp),
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Снять фильтр вида",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                // V07: clearly distinguish active personal mode with explicit "Только мои наблюдения ×" badge
                if (mapState.onlyMine) {
                    InputChip(
                        selected = true,
                        onClick = { onToggleOnlyMine(false) },
                        label = { Text("Только мои наблюдения ×", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold) },
                        colors = InputChipDefaults.inputChipColors(
                            selectedContainerColor = BirdBrand.ActionGreen,
                            selectedLabelColor = Color.White,
                        ),
                    )
                }
            }
        }
        Divider(color = BirdBrand.DividerGray, thickness = 0.75.dp)

        val effectiveSheetHeight = when {
            drawerMode == NearbyDrawerMode.COLLAPSED -> SheetHeightState.COLLAPSED
            sheetHeightState == SheetHeightState.COLLAPSED && drawerMode != NearbyDrawerMode.CLUSTER -> SheetHeightState.HALF
            else -> sheetHeightState
        }
        val mapWeight = when (effectiveSheetHeight) {
            SheetHeightState.COLLAPSED -> 1f
            SheetHeightState.HALF -> 0.50f
            SheetHeightState.EXPANDED -> 0.30f
        }
        val drawerWeight = when (effectiveSheetHeight) {
            SheetHeightState.COLLAPSED -> 0f
            SheetHeightState.HALF -> 0.50f
            SheetHeightState.EXPANDED -> 0.70f
        }

        // Interactive Map
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(mapWeight)
                .clipToBounds(),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize().clipToBounds(),
                factory = { context ->
                    MapView(context).apply {
                        clipToOutline = true
                        setTileSource(TileSourceFactory.MAPNIK)
                        zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
                        minZoomLevel = 3.0
                        maxZoomLevel = 19.0
                        setMultiTouchControls(true)
                        val startLat = savedMapLat
                        val startLon = savedMapLon
                        val start = if (startLat != null && startLon != null) {
                            LatLon(startLat, startLon)
                        } else {
                            effectiveCenterLat?.let { lat -> effectiveCenterLon?.let { LatLon(lat, it) } }
                                ?: currentGps ?: LatLon(55.7558, 37.6173)
                        }
                        controller.setZoom(savedMapZoom ?: 12.0)
                        controller.setCenter(GeoPoint(start.lat, start.lon))
                        mapViewRef = this
                    }
                },
                update = { mv ->
                    mv.overlays.clear()

                    val centerLat = effectiveCenterLat
                    val centerLon = effectiveCenterLon
                    if (centerLat != null && centerLon != null) {
                        val ring = org.osmdroid.views.overlay.Polygon(mv).apply {
                            points = org.osmdroid.views.overlay.Polygon.pointsAsCircle(
                                GeoPoint(centerLat, centerLon), nearbyState.radiusKm * 1000.0)
                            outlinePaint.color = 0xb32563eb.toInt()
                            outlinePaint.strokeWidth = 2f * mv.resources.displayMetrics.density
                            fillPaint.color = 0x0d2563eb
                            setOnClickListener { _, _, _ -> false }
                        }
                        mv.overlays.add(ring)
                    }
                    val trk = activeCard?.trackPoints.orEmpty()
                    if (trk.size >= 2) {
                        val line = Polyline(mv).apply {
                            setPoints(trk.map { GeoPoint(it.latitude, it.longitude) })
                            outlinePaint.color = android.graphics.Color.rgb(20, 108, 67)
                            outlinePaint.strokeWidth = 6f
                        }
                        mv.overlays.add(line)
                    }

                    // Task 12: disable taps on stale map points/clusters when filters changed
                    if (filteredMapPoints.isNotEmpty() && mapState.filterTaxonCode == selectedCode && !isNearbySnapshotStale) {
                        mv.overlays.add(BirdLayer(filteredMapPoints, selectedClusterKey = selectedCluster?.key) { hit ->
                            val qLat = effectiveCenterLat ?: hit.center.latitude
                            val qLon = effectiveCenterLon ?: hit.center.longitude
                            val b = hit.bounds
                            val sameAsLastZoom = (lastZoomedClusterKey == hit.selectionKey && lastZoomedClusterCount == hit.count)
                            val decision = decideClusterTapAction(
                                count = hit.count,
                                bounds = b,
                                currentZoom = mv.zoomLevelDouble,
                                maxSplitZoom = CLUSTER_MAX_SPLIT_ZOOM,
                                subPointCount = hit.subPointCount,
                                sameClusterAsLastZoomTap = sameAsLastZoom,
                            )
                            when (decision.action) {
                                ClusterTapActionType.ZOOM_TO_SPLIT -> {
                                    lastZoomedClusterKey = hit.selectionKey
                                    lastZoomedClusterCount = hit.count
                                    val targetZoom = decision.targetZoom ?: (mv.zoomLevelDouble + 1.5).coerceAtMost(CLUSTER_MAX_SPLIT_ZOOM)
                                    mv.controller.animateTo(hit.center, targetZoom, 380L)
                                    return@BirdLayer
                                }
                                ClusterTapActionType.OPEN_SINGLE -> {
                                    lastZoomedClusterKey = null
                                    selectedCluster = SelectedClusterInfo(
                                        key = hit.selectionKey,
                                        centerLat = hit.center.latitude,
                                        centerLon = hit.center.longitude,
                                        count = hit.count,
                                        speciesCount = hit.speciesCount,
                                        lastDate = hit.date,
                                        names = hit.names,
                                        bounds = b,
                                    )
                                    if (drawerMode != NearbyDrawerMode.DETAIL && drawerMode != NearbyDrawerMode.CLUSTER) {
                                        drawerReturnMode = drawerMode
                                    }
                                    detailCenterLatLon = LatLon(hit.center.latitude, hit.center.longitude)
                                    mv.controller.animateTo(hit.center)
                                    val dtText = formatRelativeBirdDate(hit.date)
                                    val titleText = hit.names.firstOrNull()?.ifBlank { null } ?: "Наблюдение"
                                    val subText = dtText.takeIf { it.isNotBlank() }?.let { "дата: $it" }.orEmpty()
                                    onLoadNearbyObs(
                                        titleText,
                                        subText,
                                        emptyList(),
                                        qLat,
                                        qLon,
                                        nearbyState.radiusKm,
                                        nearbyState.days,
                                        nearbyState.seasonMode,
                                        mapState.onlyMine,
                                        selectedCode.ifBlank { null },
                                        if (mapState.onlyMine) null else goal?.name,
                                        activeRegionName.ifBlank { null },
                                        b?.s ?: hit.center.latitude,
                                        b?.n ?: hit.center.latitude,
                                        b?.w ?: hit.center.longitude,
                                        b?.e ?: hit.center.longitude,
                                    )
                                    drawerMode = NearbyDrawerMode.DETAIL
                                    sheetHeightState = SheetHeightState.HALF
                                }
                                ClusterTapActionType.OPEN_CLUSTER_SHEET -> {
                                    lastZoomedClusterKey = null
                                    // Repeated tap on the already selected cluster: keep panel without duplicating/reloading
                                    if (selectedCluster?.key == hit.selectionKey && drawerMode == NearbyDrawerMode.CLUSTER) {
                                        if (sheetHeightState == SheetHeightState.COLLAPSED) {
                                            sheetHeightState = SheetHeightState.HALF
                                        }
                                        return@BirdLayer
                                    }
                                    selectedCluster = SelectedClusterInfo(
                                        key = hit.selectionKey,
                                        centerLat = hit.center.latitude,
                                        centerLon = hit.center.longitude,
                                        count = hit.count,
                                        speciesCount = hit.speciesCount,
                                        lastDate = hit.date,
                                        names = hit.names,
                                        bounds = b,
                                    )
                                    clusterSheetLevel = ClusterSheetLevel.SpeciesList
                                    clusterAutoSkipped = false
                                    clusterBaseItems = emptyList()
                                    clusterBaseTotal = hit.count
                                    clusterBaseHasMore = false
                                    clusterIsSpeciesSubquery = false
                                    detailCenterLatLon = LatLon(hit.center.latitude, hit.center.longitude)
                                    mv.controller.animateTo(hit.center)
                                    onLoadNearbyObs(
                                        "Наблюдения в точке",
                                        "",
                                        emptyList(),
                                        qLat,
                                        qLon,
                                        nearbyState.radiusKm,
                                        nearbyState.days,
                                        nearbyState.seasonMode,
                                        mapState.onlyMine,
                                        selectedCode.ifBlank { null },
                                        if (mapState.onlyMine) null else goal?.name,
                                        activeRegionName.ifBlank { null },
                                        b?.s ?: hit.center.latitude,
                                        b?.n ?: hit.center.latitude,
                                        b?.w ?: hit.center.longitude,
                                        b?.e ?: hit.center.longitude,
                                    )
                                    drawerMode = NearbyDrawerMode.CLUSTER
                                    sheetHeightState = SheetHeightState.HALF
                                }
                            }
                        })
                    }
                    for ((hs, hsRows) in places) {
                        val hm = Marker(mv).apply {
                            position = GeoPoint(hs.lat, hs.lon)
                            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                            title = hs.title
                        }
                        hm.icon = android.graphics.drawable.GradientDrawable().apply {
                            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                            cornerRadius = 6 * mv.resources.displayMetrics.density
                            setColor(0xff146c43.toInt())
                            setStroke(2, android.graphics.Color.WHITE)
                            val px = (14 * mv.resources.displayMetrics.density).toInt()
                            setSize(px, px)
                        }
                        hm.setOnMarkerClickListener { _, _ ->
                            if (isNearbySnapshotStale) return@setOnMarkerClickListener true
                            drawerReturnMode = if (drawerMode == NearbyDrawerMode.DETAIL) drawerReturnMode else drawerMode
                            detailCenterLatLon = LatLon(hs.lat, hs.lon)
                            mv.controller.animateTo(GeoPoint(hs.lat, hs.lon), maxOf(mv.zoomLevelDouble, 13.5), 400L)
                            val sub = listOfNotNull(
                                formatDistanceLabel(hs.distKm).takeIf { it.isNotBlank() },
                                "видов: ${hsRows.size}",
                                if (hs.observationsCount > 0) "встреч: ${hs.observationsCount}" else null,
                            ).joinToString(" · ")
                            onLoadNearbyObs(
                                hs.title,
                                sub,
                                hsRows.take(12).map { it.ru },
                                hs.lat,
                                hs.lon,
                                2,
                                nearbyState.days,
                                nearbyState.seasonMode,
                                mapState.onlyMine,
                                selectedCode.ifBlank { null },
                                if (mapState.onlyMine) null else goal?.name,
                                activeRegionName.ifBlank { null },
                                null,
                                null,
                                null,
                                null,
                            )
                            selectedCluster = null
                            drawerMode = NearbyDrawerMode.DETAIL
                            sheetHeightState = SheetHeightState.HALF
                            true
                        }
                        mv.overlays.add(hm)
                    }

                    effectiveCenterLat?.let { cLat ->
                        effectiveCenterLon?.let { cLon ->
                            val anchor = Marker(mv).apply {
                                position = GeoPoint(cLat, cLon)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                title = if (nearbyState.centerMode == ru.rubirds.app.ui.viewmodel.SearchCenterMode.FIXED_POINT)
                                    "Выбранная точка поиска" else "Ваш GPS-центр поиска"
                            }
                            anchor.icon = android.graphics.drawable.GradientDrawable().apply {
                                shape = android.graphics.drawable.GradientDrawable.OVAL
                                setColor(0xff2563eb.toInt())
                                setStroke(3, android.graphics.Color.WHITE)
                                val px = (16 * mv.resources.displayMetrics.density).toInt()
                                setSize(px, px)
                            }
                            mv.overlays.add(anchor)
                        }
                    }

                    mv.overlays.add(
                        MapEventsOverlay(object : MapEventsReceiver {
                            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                                if (drawerMode == NearbyDrawerMode.CLUSTER || selectedCluster != null) {
                                    closeClusterSheet()
                                    return true
                                }
                                return false
                            }
                            override fun longPressHelper(p: GeoPoint?): Boolean {
                                if (p != null) {
                                    mv.controller.animateTo(p)
                                    onRefreshNearby(
                                        p.latitude,
                                        p.longitude,
                                        nearbyState.radiusKm,
                                        nearbyState.days,
                                        nearbyState.seasonMode,
                                        activeRegionName,
                                        mapState.onlyMine,
                                        true,
                                    )
                                }
                                return true
                            }
                        })
                    )
                    mv.invalidate()
                },
            )

            Text("© OpenStreetMap contributors",
                modifier = Modifier.align(Alignment.BottomStart).background(MaterialTheme.colorScheme.surface.copy(alpha=0.88f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall)

            if (mapState.loading || nearbyState.loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
            } else if (mapState.data != null && filteredMapPoints.isEmpty() && mapState.error.isBlank()) {
                Surface(Modifier.align(Alignment.TopCenter).padding(6.dp), shape = RoundedCornerShape(10.dp)) {
                    Text("Здесь нет открытых встреч по фильтру", Modifier.padding(6.dp), style = MaterialTheme.typography.labelSmall)
                }
            } else if (filteredMapPoints.size == 500) {
                Surface(Modifier.align(Alignment.TopCenter).padding(6.dp), shape = RoundedCornerShape(10.dp)) {
                    Text("Нажмите на группу, чтобы узнать подробности", Modifier.padding(6.dp),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
            if (mapState.error.isNotBlank()) {
                Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(8.dp)) {
                    Text(mapState.error, Modifier.padding(10.dp))
                }
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.End,
            ) {
                FilledTonalButton(
                    onClick = {
                        val center = mapViewRef?.mapCenter ?: return@FilledTonalButton
                        initialLocationApplied = true
                        onRefreshNearby(center.latitude, center.longitude, nearbyState.radiusKm,
                            nearbyState.days, nearbyState.seasonMode, activeRegionName, mapState.onlyMine, true)
                        selectedCluster = null
                        drawerMode = NearbyDrawerMode.SPECIES
                        sheetHeightState = SheetHeightState.HALF
                    },
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text("Искать здесь")
                }

                FloatingActionButton(
                    onClick = {
                        val cached = locate() ?: currentGps
                        if (cached != null) {
                            mapViewRef?.controller?.animateTo(GeoPoint(cached.lat, cached.lon))
                            onRefreshNearby(cached.lat, cached.lon, nearbyState.radiusKm, nearbyState.days, nearbyState.seasonMode, activeRegionName, mapState.onlyMine, false)
                        }
                        onRequestFreshLocation { fresh ->
                            if (fresh != null) {
                                mapViewRef?.controller?.animateTo(GeoPoint(fresh.lat, fresh.lon))
                                onRefreshNearby(fresh.lat, fresh.lon, nearbyState.radiusKm, nearbyState.days, nearbyState.seasonMode, activeRegionName, mapState.onlyMine, false)
                            } else if (cached == null) {
                                android.widget.Toast.makeText(
                                    ctx,
                                    "Нет координат. Удерживайте точку на карте.",
                                    android.widget.Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = BirdBrand.ActionGreen,
                    shape = CircleShape,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Default.NearMe, contentDescription = "Мои координаты", modifier = Modifier.size(20.dp))
                }
            }
        }

        // Bottom rounded drawer: Cluster / Detail / Nearby Species & Hotspots
        Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (drawerWeight <= 0f) Modifier else Modifier.weight(drawerWeight)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 12.dp),
            ) {
                // Visual drag handle + 3-state vertical swipe (COLLAPSED <-> HALF <-> EXPANDED)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(drawerMode, sheetHeightState) {
                            var dragAcc = 0f
                            var steppedInGesture = false
                            detectVerticalDragGestures(
                                onDragEnd = { dragAcc = 0f; steppedInGesture = false },
                                onDragCancel = { dragAcc = 0f; steppedInGesture = false },
                            ) { _, dragAmount ->
                                if (steppedInGesture) return@detectVerticalDragGestures
                                dragAcc += dragAmount
                                if (dragAcc < -36f) {
                                    steppedInGesture = true
                                    dragAcc = 0f
                                    if (sheetHeightState == SheetHeightState.COLLAPSED && drawerMode == NearbyDrawerMode.COLLAPSED) {
                                        drawerMode = NearbyDrawerMode.SPECIES
                                    }
                                    sheetHeightState = stepSheetHeightUp(sheetHeightState)
                                } else if (dragAcc > 36f) {
                                    steppedInGesture = true
                                    dragAcc = 0f
                                    val next = stepSheetHeightDown(sheetHeightState)
                                    sheetHeightState = next
                                    if (next == SheetHeightState.COLLAPSED && drawerMode != NearbyDrawerMode.CLUSTER) {
                                        if (drawerMode == NearbyDrawerMode.DETAIL) {
                                            onClearNearbyObs()
                                            detailCenterLatLon = null
                                            selectedCluster = null
                                        }
                                        drawerMode = NearbyDrawerMode.COLLAPSED
                                    }
                                }
                            }
                        }
                        .clickable {
                            if (sheetHeightState == SheetHeightState.COLLAPSED) {
                                if (drawerMode == NearbyDrawerMode.COLLAPSED) {
                                    drawerMode = NearbyDrawerMode.SPECIES
                                }
                                sheetHeightState = SheetHeightState.HALF
                            } else {
                                if (drawerMode == NearbyDrawerMode.DETAIL) {
                                    onClearNearbyObs()
                                    detailCenterLatLon = null
                                    selectedCluster = null
                                }
                                if (drawerMode != NearbyDrawerMode.CLUSTER) {
                                    drawerMode = NearbyDrawerMode.COLLAPSED
                                }
                                sheetHeightState = SheetHeightState.COLLAPSED
                            }
                        }
                        .padding(top = 2.dp, bottom = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(44.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)),
                    )
                }
                val activeCluster = selectedCluster
                if (drawerMode == NearbyDrawerMode.CLUSTER && activeCluster != null) {
                    val cl = activeCluster
                    val level = clusterSheetLevel
                    val effectiveObsTotal = if (clusterBaseTotal > 0) clusterBaseTotal else cl.count
                    val effectiveSpeciesTotal = if (clusterSpeciesGroups.isNotEmpty()) {
                        maxOf(clusterSpeciesGroups.size, if (clusterBaseHasMore) cl.speciesCount else clusterSpeciesGroups.size)
                    } else cl.speciesCount

                    // Cluster sheet header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                sheetHeightState = if (sheetHeightState == SheetHeightState.COLLAPSED) {
                                    SheetHeightState.HALF
                                } else {
                                    SheetHeightState.COLLAPSED
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val backTarget = navigateClusterSheetBack(level)
                        if (backTarget != null) {
                            IconButton(onClick = { clusterSheetLevel = backTarget }) {
                                Icon(Icons.Default.ArrowBack, contentDescription = "Назад")
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            val hdrTitle = when (level) {
                                ClusterSheetLevel.SpeciesList -> "Наблюдения в точке"
                                ClusterSheetLevel.AllObservations -> "Все наблюдения в точке"
                                is ClusterSheetLevel.SpeciesObservations -> level.ruName.ifBlank { "Наблюдения вида" }
                            }
                            Text(
                                hdrTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val hdrSub = when (level) {
                                ClusterSheetLevel.SpeciesList, ClusterSheetLevel.AllObservations -> {
                                    listOfNotNull(
                                        if (effectiveSpeciesTotal > 0) formatSpeciesCountRussian(effectiveSpeciesTotal) else null,
                                        if (effectiveObsTotal > 0) formatObservationsCountRussian(effectiveObsTotal) else null,
                                    ).joinToString(" · ")
                                }
                                is ClusterSheetLevel.SpeciesObservations -> {
                                    val spCnt = if (clusterBaseHasMore && nearbyObsState.total > 0 && !nearbyObsState.loading) {
                                        nearbyObsState.total
                                    } else {
                                        clusterBaseItems.count { speciesKey(it.taxonCode) == speciesKey(level.taxonCode) }
                                    }
                                    listOfNotNull(
                                        level.latName.takeIf { it.isNotBlank() },
                                        if (spCnt > 0) formatObservationsCountRussian(spCnt) else null,
                                    ).joinToString(" · ")
                                }
                            }
                            if (hdrSub.isNotBlank()) {
                                Text(
                                    hdrSub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(onClick = { closeClusterSheet() }) {
                            Icon(Icons.Default.Close, contentDescription = "Закрыть")
                        }
                    }

                    if (sheetHeightState != SheetHeightState.COLLAPSED) {
                        if (nearbyObsState.loading && clusterBaseItems.isEmpty()) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                        } else if (nearbyObsState.error.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    nearbyObsState.error,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = {
                                    val qLat = effectiveCenterLat ?: cl.centerLat
                                    val qLon = effectiveCenterLon ?: cl.centerLon
                                    val b = cl.bounds
                                    onLoadNearbyObs(
                                        "Наблюдения в точке",
                                        "",
                                        emptyList(),
                                        qLat,
                                        qLon,
                                        nearbyState.radiusKm,
                                        nearbyState.days,
                                        nearbyState.seasonMode,
                                        mapState.onlyMine,
                                        selectedCode.ifBlank { null },
                                        if (mapState.onlyMine) null else goal?.name,
                                        activeRegionName.ifBlank { null },
                                        b?.s ?: cl.centerLat,
                                        b?.n ?: cl.centerLat,
                                        b?.w ?: cl.centerLon,
                                        b?.e ?: cl.centerLon,
                                    )
                                }) {
                                    Text("Повторить")
                                }
                            }
                        }

                        when (level) {
                            ClusterSheetLevel.SpeciesList -> {
                                LazyColumn(
                                    state = clusterSpeciesListState,
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    contentPadding = PaddingValues(vertical = 4.dp),
                                ) {
                                    items(clusterSpeciesGroups, key = { speciesKey(it.taxonCode).ifEmpty { it.ruName.trim().lowercase() } }) { grp ->
                                        ClusterSpeciesGroupRow(
                                            group = grp,
                                            onClick = {
                                                clusterSheetLevel = ClusterSheetLevel.SpeciesObservations(
                                                    taxonCode = grp.taxonCode,
                                                    ruName = grp.ruName,
                                                    latName = grp.latName,
                                                    skippedSpeciesList = false,
                                                )
                                                if (clusterBaseHasMore && grp.taxonCode.isNotBlank()) {
                                                    val qLat = effectiveCenterLat ?: cl.centerLat
                                                    val qLon = effectiveCenterLon ?: cl.centerLon
                                                    val b = cl.bounds
                                                    clusterIsSpeciesSubquery = true
                                                    onLoadNearbyObs(
                                                        grp.ruName,
                                                        grp.latName,
                                                        emptyList(),
                                                        qLat,
                                                        qLon,
                                                        nearbyState.radiusKm,
                                                        nearbyState.days,
                                                        nearbyState.seasonMode,
                                                        mapState.onlyMine,
                                                        grp.taxonCode,
                                                        if (mapState.onlyMine) null else goal?.name,
                                                        activeRegionName.ifBlank { null },
                                                        b?.s ?: cl.centerLat,
                                                        b?.n ?: cl.centerLat,
                                                        b?.w ?: cl.centerLon,
                                                        b?.e ?: cl.centerLon,
                                                    )
                                                }
                                            },
                                        )
                                    }
                                    if (clusterBaseHasMore) {
                                        item(key = "__load_more_cluster__") {
                                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                                                if (nearbyObsState.loadingMore) {
                                                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                                } else {
                                                    TextButton(onClick = {
                                                        if (clusterIsSpeciesSubquery) loadClusterBaseQuery(cl)
                                                        else onLoadMoreNearbyObs()
                                                    }) {
                                                        Text("Загрузить ещё (${clusterBaseItems.size} из $clusterBaseTotal)")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (effectiveObsTotal > 0 && clusterSpeciesGroups.isNotEmpty()) {
                                        item(key = "__show_all_obs__") {
                                            OutlinedButton(
                                                onClick = {
                                                    clusterSheetLevel = ClusterSheetLevel.AllObservations
                                                    if (clusterIsSpeciesSubquery) {
                                                        loadClusterBaseQuery(cl)
                                                    }
                                                },
                                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                                shape = RoundedCornerShape(12.dp),
                                            ) {
                                                Text("Показать все ${formatObservationsCountRussian(effectiveObsTotal)}")
                                            }
                                        }
                                    }
                                }
                            }
                            is ClusterSheetLevel.SpeciesObservations -> {
                                val spItems = remember(clusterBaseItems, nearbyObsState.items, clusterBaseHasMore, level.taxonCode, nearbyObsState.sort) {
                                    val src = if (clusterBaseHasMore && nearbyObsState.items.isNotEmpty() &&
                                        nearbyObsState.items.all { speciesKey(it.taxonCode) == speciesKey(level.taxonCode) }
                                    ) {
                                        nearbyObsState.items
                                    } else {
                                        clusterBaseItems.filter { speciesKey(it.taxonCode) == speciesKey(level.taxonCode) }
                                    }
                                    val dedup = src.distinctBy { it.id }
                                    if (nearbyObsState.sort == "dist") dedup.sortedWith(compareBy<NearbyObservationItemDto> { it.distKm }.thenByDescending { it.date })
                                    else dedup.sortedByDescending { it.date }
                                }
                                if (nearbyObsState.loading) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
                                }
                                LazyColumn(
                                    state = clusterObsListState,
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    contentPadding = PaddingValues(vertical = 4.dp),
                                ) {
                                    items(spItems, key = { it.id }) { obs ->
                                        NearbyObservationRow(
                                            obs = obs,
                                            showSpeciesName = false,
                                            onShowOnMap = {
                                                mapViewRef?.controller?.animateTo(GeoPoint(obs.lat, obs.lon), maxOf(mapViewRef?.zoomLevelDouble ?: 15.0, 16.0), 400L)
                                            },
                                            onNavigate = {
                                                val uri = Uri.parse("geo:${obs.lat},${obs.lon}?q=${obs.lat},${obs.lon}(${Uri.encode(obs.ru)})")
                                                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                                    .onFailure {
                                                        android.widget.Toast.makeText(ctx, "Нет приложения карт для маршрута", android.widget.Toast.LENGTH_SHORT).show()
                                                    }
                                            },
                                            onOpenCard = {
                                                if (obs.cardUrl.isNotBlank()) {
                                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(obs.cardUrl))) }
                                                }
                                            },
                                        )
                                    }
                                    if (clusterBaseHasMore && nearbyObsState.hasMore) {
                                        item(key = "__load_more_sp_obs__") {
                                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                                if (nearbyObsState.loadingMore) {
                                                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                                                } else {
                                                    OutlinedButton(onClick = onLoadMoreNearbyObs) {
                                                        Text("Показать ещё (${spItems.size} из ${nearbyObsState.total})")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            ClusterSheetLevel.AllObservations -> {
                                val allClusterObs = remember(clusterBaseItems, hybridKeys, selectedCode) {
                                    val filteredList = if (selectedCode.isNotBlank()) {
                                        clusterBaseItems
                                    } else {
                                        clusterBaseItems.filterNot { isExcludedTaxonCode(it.taxonCode, hybridKeys) }
                                    }
                                    filteredList.distinctBy { it.id }.sortedByDescending { it.date }
                                }
                                LazyColumn(
                                    state = clusterObsListState,
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    contentPadding = PaddingValues(vertical = 4.dp),
                                ) {
                                    items(allClusterObs, key = { it.id }) { obs ->
                                        NearbyObservationRow(
                                            obs = obs,
                                            showSpeciesName = true,
                                            onShowOnMap = {
                                                mapViewRef?.controller?.animateTo(GeoPoint(obs.lat, obs.lon), maxOf(mapViewRef?.zoomLevelDouble ?: 15.0, 16.0), 400L)
                                            },
                                            onNavigate = {
                                                val uri = Uri.parse("geo:${obs.lat},${obs.lon}?q=${obs.lat},${obs.lon}(${Uri.encode(obs.ru)})")
                                                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                                    .onFailure {
                                                        android.widget.Toast.makeText(ctx, "Нет приложения карт для маршрута", android.widget.Toast.LENGTH_SHORT).show()
                                                    }
                                            },
                                            onOpenCard = {
                                                if (obs.cardUrl.isNotBlank()) {
                                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(obs.cardUrl))) }
                                                }
                                            },
                                        )
                                    }
                                    if (clusterBaseHasMore) {
                                        item(key = "__load_more_all_obs__") {
                                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                                if (nearbyObsState.loadingMore) {
                                                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                                                } else {
                                                    OutlinedButton(onClick = {
                                                        if (clusterIsSpeciesSubquery) loadClusterBaseQuery(cl)
                                                        else onLoadMoreNearbyObs()
                                                    }) {
                                                        Text("Показать ещё (${allClusterObs.size} из $clusterBaseTotal)")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (drawerMode == NearbyDrawerMode.DETAIL) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        IconButton(onClick = {
                            onClearNearbyObs()
                            detailCenterLatLon = null
                            selectedCluster = null
                            drawerMode = drawerReturnMode
                            sheetHeightState = if (drawerReturnMode == NearbyDrawerMode.COLLAPSED) SheetHeightState.COLLAPSED else SheetHeightState.HALF
                        }) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "Назад")
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                nearbyObsState.title.ifBlank { "Встречи" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = buildString {
                                if (nearbyObsState.total > 0) append("Найдено: ${nearbyObsState.total}")
                                if (nearbyObsState.subtitle.isNotBlank()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(nearbyObsState.subtitle)
                                }
                            }
                            if (meta.isNotBlank()) {
                                Text(
                                    meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(onClick = {
                            onClearNearbyObs()
                            detailCenterLatLon = null
                            selectedCluster = null
                            drawerMode = NearbyDrawerMode.COLLAPSED
                            sheetHeightState = SheetHeightState.COLLAPSED
                        }) {
                            Icon(Icons.Default.ExpandMore, contentDescription = "Свернуть")
                        }
                    }

                    if (nearbyObsState.speciesChips.size > 1) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(bottom = 4.dp),
                        ) {
                            items(nearbyObsState.speciesChips) { spName ->
                                Surface(
                                    color = MaterialTheme.colorScheme.background,
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Text(
                                        spName,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 4.dp),
                    ) {
                        FilterChip(
                            selected = nearbyObsState.sort == "date",
                            onClick = { onSetNearbyObsSort("date") },
                            label = { Text("Сначала новые") },
                        )
                        FilterChip(
                            selected = nearbyObsState.sort == "dist",
                            onClick = { onSetNearbyObsSort("dist") },
                            label = { Text("Сначала ближайшие") },
                        )
                    }

                    if (nearbyObsState.loading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    } else if (nearbyObsState.error.isNotBlank()) {
                        Text(nearbyObsState.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        val visibleObsItems = if (selectedCode.isNotBlank()) {
                            nearbyObsState.items
                        } else {
                            nearbyObsState.items.filterNot { isExcludedTaxonCode(it.taxonCode, hybridKeys) }
                        }
                        if (!nearbyObsState.loading && nearbyObsState.error.isBlank() && visibleObsItems.isEmpty()) {
                            item {
                                Text(
                                    if (mapState.onlyMine) "За выбранный период ваших наблюдений нет."
                                    else "Открытых встреч по выбранным условиям не найдено."
                                )
                            }
                        }
                        items(visibleObsItems, key = { it.id }) { obs ->
                            NearbyObservationRow(
                                obs = obs,
                                onShowOnMap = {
                                    mapViewRef?.controller?.animateTo(GeoPoint(obs.lat, obs.lon), maxOf(mapViewRef?.zoomLevelDouble ?: 15.0, 15.5), 400L)
                                },
                                onNavigate = {
                                    val uri = Uri.parse("geo:${obs.lat},${obs.lon}?q=${obs.lat},${obs.lon}(${Uri.encode(obs.ru)})")
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                        .onFailure {
                                            android.widget.Toast.makeText(ctx, "Нет приложения карт для маршрута", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                },
                                onOpenCard = {
                                    if (obs.cardUrl.isNotBlank()) {
                                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(obs.cardUrl))) }
                                    }
                                },
                            )
                        }
                        if (nearbyObsState.hasMore) {
                            item {
                                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                    if (nearbyObsState.loadingMore) {
                                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                                    } else {
                                        OutlinedButton(onClick = onLoadMoreNearbyObs) {
                                            Text("Показать ещё (${nearbyObsState.items.size} из ${nearbyObsState.total})")
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(drawerMode, sheetHeightState) {
                            var dragAcc = 0f
                            var steppedInGesture = false
                            detectVerticalDragGestures(
                                onDragEnd = { dragAcc = 0f; steppedInGesture = false },
                                onDragCancel = { dragAcc = 0f; steppedInGesture = false },
                            ) { _, dragAmount ->
                                if (steppedInGesture) return@detectVerticalDragGestures
                                dragAcc += dragAmount
                                if (dragAcc < -36f) {
                                    steppedInGesture = true
                                    dragAcc = 0f
                                    if (drawerMode == NearbyDrawerMode.COLLAPSED) drawerMode = NearbyDrawerMode.SPECIES
                                    sheetHeightState = stepSheetHeightUp(sheetHeightState)
                                } else if (dragAcc > 36f) {
                                    steppedInGesture = true
                                    dragAcc = 0f
                                    val next = stepSheetHeightDown(sheetHeightState)
                                    sheetHeightState = next
                                    if (next == SheetHeightState.COLLAPSED) drawerMode = NearbyDrawerMode.COLLAPSED
                                }
                            }
                        }
                        .clickable {
                            if (drawerMode == NearbyDrawerMode.COLLAPSED || sheetHeightState == SheetHeightState.COLLAPSED) {
                                drawerMode = NearbyDrawerMode.SPECIES
                                sheetHeightState = SheetHeightState.HALF
                            } else {
                                drawerMode = NearbyDrawerMode.COLLAPSED
                                sheetHeightState = SheetHeightState.COLLAPSED
                            }
                        },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Что рядом · ${nearbyState.radiusKm} км",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        val loadStatus = ru.rubirds.app.ui.viewmodel.classifyNearbyLoadStatus(
                            loading = nearbyState.loading,
                            error = nearbyState.error,
                            hasData = nearbyState.data != null,
                            visibleCount = visible.size,
                        )
                        val centerLabel = if (nearbyState.centerMode == ru.rubirds.app.ui.viewmodel.SearchCenterMode.FIXED_POINT)
                            "выбранная точка" else "рядом со мной"
                        Text(
                            when (loadStatus) {
                                ru.rubirds.app.ui.viewmodel.NearbyLoadStatus.INITIAL_LOADING -> "Ищем виды и места…"
                                ru.rubirds.app.ui.viewmodel.NearbyLoadStatus.REFRESHING_WITH_DATA -> "Обновляем… · Виды: ${visible.size} · Места: ${places.size}"
                                ru.rubirds.app.ui.viewmodel.NearbyLoadStatus.ERROR_NO_DATA -> nearbyState.error
                                ru.rubirds.app.ui.viewmodel.NearbyLoadStatus.ERROR_WITH_DATA -> "Ошибка обновления · показаны прошлые данные"
                                ru.rubirds.app.ui.viewmodel.NearbyLoadStatus.IDLE -> "Выберите центр поиска на карте"
                                ru.rubirds.app.ui.viewmodel.NearbyLoadStatus.EMPTY -> "Видов не найдено · $centerLabel"
                                ru.rubirds.app.ui.viewmodel.NearbyLoadStatus.READY -> "Виды: ${visible.size} · Места: ${places.size} · $centerLabel"
                            }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (loadStatus == ru.rubirds.app.ui.viewmodel.NearbyLoadStatus.ERROR_NO_DATA ||
                                loadStatus == ru.rubirds.app.ui.viewmodel.NearbyLoadStatus.ERROR_WITH_DATA
                            ) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Surface(
                        onClick = {
                            if (drawerMode == NearbyDrawerMode.COLLAPSED || sheetHeightState == SheetHeightState.COLLAPSED) {
                                drawerMode = NearbyDrawerMode.SPECIES
                                sheetHeightState = SheetHeightState.HALF
                            } else {
                                drawerMode = NearbyDrawerMode.COLLAPSED
                                sheetHeightState = SheetHeightState.COLLAPSED
                            }
                        },
                        shape = RoundedCornerShape(18.dp),
                        color = if (drawerMode == NearbyDrawerMode.COLLAPSED) BirdBrand.HeaderYellow else MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = if (drawerMode == NearbyDrawerMode.COLLAPSED) "Список" else "Свернуть",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (drawerMode == NearbyDrawerMode.COLLAPSED) BirdBrand.OnHeaderYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Icon(
                                if (drawerMode == NearbyDrawerMode.COLLAPSED) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (drawerMode == NearbyDrawerMode.COLLAPSED) "Развернуть список" else "Свернуть список",
                                tint = if (drawerMode == NearbyDrawerMode.COLLAPSED) BirdBrand.OnHeaderYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                if (drawerMode != NearbyDrawerMode.COLLAPSED) {

                    if (mapState.onlyMine) Text("Показаны только ваши встречи", style = MaterialTheme.typography.labelMedium)
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(vertical = 4.dp),
                    ) {
                        items(listOf(5, 15, 30, 50)) { r ->
                            FilterChip(
                                selected = nearbyState.radiusKm == r,
                                onClick = { onRefreshNearby(null, null, r, nearbyState.days, nearbyState.seasonMode, activeRegionName, mapState.onlyMine, null) },
                                label = { Text("$r км") },
                            )
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(
                                selected = drawerMode == NearbyDrawerMode.SPECIES,
                                onClick = { drawerMode = NearbyDrawerMode.SPECIES },
                                label = { Text("Виды (${visible.size})") },
                            )
                        }
                        item {
                            FilterChip(
                                selected = drawerMode == NearbyDrawerMode.HOTSPOTS,
                                onClick = { drawerMode = NearbyDrawerMode.HOTSPOTS },
                                label = { Text("Места (${places.size})") },
                            )
                        }
                    }

                    if (nearbyState.loading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    } else if (nearbyState.error.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                nearbyState.error,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                onRefreshNearby(null, null, nearbyState.radiusKm, nearbyState.days, nearbyState.seasonMode, activeRegionName, mapState.onlyMine, null)
                            }) {
                                Text("Повторить")
                            }
                        }
                    }

                    LazyColumn(
                        state = nearbySpeciesListState,
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        if (drawerMode == NearbyDrawerMode.SPECIES) {
                            if (!nearbyState.loading && nearbyState.error.isBlank() && nearbyState.data != null && visible.isEmpty()) {
                                item { Text("Виды не найдены. Увеличьте радиус или измените период.") }
                            }
                            items(visible) { sp ->
                                val isSelectedSpecies = selectedCode.isNotBlank() && speciesKey(selectedCode) == speciesKey(sp.taxonCode)
                                NearbySpeciesRow(
                                    sp = sp,
                                    selected = isSelectedSpecies,
                                    onToggleFilter = {
                                        if (isNearbySnapshotStale) return@NearbySpeciesRow
                                        if (sp.isHidden || sp.nearestLat == null || sp.nearestLon == null) {
                                            hidden = sp
                                        } else {
                                            // R14: tapping species selects/unselects map filter without forcing detail drawer
                                            goal = null
                                            selectedCode = if (isSelectedSpecies) "" else sp.taxonCode
                                        }
                                    },
                                    onOpenObservations = {
                                        if (isNearbySnapshotStale) return@NearbySpeciesRow
                                        if (sp.isHidden || sp.nearestLat == null || sp.nearestLon == null) {
                                            hidden = sp
                                        } else {
                                            val qLat = effectiveCenterLat ?: sp.nearestLat
                                            val qLon = effectiveCenterLon ?: sp.nearestLon
                                            selectedCode = sp.taxonCode
                                            goal = null
                                            drawerReturnMode = NearbyDrawerMode.SPECIES
                                            detailCenterLatLon = LatLon(sp.nearestLat, sp.nearestLon)
                                            mapViewRef?.controller?.animateTo(GeoPoint(sp.nearestLat, sp.nearestLon), 15.0, 450L)
                                            val sub = listOfNotNull(
                                                sp.lat.takeIf { it.isNotBlank() },
                                                formatRelativeBirdDate(sp.lastDate).takeIf { it.isNotBlank() },
                                            ).joinToString(" · ")
                                            onLoadNearbyObs(
                                                sp.ru,
                                                sub,
                                                emptyList(),
                                                qLat,
                                                qLon,
                                                nearbyState.radiusKm,
                                                nearbyState.days,
                                                nearbyState.seasonMode,
                                                mapState.onlyMine,
                                                sp.taxonCode,
                                                null,
                                                activeRegionName.ifBlank { null },
                                                null,
                                                null,
                                                null,
                                                null,
                                            )
                                            drawerMode = NearbyDrawerMode.DETAIL
                                            sheetHeightState = SheetHeightState.HALF
                                        }
                                    },
                                )
                            }
                        } else {
                            if (!nearbyState.loading && nearbyState.error.isBlank() && places.isEmpty()) {
                                item { Text("Нет мест с открытыми встречами по выбранным условиям.") }
                            }
                            items(places, key = { it.first.guid }) { (hs, rows) ->
                                NearbyHotspotRow(
                                    hs = hs, rows = rows,
                                    onCenter = {
                                        drawerReturnMode = NearbyDrawerMode.HOTSPOTS
                                        detailCenterLatLon = LatLon(hs.lat, hs.lon)
                                        mapViewRef?.controller?.animateTo(GeoPoint(hs.lat, hs.lon), 13.5, 450L)
                                        val sub = listOfNotNull(
                                            formatDistanceLabel(hs.distKm).takeIf { it.isNotBlank() },
                                            "видов: ${rows.size}",
                                            if (hs.observationsCount > 0) "встреч: ${hs.observationsCount}" else null,
                                        ).joinToString(" · ")
                                        onLoadNearbyObs(
                                            hs.title,
                                            sub,
                                            rows.take(12).map { it.ru },
                                            hs.lat,
                                            hs.lon,
                                            2,
                                            nearbyState.days,
                                            nearbyState.seasonMode,
                                            mapState.onlyMine,
                                            selectedCode.ifBlank { null },
                                            if (mapState.onlyMine) null else goal?.name,
                                            activeRegionName.ifBlank { null },
                                            null,
                                            null,
                                            null,
                                            null,
                                        )
                                        drawerMode = NearbyDrawerMode.DETAIL
                                        sheetHeightState = SheetHeightState.HALF
                                    },
                                    onNavigate = {
                                        val uri = Uri.parse("geo:${hs.lat},${hs.lon}?q=${hs.lat},${hs.lon}(${Uri.encode(hs.title)})")
                                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                            .onFailure {
                                                android.widget.Toast.makeText(ctx, "Нет приложения карт для маршрута", android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                    },
                                )
                            }
                        }
                    }
                }
                }
            }
        }
    }

    hidden?.let { sp ->
        AlertDialog(onDismissRequest = { hidden = null }, title = { Text(sp.ru) },
            text = { Text("Последняя встреча — ${formatRelativeBirdDate(sp.lastDate)}. Точное место скрыто. Доступны только данные по квадрату.") },
            confirmButton = { TextButton(onClick = { hidden = null }) { Text("Понятно") } })
    }
    if (showSpeciesTargetPicker) {
        val localCodes = remember(nearbyState.data) {
            nearbyState.data?.species.orEmpty().mapTo(hashSetOf()) { speciesKey(it.taxonCode) }
        }
        SpeciesOrTargetPickerDialog(
            species = species,
            localSpeciesKeys = localCodes,
            regionName = activeRegionName,
            onlyMine = mapState.onlyMine,
            onToggleOnlyMine = { next ->
                if (next && goal != null) {
                    showSpeciesTargetPicker = false
                    pendingOnlyMineConflictGoal = goal
                } else {
                    onToggleOnlyMine(next)
                }
            },
            onDismiss = { showSpeciesTargetPicker = false },
            onPickRegion = { showRegionFilterPicker = true },
            onGoal = {
                if (mapState.onlyMine) {
                    pendingGoalConflictWithMine = it
                    showSpeciesTargetPicker = false
                } else {
                    selectedCode = ""
                    goal = it
                    showSpeciesTargetPicker = false
                }
            },
            onPickSpecies = { tx ->
                goal = null
                selectedCode = tx?.code.orEmpty()
                showSpeciesTargetPicker = false
            },
        )
    }

    if (showRegionFilterPicker) {
        ru.rubirds.app.ui.components.RegionPickerDialog(
            regions = regions,
            selectedCode = localRegionCode,
            allowAllOption = false,
            recentCode = localRegionCode,
            defaultRegionCode = defaultRegionCode,
            detectedRegionCode = detectedRegionCode,
            frequentCodes = frequentRegionCodes,
            onDismiss = { showRegionFilterPicker = false },
            onSelect = { reg ->
                if (reg != null) {
                    localRegionCode = reg.code
                    localRegionName = reg.name
                }
                showRegionFilterPicker = false
            },
        )
    }

    val conflictGoalForMine = pendingOnlyMineConflictGoal
    if (conflictGoalForMine != null) {
        val msg = ru.rubirds.app.ui.viewmodel.NearbyFilters(onlyMine = true, goal = conflictGoalForMine.name).onlyMineGoalConflictMessage()
            ?: "Фильтр «Только мои» несовместим с выбранной целью."
        AlertDialog(
            onDismissRequest = { pendingOnlyMineConflictGoal = null },
            title = { Text("Несовместимые фильтры") },
            text = { Text("$msg\n\nСбросить цель «${conflictGoalForMine.title}» и показать только ваши наблюдения?") },
            confirmButton = {
                Button(onClick = {
                    goal = null
                    pendingOnlyMineConflictGoal = null
                    onToggleOnlyMine(true)
                }) { Text("Показать мои") }
            },
            dismissButton = {
                TextButton(onClick = { pendingOnlyMineConflictGoal = null }) { Text("Отмена") }
            },
        )
    }

    val conflictMineForGoal = pendingGoalConflictWithMine
    if (conflictMineForGoal != null) {
        val msg = ru.rubirds.app.ui.viewmodel.NearbyFilters(onlyMine = true, goal = conflictMineForGoal.name).onlyMineGoalConflictMessage()
            ?: "Цель несовместима с фильтром «Только мои»."
        AlertDialog(
            onDismissRequest = { pendingGoalConflictWithMine = null },
            title = { Text("Несовместимые фильтры") },
            text = { Text("$msg\n\nОтключить «Только мои» и применить цель «${conflictMineForGoal.title}»?") },
            confirmButton = {
                Button(onClick = {
                    val chosen = conflictMineForGoal
                    pendingGoalConflictWithMine = null
                    selectedCode = ""
                    goal = chosen
                    onToggleOnlyMine(false)
                }) { Text("Применить цель") }
            },
            dismissButton = {
                TextButton(onClick = { pendingGoalConflictWithMine = null }) { Text("Отмена") }
            },
        )
    }

    if (showOfflineDialog) {
        OfflineMapsManagerDialog(
            regions = offlineMaps,
            cacheSizeBytes = cacheSizeBytes(),
            onDismiss = { showOfflineDialog = false },
            onDownload = onDownloadRegion,
            onCancel = onCancelDownload,
            onRemove = onRemoveOfflineRegion,
        )
    }
}

internal enum class TargetGoalFilter(val title: String) {
    LIFER("Ни разу не встречал"),
    REGION("Не встречал в регионе"),
    YEAR("Не встречал в году"),
}

@Composable
private fun SpeciesOrTargetPickerDialog(
    species: List<TaxonEntity>,
    localSpeciesKeys: Set<String> = emptySet(),
    regionName: String,
    onlyMine: Boolean = false,
    onToggleOnlyMine: (Boolean) -> Unit = {},
    onDismiss: () -> Unit,
    onPickRegion: () -> Unit = {},
    onGoal: (TargetGoalFilter) -> Unit,
    onPickSpecies: (TaxonEntity?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val choices = remember(species, localSpeciesKeys, query) {
        species
            .filter { query.isBlank() || TextNormalize.matchScore(it.ru, it.lat, query) > 0 }
            .sortedWith(
                compareByDescending<TaxonEntity> { speciesKey(it.code) in localSpeciesKeys }
                    .thenByDescending { if (query.isBlank()) 0 else TextNormalize.matchScore(it.ru, it.lat, query) }
                    .thenBy { it.ru }
            )
    }
    ru.rubirds.app.ui.components.FullscreenOverlay(onDismissRequest = onDismiss) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                BirdHeaderBar(title = "Выбор видов", backLabel = "Назад", onBack = onDismiss)
                OutlinedTextField(query, { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(12.dp), placeholder = { Text("Поиск по первым буквам") })
                LazyColumn(Modifier.fillMaxWidth().weight(1f).navigationBarsPadding()) {
                    if (query.isBlank()) {
                        // R13: "Только мои наблюдения" switch lives inside the filter panel
                        item {
                            ListItem(
                                headlineContent = { Text("Только мои наблюдения", fontWeight = FontWeight.SemiBold) },
                                supportingContent = { Text("Показать на карте и в списках только ваши встречи") },
                                trailingContent = {
                                    Switch(checked = onlyMine, onCheckedChange = onToggleOnlyMine)
                                },
                                modifier = Modifier.clickable { onToggleOnlyMine(!onlyMine) },
                            )
                            Divider()
                        }
                        item { ListItem(headlineContent = { Text("Все виды") }, modifier = Modifier.clickable { onPickSpecies(null) }) }
                        items(TargetGoalFilter.values().toList()) { group ->
                            val region = group == TargetGoalFilter.REGION
                            ListItem(
                                headlineContent = { Text(group.title, fontWeight = FontWeight.SemiBold) },
                                supportingContent = {
                                    Text(if (region) regionName.ifBlank { "Нажмите, чтобы выбрать регион" } else "Показать всю группу")
                                },
                                trailingContent = if (region) {
                                    { TextButton(onClick = onPickRegion) { Text("Регион") } }
                                } else null,
                                modifier = Modifier.clickable {
                                    if (region && regionName.isBlank()) onPickRegion() else onGoal(group)
                                },
                            )
                        }
                        item { Divider() }
                    }
                    items(choices) { sp ->
                        ListItem(
                            headlineContent = { Text(sp.ru) },
                            supportingContent = { Text(sp.lat, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.clickable { onPickSpecies(sp) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NearbySpeciesRow(
    sp: NearbySpeciesDto,
    selected: Boolean = false,
    onToggleFilter: () -> Unit,
    onOpenObservations: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) BirdBrand.ActionGreen.copy(alpha = 0.12f) else MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggleFilter),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(sp.ru, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val info = buildString {
                    val dtLabel = formatRelativeBirdDate(sp.lastDate)
                    if (sp.isHidden) {
                        append("Примерный квадрат")
                        if (dtLabel.isNotBlank()) append(" · $dtLabel")
                        append(" · точка скрыта")
                    } else {
                        val distLabel = formatDistanceLabel(sp.minDistKm)
                        if (distLabel.isNotBlank()) append(distLabel)
                        if (dtLabel.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(dtLabel)
                        }
                        if (sp.encounters > 1) append(" · ${sp.encounters} встр.")
                    }
                }
                Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    if (sp.isLifer) TargetChip("Лайфер", BirdBrand.AmberTarget)
                    else if (sp.isRegionTarget) TargetChip("Нет в регионе", BirdBrand.PurpleTarget)
                    else if (sp.isYearTarget) TargetChip("Нет в году", BirdBrand.BlueTarget)
                }
            }
            if (!sp.isHidden && sp.nearestLat != null && sp.nearestLon != null) {
                TextButton(
                    onClick = onOpenObservations,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("Встречи", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun NearbyHotspotRow(
    hs: NearbyHotspotDto,
    rows: List<NearbySpeciesDto>,
    onCenter: () -> Unit,
    onNavigate: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onCenter),
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(hs.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val distTxt = formatDistanceLabel(hs.distKm)
                Text(
                    listOfNotNull(
                        distTxt.takeIf { it.isNotBlank() },
                        "видов: ${rows.size}",
                        if (hs.observationsCount > 0) "встреч: ${hs.observationsCount}" else null,
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val lifersCnt = rows.count { it.isLifer }
                val regCnt = rows.count { it.isRegionTarget }
                val yearCnt = rows.count { it.isYearTarget }
                if (lifersCnt > 0 || regCnt > 0 || yearCnt > 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                        if (lifersCnt > 0) TargetChip("Лайферы: $lifersCnt", BirdBrand.AmberTarget)
                        if (regCnt > 0) TargetChip("Новых в регионе: $regCnt", BirdBrand.PurpleTarget)
                        if (yearCnt > 0) TargetChip("Новых в году: $yearCnt", BirdBrand.BlueTarget)
                    }
                }
            }
            IconButton(onClick = onNavigate) {
                Icon(Icons.Default.Directions, contentDescription = "Маршрут", tint = BirdBrand.ActionGreen)
            }
        }
    }
}

@Composable
private fun TargetChip(label: String, color: Color) {
    Surface(color = color.copy(alpha = 0.14f), shape = RoundedCornerShape(6.dp)) {
        Text(
            label,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
fun OfflineMapsManagerDialog(
    regions: List<OfflineMapRegionEntity>,
    cacheSizeBytes: Long,
    onDismiss: () -> Unit,
    onDownload: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    var confirmRemoveRegion by remember { mutableStateOf<OfflineMapRegionEntity?>(null) }

    ru.rubirds.app.ui.components.FullscreenOverlay(onDismissRequest = onDismiss) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                BirdHeaderBar(
                    title = "Офлайн-карты областей",
                    subtitle = String.format(Locale.US, "На диске: %.1f МБ", cacheSizeBytes / 1048576.0),
                    backLabel = "Закрыть",
                    onBack = onDismiss,
                )
                LazyColumn(
                    modifier = Modifier.weight(1f).navigationBarsPadding(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(regions, key = { it.id }) { reg ->
                        val estMb = reg.estimatedTiles * 0.018
                        GroupedCard {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(reg.name, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            String.format(Locale.US, "%s · z%d–%d · ~%.0f МБ", reg.groupName, reg.minZoom, reg.maxZoom, estMb),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    when (reg.status) {
                                        OfflineMapStatus.DOWNLOADING.name -> OutlinedButton(onClick = { onCancel(reg.id) }) { Text("Стоп") }
                                        OfflineMapStatus.READY.name -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            IconButton(onClick = { confirmRemoveRegion = reg }) {
                                                Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить")
                                            }
                                            FilledTonalButton(onClick = { onDownload(reg.id) }) { Text("Обновить") }
                                        }
                                        else -> Button(onClick = { onDownload(reg.id) }) { Text("Скачать") }
                                    }
                                }
                                if (reg.status == OfflineMapStatus.DOWNLOADING.name && reg.estimatedTiles > 0) {
                                    LinearProgressIndicator(
                                        progress = (reg.downloadedTiles.toFloat() / reg.estimatedTiles).coerceIn(0f, 1f),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Text(
                                        String.format(Locale.US, "%d / %d тайлов (%.1f МБ)", reg.downloadedTiles, reg.estimatedTiles, reg.sizeBytes / 1048576.0),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                } else if (reg.status == OfflineMapStatus.READY.name) {
                                    Text(
                                        String.format(Locale.US, "Загружено · %.1f МБ", reg.sizeBytes / 1048576.0),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = BirdBrand.ActionGreen,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val toDelete = confirmRemoveRegion
    if (toDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmRemoveRegion = null },
            title = { Text("Удалить офлайн-карту?") },
            text = {
                Text(
                    String.format(
                        Locale.US,
                        "Карта «%s» (%.1f МБ) будет удалена с устройства. При необходимости её можно скачать снова.",
                        toDelete.name,
                        toDelete.sizeBytes / 1048576.0,
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRemove(toDelete.id)
                        confirmRemoveRegion = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveRegion = null }) {
                    Text("Отмена")
                }
            },
        )
    }
}

@Composable
private fun ClusterSpeciesGroupRow(
    group: ClusterSpeciesGroup,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!group.thumb.isNullOrBlank()) {
                AsyncImage(
                    model = BuildConfig.SITE_BASE_URL + group.thumb,
                    contentDescription = group.ruName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    group.ruName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (group.latName.isNotBlank()) {
                    Text(
                        group.latName,
                        style = MaterialTheme.typography.labelSmall,
                        fontStyle = FontStyle.Italic,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = BirdBrand.ActionGreen.copy(alpha = 0.12f),
            ) {
                Text(
                    group.observationsCount.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = BirdBrand.ActionGreen,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = "Открыть наблюдения вида",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NearbyObservationRow(
    obs: NearbyObservationItemDto,
    showSpeciesName: Boolean = true,
    onShowOnMap: () -> Unit,
    onNavigate: () -> Unit,
    onOpenCard: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = if (obs.cardUrl.isNotBlank()) onOpenCard else onShowOnMap),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                if (showSpeciesName) {
                    Text(obs.ru, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (obs.latName.isNotBlank()) {
                        Text(
                            obs.latName,
                            style = MaterialTheme.typography.labelSmall,
                            fontStyle = FontStyle.Italic,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val info = listOfNotNull(
                        formatRelativeBirdDate(obs.date).takeIf { it.isNotBlank() },
                        formatDistanceLabel(obs.distKm).takeIf { it.isNotBlank() },
                        obs.cardNumber.takeIf { it.isNotBlank() }?.let { "№ $it" },
                    ).joinToString(" · ")
                    Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(
                        formatRelativeBirdDate(obs.date).ifBlank { obs.date },
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val info = listOfNotNull(
                        obs.cardNumber.takeIf { it.isNotBlank() }?.let { "Карточка № $it" },
                        formatDistanceLabel(obs.distKm).takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    if (info.isNotBlank()) {
                        Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            IconButton(onClick = onNavigate) {
                Icon(Icons.Default.Directions, contentDescription = "Маршрут", tint = BirdBrand.ActionGreen)
            }
            if (obs.cardUrl.isNotBlank()) {
                IconButton(onClick = onOpenCard) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "Открыть карточку", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

private data class MapHit(
    val center: GeoPoint,
    val count: Int,
    val speciesCount: Int,
    val date: String,
    val names: List<String>,
    val bounds: SquareBoxDto?,
    val subPointCount: Int = 1,
    val selectionKey: String = "",
)

private class BirdLayer(
    val rows: List<ru.rubirds.app.data.remote.dto.MapClusterPointDto>,
    val selectedClusterKey: String? = null,
    val onTap: (MapHit) -> Unit,
) : org.osmdroid.views.overlay.Overlay() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private data class Group(
        var x: Float,
        var y: Float,
        var n: Int,
        var count: Int,
        var speciesCount: Int,
        var date: String,
        val names: MutableSet<String>,
        var minLat: Double,
        var maxLat: Double,
        var minLon: Double,
        var maxLon: Double,
    )
    private var groups = listOf<Group>()
    override fun draw(canvas: android.graphics.Canvas, map: MapView, shadow: Boolean) {
        if (shadow) return
        val projection = map.projection
        val d = map.resources.displayMetrics.density
        val clusters = mutableListOf<Group>()
        for (row in rows) {
            val p = projection.toPixels(GeoPoint(row.lat, row.lon), null)
            val g = clusters.firstOrNull { kotlin.math.hypot(it.x - p.x, it.y - p.y) < 48 * d }
            val count = row.observationsCount.coerceAtLeast(1)
            val rS = row.bounds?.s ?: row.lat
            val rN = row.bounds?.n ?: row.lat
            val rW = row.bounds?.w ?: row.lon
            val rE = row.bounds?.e ?: row.lon
            if (g == null) {
                clusters.add(
                    Group(
                        x = p.x.toFloat(),
                        y = p.y.toFloat(),
                        n = 1,
                        count = count,
                        speciesCount = row.speciesCount.coerceAtLeast(row.names.size),
                        date = row.lastDate,
                        names = row.names.toMutableSet(),
                        minLat = rS,
                        maxLat = rN,
                        minLon = rW,
                        maxLon = rE,
                    )
                )
            } else {
                g.n++
                g.x += (p.x - g.x) / g.n
                g.y += (p.y - g.y) / g.n
                g.count += count
                g.speciesCount = maxOf(g.speciesCount, row.speciesCount)
                g.date = maxOf(g.date, row.lastDate)
                g.names.addAll(row.names)
                g.minLat = minOf(g.minLat, rS)
                g.maxLat = maxOf(g.maxLat, rN)
                g.minLon = minOf(g.minLon, rW)
                g.maxLon = maxOf(g.maxLon, rE)
            }
        }
        groups = clusters
        for (g in groups) {
            val gBounds = SquareBoxDto(s = g.minLat, n = g.maxLat, w = g.minLon, e = g.maxLon)
            val gKey = clusterSelectionKey((g.minLat + g.maxLat) / 2.0, (g.minLon + g.maxLon) / 2.0, gBounds)
            val isSelected = selectedClusterKey != null && selectedClusterKey == gKey
            val r = (if (g.count > 1) 17 else 9) * d + (if (isSelected) 3 * d else 0f)
            if (isSelected) {
                paint.color = 0x55146c43
                canvas.drawCircle(g.x, g.y, r + 7 * d, paint)
            }
            paint.color = android.graphics.Color.WHITE
            canvas.drawCircle(g.x, g.y, r + (if (isSelected) 3 else 2) * d, paint)
            paint.color = if (isSelected) 0xff146c43.toInt() else 0xffb33522.toInt()
            canvas.drawCircle(g.x, g.y, r, paint)
            if (g.count > 1) {
                val label = when {
                    g.count >= 1000000 -> String.format(Locale.US, "%.1fM", g.count / 1000000.0)
                    g.count >= 10000 -> "${g.count / 1000}к"
                    else -> g.count.toString()
                }
                paint.textAlign = android.graphics.Paint.Align.CENTER
                paint.textSize = (if (label.length >= 5) 9 else 11) * d
                paint.color = android.graphics.Color.WHITE
                canvas.drawText(label, g.x, g.y - (paint.ascent() + paint.descent()) / 2, paint)
            }
        }
    }
    override fun onSingleTapConfirmed(e: android.view.MotionEvent, map: MapView): Boolean {
        val g = groups.minByOrNull { kotlin.math.hypot(it.x - e.x, it.y - e.y) } ?: return false
        if (kotlin.math.hypot(g.x - e.x, g.y - e.y) > 24 * map.resources.displayMetrics.density) return false
        val center = map.projection.fromPixels(g.x.toInt(), g.y.toInt())
        val namesList = g.names.filter { it.isNotBlank() }
        val hitBounds = SquareBoxDto(s = g.minLat, n = g.maxLat, w = g.minLon, e = g.maxLon)
        val selKey = clusterSelectionKey((g.minLat + g.maxLat) / 2.0, (g.minLon + g.maxLon) / 2.0, hitBounds)
        onTap(
            MapHit(
                center = GeoPoint(center.latitude, center.longitude),
                count = g.count,
                speciesCount = maxOf(g.speciesCount, namesList.size),
                date = g.date,
                names = namesList,
                bounds = hitBounds,
                subPointCount = g.n,
                selectionKey = selKey,
            )
        )
        return true
    }
}

internal fun buildHybridNameSet(
    species: List<TaxonEntity>,
    hybridKeys: Set<String>,
): Set<String> {
    if (hybridKeys.isEmpty()) return emptySet()
    val out = hashSetOf<String>()
    for (t in species) {
        if (isExcludedTaxonCode(t.code, hybridKeys)) {
            val ru = t.ru.trim().lowercase()
            val lat = t.lat.trim().lowercase()
            if (ru.isNotEmpty()) out += ru
            if (lat.isNotEmpty()) out += lat
            if (ru.isNotEmpty() && lat.isNotEmpty()) out += "$ru ($lat)"
        }
    }
    return out
}

internal fun filterNearbySpeciesExcludingHybrids(
    items: List<NearbySpeciesDto>,
    hybridKeys: Set<String>,
    goal: TargetGoalFilter?,
    selectedCode: String,
): List<NearbySpeciesDto> = items.filter { item ->
    val codeKey = speciesKey(item.taxonCode)
    if (selectedCode.isBlank() && isExcludedTaxonCode(item.taxonCode, hybridKeys)) return@filter false
    when (goal) {
        TargetGoalFilter.LIFER -> item.isLifer
        TargetGoalFilter.YEAR -> item.isYearTarget
        TargetGoalFilter.REGION -> item.isRegionTarget
        null -> selectedCode.isBlank() || codeKey == speciesKey(selectedCode)
    }
}

internal fun filterMapPointsExcludingHybrids(
    points: List<ru.rubirds.app.data.remote.dto.MapClusterPointDto>,
    hybridNamesLower: Set<String>,
    selectedCode: String,
): List<ru.rubirds.app.data.remote.dto.MapClusterPointDto> {
    if (selectedCode.isNotBlank() || hybridNamesLower.isEmpty()) return points
    return points.mapNotNull { pt ->
        if (pt.names.isEmpty()) return@mapNotNull pt
        val keptNames = pt.names.filterNot { it.trim().lowercase() in hybridNamesLower }
        if (keptNames.isEmpty()) null else pt.copy(names = keptNames)
    }
}
