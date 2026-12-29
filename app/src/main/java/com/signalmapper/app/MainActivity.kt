package com.signalmapper.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.signalmapper.app.databinding.ActivityMainBinding
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.TileSystem
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity(), Recorder.Listener {

    private lateinit var ui: ActivityMainBinding
    private lateinit var track: TrackOverlay
    private lateinit var myLocation: MyLocationNewOverlay
    private lateinit var filterAdapter: ArrayAdapter<String>
    private val store by lazy { Store.get(this) }

    private var trips = listOf<Trip>()
    private var filters: List<Filter> = Filter.PRESETS
    private var filter: Filter = Filter.TODAY
    private var stats = Stats()

    /** Counts loads, so that the result of an outdated one is ignored. */
    private var loadNumber = 0
    private var fitAfterLoad = true
    private var restoreSelectedId = 0L

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (RecordingService.hasPermission(this)) {
                myLocation.enableMyLocation()
                if (startWhenGranted) startRecording()
            } else if (startWhenGranted) {
                explainPermission()
            }
            startWhenGranted = false
        }
    private var startWhenGranted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)

        setUpMap()
        setUpCards()
        setUpFilter()
        showMapTiles()

        ui.keyButton.setOnClickListener { editKey() }
        ui.keyBanner.setOnClickListener { editKey() }
        ui.recordButton.setOnClickListener {
            if (Recorder.isRecording) RecordingService.stop(this) else requestStart()
        }
        ui.fitButton.setOnClickListener { if (!fit(animate = true)) toast("No points to show") }
        ui.csvButton.setOnClickListener { export() }
        ui.deleteButton.setOnClickListener { confirmDelete() }
        ui.closeDetails.setOnClickListener { select(null) }

        if (savedInstanceState != null) {
            restore(savedInstanceState)
        } else if (!RecordingService.hasPermission(this)) {
            askPermissions() // for the my-location dot; Start asks again if needed
        }
        if (!Recorder.isRecording) {
            Store.executor.execute { store.closeInterruptedSessions() }
        }
    }

    override fun onStart() {
        super.onStart()
        Recorder.listeners += this
        reload()
        showRecorderState()
    }

    override fun onResume() {
        super.onResume()
        ui.map.onResume()
        if (RecordingService.hasPermission(this)) myLocation.enableMyLocation()
    }

    override fun onPause() {
        myLocation.disableMyLocation()
        ui.map.onPause()
        super.onPause()
    }

    override fun onStop() {
        Recorder.listeners -= this
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        when (val f = filter) {
            is Filter.OneTrip -> outState.putLong("trip", f.id)
            is Filter.Recent -> outState.putInt("preset", Filter.PRESETS.indexOf(f))
        }
        outState.putDouble("zoom", ui.map.zoomLevelDouble)
        outState.putDouble("lat", ui.map.mapCenter.latitude)
        outState.putDouble("lon", ui.map.mapCenter.longitude)
        outState.putLong("selected", track.selected?.id ?: 0)
    }

    private fun restore(state: Bundle) {
        filter = if (state.containsKey("trip")) Filter.OneTrip(state.getLong("trip"))
        else Filter.PRESETS.getOrElse(state.getInt("preset")) { Filter.TODAY }
        ui.map.controller.setZoom(state.getDouble("zoom"))
        ui.map.controller.setCenter(GeoPoint(state.getDouble("lat"), state.getDouble("lon")))
        restoreSelectedId = state.getLong("selected")
        fitAfterLoad = false
    }

    // Map

    private fun setUpMap() = with(ui.map) {
        isTilesScaledToDpi = true
        setMultiTouchControls(true)
        zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        minZoomLevel = 3.0
        maxZoomLevel = 20.0
        isHorizontalMapRepetitionEnabled = false
        isVerticalMapRepetitionEnabled = false
        setScrollableAreaLimitLatitude(MapView.getTileSystem().maxLatitude, MapView.getTileSystem().minLatitude, 0)
        controller.setZoom(4.0)
        controller.setCenter(GeoPoint(39.5, -98.35))

        track = TrackOverlay(resources.displayMetrics.density) { showSelection() }
        myLocation = MyLocationNewOverlay(GpsMyLocationProvider(this@MainActivity), this).apply {
            val dot = locationDot()
            setPersonIcon(dot)
            setPersonAnchor(0.5f, 0.5f)
            setDirectionIcon(dot)
            setDirectionAnchor(0.5f, 0.5f)
            runOnFirstFix {
                runOnUiThread {
                    // With nothing recorded yet, start at the user's position.
                    if (track.isEmpty && zoomLevelDouble < 6) lastFix?.let {
                        controller.setZoom(15.0)
                        controller.setCenter(GeoPoint(it.latitude, it.longitude))
                    }
                }
            }
        }
        overlays += track
        overlays += myLocation
        overlays += CopyrightOverlay(this@MainActivity).apply {
            setTextSize(10)
            setTextColor(Color.parseColor("#20262E"))
            val gap = (6 * resources.displayMetrics.density).toInt()
            // Keep the credit just above the bottom card, whatever the card's height.
            ui.bottomCard.addOnLayoutChangeListener { _, _, top, _, _, _, _, _, _ ->
                setOffset(ui.bottomCard.left + gap, max(0, ui.root.height - top) + gap)
                invalidate()
            }
        }
        Unit
    }

    /** Without a key CARTO only sends a watermark, so nothing is downloaded until there is one. */
    private fun showMapTiles() {
        val key = MapTiles.key(this)
        ui.map.setTileSource(MapTiles.source(key))
        ui.map.setUseDataConnection(key.isNotEmpty())
        ui.keyBanner.isVisible = key.isEmpty()
        ui.map.invalidate()
    }

    private fun editKey() {
        val input = EditText(this).apply {
            setText(MapTiles.key(context))
            hint = getString(R.string.map_key)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = true
        }
        val side = (24 * resources.displayMetrics.density).toInt()
        val holder = FrameLayout(this).apply {
            setPadding(side, 0, side, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.map_key)
            .setMessage(R.string.key_explanation)
            .setView(holder)
            .setPositiveButton(R.string.save) { _, _ -> saveKey(input.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.get_key) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(MapTiles.KEY_PAGE)))
                } catch (e: ActivityNotFoundException) {
                    toast("Open ${MapTiles.KEY_PAGE} in a browser")
                }
            }
            .show()
    }

    private fun saveKey(key: String) {
        MapTiles.saveKey(this, key)
        showMapTiles()
        if (key.isEmpty()) return
        thread {
            val message = try {
                if (MapTiles.isKeyAccepted(key)) "Map key works" else "CARTO did not accept this key. Check it and try again."
            } catch (e: IOException) {
                "Key saved, but it could not be checked (no connection?)"
            }
            runOnUiThread { if (!isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
        }
    }

    private fun locationDot(): Bitmap {
        val d = resources.displayMetrics.density
        val size = (22 * d).toInt()
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val c = size / 2f
            paint.color = Color.WHITE
            canvas.drawCircle(c, c, 10 * d, paint)
            paint.color = Color.parseColor("#1E88E5")
            canvas.drawCircle(c, c, 7 * d, paint)
        }
    }

    /** The part of the map not covered by the cards: between them, or beside them in landscape. */
    private fun clearArea(): Rect {
        val w = ui.root.width
        val h = ui.root.height
        return if (ui.topCard.right < w * 0.7f) Rect(ui.topCard.right, 0, w, h)
        else Rect(0, ui.topCard.bottom, w, max(ui.topCard.bottom, ui.bottomCard.top))
    }

    /** Zooms to all points, inside [clearArea]. Returns false if there are none. */
    private fun fit(animate: Boolean): Boolean {
        val b = track.bounds() ?: return false
        ui.root.doOnLayout {
            val area = clearArea()
            val margin = 32 * resources.displayMetrics.density
            val width = max(area.width() - 2 * margin, margin)
            val height = max(area.height() - 2 * margin, margin)
            val scale = min(width / max(b[2] - b[0], 1e-9), height / max(b[3] - b[1], 1e-9))
            val zoom = log2(scale / TileSystem.getTileSize()).coerceIn(ui.map.minZoomLevel, Tuning.MAX_FIT_ZOOM)
            // Shift the map's center so that the points are centered in the clear area.
            val mapSize = TileSystem.MapSize(zoom)
            val x = (b[0] + b[2]) / 2 + (ui.root.width / 2.0 - area.exactCenterX()) / mapSize
            val y = (b[1] + b[3]) / 2 + (ui.root.height / 2.0 - area.exactCenterY()) / mapSize
            val center = GeoPoint(Mercator.lat(y), Mercator.lon(x))
            if (animate) {
                ui.map.controller.animateTo(center, zoom, 600L)
            } else {
                ui.map.controller.setZoom(zoom)
                ui.map.controller.setCenter(center)
            }
        }
        return true
    }

    // Cards

    private fun setUpCards() {
        val d = resources.displayMetrics.density
        val margin = (10 * d).toInt()
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        for (card in listOf(ui.topCard, ui.bottomCard)) {
            card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply {
                val vertical = gravity and Gravity.VERTICAL_GRAVITY_MASK
                gravity = vertical or if (landscape) Gravity.START else Gravity.CENTER_HORIZONTAL
                val available = resources.configuration.screenWidthDp - 20
                width = if (available > 460) (440 * d).toInt() else ViewGroup.LayoutParams.MATCH_PARENT
                setMargins(margin, margin, margin, margin)
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(ui.cards) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        for (row in Level.entries.chunked(3)) {
            ui.legend.addView(LinearLayout(this).apply {
                for (level in row) addView(TextView(context).apply {
                    text = level.label
                    textSize = 12f
                    setTextColor(getColor(R.color.text_secondary))
                    val size = (10 * d).toInt()
                    val swatch = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(level.color)
                        setSize(size, size)
                    }
                    setCompoundDrawablesRelativeWithIntrinsicBounds(swatch, null, null, null)
                    compoundDrawablePadding = (6 * d).toInt()
                    setPadding(0, (2 * d).toInt(), 0, (2 * d).toInt())
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
    }

    private fun showSummary() {
        ui.summary.text = if (stats.count == 0) "No points in this view" else listOfNotNull(
            if (stats.count == 1) "1 point" else "%,d points".format(stats.count),
            stats.average?.let { "avg ${formatDbm(it)}" },
            stats.worst?.let { "worst ${formatDbm(it)}" },
            "%,d no service".format(stats.noService)
        ).joinToString(" · ")
    }

    private fun select(point: SignalPoint?) {
        track.selected = point
        ui.map.invalidate()
        showSelection()
    }

    private fun showSelection() {
        val p = track.selected
        ui.details.isVisible = p != null
        ui.summary.isVisible = p == null
        if (p == null) return
        val level = Level.of(p.signal.level)
        ui.bars.level = level
        ui.detailSignal.text = listOfNotNull(p.signal.dbm?.let(::formatDbm), level.label).joinToString(" · ")
        ui.detailNetwork.text =
            listOf(p.signal.network, p.signal.carrier).filter { it.isNotBlank() }.joinToString(" · ")
        ui.detailNetwork.isVisible = ui.detailNetwork.text.isNotEmpty()
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(p.time))
        ui.detailTime.text = "$time · ±${Math.round(p.accuracy)} m"
    }

    // Filter

    private fun setUpFilter() {
        filterAdapter = ArrayAdapter(this, R.layout.item_filter, mutableListOf<String>())
        filterAdapter.setDropDownViewResource(R.layout.item_filter_dropdown)
        ui.filter.adapter = filterAdapter
        showFilters()
        ui.filter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                // Also called when the list is refreshed, which must not count as a choice.
                val chosen = filters.getOrNull(position) ?: return
                if (chosen != filter) changeFilter(chosen)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun changeFilter(new: Filter) {
        filter = new
        fitAfterLoad = true
        select(null)
        reload()
    }

    private fun showFilters() {
        filters = Filter.PRESETS + trips.map { Filter.OneTrip(it.id) }
        filterAdapter.setNotifyOnChange(false)
        filterAdapter.clear()
        filterAdapter.addAll(Filter.PRESETS.map { it.label } + trips.map(::tripLabel))
        filterAdapter.notifyDataSetChanged()
        val index = filters.indexOf(filter)
        if (index >= 0) ui.filter.setSelection(index)
        ui.deleteButton.isVisible = selectedFinishedTrip() != null
    }

    private fun tripLabel(trip: Trip): String {
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(trip.startedAt))
        val count = if (trip.pointCount == 1) "1 pt" else "%,d pts".format(trip.pointCount)
        return "$time · $count" + if (trip.endedAt == null) " · recording" else ""
    }

    private fun selectedFinishedTrip(): Trip? =
        (filter as? Filter.OneTrip)?.let { f -> trips.firstOrNull { it.id == f.id && it.endedAt != null } }

    private fun reload() {
        val number = ++loadNumber
        val wanted = filter
        Store.executor.execute {
            val newTrips = store.trips()
            val points = store.points(wanted)
            runOnUiThread { if (number == loadNumber && !isDestroyed) show(newTrips, points) }
        }
    }

    private fun show(newTrips: List<Trip>, points: List<SignalPoint>) {
        trips = newTrips
        val f = filter
        if (f is Filter.OneTrip && trips.none { it.id == f.id }) { // e.g. it ended without any points
            changeFilter(Filter.TODAY)
            return
        }
        track.setPoints(points)
        stats = Stats().also { points.forEach(it::add) }
        showFilters()
        showSummary()
        val selectedId = track.selected?.id ?: restoreSelectedId
        restoreSelectedId = 0
        select(if (selectedId == 0L) null else points.firstOrNull { it.id == selectedId })
        if (fitAfterLoad) fit(animate = false)
        fitAfterLoad = false
    }

    // Live recording

    override fun onRecorderChanged() = showRecorderState()

    override fun onTripStarted(id: Long) {
        // Someone looking at an old trip would not see the new one, so switch to it.
        if (filter is Filter.OneTrip) changeFilter(Filter.OneTrip(id)) else reload()
    }

    override fun onTripEnded(id: Long) = reload()

    override fun onPointRecorded(point: SignalPoint) {
        trips.firstOrNull { it.id == point.sessionId }?.let {
            it.pointCount++
            showFilters()
        }
        val f = filter
        if (f is Filter.OneTrip && f.id != point.sessionId) return

        val previous = track.last
        track.add(point)
        stats.add(point)
        showSummary()
        if (previous == null) {
            fit(animate = true)
        } else if (previous.sessionId != point.sessionId) {
            // First point of a new trip: go there if it is out of sight.
            if (!isOnScreen(point)) {
                ui.map.controller.animateTo(GeoPoint(point.lat, point.lon), max(ui.map.zoomLevelDouble, 15.0), 600L)
            }
        } else if (track.selected == null && isOnScreen(previous) && !isOnScreen(point)) {
            // The user is watching the end of the route and it just left the screen: follow it.
            ui.map.controller.animateTo(GeoPoint(point.lat, point.lon))
        }
        ui.map.invalidate()
    }

    /** True when the point is on the part of the map that is not under a card. */
    private fun isOnScreen(p: SignalPoint): Boolean {
        val px = ui.map.projection.toPixels(GeoPoint(p.lat, p.lon), null)
        return clearArea().contains(px.x, px.y)
    }

    private fun showRecorderState() {
        val on = Recorder.isRecording
        ui.status.isVisible = on
        if (on) ui.status.text = getString(R.string.recording_status, Recorder.statusLine())
        ui.recordButton.setText(if (on) R.string.stop else R.string.start)
        ui.recordButton.setIconResource(if (on) R.drawable.ic_stop else R.drawable.ic_record)
        ui.recordButton.backgroundTintList =
            ColorStateList.valueOf(getColor(if (on) R.color.stop else R.color.accent))
    }

    private fun requestStart() {
        if (RecordingService.hasPermission(this)) {
            startRecording()
        } else {
            startWhenGranted = true
            askPermissions()
        }
    }

    private fun askPermissions() {
        permissionRequest.launch(
            buildList {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            }.toTypedArray()
        )
    }

    private fun startRecording() {
        val locationManager = getSystemService(LocationManager::class.java)
        when {
            LocationManager.GPS_PROVIDER !in locationManager.allProviders -> toast("This device has no GPS")
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> RecordingService.start(this)
            else -> MaterialAlertDialogBuilder(this)
                .setTitle("Location is off")
                .setMessage("Turn on location, then press Start again.")
                .setPositiveButton("Settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun explainPermission() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Precise location needed")
            .setMessage("To map your signal, allow location for Signal Mapper with \"Use precise location\" on.")
            .setPositiveButton("App settings") { _, _ ->
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // Export and delete

    private fun export() {
        val points = track.points
        if (points.isEmpty()) {
            toast("No points to export")
            return
        }
        Store.executor.execute {
            try {
                val file = CsvExport.write(applicationContext, points)
                runOnUiThread { if (!isDestroyed) startActivity(CsvExport.shareIntent(this, file)) }
            } catch (e: IOException) {
                runOnUiThread { toast("Export failed: ${e.message}") }
            }
        }
    }

    private fun confirmDelete() {
        val trip = selectedFinishedTrip() ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete this trip?")
            .setMessage("${tripLabel(trip)}\n\nThis can't be undone.")
            .setPositiveButton(R.string.delete) { _, _ ->
                Store.executor.execute { store.deleteSession(trip.id) }
                changeFilter(Filter.TODAY)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
