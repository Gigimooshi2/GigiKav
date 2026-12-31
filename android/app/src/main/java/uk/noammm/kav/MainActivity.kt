package uk.noammm.kav

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uk.noammm.kav.data.Backup
import uk.noammm.kav.data.JourneyFile
import uk.noammm.kav.data.MapFile
import uk.noammm.kav.data.Moovit
import uk.noammm.kav.data.MoovitLink
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.Updates
import uk.noammm.kav.ui.*

enum class Tab {
    Directions, Stations, Lines, Live;

    val label: String get() = when (this) {
        Directions -> T("Home", "בית")
        Stations -> T("Stations", "תחנות")
        Lines -> T("Lines", "קווים")
        Live -> T("Live", "בזמן אמת")
    }
}

object Loaded {
    @Volatile private var net_: Net? = null

    val net: Net? get() = net_

    fun store(net: Net) { net_ = net }

    fun clear() { net_ = null }
}

object Pip {
    var active by mutableStateOf(false)
    var wanted by mutableStateOf(false)
    /** Walking: the floating window stands upright for the map (Google Maps' walking window does too). */
    var portrait by mutableStateOf(false)
    /** The phone is turned on its side (often over a full-screen video): a flatter, smaller window. */
    var landscape by mutableStateOf(false)
    /** Flipped to change the window's shape by a hair, which makes Android place it afresh (see keepPipOnScreen). */
    var nudge = false
    fun ratio(): Rational {
        val r = when {
            landscape && portrait -> Rational(4, 3)       // the walking map, not standing tall over a video
            landscape -> Rational(47, 20)                 // about the flattest Android allows (2.39): least of the video covered
            portrait -> Rational(2, 3)
            else -> Rational(2, 1)
        }
        // A hair narrower, never wider: wider than Android's limit would be refused.
        return if (nudge) Rational(r.numerator * 100 - 1, r.denominator * 100) else r
    }

    /**
     * Android tucks the floating window past the screen's edge ("stashed"), leaving a strip about
     * 32 dp wide: after a fling, and on this Samsung again and again over a full-screen video.
     * +1: tucked to the right (the window's left strip shows); -1: to the left; 0: not tucked.
     */
    fun stashSide(activity: android.app.Activity?): Int {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
        return runCatching {
            val b = activity.windowManager.currentWindowMetrics.bounds
            val size = android.graphics.Point()
            activity.getSystemService(android.hardware.display.DisplayManager::class.java)
                ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.getRealSize(size)
            when {
                size.x <= 0 || b.width() <= 0 -> 0
                b.right > size.x + b.width() / 4 -> 1
                b.left < -b.width() / 4 -> -1
                else -> 0
            }
        }.getOrDefault(0)
    }
}

object PendingLink {
    var plan by mutableStateOf<MoovitLink.Plan?>(null)
    const val ACTION_OPEN_TRIP = "uk.noammm.kav.OPEN_TRIP"
    /** Tapped the trip notification: go straight to the running trip. */
    var openTrip by mutableStateOf(false)
    /** Saved-place id to set, from tapping an unset place on the widget. */
    var favourite by mutableStateOf<String?>(null)
}

object PendingBackup {
    var uri by mutableStateOf<android.net.Uri?>(null)

    fun offer(ctx: android.content.Context, uri: android.net.Uri?): Boolean {
        if (uri == null || !Backup.looksLikeBackup(ctx, uri)) return false
        this.uri = uri
        return true
    }
}

class MainActivity : ComponentActivity() {
    // While Kav is open, refresh the home-screen widgets from here once a minute. Background refreshes
    // can be blocked (Data saver / restricted background data); the open app has foreground access.
    private var widgetJob: kotlinx.coroutines.Job? = null
    override fun onStart() {
        super.onStart()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Pip.active = isInPictureInPictureMode
        AutoUpdate.visible = true
        Beta.log("app_open")
        widgetJob?.cancel()
        widgetJob = lifecycleScope.launch {
            while (true) {
                for (id in TripWidget.liveIds(this@MainActivity)) runCatching { TripWidgetWorker.run(this@MainActivity, id) }
                for (id in StationWidget.liveIds(this@MainActivity)) runCatching { StationWidgetWorker.run(this@MainActivity, id) }
                for (id in LiveWidgets.liveIds(this@MainActivity)) runCatching { LiveWidgetWorker.run(this@MainActivity, id) }
                // Kav Beta's two lists: fetched from here too, since their own hourly refresh runs in the background.
                runCatching { PlacesUsageWidget.refreshInApp(applicationContext) }
                runCatching { BetaFeaturesWidget.refreshInApp(applicationContext) }
                kotlinx.coroutines.delay(60_000)
            }
        }
    }
    override fun onStop() {
        widgetJob?.cancel(); widgetJob = null
        super.onStop()
        AutoUpdate.visible = false
        Beta.log("app_close")
        if (!isChangingConfigurations) { Beta.sendNow(); AutoUpdate.soon(this); TripWidget.refreshAll(this); StationWidget.refreshAll(this); LiveWidgets.refreshAll(this) }
    }

    override fun onDestroy() {
        runCatching { getSystemService(android.hardware.display.DisplayManager::class.java)?.unregisterDisplayListener(displayListener) }
        // The popup window going away (closed, or finished after a trip) must not leave the app in popup mode.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isChangingConfigurations) Pip.active = false
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lastRotation = mainDisplay()?.rotation ?: -1
        Pip.landscape = lastRotation == android.view.Surface.ROTATION_90 || lastRotation == android.view.Surface.ROTATION_270
        runCatching {
            getSystemService(android.hardware.display.DisplayManager::class.java)
                ?.registerDisplayListener(displayListener, android.os.Handler(android.os.Looper.getMainLooper()))
        }
        enableEdgeToEdge()
        Prefs.upgrade(this)
        K.accent = Color(Prefs.accent(this))
        K.pack = Prefs.pack(this)
        K.applyTheme(Prefs.look(this))
        K.liquid = Prefs.liquidGlass(this)
        Shown.co2 = Prefs.showCo2(this)
        Moovit.shareLocation = !Prefs.privateSearch(this)
        MapFile.init(this)
        StopPhotos.init(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Pip.active is app-wide: a fresh window always starts from what this one really is, so a
            // popup closed earlier can't leave the full app drawing itself as "Trip ended".
            Pip.active = isInPictureInPictureMode
            addOnPictureInPictureModeChangedListener { Pip.active = it.isInPictureInPictureMode }
        }
        T.lang = Prefs.lang(this)
        if (!PendingBackup.offer(this, intent?.data)) {
            MoovitLink.parse(intent?.dataString)?.let { PendingLink.plan = it }
        }
        intent?.getStringExtra(PlacesWidget.EXTRA_SET)?.let { PendingLink.favourite = it }
        Reroute.load(this)
        Online.init(this)
        Beta.init(this)
        ClaudeFeedback.load(this)
        DualGps.load(this)
        TripWidget.init(this)
        AutoUpdate.schedule(this)
        if (intent?.action == Reroute.ACTION_SWITCH) Reroute.accept(this)
        if (intent?.action == PendingLink.ACTION_OPEN_TRIP) PendingLink.openTrip = true
        setContent {
            val light = K.light
            val view = androidx.compose.ui.platform.LocalView.current
            androidx.compose.runtime.SideEffect {
                val bars = androidx.core.view.WindowCompat.getInsetsController(window, view)
                // Moovit keeps a charcoal (or green) band under the status bar on every look.
                bars.isAppearanceLightStatusBars = light && !Mv.on
                bars.isAppearanceLightNavigationBars = light
            }
            KavTheme {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (T.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) { LanguageSwitch { Root() } }
            }
        }
    }

    fun updatePipParams(ratio: Rational = Pip.ratio()) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val builder = PictureInPictureParams.Builder().setAspectRatio(ratio)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(Pip.wanted).setSeamlessResizeEnabled(false)
        runCatching { setPictureInPictureParams(builder.build()) }
    }

    /*
     * The floating window after the phone is turned. Android (not Kav) places it, and on a turn it can
     * leave it tucked past the screen's edge with only a strip showing (its "stashed" state), e.g. over
     * a full-screen video in landscape. An app can't move its floating window, but a change of shape
     * makes Android work out its place again, inside the screen: so after a turn, if most of the window
     * is off the screen, its shape is changed by a hair and put back.
     */
    private var lastRotation = -1
    private var reseatJob: kotlinx.coroutines.Job? = null
    private val displayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            val rot = mainDisplay()?.rotation ?: return
            if (rot == lastRotation) return
            lastRotation = rot
            Pip.landscape = rot == android.view.Surface.ROTATION_90 || rot == android.view.Surface.ROTATION_270
            updatePipParams()   // the window's shape follows the turn (and Android places it afresh)
            if (Pip.active) keepPipOnScreen()
        }
    }

    private fun mainDisplay(): android.view.Display? = runCatching {
        getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
    }.getOrNull()

    /** How much of the floating window is on the screen, 0..1 (null when it can't be told: before Android 11). */
    private fun pipOnScreen(): Float? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val b = runCatching { windowManager.currentWindowMetrics.bounds }.getOrNull() ?: return null
        val size = android.graphics.Point().also { mainDisplay()?.getRealSize(it) ?: return null }
        if (b.width() <= 0 || b.height() <= 0 || size.x <= 0) return null
        val seen = android.graphics.Rect(b)
        if (!seen.intersect(0, 0, size.x, size.y)) return 0f
        return seen.width().toFloat() * seen.height() / (b.width().toFloat() * b.height())
    }

    private fun keepPipOnScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        reseatJob?.cancel()
        reseatJob = lifecycleScope.launch {
            // Once the turn has settled, and again a little later in case Android was still moving it.
            for (wait in longArrayOf(700, 1200, 2000)) {
                kotlinx.coroutines.delay(wait)
                if (!Pip.active) return@launch
                val on = pipOnScreen()
                if (on != null && on >= 0.85f) continue
                // One change of shape per try (changing it back straight away tucked it in again).
                Pip.nudge = !Pip.nudge
                updatePipParams()
                kotlinx.coroutines.delay(600)
                Beta.log("pip_reseat", "wasOn" to on?.let { "%.2f".format(it) }, "nowOn" to pipOnScreen()?.let { "%.2f".format(it) }, "rotation" to lastRotation)
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Pip.wanted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Pip.ratio()).build()) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (PendingBackup.offer(this, intent.data)) return
        MoovitLink.parse(intent.dataString)?.let { PendingLink.plan = it }
        intent.getStringExtra(PlacesWidget.EXTRA_SET)?.let { PendingLink.favourite = it }
        if (intent.action == Reroute.ACTION_SWITCH) Reroute.accept(this)
        if (intent.action == PendingLink.ACTION_OPEN_TRIP) PendingLink.openTrip = true
    }
}

data class ActiveJourney(
    val trip: Moovit.Itinerary,
    val resolved: Moovit.Resolved,
    val fromLabel: String,
    val toLabel: String,
    val chosen: Map<Int, Int> = emptyMap(),
)

data class RecentTrip(
    val from: Moovit.Place?,
    val to: Moovit.Place,
    val at: Long,
    val lines: List<Int> = emptyList(),
    val group: Int = -1,
)

class KavModel(net: Net? = null, ctx: Context? = null) : ViewModel() {
    var net by mutableStateOf(net)
    var netLoading by mutableStateOf(false)
    var netError by mutableStateOf<String?>(null)
    var netLoadAttempt by mutableIntStateOf(0)

    var tab by mutableStateOf(Tab.Directions)
    var settingsOpen by mutableStateOf(false)
    var activeJourney by mutableStateOf<ActiveJourney?>(null)
    var returnHome by mutableStateOf(false)

    var navigating by mutableStateOf(false)

    var journeyStep by mutableIntStateOf(0)

    var pendingFrom by mutableStateOf<Moovit.Place?>(null)
    var pendingTo by mutableStateOf<Moovit.Place?>(null)
    var pendingLink by mutableStateOf<MoovitLink.Plan?>(null)
    var settingFavourite by mutableStateOf<uk.noammm.kav.ui.Favourite?>(null)

    var favourites by mutableStateOf(ctx?.let { Prefs.favourites(it) } ?: emptyList())
    fun saveFavourites(ctx: Context, list: List<uk.noammm.kav.ui.Favourite>) {
        favourites = list
        Prefs.saveFavourites(ctx, list)
    }

    var stationStop by mutableIntStateOf(-1)
    var lineRoute by mutableIntStateOf(-1)

    var stopQuery by mutableStateOf("")
    var lineQuery by mutableStateOf("")
    var placeQuery by mutableStateOf("")

    var fix by mutableStateOf<Fix?>(null)
    var here by mutableStateOf<Pair<Double, Double>?>(null)
    var heading by mutableStateOf<Float?>(null)

    var filters by mutableStateOf(ctx?.let { Prefs.filters(it) } ?: ResultFilter.entries.toSet())
        private set

    fun setFilter(ctx: Context, f: ResultFilter, on: Boolean) {
        filters = if (on) filters + f else filters - f
        Prefs.setFilter(ctx, f, on)
    }

    fun reloadPrefs(ctx: Context) {
        favourites = Prefs.favourites(ctx)
        filters = Prefs.filters(ctx)
        K.accent = Color(Prefs.accent(ctx))
        K.pack = Prefs.pack(ctx)
        K.applyTheme(Prefs.look(ctx))
        K.liquid = Prefs.liquidGlass(ctx)
        Shown.co2 = Prefs.showCo2(ctx)
        Moovit.shareLocation = !Prefs.privateSearch(ctx)
        T.switchTo(Prefs.lang(ctx))
    }

    private var hereLogged = 0L
    /** [at]: when you were there (utc seconds), if that isn't now. */
    fun locate(lat: Double, lon: Double, speed: Float = 0f, acc: Float = 0f, at: Long = System.currentTimeMillis() / 1000) {
        // A place remembered from before (the phone's last known one) is no news of where you are now,
        // and neither is one that doesn't say how good it is while there's one that does.
        val old = at < System.currentTimeMillis() / 1000 - 5
        fix?.let { if ((old && at < it.at) || (acc <= 0f && it.acc > 0f && at - it.at < 30)) return }
        // Kav Beta: where the app thinks you are, at most every 30 s (trip fixes are logged in detail).
        if (System.currentTimeMillis() - hereLogged > 30_000) {
            hereLogged = System.currentTimeMillis()
            Beta.log("here", "lat" to "%.5f".format(java.util.Locale.US, lat).toDouble(),
                "lon" to "%.5f".format(java.util.Locale.US, lon).toDouble(), "spd" to speed.toDouble())
        }
        here = lat to lon
        TripWidget.noteHere(lat, lon)
        fix = Fix(lat, lon, at, speed, acc)
    }

    var update by mutableStateOf<Updates.Release?>(null)
    var updateDismissed by mutableStateOf(false)
    var updateProgress by mutableStateOf<Float?>(null)
    var updateError by mutableStateOf<String?>(null)
    var updateChecked by mutableStateOf(false)

    suspend fun checkForUpdate(ctx: Context) {
        try {
            val installed = Updates.installedVersion(ctx)
            val latest = withContext(Dispatchers.IO) { Updates.latest(Prefs.betaChannel(ctx)) }
            update = latest.takeIf { Updates.isNewer(it.version, installed) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("KavUpdate", "update check failed", e)
        } finally {
            updateChecked = true
        }
    }

    suspend fun installUpdate(ctx: Context) {
        val release = update ?: return
        if (!Updates.canInstall(ctx)) { Updates.askInstallPermission(ctx); return }
        updateError = null
        updateProgress = 0f
        try {
            val file = withContext(Dispatchers.IO) {
                Updates.download(ctx, release) { done, total ->
                    updateProgress = if (total > 0) done.toFloat() / total else 0f
                }
            }
            updateProgress = 1f
            Updates.install(ctx, file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("KavUpdate", "update failed", e)
            updateError = e.message ?: e.javaClass.simpleName
        } finally {
            updateProgress = null
        }
    }
}

private val netLoadMutex = Mutex()

suspend fun loadNet(ctx: Context): Net = withContext(Dispatchers.Default) {
    netLoadMutex.withLock {
        Loaded.net ?: run {
            val n = ctx.assets.open("il.kav").use { Net.read(it) }
            Loaded.store(n)
            n
        }
    }
}

@Composable
private fun Root() {
    val ctx = LocalContext.current
    var onboarded by remember { mutableStateOf(Prefs.onboarded(ctx)) }
    if (!onboarded) {
        OnboardingScreen { Prefs.setOnboarded(ctx); onboarded = true }
        return
    }
    val app = ctx.applicationContext
    val model: KavModel = viewModel { KavModel(Loaded.net, app) }
    LaunchedEffect(model) { if (!model.updateChecked) model.checkForUpdate(app) }
    // Trip over while shown as a popup: show "Trip ended" for a moment, then close the popup.
    val pipActivity = LocalContext.current as? android.app.Activity
    LaunchedEffect(Pip.active, model.activeJourney == null) {
        if (!Pip.active || model.activeJourney != null) return@LaunchedEffect
        kotlinx.coroutines.delay(2500)
        if (!Pip.active || model.activeJourney != null) return@LaunchedEffect
        pipActivity?.moveTaskToBack(true)
        kotlinx.coroutines.delay(800)
        if (Pip.active) { Pip.active = false; pipActivity?.finish() }
    }

    var pickLook by remember { mutableStateOf(Prefs.pickLook(ctx)) }
    var pickSupport by remember { mutableStateOf(Prefs.pickSupport(ctx)) }
    Box(Modifier.fillMaxSize()) {
        Shell(model)
        if (Pip.active) PipOverlay(model)
        else if (pickLook) LookPrompt { Prefs.lookPicked(ctx); pickLook = false }
        else if (pickSupport) SupportPrompt { Prefs.supportShown(ctx); pickSupport = false }
        else if (PendingBackup.uri != null) ImportPrompt(model)
        else {
            UpdatePrompt(model)
            if (model.update == null || model.updateDismissed) MapPrompt()
        }
        // Kav Beta: the Claude button, if turned on in Settings (not in the floating window).
        if (!Pip.active) ClaudeOverlay(model)
    }
    // Kav Beta: keep Kav's last 15 seconds on screen for the Claude button, and say when Claude is done.
    val activity = ctx as? android.app.Activity
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(activity, ClaudeFeedback.button) {
        if (activity == null || !ClaudeFeedback.button) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { ClaudeFeedback.record(activity) }
    }
    LaunchedEffect(ClaudeFeedback.on) { if (ClaudeFeedback.on) ClaudeFeedback.watch(ctx) }
}

@Composable
private fun Shell(model: KavModel) {
    val ctx = LocalContext.current
    val askLocation = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted.values.any { it }) requestLocationOnce(ctx) { model.locate(it.first, it.second) }
    }
    LaunchedEffect(Unit) {
        if (!hasPreciseLocation(ctx)) askLocation.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }
    val shellLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(shellLifecycle) {
        shellLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Every return to the app: refresh where you are, so "Current location" is now, not then.
            if (hasLocationPermission(ctx)) {
                requestLocationOnce(ctx) { model.locate(it.first, it.second) }
            }
        }
    }

    LaunchedEffect(model) {
        snapshotFlow { model.tab to model.netLoadAttempt }.collect { (tab, _) ->
            if (tab != Tab.Stations && tab != Tab.Lines) return@collect
            if (model.net != null || model.netLoading || model.netError != null) return@collect
            model.netLoading = true
            try {
                model.net = loadNet(ctx)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                model.netError = e.message ?: e.javaClass.simpleName
            } finally {
                model.netLoading = false
            }
        }
    }

    LaunchedEffect(model) {
        withContext(Dispatchers.IO) { JourneyFile.load(ctx) }?.let { (journey, step) ->
            if (model.activeJourney == null) {
                val last = buildSteps(journey.trip, journey.fromLabel, journey.toLabel).size - 1
                model.journeyStep = step.coerceIn(0, last.coerceAtLeast(0))
                model.activeJourney = journey
            }
        }
        snapshotFlow { model.activeJourney to model.journeyStep }.collect { (journey, step) ->
            withContext(Dispatchers.IO) {
                if (journey == null) JourneyFile.clear(ctx) else JourneyFile.save(ctx, journey, step)
            }
        }
    }

    LaunchedEffect(model) {
        snapshotFlow { PendingLink.plan }.collect { plan ->
            if (plan == null) return@collect
            PendingLink.plan = null
            if (plan.toLat == null || plan.toLon == null) return@collect
            model.pendingLink = plan
            model.settingsOpen = false
            model.tab = Tab.Directions
        }
    }

    LaunchedEffect(model) {
        snapshotFlow { PendingLink.favourite }.collect { id ->
            if (id == null) return@collect
            PendingLink.favourite = null
            val fav = model.favourites.firstOrNull { it.id == id } ?: return@collect
            model.settingsOpen = false
            model.tab = Tab.Directions
            model.settingFavourite = fav
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, model.activeJourney?.trip) {
        while (true) {
            val journey = model.activeJourney ?: break
            val session = try {
                Online.open(journey.trip.legs.firstOrNull { it.shape.isNotEmpty() }?.shape?.first() ?: model.here ?: (32.0759 to 34.7745))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (session == null) { delay(15_000L); continue }
            val needsNames = journey.trip.rides.flatMap { it.options }.any { ride ->
                (ride.lineId > 0 && journey.resolved.line(ride.lineId) == null) ||
                    (ride.fromStop > 0 && journey.resolved.stop(ride.fromStop) == null) ||
                    (ride.toStop > 0 && journey.resolved.stop(ride.toStop) == null)
            }
            if (needsNames) {
                val names = withContext(Dispatchers.IO) { Moovit.hydrate(session, listOf(journey.trip)) }
                model.activeJourney?.takeIf { it.trip == journey.trip }?.let { current ->
                    val previous = current.resolved
                    model.activeJourney = current.copy(resolved = Moovit.Resolved(
                        previous.lines + names.lines, previous.stops + names.stops,
                        previous.routeTypes + names.routeTypes, previous.live + names.live,
                        previous.shapes + names.shapes, names.pollSecs, previous.patterns + names.patterns,
                    ))
                }
            }
            delay(journey.resolved.pollSecs.coerceIn(15, 120) * 1000L)
            val current = model.activeJourney?.takeIf { it.trip == journey.trip } ?: break
            val refreshed = withContext(Dispatchers.IO) {
                Moovit.refreshLive(session, listOf(current.trip), current.resolved)
            }
            model.activeJourney?.takeIf { it.trip == journey.trip }?.let {
                // A live bus that vanished from the board is kept, greyed, from where it was last seen.
                model.activeJourney = it.copy(resolved = Moovit.carryLost(it.resolved, Moovit.Resolved(
                    refreshed.lines + it.resolved.lines, refreshed.stops + it.resolved.stops,
                    refreshed.routeTypes + it.resolved.routeTypes, refreshed.live,
                    refreshed.shapes + it.resolved.shapes, refreshed.pollSecs, refreshed.patterns,
                )))
            }
            model.activeJourney?.let { logLive(it, System.currentTimeMillis() / 1000) }
        }
    }

    // Where every stop of the trip's rides is. Its own data has only the ones you board and get off at,
    // and without those between there's no counting the stops left (the get-off alerts, see OffAlerts).
    LaunchedEffect(model.activeJourney?.trip) {
        val trip = model.activeJourney?.trip ?: return@LaunchedEffect
        while (true) {   // again if there was no connection, or you picked another bus
            val journey = model.activeJourney?.takeIf { it.trip === trip } ?: break
            val missing = chosenLegs(trip, journey.chosen).filter { it.kind == Moovit.LegKind.RIDE }
                .flatMap { it.stops }.filter { it > 0 && it !in journey.resolved.stops }.distinct()
            loadStops(missing) { found ->
                model.activeJourney?.takeIf { it.trip === trip }?.let {
                    model.activeJourney = it.copy(resolved = it.resolved + Moovit.Resolved(stops = found))
                }
            }
            delay(30_000)
        }
    }

    // Kav Beta: a walk you've strayed from is planned again from where you are.
    LaunchedEffect(model.activeJourney?.trip, WalkRecal.on) {
        if (model.activeJourney != null && WalkRecal.on) WalkRecal.run(model)
    }

    // Smart reroute: keep looking for a faster way while the trip runs.
    LaunchedEffect(model.activeJourney?.trip, Reroute.enabled) {
        if (model.activeJourney == null || !Reroute.enabled) { Reroute.clear(ctx); return@LaunchedEffect }
        Reroute.clear(ctx)
        Reroute.run(ctx, model)
    }
    LaunchedEffect(PendingLink.openTrip) {
        if (PendingLink.openTrip && model.activeJourney != null) { model.settingsOpen = false; model.tab = Tab.Directions }
    }
    LaunchedEffect(Reroute.switchTo) {
        if (Reroute.switchTo != null) { model.settingsOpen = false; model.tab = Tab.Directions }
    }

    val journeyActive = model.activeJourney != null
    // Kav Beta log: which screen is up.
    LaunchedEffect(model.tab, model.settingsOpen, model.navigating, model.stationStop, model.lineRoute) {
        Beta.log("screen", "tab" to model.tab.name, "settings" to model.settingsOpen, "navigating" to model.navigating,
            "station" to model.stationStop, "line" to model.lineRoute)
    }
    // Kav Beta log: trips starting and ending, and each step you move to.
    LaunchedEffect(journeyActive) { Beta.tripRunning = journeyActive }
    LaunchedEffect(model.activeJourney?.trip) {
        val j = model.activeJourney
        if (j == null) Beta.log("trip", "running" to false)
        else Beta.log("trip", "running" to true, "from" to j.fromLabel, "to" to j.toLabel,
            "lines" to j.trip.rides.joinToString(" › ") { it.shortName.ifBlank { j.resolved.line(it.lineId)?.number.orEmpty() } }, "dep" to j.trip.dep, "arr" to j.trip.arr)
    }
    LaunchedEffect(model.journeyStep, model.activeJourney?.trip) {
        val j = model.activeJourney ?: return@LaunchedEffect
        val steps = buildSteps(j.trip, j.fromLabel, j.toLabel)
        Beta.log("step", "i" to model.journeyStep, "of" to steps.size,
            "kind" to when (steps.getOrNull(model.journeyStep)) {
                is Step.Start -> "start"; is Step.Walk -> "walk"; is Step.Wait -> "wait"; is Step.Ride -> "ride"
                is Step.Taxi -> "taxi"; is Step.Cycle -> "cycle"; is Step.Arrive -> "arrive"; null -> null
            })
    }
    LaunchedEffect(journeyActive, lifecycle) {
        if (!journeyActive) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val stop = trackLocation(ctx) {
                model.locate(it.latitude, it.longitude, it.speed, it.accuracy, at = if (it.provider == "cached") it.time / 1000 else System.currentTimeMillis() / 1000)
            }
            try { awaitCancellation() } finally { stop() }
        }
    }
    LaunchedEffect(model.activeJourney?.trip) {
        val journey = model.activeJourney ?: return@LaunchedEffect
        var steps = buildSteps(journey.trip, journey.fromLabel, journey.toLabel)
        var walkVersion = WalkRecal.version
        val offAlerts = OffAlerts()
        val track = TripTrack()
        while (true) {
            val current = model.activeJourney?.takeIf { it.trip === journey.trip } ?: break
            // A recalculated walk: follow its new path.
            if (WalkRecal.version != walkVersion) {
                walkVersion = WalkRecal.version
                steps = buildSteps(journey.trip, journey.fromLabel, journey.toLabel)
            }
            val now = System.currentTimeMillis() / 1000
            // The alerts first: they follow you along the ride, which its step's end goes by.
            val on = steps.getOrNull(model.journeyStep) as? Step.Ride
            val ride = on?.let { boardingChoice(it.ride, it.wait, current.chosen[it.legIndex] ?: 0).first }
            val here = Prefs.alertHere(ctx)
            var due = ride?.let { offAlerts.due(on.legIndex, it, current.resolved, model.fix, now, here) }
            val next = journeyProgress(steps, model.journeyStep, current.resolved, current.chosen, now, model.fix, track)
            if (on != null && due == null && next != model.journeyStep) due = offAlerts.ended(on.legIndex, now, here)
            if (ride != null && due != null) tellOff(ctx, due, ride, current, model.fix, now)
            if (next != model.journeyStep) model.journeyStep = next
            delay(2000)
        }
    }
    val askNotice = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    LaunchedEffect(journeyActive) {
        if (!journeyActive) { TripService.stop(ctx); return@LaunchedEffect }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotice.launch(Manifest.permission.POST_NOTIFICATIONS)
        while (true) {
            if (model.activeJourney != null) TripService.show(ctx)
            withTimeoutOrNull(30_000) {
                snapshotFlow { model.activeJourney to model.journeyStep }.drop(1).first()
            }
        }
    }
    DisposableEffect(Unit) {
        TripBridge.end = { model.activeJourney = null }
        TripBridge.journey = { model.activeJourney?.let { it to model.journeyStep } }
        TripBridge.fix = { model.locate(it.lat, it.lon, it.speed, it.acc) }
        onDispose {
            TripBridge.end = null
            TripBridge.journey = null
            TripBridge.fix = null
        }
    }
    LaunchedEffect(model.activeJourney?.trip) {
        val journey0 = model.activeJourney ?: return@LaunchedEffect
        val steps = buildSteps(journey0.trip, journey0.fromLabel, journey0.toLabel)
        val fired = HashSet<String>()
        while (true) {
            val journey = model.activeJourney?.takeIf { it.trip === journey0.trip } ?: break
            val now = System.currentTimeMillis() / 1000
            val r = journey.resolved
            when (val step = steps.getOrNull(model.journeyStep.coerceIn(0, steps.lastIndex))) {
                is Step.Wait -> {
                    val (ride, wait) = boardingChoice(step.ride, step.wait, journey.chosen[step.legIndex] ?: 0)
                    // The bus the waiting card shows, not just the planned trip.
                    val at = waitDeparture(r, ride, wait, now).timeUtc
                    val line = ride.shortName.ifBlank { r.line(ride.lineId)?.number.orEmpty() }
                    if (at - now in 0..90 && line.isNotBlank() && fired.add("wait-${step.legIndex}")) {
                        TripService.alert(
                            ctx, T("$line is arriving", "$line מגיע"),
                            listOfNotNull(r.stopName(ride.fromStop), whenLabel(at, now)).joinToString(" · "),
                        )
                    }
                }
                // Getting off is told by the loop above, which follows you closer.
                else -> {}
            }
            delay(5_000)
        }
    }
    // No popup once you're on the last step (arrived) or the trip is gone: nothing left to follow.
    val lastStep = remember(model.activeJourney?.trip) {
        model.activeJourney?.let { j -> buildSteps(j.trip, j.fromLabel, j.toLabel).lastIndex }
    }
    val atArrival = lastStep == null || model.journeyStep >= lastStep
    LaunchedEffect(model.navigating, atArrival) {
        Pip.wanted = model.navigating && !atArrival
        (ctx as? MainActivity)?.updatePipParams()
    }
    // Upright while walking (the map), wide otherwise (the text): follows the step, in or out of the window.
    val walkingNow = model.activeJourney?.let { j ->
        uk.noammm.kav.ui.pipWalking(buildSteps(j.trip, j.fromLabel, j.toLabel), model.journeyStep)
    } == true
    LaunchedEffect(walkingNow) {
        Pip.portrait = walkingNow
        (ctx as? MainActivity)?.updatePipParams()
    }
    LaunchedEffect(model.navigating, lifecycle) {
        if (!model.navigating) { model.heading = null; return@LaunchedEffect }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val stop = trackHeading(ctx) { model.heading = it }
            try { awaitCancellation() } finally { stop() }
        }
    }

    var exitAsk by remember { mutableStateOf(false) }
    BackHandler(enabled = !model.navigating) {
        when {
            model.settingsOpen -> { model.settingsOpen = false; model.tab = Tab.Directions }
            model.tab != Tab.Directions -> {
                model.stationStop = -1; model.lineRoute = -1
                model.tab = Tab.Directions
            }
            else -> exitAsk = true
        }
    }
    if (exitAsk) ExitPrompt(onStay = { exitAsk = false }) {
        exitAsk = false
        (ctx as? ComponentActivity)?.finish()
    }

    val liquid = rememberLiquidBackdrop()
    CompositionLocalProvider(LocalLiquidBackdrop provides liquid) {
    Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().background(K.bg))
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing)
                .background(if (Mv.on) Mv.statusBar ?: Mv.bar else K.bg))
        },
        bottomBar = {
            if (model.navigating) Spacer(Modifier.fillMaxWidth().windowInsetsBottomHeight(WindowInsets.safeDrawing)
                .then(if (Mv.on) Modifier.background(K.surface1) else Modifier))
            else if (Mv.on) MvTabBar(model)
            else TabBar(model)
        },
    ) { pad ->
        val direction = LocalLayoutDirection.current
        CompositionLocalProvider(LocalBottomBarInset provides pad.calculateBottomPadding()) {
        Box(Modifier.padding(
            start = pad.calculateStartPadding(direction), top = pad.calculateTopPadding(),
            end = pad.calculateEndPadding(direction),
        ).fillMaxSize().clipToBounds()
            .then(if (K.liquid && liquid != null) Modifier.liquidSource(liquid) else Modifier)) {
        CompositionLocalProvider(LocalLiquidBackdrop provides null) {
            androidx.compose.animation.Crossfade(model.tab, label = "tab") { tab ->
                when (tab) {
                    Tab.Directions -> DirectionsOnline(model)
                    Tab.Stations -> StationsScreen(model)
                    Tab.Lines -> LinesScreen(model)
                    Tab.Live -> LiveScreen(model)
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                model.settingsOpen,
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200)) +
                    androidx.compose.animation.slideInVertically(androidx.compose.animation.core.tween(240)) { it / 10 },
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(200)) +
                    androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(220)) { it / 10 },
            ) {
                SettingsScreen(model) { model.settingsOpen = false }
            }
        }
        }
        }
    }
    }
    }
}

/** Gives the get-off alert [due], if its switch (Settings → Notifications) is on. */
private fun tellOff(ctx: Context, due: OffAlert, ride: Moovit.Leg, journey: ActiveJourney, fix: Fix?, now: Long) {
    val r = journey.resolved
    val off = getOff(ride, fix, now, r)
    val on = due == OffAlert.HERE || Prefs.alertNext(ctx)
    Beta.log(
        "off_alert", "kind" to due.name, "shown" to on, "stops" to stopsLeft(ride, r.stops, r, fix, now), "eta" to off.at - now,
        "m" to fix?.let { (pathLength(ride.shape) - alongPath(it.lat, it.lon, ride.shape)).toInt() }, "fixAge" to fix?.let { now - it.at },
    )
    if (!on) return
    TripService.alert(
        ctx,
        when (due) {
            OffAlert.NEXT -> T("Get off at the next stop", "רדו בתחנה הבאה")
            OffAlert.HERE -> T("Get off at this stop", "רדו בתחנה הזאת")
            OffAlert.SOON -> T("Your stop is about a minute away", "התחנה שלכם בעוד כדקה")
        },
        listOfNotNull(
            r.stopName(ride.toStop) ?: journey.toLabel,
            plannedTime(off.at).takeIf { due == OffAlert.SOON && off.timetable },
        ).joinToString(" · "),
    )
}

@Composable
private fun ImportPrompt(model: KavModel) {
    val ctx = LocalContext.current
    val uri = PendingBackup.uri ?: return
    var failed by remember(uri) { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = { PendingBackup.uri = null }) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(K.rCard)).background(K.surface1).padding(K.gap5),
            verticalArrangement = Arrangement.spacedBy(K.gap4),
        ) {
            Text(T("Import this backup?", "לייבא את הגיבוי הזה?"), fontSize = 19.sp, color = K.text, fontWeight = FontWeight.SemiBold)
            Text(
                failed ?: T(
                    "Your saved places, trip history and settings are replaced by what this file holds. " +
                        "The map stays where it is.",
                    "המקומות השמורים, היסטוריית הנסיעות וההגדרות שלכם יוחלפו במה שיש בקובץ הזה. " +
                        "המפה נשארת במקומה.",
                ),
                fontSize = 14.sp, color = if (failed != null) K.critical else K.dim, lineHeight = 20.sp,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                Box(
                    Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(K.rPill)).background(K.plateStrong)
                        .clickable(role = Role.Button) { PendingBackup.uri = null },
                    contentAlignment = Alignment.Center,
                ) { Text(T("Cancel", "ביטול"), fontSize = 15.sp, color = K.text) }
                Box(
                    Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(K.rPill)).background(K.accent)
                        .clickable(role = Role.Button) {
                            Backup.read(ctx, uri)
                                .onSuccess { r ->
                                    model.reloadPrefs(ctx)
                                    PendingBackup.uri = null
                                    android.widget.Toast.makeText(
                                        ctx,
                                        T("Imported: ${r.favourites} places, ${r.trips} trips, ${r.recents} searches",
                                          "יובא: ${r.favourites} מקומות, ${r.trips} נסיעות, ${r.recents} חיפושים"),
                                        android.widget.Toast.LENGTH_LONG,
                                    ).show()
                                }
                                .onFailure { e -> failed = importError(e) }
                        },
                    contentAlignment = Alignment.Center,
                ) { Text(T("Import", "ייבוא"), fontSize = 15.sp, color = K.onAccent, fontWeight = FontWeight.Medium) }
            }
        }
    }
}

@Composable
private fun LookPrompt(onDone: () -> Unit) {
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(K.rCard)).background(K.surface1).padding(K.gap5),
        ) {
            Text(T("Pick a look", "בחרו מראה"), fontSize = 19.sp, color = K.text, fontWeight = FontWeight.SemiBold)
            Text(
                T(
                    "Kav 2.0 comes in OLED black, light and dark, with liquid glass or solid on top. " +
                        "You can change this later in Settings.",
                    "Kav 2.0 מגיעה בשחור OLED, בבהיר ובכהה, עם זכוכית נוזלית או משטחים אטומים. " +
                        "אפשר לשנות את זה אחר כך בהגדרות.",
                ),
                fontSize = 14.sp, color = K.dim, lineHeight = 20.sp, modifier = Modifier.padding(top = K.gap2),
            )
            LookChoices { Text(it, style = DisplayItalic, fontSize = 12.sp, color = K.dim, modifier = Modifier.padding(top = K.gap4, bottom = K.gap2)) }
            Box(
                Modifier.padding(top = K.gap5).fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(K.rPill))
                    .background(K.accent).clickable(role = Role.Button, onClick = onDone),
                contentAlignment = Alignment.Center,
            ) { Text(T("Done", "סיום"), fontSize = 15.sp, color = K.onAccent, fontWeight = FontWeight.Medium) }
        }
    }
}

// Shown once per install: after setup, or after the look prompt on an update.
@Composable
private fun SupportPrompt(onDone: () -> Unit) {
    val ctx = LocalContext.current
    Dialog(onDismissRequest = onDone) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(K.rCard)).background(K.surface1).padding(K.gap5),
        ) {
            Text(T("Enjoying Kav?", "נהנים מקו?"), fontSize = 19.sp, color = K.text, fontWeight = FontWeight.SemiBold)
            Text(
                T(
                    "Kav is made to protect every user's privacy and to make riding the bus a little more " +
                        "bearable (as much as possible).",
                    "קו מפותחת במטרה לשמור על הפרטיות של כל משתמש ולהפוך את השימוש באוטובוסים לחוויה " +
                        "נסבלת יותר (כמה שאפשר).",
                ),
                fontSize = 14.sp, color = K.dim, lineHeight = 20.sp, modifier = Modifier.padding(top = K.gap2),
            )
            Text(
                buildAnnotatedString {
                    append(T(
                        "If you'd like to support Kav's development, you're welcome to tap the button below. " +
                            "If that's not an option for you, you can show your support with ",
                        "אם תרצו לתרום להמשך הפיתוח של האפליקציה, אתם מוזמנים ללחוץ על הכפתור למטה. " +
                            "אם אין לכם אפשרות, אתם מוזמנים להביע תמיכה דרך ",
                    ))
                    withLink(LinkAnnotation.Url(REPO_URL, TextLinkStyles(SpanStyle(color = K.accent)))) {
                        append(T("a star on GitHub", "כוכב בגיטהאב"))
                    }
                    append(".")
                },
                fontSize = 14.sp, color = K.dim, lineHeight = 20.sp, modifier = Modifier.padding(top = K.gap2),
            )
            Text(
                T(
                    "*Donating is just a thank-you and 100% optional. You won't lose any features if you can't :)",
                    "*תרומה היא אות הערכה בלבד, והיא אופציונלית לגמרי. לא תאבדו אף פיצ'ר אם אין ביכולתכם לתרום :)",
                ),
                fontSize = 11.sp, color = K.dim, lineHeight = 16.sp, modifier = Modifier.padding(top = K.gap3),
            )
            Box(
                Modifier.padding(top = K.gap5).fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(K.rPill))
                    .background(K.accent).clickable(role = Role.Button) { openLink(ctx, COFFEE_URL); onDone() },
                contentAlignment = Alignment.Center,
            ) { Text(T("Buy me a coffee", "קנו לי קפה"), fontSize = 15.sp, color = K.onAccent, fontWeight = FontWeight.Medium) }
            Box(
                Modifier.padding(top = K.gap2).fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(K.rPill))
                    .background(K.plateStrong).clickable(role = Role.Button, onClick = onDone),
                contentAlignment = Alignment.Center,
            ) { Text(T("Have you seen the economy??", "ראית את מצב האקונומיה??"), fontSize = 15.sp, color = K.text) }
        }
    }
}

@Composable
private fun ExitPrompt(onStay: () -> Unit, onExit: () -> Unit) {
    Dialog(onDismissRequest = onStay) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(K.rCard)).background(K.surface1).padding(K.gap5),
            verticalArrangement = Arrangement.spacedBy(K.gap4),
        ) {
            Text(T("Exit Kav?", "לצאת מ־Kav?"), fontSize = 19.sp, color = K.text, fontWeight = FontWeight.SemiBold)
            Text(T("A trip in progress is kept until you end it.", "נסיעה שמתבצעת נשמרת עד שתסיימו אותה."), fontSize = 14.sp, color = K.dim, lineHeight = 20.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                Box(
                    Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(K.rPill)).background(K.plateStrong)
                        .clickable(role = Role.Button, onClick = onStay),
                    contentAlignment = Alignment.Center,
                ) { Text(T("Stay", "השארות"), fontSize = 15.sp, color = K.text) }
                Box(
                    Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(K.rPill)).background(K.accent)
                        .clickable(role = Role.Button, onClick = onExit),
                    contentAlignment = Alignment.Center,
                ) { Text(T("Exit", "יציאה"), fontSize = 15.sp, color = K.onAccent, fontWeight = FontWeight.Medium) }
            }
        }
    }
}

@Composable
private fun TabBar(model: KavModel) {
    NavigationBar(modifier = Modifier.padding(horizontal = K.gap3, vertical = K.gap2).glassSurface(28.dp),
        containerColor = Color.Transparent, contentColor = K.muted, tonalElevation = 0.dp) {
        Tab.entries.forEach { t ->
            val on = model.tab == t
            NavigationBarItem(
                selected = on,
                onClick = {
                    model.settingsOpen = false
                    if (on) { model.stationStop = -1; model.lineRoute = -1 }
                    if (t == Tab.Directions) model.returnHome = true
                    model.tab = t
                },
                icon = { TabGlyph(t, if (on) K.text else K.dim) },
                label = { Text(t.label, fontSize = 11.sp, color = if (on) K.text else K.dim) },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = K.plateStrong,
                    selectedIconColor = K.text, unselectedIconColor = K.dim,
                    selectedTextColor = K.text, unselectedTextColor = K.dim,
                ),
            )
        }
    }
}

private fun selectTab(model: KavModel, t: Tab) {
    val on = model.tab == t
    model.settingsOpen = false
    if (on) { model.stationStop = -1; model.lineRoute = -1 }
    if (t == Tab.Directions) model.returnHome = true
    model.tab = t
}

/** Moovit's bottom bar: flat, white, a hairline on top, the chosen tab in blue. */
@Composable
private fun MvTabBar(model: KavModel) {
    Column(Modifier.fillMaxWidth().background(K.surface1)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(K.border))
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).height(60.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.entries.forEach { t ->
                val on = model.tab == t
                val tint = if (on) Mv.link else K.dim
                Column(
                    Modifier.weight(1f).fillMaxHeight()
                        .semantics { selected = on }
                        .clickable(role = Role.Tab) { selectTab(model, t) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    MvTabGlyph(t, tint)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        if (t == Tab.Directions) T("Directions", "הוראות הגעה") else t.label,
                        fontSize = 12.sp, color = tint, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun MvTabGlyph(tab: Tab, tint: Color) {
    Canvas(Modifier.size(width = 30.dp, height = 22.dp)) {
        val w = size.width; val h = size.height; val sw = h * .09f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(tint, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), sw, StrokeCap.Round)
        when (tab) {
            // •→● : where you are, an arrow, where you're going.
            Tab.Directions -> {
                val l = mirrorX(.14f); val r = mirrorX(.86f)
                drawCircle(tint, h * .13f, Offset(w * l, h * .5f), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                drawCircle(tint, h * .17f, Offset(w * r, h * .5f))
                line(mirrorX(.28f), .5f, mirrorX(.62f), .5f)
                line(mirrorX(.62f), .5f, mirrorX(.52f), .36f); line(mirrorX(.62f), .5f, mirrorX(.52f), .64f)
            }
            Tab.Stations -> {
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * .5f, h * .96f)
                    cubicTo(w * .36f, h * .70f, w * .30f, h * .55f, w * .30f, h * .40f)
                    cubicTo(w * .30f, h * .16f, w * .40f, h * .04f, w * .5f, h * .04f)
                    cubicTo(w * .60f, h * .04f, w * .70f, h * .16f, w * .70f, h * .40f)
                    cubicTo(w * .70f, h * .55f, w * .64f, h * .70f, w * .5f, h * .96f)
                    close()
                }
                drawPath(p, tint, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                drawCircle(tint, h * .09f, Offset(w * .5f, h * .38f))
            }
            // o-o-o
            Tab.Lines -> {
                for (x in listOf(.16f, .5f, .84f)) drawCircle(tint, h * .14f, Offset(w * x, h * .5f), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                line(.16f + .14f * h / w, .5f, .5f - .14f * h / w, .5f)
                line(.5f + .14f * h / w, .5f, .84f - .14f * h / w, .5f)
            }
            // A bus front with Moovit's live arcs beside it.
            Tab.Live -> {
                val bw = w * .46f; val bx = if (T.rtl) w * .16f else w * .38f
                drawRoundRect(tint, Offset(bx, h * .08f), androidx.compose.ui.geometry.Size(bw, h * .72f),
                    androidx.compose.ui.geometry.CornerRadius(h * .14f), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                line((bx / w) + .02f, .44f, (bx + bw) / w - .02f, .44f)
                drawCircle(tint, h * .06f, Offset(bx + bw * .25f, h * .62f))
                drawCircle(tint, h * .06f, Offset(bx + bw * .75f, h * .62f))
                line((bx / w) + .07f, .82f, (bx / w) + .07f, .94f); line((bx + bw) / w - .07f, .82f, (bx + bw) / w - .07f, .94f)
                for (r in listOf(.20f, .34f)) drawArc(
                    tint, if (T.rtl) -40f else 140f, 80f, false,
                    topLeft = Offset(w * mirrorX(.30f) - h * r, h * .44f - h * r), size = androidx.compose.ui.geometry.Size(h * r * 2, h * r * 2),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = StrokeCap.Round),
                )
            }
        }
    }
}

@Composable
private fun TabGlyph(tab: Tab, tint: Color) {
    Canvas(Modifier.size(18.dp)) {
        val w = size.width; val h = size.height; val sw = w * 0.09f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(tint, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), sw, StrokeCap.Round)
        when (tab) {
            Tab.Directions -> {
                line(.10f, .45f, .50f, .12f); line(.50f, .12f, .90f, .45f)
                line(.23f, .40f, .23f, .86f); line(.23f, .86f, .77f, .86f)
                line(.77f, .86f, .77f, .40f); line(.43f, .86f, .43f, .62f)
                line(.43f, .62f, .59f, .62f); line(.59f, .62f, .59f, .86f)
            }
            Tab.Stations -> {
                drawCircle(tint, w * .20f, Offset(w * .50f, h * .34f), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                line(.50f, .54f, .50f, .86f); line(.32f, .86f, .68f, .86f)
            }
            Tab.Lines -> listOf(.22f, .50f, .78f).forEachIndexed { i, y ->
                drawCircle(tint, w * .085f, Offset(w * .18f, h * y))
                line(.34f, y, if (i == 1) .86f else .70f, y)
            }
            Tab.Live -> {
                drawCircle(tint, w * .14f, Offset(w * .5f, h * .5f))
                drawCircle(tint, w * .30f, Offset(w * .5f, h * .5f), style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                drawCircle(tint, w * .46f, Offset(w * .5f, h * .5f), style = androidx.compose.ui.graphics.drawscope.Stroke(sw * .7f))
            }
        }
    }
}

fun hasLocationPermission(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

fun hasPreciseLocation(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

fun lastKnownLocation(ctx: Context): Pair<Double, Double>? = lastKnown(ctx)?.let { it.latitude to it.longitude }

private fun lastKnown(ctx: Context): Location? {
    if (!hasLocationPermission(ctx)) return null
    return try {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .asSequence()
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
    } catch (e: SecurityException) { null }
}

private fun freshLastKnown(ctx: Context, maxAgeMs: Long): Pair<Double, Double>? = try {
    val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
        .filter { System.currentTimeMillis() - it.time <= maxAgeMs }
        .maxByOrNull { it.time }?.let { it.latitude to it.longitude }
} catch (e: SecurityException) { null }

fun requestLocationOnce(ctx: Context, onResult: (Pair<Double, Double>) -> Unit) {
    // Kav Beta with Google as the main source: ask Google first, Kav's own if Google has nothing.
    if (DualGps.enabled && DualGps.main == DualGps.Source.GOOGLE) {
        GoogleGps.once(ctx) { l ->
            if (l != null) { Beta.fix(l, "google"); onResult(l.latitude to l.longitude) }
            else requestKavLocationOnce(ctx, onResult)
        }
        return
    }
    requestKavLocationOnce(ctx, onResult)
}

private fun requestKavLocationOnce(ctx: Context, onResult: (Pair<Double, Double>) -> Unit) {
    if (!hasLocationPermission(ctx)) return
    // Only a recent last-known position is worth showing while the fresh fix comes in.
    freshLastKnown(ctx, 120_000L)?.let(onResult)
    val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
    if (providers.isEmpty()) return

    var done = false
    var listener: LocationListener? = null
    fun stop() {
        if (done) return
        done = true
        listener?.let { runCatching { lm.removeUpdates(it) } }
    }
    listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (done) return
            stop()
            onResult(location.latitude to location.longitude)
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("required below API 30")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }
    try {
        providers.forEach { lm.requestLocationUpdates(it, 0L, 0f, listener, Looper.getMainLooper()) }
    } catch (e: SecurityException) { stop(); return }
    Handler(Looper.getMainLooper()).postDelayed({ stop() }, 25_000)
}

fun trackLocation(ctx: Context, onFix: (Location) -> Unit): () -> Unit {
    // Kav Beta `dual_gps`: Kav's own and Google's side by side, the chosen one driving the app.
    if (DualGps.enabled) {
        val stopKav = trackKavLocation(ctx) { DualGps.got(DualGps.Source.KAV, it, onFix) }
        val stopGoogle = GoogleGps.track(ctx) { DualGps.got(DualGps.Source.GOOGLE, it, onFix) }
        return { stopKav(); stopGoogle() }
    }
    return trackKavLocation(ctx) { Beta.fix(it, "kav"); onFix(it) }
}

/** Kav's own location: Android's GPS and network providers. */
fun trackKavLocation(ctx: Context, onFix: (Location) -> Unit): () -> Unit {
    if (!hasLocationPermission(ctx)) return {}
    val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return {}
    val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) { onFix(location) }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("required below API 30")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }
    val wanted = listOf(LocationManager.GPS_PROVIDER to 1000L, LocationManager.NETWORK_PROVIDER to 4000L)
    var any = false
    for ((provider, interval) in wanted) {
        if (!runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) continue
        try {
            lm.requestLocationUpdates(provider, interval, 2f, listener, Looper.getMainLooper())
            any = true
        } catch (e: SecurityException) {}
    }
    if (!any) return {}
    // Keeps its own time: hours old, it once counted as where you are now.
    lastKnown(ctx)?.let { onFix(Location(it).apply { provider = "cached"; speed = 0f }) }
    return { runCatching { lm.removeUpdates(listener) } }
}

fun trackHeading(ctx: Context, onHeading: (Float) -> Unit): () -> Unit {
    val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return {}
    val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return {}
    val rotation = FloatArray(9); val remapped = FloatArray(9); val orientation = FloatArray(3)
    var smoothed: Float? = null
    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(rotation, event.values)
            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ctx.display?.rotation
                else @Suppress("DEPRECATION") (ctx.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)?.defaultDisplay?.rotation
            val (ax, ay) = when (display) {
                Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
            }
            SensorManager.remapCoordinateSystem(rotation, ax, ay, remapped)
            SensorManager.getOrientation(remapped, orientation)
            val raw = ((Math.toDegrees(orientation[0].toDouble()) + 360.0) % 360.0).toFloat()
            val previous = smoothed
            val next = if (previous == null) raw else {
                var delta = raw - previous
                if (delta > 180f) delta -= 360f
                if (delta < -180f) delta += 360f
                ((previous + delta * 0.25f) + 360f) % 360f
            }
            smoothed = next
            onHeading(next)
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
    return { sm.unregisterListener(listener) }
}

fun hasNetwork(ctx: Context): Boolean = try {
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
    val n = cm.activeNetwork
    val caps = n?.let { cm.getNetworkCapabilities(it) }
    caps != null &&
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
} catch (e: Exception) { false }

object Prefs {
    private const val FILE = "kav"

    private fun store(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private const val RECENTS = "recents"
    private const val MAX_RECENTS = 8

    fun recents(ctx: Context): List<Moovit.Place> = try {
        val raw = store(ctx).getString(RECENTS, "[]")
        val arr = org.json.JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            place(o)
        }
    } catch (e: Exception) { emptyList() }

    fun remember(ctx: Context, p: Moovit.Place) {
        val kept = (listOf(p) + recents(ctx))
            .distinctBy { "%.5f,%.5f".format(it.lat, it.lon) }
            .take(MAX_RECENTS)
        val arr = org.json.JSONArray()
        for (r in kept) arr.put(json(r))
        store(ctx).edit().putString(RECENTS, arr.toString()).apply()
    }

    private const val TRIPS = "trips"
    private const val MAX_TRIPS = 6

    private fun place(o: org.json.JSONObject) = Moovit.Place(
        o.optString("n"), o.optString("d"), o.optDouble("lat"), o.optDouble("lon"),
        o.optInt("t", 5), o.optInt("m", -1),
    )

    private fun json(p: Moovit.Place): org.json.JSONObject = org.json.JSONObject()
        .put("n", p.name).put("d", p.detail).put("lat", p.lat).put("lon", p.lon)
        .put("t", p.type).put("m", p.meters)

    fun trips(ctx: Context): List<RecentTrip> = try {
        val raw = store(ctx).getString(TRIPS, "[]")
        val arr = org.json.JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val to = o.optJSONObject("to") ?: return@mapNotNull null
            val lines = o.optJSONArray("lines")
            RecentTrip(
                o.optJSONObject("from")?.let { place(it) }, place(to), o.optLong("at"),
                lines = (0 until (lines?.length() ?: 0)).map { j -> lines!!.optInt(j) },
                group = o.optInt("group", -1),
            )
        }
    } catch (e: Exception) { emptyList() }

    private fun tripKey(t: RecentTrip) =
        "%.4f,%.4f>%.4f,%.4f".format(t.from?.lat ?: 0.0, t.from?.lon ?: 0.0, t.to.lat, t.to.lon)

    private fun saveTrips(ctx: Context, trips: List<RecentTrip>) {
        val arr = org.json.JSONArray()
        for (t in trips) {
            arr.put(
                org.json.JSONObject()
                    .put("from", t.from?.let { json(it) }).put("to", json(t.to)).put("at", t.at)
                    .put("lines", org.json.JSONArray(t.lines)).put("group", t.group),
            )
        }
        store(ctx).edit().putString(TRIPS, arr.toString()).apply()
    }

    fun rememberTrip(
        ctx: Context,
        from: Moovit.Place?,
        to: Moovit.Place,
        at: Long,
        trip: Moovit.Itinerary? = null,
    ) {
        val fresh = RecentTrip(
            from, to, at,
            lines = trip?.rides?.map { it.lineId } ?: emptyList(),
            group = trip?.group ?: -1,
        )
        saveTrips(ctx, (listOf(fresh) + trips(ctx)).distinctBy(::tripKey).take(MAX_TRIPS))
    }

    fun noteTripRoute(ctx: Context, from: Moovit.Place?, to: Moovit.Place, trip: Moovit.Itinerary) {
        val want = tripKey(RecentTrip(from, to, 0L))
        val trips = trips(ctx)
        if (trips.none { tripKey(it) == want }) return
        saveTrips(
            ctx,
            trips.map {
                if (tripKey(it) != want) it
                else it.copy(lines = trip.rides.map { r -> r.lineId }, group = trip.group)
            },
        )
    }

    fun clearRecents(ctx: Context) = store(ctx).edit().remove(RECENTS).apply()

    private const val RECENT_LINES = "recentLines"
    private const val MAX_RECENT_LINES = 8

    fun recentLines(ctx: Context): List<String> = try {
        val arr = org.json.JSONArray(store(ctx).getString(RECENT_LINES, "[]"))
        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
    } catch (e: Exception) { emptyList() }

    fun rememberLine(ctx: Context, key: String) {
        val kept = (listOf(key) + recentLines(ctx)).distinct().take(MAX_RECENT_LINES)
        store(ctx).edit().putString(RECENT_LINES, org.json.JSONArray(kept).toString()).apply()
    }

    /** Beta channel: updates come from beta builds, and in a beta build the experiments and log run. */
    fun betaChannel(ctx: Context): Boolean = store(ctx).getBoolean("betaChannel", false)
    fun setBetaChannel(ctx: Context, on: Boolean) = store(ctx).edit().putBoolean("betaChannel", on).apply()

    fun accent(ctx: Context): Int {
        val a = store(ctx).getInt("accent", android.graphics.Color.rgb(0x9A, 0xBE, 0xFF))
        // The Moovit pack used to bring an orange accent; it now brings Moovit's action blue.
        return if (a == 0xFFF27B35.toInt() && pack(ctx) == Pack.MOOVIT) Pack.MOOVIT.accent.toArgb() else a
    }
    fun setAccent(ctx: Context, argb: Int) = store(ctx).edit().putInt("accent", argb).apply()

    fun lang(ctx: Context): Lang =
        Lang.entries.firstOrNull { it.code == store(ctx).getString("lang", null) } ?: Lang.EN
    fun setLang(ctx: Context, lang: Lang) = store(ctx).edit().putString("lang", lang.code).apply()

    /** The two get-off alerts (Settings → Notifications). */
    fun alertNext(ctx: Context): Boolean = store(ctx).getBoolean("alertNext", true)
    fun setAlertNext(ctx: Context, on: Boolean) = store(ctx).edit().putBoolean("alertNext", on).apply()
    fun alertHere(ctx: Context): Boolean = store(ctx).getBoolean("alertHere", true)
    fun setAlertHere(ctx: Context, on: Boolean) = store(ctx).edit().putBoolean("alertHere", on).apply()

    fun showCo2(ctx: Context): Boolean = store(ctx).getBoolean("showCo2", false)
    fun setShowCo2(ctx: Context, on: Boolean) = store(ctx).edit().putBoolean("showCo2", on).apply()

    private val looks = Look.entries.map { it.name.lowercase() }

    fun look(ctx: Context): Look =
        Look.entries.firstOrNull { it.name.lowercase() == store(ctx).getString("look", null) } ?: Look.OLED
    fun setLook(ctx: Context, look: Look) = store(ctx).edit().putString("look", look.name.lowercase()).apply()

    fun pack(ctx: Context): Pack = Pack.entries.firstOrNull { it.name == store(ctx).getString("pack", null) } ?: Pack.KAV
    fun setPack(ctx: Context, p: Pack) = store(ctx).edit().putString("pack", p.name).apply()

    // Liquid glass belongs to Kav's own pack; Google and Moovit looks are flat.
    fun liquidGlass(ctx: Context): Boolean =
        liquidGlassReady && pack(ctx) == Pack.KAV && store(ctx).getBoolean("liquidGlass", true)
    fun setLiquidGlass(ctx: Context, on: Boolean) = store(ctx).edit().putBoolean("liquidGlass", on).apply()

    /** User's own Google Places key. Lives only on this phone: not in backups, the repo or the APK. */
    fun placesKey(ctx: Context): String? = store(ctx).getString("placesKey", null)?.takeIf { it.isNotBlank() }
    fun setPlacesKey(ctx: Context, key: String?) {
        store(ctx).edit().apply { if (key.isNullOrBlank()) remove("placesKey") else putString("placesKey", key.trim()) }.apply()
    }

    /** Businesses in search through Kav's shared Google relay, when there's no key of your own. On by default. */
    fun sharedPlaces(ctx: Context): Boolean = store(ctx).getBoolean("sharedPlaces", true)
    fun setSharedPlaces(ctx: Context, on: Boolean) = store(ctx).edit().putBoolean("sharedPlaces", on).apply()

    /** A random id for this install, sent to the shared relay so it can cap use per phone. Nothing else in it. */
    fun installId(ctx: Context): String = store(ctx).getString("installId", null) ?: java.util.UUID.randomUUID().toString()
        .also { store(ctx).edit().putString("installId", it).apply() }

    fun autoUpdate(ctx: Context): Boolean = store(ctx).getBoolean("autoUpdate", true)
    fun setAutoUpdate(ctx: Context, on: Boolean) = store(ctx).edit().putBoolean("autoUpdate", on).apply()
    fun lastUpdateCheck(ctx: Context): Long = store(ctx).getLong("lastUpdateCheck", 0L)
    fun setLastUpdateCheck(ctx: Context, t: Long) = store(ctx).edit().putLong("lastUpdateCheck", t).apply()
    fun pendingUpdate(ctx: Context): String? = store(ctx).getString("pendingUpdate", null)
    fun setPendingUpdate(ctx: Context, v: String?) = store(ctx).edit().putString("pendingUpdate", v).apply()

    fun privateSearch(ctx: Context): Boolean = store(ctx).getBoolean("privateSearch", true)
    fun setPrivateSearch(ctx: Context, on: Boolean) = store(ctx).edit().putBoolean("privateSearch", on).apply()

    fun onboarded(ctx: Context): Boolean = store(ctx).getBoolean("onboarded", false)
    fun setOnboarded(ctx: Context) = store(ctx).edit().putBoolean("onboarded", true).putBoolean("pickSupport", true).apply()

    fun pickLook(ctx: Context): Boolean = store(ctx).getBoolean("pickLook", false)
    fun lookPicked(ctx: Context) {
        val e = store(ctx).edit().remove("pickLook").putString("look", K.look.name.lowercase())
        if (liquidGlassReady) e.putBoolean("liquidGlass", K.liquid)
        e.apply()
    }

    fun pickSupport(ctx: Context): Boolean = store(ctx).getBoolean("pickSupport", false)
    fun supportShown(ctx: Context) = store(ctx).edit().remove("pickSupport").apply()

    // Runs once, the first time 2.0 opens on an install that had an older version.
    fun upgrade(ctx: Context) {
        val s = store(ctx)
        if (s.getInt("prefsVersion", 0) >= 2) return
        val e = s.edit()
        s.getStringSet("filtersOff", null)?.let { off ->
            val cable = if ("CARMELIT" in off && "RAKAVLIT" in off) setOf("CARMELIT_RAKAVLIT") else emptySet()
            e.putStringSet("filtersOff", off - setOf("CARMELIT", "RAKAVLIT", "SHARE_TAXI") + cable)
        }
        if (s.getBoolean("onboarded", false)) {
            e.putBoolean("privateSearch", true).putBoolean("pickLook", true).putBoolean("pickSupport", true)
        }
        e.putInt("prefsVersion", 2).apply()
        java.io.File(ctx.filesDir, "moovit-stops.bin").delete()
    }

    // Fresh installs start with taxi and shared mobility hidden.
    private val defaultOff = setOf(ResultFilter.TAXI.name, ResultFilter.SHARED.name)

    fun filters(ctx: Context): Set<ResultFilter> {
        val off = store(ctx).getStringSet("filtersOff", null) ?: defaultOff
        return ResultFilter.entries.filter { it.name !in off }.toSet()
    }
    fun setFilter(ctx: Context, f: ResultFilter, on: Boolean) {
        val off = (store(ctx).getStringSet("filtersOff", null) ?: defaultOff).toMutableSet()
        if (on) off.remove(f.name) else off.add(f.name)
        store(ctx).edit().putStringSet("filtersOff", off).apply()
    }

    private val oldFilters = setOf(
        ResultFilter.BUS, ResultFilter.TRAIN, ResultFilter.LIGHT_RAIL, ResultFilter.TAXI, ResultFilter.BIKE, ResultFilter.WALK,
    )

    fun backupJson(ctx: Context): org.json.JSONObject {
        val s = store(ctx)
        fun arr(key: String) =
            runCatching { org.json.JSONArray(s.getString(key, "[]")) }.getOrElse { org.json.JSONArray() }
        val on = filters(ctx)
        // 1.5 reads filtersOff, where Carmelit and Rakavlit are apart and share taxis have their own switch.
        val off = ResultFilter.entries.filter { it !in on }.map { it.name } +
            (if (ResultFilter.CARMELIT_RAKAVLIT in on) emptyList() else listOf("CARMELIT", "RAKAVLIT")) +
            (if (ResultFilter.BUS in on) emptyList() else listOf("SHARE_TAXI"))
        return org.json.JSONObject()
            .put("favourites", arr("favourites"))
            .put("trips", arr("trips"))
            .put("recents", arr("recents"))
            .put("recentLines", arr(RECENT_LINES))
            .put("lang", lang(ctx).code)
            .put("accent", accent(ctx))
            .put("look", look(ctx).name.lowercase())
            .put("liquidGlass", s.getBoolean("liquidGlass", true))
            .put("privateSearch", privateSearch(ctx))
            .put("filters", org.json.JSONObject().apply { ResultFilter.entries.forEach { put(it.name, it in on) } })
            .put("filtersOff", org.json.JSONArray(off))
            .put("showCo2", showCo2(ctx))
    }

    // Only what the file holds is restored, so settings an older backup lacks stay as they are.
    fun restoreBackup(ctx: Context, o: org.json.JSONObject) {
        val on = filters(ctx)
        val e = store(ctx).edit()
        for (key in listOf("favourites", "trips", "recents", RECENT_LINES)) {
            o.optJSONArray(key)?.let { e.putString(key, it.toString()) }
        }
        if (o.has("lang")) e.putString("lang", o.optString("lang"))
        if (o.has("accent")) e.putInt("accent", o.optInt("accent"))
        o.optString("look").takeIf { it in looks }?.let { e.putString("look", it) }
        if (o.has("liquidGlass")) e.putBoolean("liquidGlass", o.optBoolean("liquidGlass"))
        if (o.has("privateSearch")) e.putBoolean("privateSearch", o.optBoolean("privateSearch"))
        if (o.has("showCo2")) e.putBoolean("showCo2", o.optBoolean("showCo2"))
        val chosen = o.optJSONObject("filters")
        val oldOff = o.optJSONArray("filtersOff")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
        val off = ResultFilter.entries.filter { f ->
            when {
                chosen != null && chosen.has(f.name) -> !chosen.optBoolean(f.name)
                chosen == null && oldOff != null && f in oldFilters -> f.name in oldOff
                else -> f !in on
            }
        }
        e.putStringSet("filtersOff", off.map { it.name }.toSet())
        e.apply()
    }

    fun reroute(ctx: Context): Boolean = store(ctx).getBoolean("reroute", false)
    /** Smart reroute's "also consider" places, as plain places (not tied to saved places). */
    fun rerouteAltPlaces(ctx: Context, key: String): List<Moovit.Place> {
        val raw = store(ctx).getString("rerouteAltPlaces_$key", null)
        if (raw == null) {
            // Earlier builds kept saved-place ids: carry those over once, as plain places.
            val oldKey = if (key == "general") "rerouteAlts" else "rerouteAlts_" + key.removePrefix("fav_")
            val ids = store(ctx).getStringSet(oldKey, null) ?: return emptyList()
            val moved = favourites(ctx).filter { it.id in ids }.mapNotNull { f -> f.place?.let { Moovit.Place(f.name, it.detail, it.lat, it.lon) } }
            setRerouteAltPlaces(ctx, key, moved)
            store(ctx).edit().remove(oldKey).apply()
            return moved
        }
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Moovit.Place(o.getString("n"), o.optString("d"), o.getDouble("la"), o.getDouble("lo"))
            }
        }.getOrDefault(emptyList())
    }
    fun setRerouteAltPlaces(ctx: Context, key: String, list: List<Moovit.Place>) {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(org.json.JSONObject().put("n", it.name).put("d", it.detail).put("la", it.lat).put("lo", it.lon)) }
        store(ctx).edit().putString("rerouteAltPlaces_$key", arr.toString()).apply()
    }
    fun setReroute(ctx: Context, on: Boolean) { store(ctx).edit().putBoolean("reroute", on).apply() }

    fun favourites(ctx: Context): List<Favourite> = try {
        val arr = org.json.JSONArray(store(ctx).getString("favourites", "[]"))
        val saved = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Favourite(
                o.optString("id"), o.optString("name"), o.optString("icon"),
                o.optJSONObject("place")?.let { place(it) },
            )
        }
        if (saved.any { it.id == Favourite.HOME }) saved else listOf(Favourite.home()) + saved
    } catch (e: Exception) { listOf(Favourite.home()) }

    fun saveFavourites(ctx: Context, list: List<Favourite>) {
        val arr = org.json.JSONArray()
        for (f in list) {
            arr.put(
                org.json.JSONObject().put("id", f.id).put("name", f.name).put("icon", f.icon)
                    .put("place", f.place?.let { json(it) }),
            )
        }
        store(ctx).edit().putString("favourites", arr.toString()).apply()
        PlacesWidget.refresh(ctx)
        LiveWidgets.refreshAll(ctx)
    }
}
