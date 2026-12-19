package com.dbd.cinehome

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.PendingIntent
import android.app.usage.UsageStatsManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.Log
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import palettes.TonalPalette
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.regex.Pattern

/**
 * Material 3 Expressive Android TV home screen with Jellyfin "Weiterschauen" (Continue Watching),
 * live Now Playing with wavy progress, dynamic Material You colors from the focused app or film,
 * a floating tonal dock, and an Apps grid. Pure Android Views for locked 60 fps performance.
 */
class MainActivity : Activity() {

    companion object {
        private const val SIDE = 48
        private const val DOCK_PAD = 6
        private const val SCROLL_PAD = 12
        private const val GAP = 10
        private const val RING = Focus.RING
        private const val APP_MARGIN = 9
        private const val DOCK_SIZE = 6
        private const val MAX_PINNED_DOCK = 8
        private const val CONTINUE_LIMIT = 2
        private const val REMEMBER_MS = 6 * 3_600_000L
        private const val RESUME_CHECK_MS = 1500L
        /** Palette cross-fade: short enough to feel instant, long enough to avoid a hard cut. */
        private const val RETINT_MS = 110L
        /** Backdrop art only loads once focus has rested this long on a Jellyfin item. */
        private const val BACKDROP_DEBOUNCE_MS = 250L
        /** Prepared full-screen backdrops kept in memory: one per Jellyfin row item (2 + 10). */
        private const val BACKDROP_CACHE = 12
        /** Preload starts this long after the rows rendered, so boot and first frames stay smooth. */
        private const val PRELOAD_DELAY_MS = 1500L
        private const val TAG = "CineHome"
        /** Backdrop cross-fade and cookie-shape fade back in when art leaves. */
        private const val BACKDROP_MS = 350L
        /** The cookie shape hides fast when focus lands on a Jellyfin tile. */
        private const val SHAPE_HIDE_MS = 120L
        private const val SHAPE_ALPHA = 0.55f
        /** Jellyfin's brand colour, used while either Jellyfin row is focused. */
        private const val JELLYFIN_SEED = 0xFF00A4DC.toInt()
        /** Distinct seed for the dark, wash-free palette shown while backdrop art loads. */
        private const val JELLYFIN_CALM_SEED = JELLYFIN_SEED xor 0x101010
        private const val YOUTUBE = "com.google.android.youtube.tv"

        private val NOT_IN_DOCK = setOf(
            "com.android.tv.settings",
            "com.google.android.apps.tv.launcherx",
            "com.google.android.tungsten.setupwraith",
            "com.google.android.katniss",
            "com.android.vending",
            "com.android.systemui",
        )

        private val YOUTUBE_URL_ID =
            Pattern.compile("(?:[?&]v=|youtu\\.be/|/embed/|/v/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])")
        private val YOUTUBE_BARE_ID =
            Pattern.compile("(?<![A-Za-z0-9_-])(?=[a-z]*[A-Z0-9_-])([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])")
    }

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var pm: PackageManager
    private lateinit var prefs: Prefs
    private lateinit var config: AppConfig

    private val seedCache = ConcurrentHashMap<String, Int>()
    private val paletteCache = ConcurrentHashMap<Int, MaterialPalette>()
    private val fonts = HashMap<Int, Typeface>()
    private val clockFonts = HashMap<Int, Typeface>()

    private var palette: MaterialPalette = MaterialPalette.of(MaterialPalette.DEFAULT_SEED)
    private val jellyfinPalette: MaterialPalette by lazy { MaterialPalette.of(JELLYFIN_SEED) }
    private val jellyfinCalmPalette: MaterialPalette by lazy {
        MaterialPalette.calmOf(jellyfinPalette, JELLYFIN_CALM_SEED)
    }

    // Core UI views
    private lateinit var root: FrameLayout
    private lateinit var mainContent: ViewGroup
    private lateinit var aurora: AuroraBackground
    private lateinit var cookie: CookieDrawable
    private lateinit var shape: ImageView
    private lateinit var dockShape: GradientDrawable
    private lateinit var homePage: View
    private lateinit var appsPage: ScrollView
    private lateinit var appsGrid: GridLayout
    private lateinit var appsTitle: TextView
    private lateinit var dock: LinearLayout
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var nav: ButtonGroup

    // Continue Watching ("Weiterschauen") in the middle-left blue-box region
    private lateinit var continueSection: LinearLayout
    private lateinit var continueTitle: TextView
    private lateinit var continueRow: LinearLayout
    private val continueProgressFills = mutableListOf<GradientDrawable>()
    private var continueItems: List<MediaItem> = emptyList()
    private var jellyfinJob: Job? = null
    private var jellyfinRetries = 0
    /** True once the saved rows have been offered for this server/user. */
    private var cacheLoaded = false
    /** "<server>|<userId>" the currently displayed rows belong to. */
    private var rowsIdentity: String? = null
    /** The right-most focusable of the Weiterschauen row, linked to the Now Playing card. */
    private var lastContinueFocusView: View? = null

    // "Zuletzt hinzugefügt": ten Jellyfin posters below the middle zone
    private lateinit var recentSection: LinearLayout
    private lateinit var recentTitle: TextView
    private lateinit var recentFocusedTitle: TextView
    private lateinit var recentRow: LinearLayout
    private var recentItems: List<MediaItem> = emptyList()

    // Modal overlay for Settings / Jellyfin Quick Connect / App Options
    private var overlayView: View? = null
    private var returnFocusView: View? = null
    private var qcJob: Job? = null

    // Live dock reorder mode (entered via long-press -> "Move in dock")
    private var movingDockPkg: String? = null
    private var consumeNextOkUp = false
    private val dockCards = HashMap<String, View>()
    private val dockCaptions = HashMap<String, TextView>()
    private val dockLabels = HashMap<String, CharSequence>()
    private val dockHolders = HashMap<String, ViewGroup>()
    private val dockCaptionRows = HashMap<String, View>()
    private val dockCaptionLps = HashMap<String, LinearLayout.LayoutParams>()

    // The Material shape is static: it only morphs while the palette changes, so an idle home
    // screen invalidates nothing (no 60 fps redraw).

    private val prebuildApps = Runnable {
        if (!showingApps) fillApps()
    }

    // Focus settle debounce so rapid D-pad movement never stutters
    private var pendingKey: String? = null
    private var pendingArt: Drawable? = null
    private var pendingBmp: Bitmap? = null
    private val settle = Runnable {
        applyFocus(pendingKey, pendingArt, pendingBmp)
    }

    // Softened backdrop art for the focused Jellyfin item ("media:" / "recent:" keys)
    private val backdropCache = LruCache<String, Bitmap>(BACKDROP_CACHE)
    private var backdropJob: Job? = null
    private var backdropShownKey: String? = null
    private var pendingBackdropKey: String? = null
    private val backdropSettle = Runnable { loadBackdrop(pendingBackdropKey) }

    // Sequential low-priority preload of every row item's backdrop so each focus is instant.
    // One dedicated thread at minimum priority keeps the focus path (Dispatchers.Default/IO)
    // and the UI thread out of its way.
    private val preloadDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "backdrop-preload").apply { priority = Thread.MIN_PRIORITY }
    }.asCoroutineDispatcher()
    private var preloadJob: Job? = null
    /** Row item ids the current/last preload run was started for. */
    private var preloadIds: List<String> = emptyList()
    private val preloadStart = Runnable { startPreload() }

    // HDMI CEC devices
    private val inputDevices = HashMap<String, Array<String>>()
    private val deviceDots = HashMap<String, View>()
    private val inputCallback = object : TvInputManager.TvInputCallback() {
        override fun onInputStateChanged(inputId: String, state: Int) = showDeviceState(inputId, state)
        override fun onInputAdded(inputId: String) = refreshDockSoon()
        override fun onInputRemoved(inputId: String) = refreshDockSoon()
        override fun onInputUpdated(inputId: String) = refreshDockSoon()
        override fun onTvInputInfoUpdated(info: TvInputInfo) = refreshDockSoon()
    }
    private val refreshDockRunnable = Runnable { if (foreground) fillDock() }

    private fun refreshDockSoon() {
        handler.removeCallbacks(refreshDockRunnable)
        handler.postDelayed(refreshDockRunnable, 500)
    }

    // Now Playing (MediaSessionManager + MediaListener)
    private var sessions: MediaSessionManager? = null
    private var mediaListener: ComponentName? = null
    private var playing: MediaController? = null
    private lateinit var nowCard: LinearLayout
    private lateinit var nowArt: ImageView
    private lateinit var nowLabel: TextView
    private lateinit var nowTitle: TextView
    private lateinit var nowArtist: TextView
    private lateinit var nowProgress: WavyProgress
    private lateinit var nowButton: ImageView
    private lateinit var nowPrev: ImageView
    private lateinit var nowNext: ImageView
    private lateinit var nowShape: GradientDrawable
    private lateinit var nowButtonShape: GradientDrawable
    private lateinit var nowPrevShape: GradientDrawable
    private lateinit var nowNextShape: GradientDrawable

    private var listening = false
    private var foreground = false
    private var liveMeta: MediaMetadata? = null
    private var liveState: PlaybackState? = null
    private var lastTitle: CharSequence? = null
    private var lastArtist: CharSequence? = null
    private var lastArt: Bitmap? = null
    private var lastArtUri: String? = null
    private var resolvedArt: Bitmap? = null
    private var resolvedArtUri: String? = null
    private var shownArt: Bitmap? = null
    private var lastPkg: String? = null
    private var lastItem: String? = null
    private var lastMediaId: String? = null
    private var lastMediaUri: String? = null
    private var lastSessionActivity: PendingIntent? = null
    private var lastState = 0
    private var lastSpeed = 0f
    private var lastPosition = 0L
    private var lastUpdateTime = 0L
    private var lastDuration = 0L
    private var lastSeenAt = 0L
    private var wasActive = false
    private var showingRemembered = false
    private var sessionPlayFailed = false
    private var pendingResume: MediaResume? = null

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            liveMeta = metadata
            showNowPlaying()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            liveState = state
            showNowPlaying()
        }

        override fun onSessionDestroyed() {
            pickSession()
        }
    }
    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { pickSession() }

    private val expire = Runnable {
        forget()
        if (foreground) showNowPlaying()
    }
    private val checkResumed = Runnable {
        if (!foreground) return@Runnable
        val state = playing?.playbackState
        if (state != null && (state.state == PlaybackState.STATE_PLAYING || state.state == PlaybackState.STATE_BUFFERING)) {
            return@Runnable
        }
        sessionPlayFailed = true
        resumeRemembered()
    }

    private var showingApps = false
    private var appsKey = ""
    private var dockKey = ""
    private var colorAnimator: ValueAnimator? = null
    private var shapeAnimator: ValueAnimator? = null
    private var focusedCardView: View? = null
    private var focusedCardRing: GradientDrawable? = null
    /** The "now:" key whose cover colour is currently tinting the background. */
    private var tintedItem: String? = null
    private var tintRetries = 0

    private var activeLoader: View? = null
    private var loaderAnim: ValueAnimator? = null
    private var pendingLoader: Runnable? = null

    // Clock & Date formatters (cached)
    private var clockFormatter: SimpleDateFormat? = null
    private var dateFormatter: SimpleDateFormat? = null

    private val tick = object : Runnable {
        override fun run() {
            val now = Date()
            val cf = clockFormatter ?: SimpleDateFormat(
                DateFormat.getBestDateTimePattern(
                    Locale.getDefault(),
                    if (DateFormat.is24HourFormat(this@MainActivity)) "Hm" else "hm",
                ),
                Locale.getDefault(),
            ).also { clockFormatter = it }
            val df = dateFormatter ?: SimpleDateFormat(
                DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEE d. MMMM"),
                Locale.getDefault(),
            ).also { dateFormatter = it }

            val time = cf.format(now)
            if (clock.text.isEmpty()) {
                clock.text = time
                clock.typeface = clockFont(clockWeight())
            } else if (!time.contentEquals(clock.text)) {
                changeClock(time)
            }
            date.text = df.format(now)
            handler.postDelayed(this, 15_000)
        }
    }

    // ---- Lifecycle ----

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pm = packageManager
        prefs = Prefs(this)
        config = ConfigLoader.load(this)
        setContentView(buildRoot())
        // The root view paints the opaque aurora over the whole window; the theme's window
        // background would only add a hidden full-screen clear pass behind it.
        window.setBackgroundDrawable(null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        config = ConfigLoader.load(this)
        dismissOverlay()
        showHome()
        fillDock()
        refreshJellyfin()
    }

    override fun onResume() {
        super.onResume()
        pendingResume?.cancel()
        pendingResume = null
        config = ConfigLoader.load(this)
        clockFormatter = null
        dateFormatter = null
        fillDock()
        if (showingApps) fillApps()
        refreshJellyfin()
        handler.removeCallbacks(tick)
        handler.post(tick)
        handler.removeCallbacks(prebuildApps)
        handler.postDelayed(prebuildApps, 1500)
        foreground = true
        startNowPlaying()
        runCatching {
            getSystemService(android.net.ConnectivityManager::class.java)
                ?.registerDefaultNetworkCallback(networkCallback)
        }
        getSystemService(TvInputManager::class.java)?.let { inputs ->
            runCatching { inputs.registerCallback(inputCallback, handler) }
            for (id in deviceDots.keys) showDeviceState(id, inputs.getInputState(id))
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
        handler.removeCallbacks(prebuildApps)
        colorAnimator?.end()
        shapeAnimator?.end()
        nav.stopAnimations()
        handler.removeCallbacks(settle)
        foreground = false
        movingDockPkg = null
        handler.removeCallbacks(checkResumed)
        getSystemService(TvInputManager::class.java)?.let { inputs ->
            runCatching { inputs.unregisterCallback(inputCallback) }
        }
        runCatching {
            getSystemService(android.net.ConnectivityManager::class.java)
                ?.unregisterNetworkCallback(networkCallback)
        }
        handler.removeCallbacks(jellyfinRetry)
        handler.removeCallbacks(networkRefresh)
        hideLoader()
    }

    override fun onDestroy() {
        pendingResume?.cancel()
        stopNowPlaying()
        handler.removeCallbacks(expire)
        handler.removeCallbacks(checkResumed)
        handler.removeCallbacks(refreshDockRunnable)
        handler.removeCallbacks(preloadStart)
        scope.cancel()
        preloadDispatcher.close()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (consumeNextOkUp && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
            if (event.action == KeyEvent.ACTION_UP) consumeNextOkUp = false
            return true
        }
        val moving = movingDockPkg
        if (moving != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        moveDockApp(moving, -1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        moveDockApp(moving, 1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        consumeNextOkUp = true
                        stopDockReorder()
                        return true
                    }
                    KeyEvent.KEYCODE_BACK -> {
                        stopDockReorder()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> return true
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_BACK,
                    -> return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (movingDockPkg != null) {
            stopDockReorder()
            return
        }
        if (overlayView != null) {
            dismissOverlay()
            return
        }
        if (showingApps) {
            showHome()
            return
        }
        // Launcher root swallows Back.
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (overlayView != null) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                dismissOverlay()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }
        val mapped = config.keys[keyCode]
        if (mapped != null) {
            performKey(mapped)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (showingApps) showHome() else showApps()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun performKey(action: String) {
        when {
            action == "row_up" -> {
                if (showingApps) return
                when {
                    dock.hasFocus() -> firstFocusable(recentRow)?.requestFocus()
                        ?: firstFocusable(continueRow)?.requestFocus()
                        ?: nav.button(0).requestFocus()
                    recentRow.hasFocus() -> firstFocusable(continueRow)?.requestFocus()
                        ?: nav.button(0).requestFocus()
                    continueRow.hasFocus() || nowCard.hasFocus() -> nav.button(0).requestFocus()
                }
            }
            action == "row_down" -> {
                if (showingApps) return
                when {
                    nav.hasFocus() -> firstFocusable(continueRow)?.requestFocus()
                        ?: firstFocusable(recentRow)?.requestFocus()
                        ?: firstFocusable(dock)?.requestFocus()
                    continueRow.hasFocus() || nowCard.hasFocus() ->
                        firstFocusable(recentRow)?.requestFocus() ?: firstFocusable(dock)?.requestFocus()
                    recentRow.hasFocus() -> firstFocusable(dock)?.requestFocus()
                }
            }
            action == "settings" -> openSettingsOverlay()
            action == "tv_settings" -> openTvSettings(this)
            action == "player" || action == "wholphin" -> openPlayer(this)
            action == "none" -> Unit
            action.startsWith("app:") -> launchPackage(this, action.removePrefix("app:"))
        }
    }

    /** The first focusable view inside a row (the rows hold non-focusable wrappers). */
    private fun firstFocusable(root: View): View? {
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                firstFocusable(root.getChildAt(i))?.let { return it }
            }
        }
        return if (root.isFocusable && root.visibility == View.VISIBLE) root else null
    }

    // ---- Layout ----

    private fun buildRoot(): View {
        root = FrameLayout(this)
        aurora = AuroraBackground()
        root.background = aurora

        // One Material 3 Expressive scalloped "cookie" shape on its own hardware GPU layer.
        cookie = CookieDrawable(palette.primaryContainer, 9, 0.08f)
        shape = ImageView(this).apply {
            setImageDrawable(cookie)
            alpha = SHAPE_ALPHA
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        val bigLp = FrameLayout.LayoutParams(dp(560f), dp(560f), Gravity.END or Gravity.TOP).apply {
            setMargins(0, -dp(150f), -dp(120f), 0)
        }
        root.addView(shape, bigLp)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(SIDE.toFloat()), dp(22f), dp(SIDE.toFloat()), dp(16f))
            clipChildren = false
            clipToPadding = false
        }
        mainContent = column
        root.addView(column, match())
        root.post {
            aurora.setColors(
                palette.surfaceBright,
                palette.surface,
                palette.washA,
                palette.washB,
                palette.washC,
            )
            aurora.setCrossfade(1f)
        }

        column.addView(
            buildTopBar(),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        val pages = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        column.addView(
            pages,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        homePage = buildHomePage()
        pages.addView(homePage, match())

        appsPage = buildAppsPage()
        appsPage.visibility = View.GONE
        pages.addView(appsPage, match())

        return root
    }

    private fun buildTopBar(): View {
        val bar = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(4f), dp(6f), dp(4f))
        }

        val whenBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        clock = text("", 40f, palette.onSurface, 300).apply {
            includeFontPadding = false
        }
        whenBox.addView(clock)
        date = text("", 15f, palette.onSurfaceVariant, 500).apply {
            setPadding(dp(2f), dp(2f), 0, 0)
        }
        whenBox.addView(date)
        bar.addView(
            whenBox,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.TOP,
            ),
        )

        nav = ButtonGroup(
            this,
            font(600),
            palette,
            arrayOf(
                getString(R.string.nav_home),
                getString(R.string.nav_apps),
                getString(R.string.nav_settings),
            ),
            intArrayOf(R.drawable.ic_home, R.drawable.ic_apps, R.drawable.ic_settings),
            booleanArrayOf(true, true, false),
        ) { index ->
            when (index) {
                0 -> showHome()
                1 -> showApps()
                2 -> openSettingsOverlay()
            }
        }
        nav.select(0)
        bar.addView(
            nav,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.TOP,
            ),
        )
        return bar
    }

    private fun buildHomePage(): View {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // Middle zone: Left = "Weiterschauen" (blue box), Right = Now Playing pill card.
        // The old giant focused-app title (red box) is removed.
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(4f), 0, dp(6f))
        }

        continueSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = View.INVISIBLE
        }
        continueTitle = text(getString(R.string.row_continue), 15f, palette.onSurfaceVariant, 600).apply {
            setPadding(dp(6f), 0, dp(12f), dp(2f))
        }
        val continueHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        continueHeader.addView(continueTitle)
        continueSection.addView(continueHeader)

        val continueScroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
            setPadding(dp(4f), dp(6f), dp(14f), dp(2f))
        }
        continueRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        continueScroller.addView(continueRow)
        continueSection.addView(
            continueScroller,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        middle.addView(
            continueSection,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        nowCard = buildNowPlaying()
        val nowLp = LinearLayout.LayoutParams(dp(470f), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(20f)
            // Both sit on the bottom of the middle zone; this margin lifts the card past the
            // title and caption lines of the Weiterschauen row so the tile and the card start
            // at the same height.
            bottomMargin = dp(30f)
            gravity = Gravity.BOTTOM
        }
        middle.addView(nowCard, nowLp)

        page.addView(
            middle,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        // Full-width "Zuletzt hinzugefügt" row from Jellyfin: ten posters, no captions, the
        // focused title appears in the header instead.
        recentSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = View.INVISIBLE
            setPadding(0, dp(2f), 0, dp(8f))
        }
        val recentHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        recentTitle = text(getString(R.string.row_recent), 15f, palette.onSurfaceVariant, 600).apply {
            setPadding(dp(6f), 0, dp(12f), dp(2f))
        }
        recentHeader.addView(recentTitle)
        recentFocusedTitle = text("", 13f, palette.onSurface, 560).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            alpha = 0f
        }
        recentHeader.addView(
            recentFocusedTitle,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        recentSection.addView(recentHeader)

        val recentScroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        recentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        recentScroller.addView(recentRow)
        recentSection.addView(
            recentScroller,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        page.addView(
            recentSection,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // Bottom dock: floating rounded tonal container
        val dockFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            dockShape = GradientDrawable().apply {
                cornerRadius = dp(26f).toFloat()
                setColor(withAlpha(palette.container, 0xB3))
            }
            background = dockShape
            setPadding(dp(DOCK_PAD.toFloat()), dp(3f), dp(DOCK_PAD.toFloat()), dp(3f))
        }

        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
            setPadding(dp(SCROLL_PAD.toFloat()), dp(8f), dp(SCROLL_PAD.toFloat()), dp(4f))
        }
        dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        scroller.addView(dock)
        dockFrame.addView(scroller)
        page.addView(
            dockFrame,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )
        return page
    }

    private fun buildAppsPage(): ScrollView {
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
        }
        val appsColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        appsTitle = text(getString(R.string.all_apps), 34f, palette.onSurface, 760).apply {
            setPadding(dp(4f), dp(24f), 0, dp(8f))
        }
        appsColumn.addView(appsTitle)
        appsGrid = GridLayout(this).apply {
            columnCount = 5
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(12f), 0, dp(32f))
        }
        appsColumn.addView(appsGrid)
        scroll.addView(
            appsColumn,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        return scroll
    }

    // ---- Continue Watching ("Weiterschauen") ----

    private fun refreshJellyfin() {
        jellyfinJob?.cancel()
        handler.removeCallbacks(jellyfinRetry)
        if (!prefs.signedIn()) {
            continueItems = emptyList()
            recentItems = emptyList()
            rowsIdentity = null
            cacheLoaded = false
            JellyfinCache.clear(this)
            clearBackdrops()
            onRowsChanged()
            renderContinueConnectButton()
            renderRecentRow()
            return
        }
        val url = prefs.serverUrl ?: return
        val uid = prefs.userId ?: return
        val identity = url.trimEnd('/') + "|" + uid
        if (rowsIdentity != null && rowsIdentity != identity) {
            // Another server or account was signed in: drop the old rows and its caches.
            continueItems = emptyList()
            recentItems = emptyList()
            cacheLoaded = false
            JellyfinCache.clear(this)
            clearBackdrops()
            onRowsChanged()
            renderContinueRow()
            renderRecentRow()
        }
        jellyfinJob = scope.launch {
            // Show the last saved rows first so the home screen is never empty at boot while
            // the network is still coming up. The live fetch below replaces them right after.
            if (!cacheLoaded) {
                val snap = JellyfinCache.load(this@MainActivity, url, uid, prefs.token)
                if (snap != null) {
                    var shown = false
                    if (continueItems.isEmpty() && snap.continueItems.isNotEmpty()) {
                        continueItems = snap.continueItems.take(CONTINUE_LIMIT)
                        renderContinueRow()
                        shown = true
                    }
                    if (recentItems.isEmpty() && snap.recentItems.isNotEmpty()) {
                        recentItems = snap.recentItems
                        renderRecentRow()
                        shown = true
                    }
                    if (shown) onRowsChanged()
                }
                cacheLoaded = true
            }
            val client = JellyfinClient(url, prefs.token, prefs.deviceId)
            val resumeResult = runCatching { client.continueWatching(uid) }
            val nextResult = runCatching { client.nextUp(uid) }
            var changed = false
            // Only replace a row when one of its calls answered; if both fail, the cached row
            // (or the previously rendered one) stays on screen instead of blanking out.
            if (resumeResult.isSuccess || nextResult.isSuccess) {
                val seen = HashSet<String>()
                val merged = buildList {
                    for (item in resumeResult.getOrDefault(emptyList())) if (seen.add(item.id)) add(item)
                    for (item in nextResult.getOrDefault(emptyList())) if (seen.add(item.id)) add(item)
                }.take(CONTINUE_LIMIT)
                if (merged != continueItems || continueRow.childCount == 0) {
                    continueItems = merged
                    renderContinueRow()
                    changed = true
                    onRowsChanged()
                }
            }
            val recentResult = runCatching { client.recentlyAdded(uid) }
            if (recentResult.isSuccess) {
                val recent = recentResult.getOrDefault(emptyList()).take(10)
                if (recent != recentItems || recentRow.childCount == 0) {
                    recentItems = recent
                    renderRecentRow()
                    changed = true
                    onRowsChanged()
                }
            }
            rowsIdentity = identity
            if (changed) {
                JellyfinCache.save(this@MainActivity, url, uid, prefs.token, continueItems, recentItems)
            }
            // At boot the launcher can come up before the network is ready: retry a few
            // times with a growing delay instead of leaving the rows empty until the next resume.
            val failed = resumeResult.isFailure && nextResult.isFailure && recentResult.isFailure
            // Only a successful live answer tells us which backdrops are still in the rows;
            // offline or failed starts keep every stored file.
            if (!failed) pruneBackdrops()
            if (failed && foreground && jellyfinRetries < 5) {
                jellyfinRetries++
                handler.postDelayed(jellyfinRetry, 2_000L * (1 shl (jellyfinRetries - 1)))
            } else if (!failed) {
                jellyfinRetries = 0
            }
        }
    }

    /** Retries the library load when the first attempt happened before the network was up. */
    private val jellyfinRetry = Runnable {
        if (foreground) refreshJellyfin()
    }

    /** Any network becoming available (Wi-Fi, VPN) reloads the library. */
    private val networkRefresh = Runnable {
        if (foreground) refreshJellyfin()
    }

    private val networkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) {
            handler.removeCallbacks(networkRefresh)
            handler.postDelayed(networkRefresh, 1_500L)
        }
    }

    private fun renderRecentRow() {
        recentRow.removeAllViews()
        if (recentItems.isEmpty()) {
            recentSection.visibility = View.INVISIBLE
            return
        }
        recentItems.forEachIndexed { idx, item ->
            val tile = recentTile(item)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            if (idx > 0) lp.marginStart = dp(8f)
            recentRow.addView(tile, lp)
        }
        if (recentSection.visibility != View.VISIBLE) {
            recentSection.alpha = 0f
            recentSection.translationY = dp(10f).toFloat()
            recentSection.visibility = View.VISIBLE
            recentSection.animate().alpha(1f).translationY(0f)
                .setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start()
        }
    }

    /** A minimal Material poster: rounded card, focus ring, slight scale; no captions. */
    private fun recentTile(item: MediaItem): View {
        val w = dp(70f)
        val h = dp(105f)
        val radius = dp(14f)

        val card = FrameLayout(this).apply {
            id = View.generateViewId()
            isFocusable = true
            isClickable = true
            contentDescription = item.title
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = radius.toFloat()
                setColor(palette.containerHigh)
            }
        }
        val artView = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        card.addView(artView, match())

        val ring = GradientDrawable().apply {
            cornerRadius = (radius + dp(3f)).toFloat()
            setColor(Color.TRANSPARENT)
        }
        val ringFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
            background = ring
        }
        ringFrame.addView(card, FrameLayout.LayoutParams(w, h))

        // The poster also drives the background colour: its seed is worked out as soon as the
        // image is there, so scrolling the row re-tints the screen without a wait.
        val tintKey = "recent:${item.id}"
        val url = item.posterUrl ?: item.cardUrl
        var loadedBmp: Bitmap? = url?.let { ImageCache.peek(it) }
        if (loadedBmp != null) {
            artView.setImageBitmap(loadedBmp)
        } else if (url != null) {
            scope.launch {
                ImageCache.load(this@MainActivity, url, 240, 360)?.let { bmp ->
                    if (!bmp.isRecycled) {
                        loadedBmp = bmp
                        artView.setImageBitmap(bmp)
                    }
                }
            }
        }

        // OK opens the item's page in the player; hold OK or Menu plays it from the start.
        card.setOnClickListener { viewInPlayer(this, item.id) }
        card.setOnLongClickListener {
            playInPlayer(this, item.id, null)
            true
        }
        card.setOnKeyListener { _, keyCode, ev ->
            if (keyCode == KeyEvent.KEYCODE_MENU && ev.action == KeyEvent.ACTION_DOWN) {
                playInPlayer(this, item.id, null)
                true
            } else {
                false
            }
        }
        card.setOnFocusChangeListener { _, focused ->
            val scale = if (focused) 1.08f else 1f
            ringFrame.animate().scaleX(scale).scaleY(scale)
                .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
            ring.setStroke(dp(2f), if (focused) palette.inverseSurface else Color.TRANSPARENT)
            recentFocusedTitle.animate().cancel()
            if (focused) {
                recentFocusedTitle.text = item.title
                recentFocusedTitle.animate().alpha(1f)
                    .setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.FAST_EFFECTS_MS).start()
            } else {
                recentFocusedTitle.animate().alpha(0f)
                    .setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.FAST_EFFECTS_MS).start()
            }
            if (focused) onItemFocused(tintKey, null, null)
        }
        return ringFrame
    }

    private fun renderContinueConnectButton() {
        continueRow.removeAllViews()
        continueProgressFills.clear()
        continueTitle.text = getString(R.string.row_continue)
        val btn = text(getString(R.string.setup_title), 15f, palette.onSurface, 600).apply {
            id = View.generateViewId()
            setPadding(dp(20f), dp(12f), dp(20f), dp(12f))
            isFocusable = true
            isClickable = true
            val bg = GradientDrawable().apply {
                cornerRadius = dp(24f).toFloat()
                setColor(withAlpha(palette.containerHigh, 0xE6))
            }
            background = bg
            setOnFocusChangeListener { v, focused ->
                v.animate().scaleX(if (focused) 1.06f else 1f).scaleY(if (focused) 1.06f else 1f)
                    .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
                bg.setColor(if (focused) palette.inverseSurface else withAlpha(palette.containerHigh, 0xE6))
                setTextColor(if (focused) palette.inverseOnSurface else palette.onSurface)
            }
            setOnClickListener { openSetupOverlay() }
        }
        continueRow.addView(btn)
        continueSection.visibility = View.VISIBLE
        linkContinueRowToCard(btn)
    }

    /** Left from the Now Playing card lands on the last Weiterschauen item, and back again. */
    private fun linkContinueRowToCard(view: View?) {
        lastContinueFocusView = view
        if (view == null) {
            nowCard.nextFocusLeftId = View.NO_ID
            return
        }
        view.nextFocusRightId = nowCard.id
        nowCard.nextFocusLeftId = view.id
    }

    private fun renderContinueRow() {
        val hadFocus = continueRow.hasFocus()
        continueRow.removeAllViews()
        continueProgressFills.clear()
        lastContinueFocusView = null
        if (continueItems.isEmpty()) {
            continueSection.visibility = View.INVISIBLE
            linkContinueRowToCard(null)
            if (hadFocus && dock.childCount > 0) dock.getChildAt(0).requestFocus()
            return
        }
        continueTitle.text = getString(R.string.row_continue)
        continueItems.forEachIndexed { idx, item ->
            val tile = mediaTile(item)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            if (idx > 0) lp.marginStart = dp(12f)
            continueRow.addView(tile, lp)
        }
        linkContinueRowToCard(lastContinueFocusView)
        if (continueSection.visibility != View.VISIBLE) {
            continueSection.alpha = 0f
            continueSection.translationY = dp(10f).toFloat()
            continueSection.visibility = View.VISIBLE
            continueSection.animate().alpha(1f).translationY(0f)
                .setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start()
        }
        if (hadFocus && continueRow.childCount > 0) continueRow.getChildAt(0).requestFocus()
    }

    private fun mediaTile(item: MediaItem): View {
        val w = dp(150f)
        val h = w * 9 / 16
        val radius = dp(Focus.MEDIA.toFloat())

        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        val card = FrameLayout(this).apply {
            id = View.generateViewId()
            isFocusable = true
            isClickable = true
            contentDescription = item.title
            clipToOutline = true
        }
        lastContinueFocusView = card
        val cardShape = GradientDrawable().apply {
            cornerRadius = radius.toFloat()
            setColor(palette.containerHigh)
        }
        card.background = cardShape

        val artView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        card.addView(artView, match())

        // Subtle bottom scrim so the progress bar stays readable on bright scenes
        val scrim = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xB8000000.toInt(), 0x00000000),
            )
        }
        card.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42f), Gravity.BOTTOM))

        // Play indicator that fades in on focus
        val playBadge = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.ic_play)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            alpha = 0f
        }
        card.addView(playBadge, FrameLayout.LayoutParams(dp(38f), dp(38f), Gravity.CENTER))

        // Progress bar along the bottom edge
        val p = item.progress
        if (p != null && p > 0f) {
            val barTrack = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(3f).toFloat()
                    setColor(0x55FFFFFF)
                }
                clipToOutline = true
            }
            val fillDrawable = GradientDrawable().apply {
                cornerRadius = dp(3f).toFloat()
                setColor(palette.primary)
            }
            continueProgressFills.add(fillDrawable)
            val barFill = View(this).apply { background = fillDrawable }
            val fillW = ((w - dp(20f)) * p.coerceIn(0.03f, 1f)).toInt().coerceAtLeast(dp(6f))
            barTrack.addView(barFill, FrameLayout.LayoutParams(fillW, ViewGroup.LayoutParams.MATCH_PARENT))
            val barLp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4f), Gravity.BOTTOM).apply {
                setMargins(dp(10f), 0, dp(10f), dp(8f))
            }
            card.addView(barTrack, barLp)
        }

        val ring = GradientDrawable().apply {
            cornerRadius = (radius + dp(RING.toFloat())).toFloat()
            setColor(Color.TRANSPARENT)
        }
        val ringFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(RING.toFloat()), dp(RING.toFloat()), dp(RING.toFloat()), dp(RING.toFloat()))
            background = ring
        }
        ringFrame.addView(card, FrameLayout.LayoutParams(w, h))

        val titleView = text(item.title, 13f, palette.onSurfaceVariant, 600).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6f), dp(6f), dp(6f), 0)
        }
        val metaText = buildMediaMeta(item)
        val subView = text(metaText, 11f, palette.onSurfaceVariant, 500).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            alpha = 0.8f
            setPadding(dp(6f), dp(1f), dp(6f), 0)
        }

        val artUrl = item.cardUrl ?: item.backdropUrl ?: item.posterUrl
        var loadedBmp: Bitmap? = artUrl?.let { ImageCache.peek(it) }
        if (loadedBmp != null) {
            artView.setImageBitmap(loadedBmp)
        } else if (artUrl != null) {
            scope.launch {
                val bmp = ImageCache.load(this@MainActivity, artUrl, 640, 360)
                if (bmp != null && !bmp.isRecycled) {
                    loadedBmp = bmp
                    artView.setImageBitmap(bmp)
                    if (card.hasFocus()) onItemFocused("media:${item.id}", null, null)
                }
            }
        }

        // OK = resume in the player; Long-press OK or Menu = item details
        card.setOnClickListener {
            ringFrame.animate().scaleX(1.0f).scaleY(1.0f)
                .setInterpolator(Motion.FAST_SPATIAL).setDuration(110)
                .withEndAction {
                    ringFrame.animate().scaleX(1.07f).scaleY(1.07f)
                        .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
                }.start()
            playInPlayer(this, item.id, item.positionMs)
        }
        card.setOnLongClickListener {
            viewInPlayer(this, item.id)
            true
        }
        card.setOnKeyListener { _, keyCode, ev ->
            if (keyCode == KeyEvent.KEYCODE_MENU && ev.action == KeyEvent.ACTION_DOWN) {
                viewInPlayer(this, item.id)
                true
            } else {
                false
            }
        }

        card.setOnFocusChangeListener { _, focused ->
            if (focused) {
                focusedCardView = card
                focusedCardRing = ring
            } else if (focusedCardView === card) {
                focusedCardView = null
                focusedCardRing = null
            }
            val scale = if (focused) 1.07f else 1f
            ringFrame.animate().scaleX(scale).scaleY(scale)
                .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
            card.outlineSpotShadowColor = palette.primary
            card.outlineAmbientShadowColor = palette.primary
            card.animate().translationZ(if (focused) dp(14f).toFloat() else 0f)
                .setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.DEFAULT_EFFECTS_MS).start()
            val targetR = if (focused) radius * 0.62f else radius.toFloat()
            ObjectAnimator.ofFloat(cardShape, "cornerRadius", cardShape.cornerRadius, targetR).apply {
                duration = Motion.FAST_SPATIAL_MS
                interpolator = Motion.FAST_SPATIAL
                start()
            }
            ring.cornerRadius = targetR + dp(RING.toFloat())
            fadeRing(ring, focused)
            playBadge.animate().alpha(if (focused) 1f else 0f)
                .setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.FAST_EFFECTS_MS).start()
            // The title and time left stay under the tile; focus only brightens them.
            titleView.setTextColor(if (focused) palette.onSurface else palette.onSurfaceVariant)
            subView.setTextColor(if (focused) palette.onSurfaceVariant else palette.onSurfaceVariant)
            if (focused) onItemFocused("media:${item.id}", null, loadedBmp)
        }

        holder.addView(ringFrame, LinearLayout.LayoutParams(w + dp(2f * RING), h + dp(2f * RING)))
        holder.addView(titleView, LinearLayout.LayoutParams(w + dp(2f * RING), ViewGroup.LayoutParams.WRAP_CONTENT))
        holder.addView(subView, LinearLayout.LayoutParams(w + dp(2f * RING), ViewGroup.LayoutParams.WRAP_CONTENT))
        return holder
    }

    private fun buildMediaMeta(item: MediaItem): String {
        val parts = mutableListOf<String>()
        item.subtitle?.let { parts.add(it) }
        val runtime = item.runtimeMs
        val pos = item.positionMs
        if (runtime != null && pos != null && runtime > pos) {
            parts.add(getString(R.string.remaining, formatDuration(runtime - pos)))
        } else if (item.year != null) {
            parts.add(item.year.toString())
        }
        return parts.joinToString(" · ")
    }

    // ---- Dock & Apps ----

    private fun dockApps(): List<String> {
        val hidden = config.hiddenApps
        val out = ArrayList<String>()

        // Screensaver apps never belong in the dock.
        val screensavers = HashSet<String>()
        for (r in pm.queryIntentServices(Intent("android.service.dreams.DreamService"), 0)) {
            screensavers.add(r.serviceInfo.packageName)
        }

        // 1. Honor pinned dock apps from config.json when present (never drop an explicitly
        // pinned app even if it also exposes a DreamService screensaver).
        if (config.dock.isNotEmpty()) {
            for (pkg in config.dock) {
                if (out.size >= MAX_PINNED_DOCK) break
                if (pkg == packageName || pkg in hidden) continue
                if (launchIntent(pkg) != null && pkg !in out) out.add(pkg)
            }
            // Append connected HDMI CEC consoles if there is room
            for (d in cecDevices()) {
                if (out.size >= DOCK_SIZE) break
                if (d !in out) out.add(d)
            }
            if (out.isNotEmpty()) return out
        }

        // 2. No pinned dock: rank installed TV apps by recent use (matched material-tv-launcher)
        runCatching {
            val usm = getSystemService(UsageStatsManager::class.java) ?: return@runCatching
            val now = System.currentTimeMillis()
            val used = ArrayList(usm.queryAndAggregateUsageStats(now - 14L * 86_400_000L, now).values)
            used.sortByDescending { it.totalTimeInForeground }
            for (u in used) {
                if (out.size >= DOCK_SIZE || u.totalTimeInForeground < 60_000) break
                val pkg = u.packageName
                if (pkg == packageName || pkg in NOT_IN_DOCK || pkg in hidden || pkg in screensavers) continue
                if (launchIntent(pkg) != null) out.add(pkg)
            }
        }

        val inputApp = inputApp()
        val devices = cecDevices()
        val at = if (inputApp == null) -1 else out.indexOf(inputApp)
        if (at >= 0 && devices.isNotEmpty()) {
            out.removeAt(at)
            out.addAll(at, devices)
            while (out.size > DOCK_SIZE) out.removeAt(out.size - 1)
        } else if (devices.isNotEmpty()) {
            for (d in devices) if (out.size < DOCK_SIZE) out.add(d)
        }

        if (out.size < DOCK_SIZE) {
            val rest = ArrayList<String>()
            for (info in pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                0,
            )) {
                val pkg = info.activityInfo.packageName
                if (pkg !in out && pkg !in rest && pkg != packageName && pkg !in NOT_IN_DOCK &&
                    pkg !in hidden && pkg !in screensavers
                ) {
                    rest.add(pkg)
                }
            }
            val labels = HashMap<String, String>()
            for (pkg in rest) {
                labels[pkg] = runCatching {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                }.getOrDefault(pkg)
            }
            rest.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { labels[it] ?: it })
            for (pkg in rest) {
                if (out.size >= DOCK_SIZE) break
                out.add(pkg)
            }
        }
        return out
    }

    private fun cecDevices(): List<String> {
        val keys = ArrayList<String>()
        inputDevices.clear()
        runCatching {
            val tim = getSystemService(TvInputManager::class.java) ?: return keys
            for (input in tim.tvInputList) {
                if (input.type != TvInputInfo.TYPE_HDMI || input.parentId == null) continue
                val label = input.loadLabel(this) ?: continue
                if (label.isEmpty()) continue
                val key = "input:${input.id}"
                inputDevices[key] = arrayOf(label.toString(), input.parentId!!)
                if (isConsole(label.toString())) keys.add(0, key) else keys.add(key)
            }
        }
        return keys
    }

    private fun inputApp(): String? {
        val r = pm.resolveActivity(
            Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput("x")),
            0,
        )
        return r?.activityInfo?.packageName
    }

    private fun isConsole(label: String): Boolean {
        val l = label.lowercase(Locale.ROOT)
        return l.contains("playstation") || l.matches(Regex(".*\\bps[2-5]\\b.*")) ||
            l.contains("xbox") || l.contains("nintendo") || l.contains("switch")
    }

    private fun inputBanner(label: String): Drawable {
        val l = label.lowercase(Locale.ROOT)
        var brand = 0xFF5F6368.toInt()
        when {
            l.contains("playstation") || l.matches(Regex(".*\\bps[2-5]\\b.*")) -> brand = 0xFF0047AB.toInt()
            l.contains("xbox") -> brand = 0xFF107C10.toInt()
            l.contains("nintendo") || l.contains("switch") -> brand = 0xFFE60012.toInt()
        }
        val tones = TonalPalette.fromInt(brand)
        val icon = if (isConsole(label)) R.drawable.ic_gamepad else R.drawable.ic_input_tv
        val b = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(tones.tone(30))
        getDrawable(icon)?.mutate()?.let { d ->
            d.setTint(tones.tone(90))
            val size = 250
            d.setBounds((640 - size) / 2, (360 - size) / 2, (640 + size) / 2, (360 + size) / 2)
            d.draw(c)
        }
        return BitmapDrawable(resources, b)
    }

    private fun dockIntent(key: String): Intent? {
        val dev = inputDevices[key]
        if (dev != null) {
            return Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(dev[1]))
        }
        return launchIntent(key)
    }

    private fun fillDock(animate: Boolean = true, focusPkg: String? = null) {
        val present = dockApps()
        val names = StringBuilder()
        for (p in present) inputDevices[p]?.let { names.append('|').append(it[0]) }
        val key = TextUtils.join(",", present) + names
        if (key == dockKey && dock.childCount > 0) {
            if (focusPkg != null) {
                dockCards[focusPkg]?.requestFocus()
            } else if (!showingApps && currentFocus == null) {
                dock.getChildAt(0).requestFocus()
            }
            return
        }
        dockKey = key
        dock.removeAllViews()
        deviceDots.clear()
        dockCards.clear()
        dockCaptions.clear()
        dockLabels.clear()
        dockHolders.clear()
        dockCaptionRows.clear()
        dockCaptionLps.clear()
        warmPalettes(present)

        val n = maxOf(1, present.size)
        val screenDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val inner = screenDp - 2 * (SIDE + DOCK_PAD + SCROLL_PAD) - (n - 1) * GAP - n * 2 * RING
        val tileDp = (inner / n).toInt().coerceIn(72, 96)

        present.forEachIndexed { idx, pkg ->
            val intent = dockIntent(pkg) ?: return@forEachIndexed
            val tile = appTile(pkg, intent, tileDp, inDock = true)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            if (idx > 0) lp.marginStart = dp(GAP.toFloat())
            dock.addView(tile, lp)
            if (animate) arrive(tile, idx)
        }
        if (!showingApps && dock.childCount > 0) {
            val target = focusPkg?.let { dockCards[it] } ?: dock.getChildAt(0)
            target.requestFocus()
        }
        refreshReorderCaption()
    }

    private fun fillApps() {
        val hidden = config.hiddenApps
        val seen = LinkedHashSet<String>()
        val found = ArrayList<ResolveInfo>()
        for (category in arrayOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            for (info in pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                val pkg = info.activityInfo.packageName
                if (pkg == packageName || pkg in hidden || !seen.add(pkg)) continue
                found.add(info)
            }
        }
        val key = TextUtils.join(",", seen)
        if (key == appsKey && appsGrid.childCount > 0) return
        appsKey = key
        appsGrid.removeAllViews()

        val labels = HashMap<ResolveInfo, String>()
        for (info in found) labels[info] = info.loadLabel(pm).toString()
        found.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { labels[it] ?: "" })

        val cols = appsGrid.columnCount
        val screenDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val inner = screenDp - 2 * SIDE - cols * (2 * RING + 2 * APP_MARGIN)
        val tileDp = minOf(170, (inner / cols).toInt())

        for (info in found) {
            val pkg = info.activityInfo.packageName
            val intent = launchIntent(pkg) ?: continue
            val tile = appTile(pkg, intent, tileDp, inDock = false)
            val lp = GridLayout.LayoutParams().apply {
                setMargins(dp(APP_MARGIN.toFloat()), dp(10f), dp(APP_MARGIN.toFloat()), dp(16f))
            }
            appsGrid.addView(tile, lp)
        }
    }

    private fun appTile(pkg: String, intent: Intent, widthDp: Int, inDock: Boolean): View {
        val w = dp(widthDp.toFloat())
        val h = w * 9 / 16
        val radius = dp(if (inDock) 14f else Focus.MEDIA.toFloat())

        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            gravity = Gravity.CENTER_HORIZONTAL
        }

        var name: CharSequence = pkg
        var banner: Drawable? = null
        var icon: Drawable? = null
        val device = inputDevices[pkg]
        if (device != null) {
            name = device[0]
            banner = inputBanner(device[0])
        } else {
            runCatching {
                val ai = pm.getApplicationInfo(pkg, 0)
                name = pm.getApplicationLabel(ai)
                banner = pm.getApplicationBanner(ai)
                if (banner == null) icon = pm.getApplicationIcon(ai)
            }
        }
        val label = name
        val art = banner ?: icon

        val card = FrameLayout(this).apply {
            isFocusable = true
            isClickable = true
            clipToOutline = true
            contentDescription = label
        }
        val cardShape = GradientDrawable().apply {
            cornerRadius = radius.toFloat()
            setColor(palette.containerHigh)
        }
        card.background = cardShape

        val image = ImageView(this)
        if (banner != null) {
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            image.setImageDrawable(banner)
            card.addView(image, match())
        } else {
            image.scaleType = ImageView.ScaleType.FIT_CENTER
            image.setImageDrawable(icon)
            card.addView(image, FrameLayout.LayoutParams(h / 2, h / 2, Gravity.CENTER))
        }

        val ring = GradientDrawable().apply {
            cornerRadius = (radius + dp(RING.toFloat())).toFloat()
            setColor(Color.TRANSPARENT)
        }
        val ringFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(RING.toFloat()), dp(RING.toFloat()), dp(RING.toFloat()), dp(RING.toFloat()))
            background = ring
        }
        ringFrame.addView(card, FrameLayout.LayoutParams(w, h))

        val loaderShape = CookieDrawable(palette.primary, 4, 0.18f)
        val loader = ImageView(this).apply {
            setImageDrawable(loaderShape)
            visibility = View.GONE
        }
        ringFrame.addView(loader, FrameLayout.LayoutParams(dp(48f), dp(48f), Gravity.CENTER))
        card.setOnClickListener { pressAndLaunch(ringFrame, loader, loaderShape, intent) }
        if (device == null) {
            card.setOnLongClickListener {
                openAppOptionsOverlay(pkg, label, card, inDock)
                true
            }
            card.setOnKeyListener { _, keyCode, ev ->
                if (keyCode == KeyEvent.KEYCODE_MENU && ev.action == KeyEvent.ACTION_DOWN) {
                    openAppOptionsOverlay(pkg, label, card, inDock)
                    true
                } else {
                    false
                }
            }
        }

        val caption = text(label, if (inDock) 15f else 14f, palette.onSurfaceVariant, 560).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            alpha = if (inDock) 0f else 0.85f
            maxWidth = w + dp(48f) - dp(30f)
            if (inDock) visibility = View.GONE
        }
        if (inDock) {
            dockCards[pkg] = card
            dockCaptions[pkg] = caption
            dockLabels[pkg] = label
        }

        card.setOnFocusChangeListener { _, focused ->
            if (focused) {
                focusedCardView = card
                focusedCardRing = ring
            } else if (focusedCardView === card) {
                focusedCardView = null
                focusedCardRing = null
            }
            val scale = if (focused) 1.10f else 1f
            ringFrame.animate().scaleX(scale).scaleY(scale)
                .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
            card.outlineSpotShadowColor = palette.primary
            card.outlineAmbientShadowColor = palette.primary
            card.animate().translationZ(if (focused) dp(14f).toFloat() else 0f)
                .setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.DEFAULT_EFFECTS_MS).start()
            val targetR = if (focused) radius * 0.62f else radius.toFloat()
            ObjectAnimator.ofFloat(cardShape, "cornerRadius", cardShape.cornerRadius, targetR).apply {
                duration = Motion.FAST_SPATIAL_MS
                interpolator = Motion.FAST_SPATIAL
                start()
            }
            ring.cornerRadius = targetR + dp(RING.toFloat())
            fadeRing(ring, focused)
            if (inDock) {
                shiftNeighbors(holder, focused)
            } else {
                caption.animate().cancel()
                caption.animate().alpha(if (focused) 1f else 0.85f)
                    .setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.FAST_EFFECTS_MS).start()
                caption.setTextColor(if (focused) palette.onSurface else palette.onSurfaceVariant)
            }
            if (focused) onItemFocused(pkg, art, null)
        }

        val captionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }
        holder.addView(ringFrame, LinearLayout.LayoutParams(w + dp(2f * RING), h + dp(2f * RING)))
        val rl = LinearLayout.LayoutParams(w + dp(48f), dp(28f)).apply {
            topMargin = dp(6f)
            leftMargin = -dp(24f)
            rightMargin = -dp(24f)
        }
        captionRow.addView(
            caption,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        if (inDock) {
            // No text under dock tiles: the status marks sit on the tile itself, and the label
            // row is only attached while an app is being moved.
            dockHolders[pkg] = holder
            dockCaptionRows[pkg] = captionRow
            dockCaptionLps[pkg] = rl
            if (device != null) {
                val dot = View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(0xFF6DD58C.toInt())
                    }
                    visibility = View.GONE
                }
                card.addView(
                    dot,
                    FrameLayout.LayoutParams(dp(8f), dp(8f), Gravity.TOP or Gravity.START).apply {
                        setMargins(dp(5f), dp(5f), 0, 0)
                    },
                )
                val inputId = pkg.removePrefix("input:")
                deviceDots[inputId] = dot
                getSystemService(TvInputManager::class.java)?.let { tim ->
                    showDeviceState(inputId, tim.getInputState(inputId))
                }
            }
            if (movingDockPkg == pkg) setDockCaptionVisible(pkg, true)
        } else {
            holder.addView(captionRow, rl)
        }
        return holder
    }

    /** The dock shows no labels; the hint row is attached only while an app is being moved. */
    private fun setDockCaptionVisible(pkg: String, visible: Boolean) {
        val holder = dockHolders[pkg] ?: return
        val row = dockCaptionRows[pkg] ?: return
        val lp = dockCaptionLps[pkg] ?: return
        if (visible && row.parent == null) holder.addView(row, lp)
        else if (!visible && row.parent != null) holder.removeView(row)
    }

    private fun fadeRing(ring: GradientDrawable, focused: Boolean) {
        val color = palette.inverseSurface
        ValueAnimator.ofInt(if (focused) 0 else 255, if (focused) 255 else 0).apply {
            duration = Motion.FAST_EFFECTS_MS
            interpolator = Motion.FAST_EFFECTS
            addUpdateListener { an ->
                ring.setStroke(dp(Focus.STROKE.toFloat()), (color and 0x00FFFFFF) or ((an.animatedValue as Int) shl 24))
            }
            start()
        }
    }

    private fun shiftNeighbors(holder: View, focused: Boolean) {
        val row = holder.parent as? ViewGroup ?: return
        val at = row.indexOfChild(holder)
        for (i in 0 until row.childCount) {
            val dx = when {
                !focused -> 0f
                i == at - 1 -> -dp(6f).toFloat()
                i == at + 1 -> dp(6f).toFloat()
                else -> 0f
            }
            if (!focused && i != at - 1 && i != at + 1) continue
            row.getChildAt(i).animate().translationX(dx)
                .setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start()
        }
    }

    private fun pressAndLaunch(tile: View, loader: ImageView, loaderShape: CookieDrawable, intent: Intent) {
        tile.animate().scaleX(1.0f).scaleY(1.0f).setInterpolator(Motion.FAST_SPATIAL).setDuration(120)
            .withEndAction {
                tile.animate().scaleX(1.10f).scaleY(1.10f)
                    .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
            }.start()
        launch(intent)
        pendingLoader?.let { handler.removeCallbacks(it) }
        val show = Runnable {
            hideLoader()
            activeLoader = loader
            loaderShape.setColor(palette.primary)
            loader.alpha = 0f
            loader.visibility = View.VISIBLE
            loader.animate().alpha(1f).setDuration(Motion.FAST_EFFECTS_MS).start()
            val seq = intArrayOf(4, 6, 7, 9, 12, 7, 6)
            var step = 0
            loaderShape.morphTo(seq[0], 0.18f)
            loaderAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 420
                repeatCount = ValueAnimator.INFINITE
                interpolator = Motion.DEFAULT_SPATIAL
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationRepeat(animation: Animator) {
                        step = (step + 1) % seq.size
                        loaderShape.morphTo(seq[step], if (seq[step] == 4) 0.18f else 0.10f)
                    }
                })
                addUpdateListener { an ->
                    loaderShape.setProgress(an.animatedValue as Float)
                    loader.rotation = loader.rotation + 2.5f
                }
                start()
            }
        }
        pendingLoader = show
        handler.postDelayed(show, 300)
    }

    private fun hideLoader() {
        pendingLoader?.let { handler.removeCallbacks(it) }
        loaderAnim?.cancel()
        activeLoader?.visibility = View.GONE
        activeLoader = null
    }

    // ---- Dynamic Material 3 Expressive Retinting ----

    private fun onItemFocused(key: String, art: Drawable?, bmp: Bitmap?) {
        pendingKey = key
        pendingArt = art
        pendingBmp = bmp
        handler.removeCallbacks(settle)
        // No debounce: the seed is cached per item and computed off the main thread, so the
        // colour can start changing on the very next frame.
        applyFocus(key, art, bmp)
    }

    private fun applyFocus(key: String?, art: Drawable?, bmp: Bitmap?) {
        if (key == null) return
        // Both Jellyfin rows carry Jellyfin's own colour, but while the film still loads a
        // dark, wash-free palette keeps the screen calm: no bright flash before the backdrop.
        if (key.startsWith("media:") || key.startsWith("recent:")) {
            retint(jellyfinCalmPalette)
            scheduleBackdrop(key)
            return
        }
        // Leaving the Jellyfin rows first, so the cookie shape morphs again right away.
        scheduleBackdrop(null)
        morphShape(key)
        val cachedSeed = seedCache[key]
        if (cachedSeed != null) {
            retint(paletteCache.computeIfAbsent(cachedSeed) { MaterialPalette.of(it) })
            return
        }
        scope.launch {
            val seed = withContext(Dispatchers.Default) {
                when {
                    // The player follows the cover's dominant colour; apps keep their scored
                    // brand colour.
                    bmp != null && key.startsWith("now:") -> MaterialPalette.dominantFromBitmap(bmp)
                    bmp != null -> MaterialPalette.seedFromBitmap(bmp)
                    art != null -> MaterialPalette.seedFrom(art)
                    else -> MaterialPalette.DEFAULT_SEED
                }
            }
            seedCache[key] = seed
            val p = paletteCache.computeIfAbsent(seed) { MaterialPalette.of(it) }
            if (pendingKey == key) retint(p)
        }
    }

    /**
     * Waits until focus rests on a Jellyfin item before loading its backdrop art, so scrolling
     * across posters never triggers loads or cross-fades. Leaving the rows fades the art out.
     */
    private fun scheduleBackdrop(key: String?) {
        handler.removeCallbacks(backdropSettle)
        backdropJob?.cancel()
        backdropJob = null
        pendingBackdropKey = key
        if (key == null) {
            fadeBackdropOut()
            return
        }
        // The cookie shape sits over the film still: hide it at once, before any load or fade.
        if (shape.alpha > 0f) fadeShape(0f, SHAPE_HIDE_MS)
        if (key == backdropShownKey) return
        // Revisits: a cached backdrop appears right away, without the debounce gap.
        val cached = findMediaItem(key)?.let { backdropCache.get(it.id) }
        if (cached != null && !cached.isRecycled) {
            showBackdrop(key, cached)
            return
        }
        handler.postDelayed(backdropSettle, BACKDROP_DEBOUNCE_MS)
    }

    private fun fadeBackdropOut() {
        if (shape.alpha < SHAPE_ALPHA) fadeShape(SHAPE_ALPHA, BACKDROP_MS)
        if (backdropShownKey == null) return
        backdropShownKey = null
        aurora.setBackdrop(null)
    }

    /** The cookie shape sits over the backdrop art, so it hides while the art is visible. */
    private fun fadeShape(target: Float, ms: Long) {
        shape.animate().alpha(target)
            .setInterpolator(Motion.DEFAULT_EFFECTS)
            .setDuration(ms).start()
    }

    private fun findMediaItem(key: String): MediaItem? {
        val id = key.substringAfter(':')
        return continueItems.firstOrNull { it.id == id } ?: recentItems.firstOrNull { it.id == id }
    }

    private fun loadBackdrop(key: String?) {
        if (key == null || key == backdropShownKey) return
        val item = findMediaItem(key) ?: return
        val dm = resources.displayMetrics
        val cached = backdropCache.get(item.id)
        if (cached != null && !cached.isRecycled) {
            showBackdrop(key, cached)
            return
        }
        val url = backdropUrlOf(item)
        if (url == null) {
            fadeBackdropOut()
            return
        }
        val w = dm.widthPixels
        val h = dm.heightPixels
        // Runs on the normal-priority dispatcher, never on the preload thread, so a focus
        // request does not wait behind the preload queue.
        backdropJob = scope.launch {
            val prepared = withContext(Dispatchers.Default) {
                loadBackdropPrepared(item.id, url, "focus", w, h)
            }
            if (prepared == null) {
                if (pendingBackdropKey == key) fadeBackdropOut()
                return@launch
            }
            putBackdrop(item.id, prepared)
            if (pendingBackdropKey == key) {
                val ready = backdropCache.get(item.id)
                if (ready != null && !ready.isRecycled) showBackdrop(key, ready)
            }
        }
    }

    /** Stores a prepared backdrop; a duplicate (preload and focus raced) is recycled. */
    private fun putBackdrop(id: String, bmp: Bitmap) {
        val existing = backdropCache.get(id)
        if (existing != null && !existing.isRecycled) {
            if (bmp !== existing) bmp.recycle()
            return
        }
        backdropCache.put(id, bmp)
    }

    private fun backdropUrlOf(item: MediaItem): String? =
        item.backdropUrl ?: item.cardUrl ?: item.posterUrl

    private fun rowItems(): List<MediaItem> =
        (continueItems + recentItems).distinctBy { it.id }

    /**
     * Loads one prepared backdrop off the main thread: persistent disk file first, only then a
     * download from Jellyfin whose bytes are stored atomically for the next start. Blocking;
     * call from a background thread. [alive] lets a cancelled preload skip the disk write.
     */
    private fun loadBackdropPrepared(
        id: String,
        url: String,
        source: String,
        w: Int,
        h: Int,
        alive: () -> Boolean = { true },
    ): Bitmap? {
        val tag = id.take(8)
        var bytes = BackdropStore.read(this, id, url)
        if (bytes != null) {
            Log.d(TAG, "backdrop $source $tag: disk hit ${bytes.size / 1024} KB")
        } else {
            bytes = ImageCache.downloadBackdrop(this, url)
            if (bytes == null) {
                Log.d(TAG, "backdrop $source $tag: disk miss, download failed")
                return null
            }
            if (!alive()) return null
            BackdropStore.write(this, id, url, bytes)
            Log.d(TAG, "backdrop $source $tag: disk miss, downloaded ${bytes.size / 1024} KB")
        }
        val raw = ImageCache.decodeBackdrop(bytes, w, h)
        if (raw == null) {
            // Unusable bytes (e.g. an error page): do not keep a broken file around.
            BackdropStore.delete(this, id, url)
            Log.d(TAG, "backdrop $source $tag: decode failed")
            return null
        }
        return prepareBackdrop(raw, jellyfinPalette.surface, w, h)
    }

    /**
     * Rows changed (offline snapshot or live refresh): evict prepared backdrops of items that
     * are no longer shown, and (re)start the sequential preload for the current items.
     */
    private fun onRowsChanged() {
        val items = rowItems()
        val ids = items.map { it.id }
        val keep = ids.toSet()
        for (k in backdropCache.snapshot().keys.toList()) {
            if (k !in keep) backdropCache.remove(k)
        }
        val covered = items.all { backdropCache.get(it.id)?.isRecycled == false }
        if (ids == preloadIds && (preloadJob?.isActive == true || handler.hasCallbacks(preloadStart) || covered)) {
            return
        }
        preloadIds = ids
        handler.removeCallbacks(preloadStart)
        preloadJob?.cancel()
        preloadJob = null
        if (items.isNotEmpty()) handler.postDelayed(preloadStart, PRELOAD_DELAY_MS)
    }

    /** One background thread, minimum priority, one item after the other. */
    private fun startPreload() {
        handler.removeCallbacks(preloadStart)
        preloadJob?.cancel()
        val items = rowItems()
        if (items.isEmpty()) return
        val total = items.size
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        preloadJob = scope.launch {
            val started = SystemClock.uptimeMillis()
            withContext(preloadDispatcher) {
                runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                val alive = { isActive }
                for (item in items) {
                    if (!isActive) return@withContext
                    val cached = backdropCache.get(item.id)
                    if (cached != null && !cached.isRecycled) continue
                    val url = backdropUrlOf(item) ?: continue
                    val prepared = loadBackdropPrepared(item.id, url, "preload", w, h, alive) ?: continue
                    if (!isActive) {
                        prepared.recycle()
                        return@withContext
                    }
                    putBackdrop(item.id, prepared)
                }
            }
            val ready = items.count { backdropCache.get(it.id)?.isRecycled == false }
            Log.d(TAG, "backdrop preload: $ready/$total ready in ${SystemClock.uptimeMillis() - started} ms")
        }
    }

    /** Successful live refresh only: drop disk files of items no longer in the rows. */
    private fun pruneBackdrops() {
        val keep = rowItems().map { it.id }.toSet()
        scope.launch(Dispatchers.IO) { BackdropStore.prune(this@MainActivity, keep) }
    }

    /** Sign-out / server change: forget every prepared and stored backdrop. */
    private fun clearBackdrops() {
        handler.removeCallbacks(preloadStart)
        preloadJob?.cancel()
        preloadJob = null
        preloadIds = emptyList()
        backdropCache.evictAll()
        scope.launch(Dispatchers.IO) { BackdropStore.clear(this@MainActivity) }
    }

    private fun showBackdrop(key: String, bmp: Bitmap) {
        if (bmp.isRecycled) return
        backdropShownKey = key
        aurora.setBackdrop(bmp)
    }

    /**
     * Prepares the full-screen backdrop off the main thread: scales to the screen, bakes in a
     * light theme-tinted dim plus a gradient scrim (strong on the left for clock/row titles and
     * at the bottom for the dock, nearly clear towards the top right) and a subtle vignette.
     * Output is RGB_565 to halve the memory, and uploaded to the GPU here so the first frame
     * does not hitch. The decoded source is recycled; the result belongs to backdropCache.
     */
    private fun prepareBackdrop(src: Bitmap, surface: Int, maxW: Int, maxH: Int): Bitmap? {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return null
        val scale = minOf(1f, minOf(maxW / w.toFloat(), maxH / h.toFloat()))
        val ow = maxOf(1, Math.round(w * scale))
        val oh = maxOf(1, Math.round(h * scale))
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.RGB_565)
        try {
            val canvas = Canvas(out)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(src, null, Rect(0, 0, ow, oh), paint)
            val fw = ow.toFloat()
            val fh = oh.toFloat()
            // Light overall dim, tinted with the palette surface so the art matches the theme.
            canvas.drawColor(withAlpha(surface, 0x47))
            // Stronger to the left (clock, date, row titles, cards), fading out to the right.
            paint.shader = LinearGradient(0f, 0f, fw * 0.62f, 0f,
                withAlpha(surface, 0xDB), withAlpha(surface, 0), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, fw, fh, paint)
            // Stronger towards the bottom (Zuletzt hinzugefuegt row, dock).
            paint.shader = LinearGradient(0f, fh * 0.50f, 0f, fh,
                withAlpha(surface, 0), withAlpha(surface, 0xD0), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, fw, fh, paint)
            // Subtle vignette.
            val r = Math.hypot(fw.toDouble(), fh.toDouble()).toFloat() * 0.62f
            paint.shader = RadialGradient(fw * 0.5f, fh * 0.48f, r,
                intArrayOf(0x00000000, 0x00000000, 0x70000000),
                floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, fw, fh, paint)
            paint.shader = null
            // Move the pixels to GPU memory only: the prepared backdrop is drawn exclusively on
            // the hardware-accelerated canvas, so the 4 MB software copy would just be a second
            // resident copy of the same image.
            val hw = out.copy(Bitmap.Config.HARDWARE, false)
            out.recycle()
            return hw
        } catch (_: Throwable) {
            out.recycle()
            return null
        } finally {
            if (!src.isRecycled) src.recycle()
        }
    }

    private fun warmPalettes(packages: List<String>) {
        scope.launch(Dispatchers.Default) {
            for (pkg in packages) {
                if (seedCache.containsKey(pkg)) continue
                runCatching {
                    val dev = inputDevices[pkg]
                    val art = if (dev != null) {
                        inputBanner(dev[0])
                    } else {
                        val ai = pm.getApplicationInfo(pkg, 0)
                        pm.getApplicationBanner(ai) ?: pm.getApplicationIcon(ai)
                    }
                    val seed = MaterialPalette.seedFrom(art)
                    seedCache[pkg] = seed
                    paletteCache.computeIfAbsent(seed) { MaterialPalette.of(it) }
                }
            }
        }
    }

    private fun morphShape(key: String) {
        // Hidden while a Jellyfin item is focused (art showing or loading); morphs when it
        // fades back in.
        if (pendingBackdropKey != null || backdropShownKey != null) return
        val lobes = intArrayOf(9, 12, 4, 8, 14, 10, 6, 7, 4)
        val depths = floatArrayOf(0.08f, 0.06f, 0.26f, 0.16f, 0.05f, 0.11f, 0.12f, 0.10f, 0.16f)
        val sharp = floatArrayOf(1f, 1f, 0.55f, 0.65f, 1f, 2.4f, 1f, 1f, 1f)
        val k = kotlin.math.abs(key.hashCode()) % lobes.size
        cookie.morphTo(lobes[k], depths[k], sharp[k])
        shapeAnimator?.cancel()
        shapeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = Motion.DEFAULT_SPATIAL
            addUpdateListener { an -> cookie.setProgress(an.animatedValue as Float) }
            start()
        }
    }

    private fun retint(next: MaterialPalette) {
        if (next.seed == palette.seed) return
        val from = palette
        palette = next
        colorAnimator?.cancel()
        // The background renders the new washes once and cross-fades with a plain alpha.
        aurora.setColors(next.surfaceBright, next.surface, next.washA, next.washB, next.washC)
        val argb = ArgbEvaluator()
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = RETINT_MS
            interpolator = Motion.FAST_EFFECTS
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                aurora.setCrossfade(t)
                cookie.setColor(argb.evaluate(t, from.washA, next.washA) as Int)
                dockShape.setColor(withAlpha(argb.evaluate(t, from.container, next.container) as Int, 0xB3))
                val accent = argb.evaluate(t, from.primary, next.primary) as Int
                for (fill in continueProgressFills) fill.setColor(accent)
                val ringColor = argb.evaluate(t, from.inverseSurface, next.inverseSurface) as Int
                focusedCardView?.let { v ->
                    v.outlineSpotShadowColor = accent
                    v.outlineAmbientShadowColor = accent
                }
                focusedCardRing?.setStroke(dp(Focus.STROKE.toFloat()), ringColor)
            }
            start()
        }
        clock.setTextColor(next.onSurface)
        date.setTextColor(next.onSurfaceVariant)
        continueTitle.setTextColor(next.onSurfaceVariant)
        recentTitle.setTextColor(next.onSurfaceVariant)
        recentFocusedTitle.setTextColor(next.onSurface)
        appsTitle.setTextColor(next.onSurface)
        nav.setPalette(next)
        styleNowPlaying()
    }

    // ---- Pages ----

    private fun showHome() {
        showingApps = false
        appsPage.visibility = View.GONE
        homePage.visibility = View.VISIBLE
        nav.select(0)
        showNowPlaying()
        if (dock.childCount > 0) dock.getChildAt(0).requestFocus()
    }

    private fun showApps() {
        showingApps = true
        fillApps()
        homePage.visibility = View.GONE
        appsPage.visibility = View.VISIBLE
        appsPage.scrollTo(0, 0)
        nav.select(1)
        nowCard.visibility = View.GONE
        if (appsGrid.childCount > 0) appsGrid.getChildAt(0).requestFocus()
    }

    // ---- Now Playing ----

    private fun buildNowPlaying(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(12f), dp(14f), dp(12f))
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
            // OK on the card itself opens the app that is playing (e.g. Spotify).
            isFocusable = true
            isClickable = true
            id = View.generateViewId()
            contentDescription = getString(R.string.open_playing_app)
            setOnClickListener { openPlayingApp() }
            setOnFocusChangeListener { v, focused ->
                v.animate().scaleX(if (focused) 1.03f else 1f).scaleY(if (focused) 1.03f else 1f)
                    .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
                styleNowPlaying()
                if (focused) focusPlayingPalette()
            }
        }
        nowShape = GradientDrawable()
        // Assign the field before anything can call styleNowPlaying(), which reads nowCard.
        nowCard = card
        card.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            nowShape.cornerRadius = (bottom - top) / 2f
        }
        card.background = nowShape

        nowArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = dp(Focus.MEDIA.toFloat()).toFloat()
                setColor(0x33FFFFFF)
            }
            clipToOutline = true
        }
        card.addView(nowArt, LinearLayout.LayoutParams(dp(64f), dp(64f)))

        val words = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), 0, dp(10f), 0)
        }
        nowLabel = text(getString(R.string.now_playing), 12f, palette.onSurfaceVariant, 760).apply {
            letterSpacing = 0.2f
        }
        words.addView(nowLabel)
        nowTitle = text("", 16f, palette.onSurface, 760).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(3f), 0, 0)
        }
        words.addView(nowTitle)
        nowArtist = text("", 14f, palette.onSurfaceVariant, 500).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        words.addView(nowArtist)
        nowProgress = WavyProgress(this)
        val pl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12f)).apply {
            topMargin = dp(6f)
        }
        words.addView(nowProgress, pl)
        card.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // Transport controls: previous track, play/pause, next track.
        nowPrev = transportButton(R.drawable.ic_skip_previous, getString(R.string.skip_previous)) {
            skipPrevious()
        }.also { nowPrevShape = it.background as GradientDrawable }
        nowButton = transportButton(R.drawable.ic_pause, getString(R.string.play_or_pause)) {
            togglePlayback()
        }.also { nowButtonShape = it.background as GradientDrawable }
        nowNext = transportButton(R.drawable.ic_skip_next, getString(R.string.skip_next)) {
            skipNext()
        }.also { nowNextShape = it.background as GradientDrawable }

        card.addView(nowPrev, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginEnd = dp(8f) })
        card.addView(nowButton, LinearLayout.LayoutParams(dp(52f), dp(52f)).apply { marginEnd = dp(8f) })
        card.addView(nowNext, LinearLayout.LayoutParams(dp(44f), dp(44f)))

        // Left/Right inside the card: body -> previous -> play/pause -> next. The body's own
        // nextFocusLeftId is left to the Weiterschauen row (set in renderContinueRow), so Left
        // from the card reaches "Weiterschauen".
        card.nextFocusRightId = nowPrev.id
        nowPrev.nextFocusLeftId = card.id
        nowPrev.nextFocusRightId = nowButton.id
        nowButton.nextFocusLeftId = nowPrev.id
        nowButton.nextFocusRightId = nowNext.id
        nowNext.nextFocusLeftId = nowButton.id
        nowNext.nextFocusRightId = nowNext.id

        styleNowPlaying()
        return card
    }

    private fun transportButton(icon: Int, description: String, onClick: () -> Unit): ImageView =
        ImageView(this).apply {
            id = View.generateViewId()
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(icon)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            isFocusable = true
            isClickable = true
            contentDescription = description
            setOnClickListener { onClick() }
            setOnFocusChangeListener { v, focused ->
                v.animate().scaleX(if (focused) 1.12f else 1f).scaleY(if (focused) 1.12f else 1f)
                    .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
                styleNowPlaying()
                if (focused) focusPlayingPalette()
            }
        }

    /** OK on the card: bring the app that is playing (or that played last) to the front. */
    private fun openPlayingApp() {
        val pkg = playing?.packageName ?: lastPkg ?: return
        launchIntent(pkg)?.let { launch(it) }
    }

    /**
     * The background takes its colour from the cover of what is playing, so focusing the player
     * tints the whole screen with the artwork instead of the last app's banner.
     */
    private fun focusPlayingPalette() {
        val art = lastArt ?: resolvedArt?.takeIf { lastArtUri != null && resolvedArtUri == lastArtUri }
        val key = "now:${lastItem ?: lastPkg ?: "none"}"
        if (art == null) {
            // Spotify posts the title before the cover: keep the current tint and look again
            // shortly instead of falling back to the app icon's colour.
            if (tintRetries < 6) {
                tintRetries++
                handler.removeCallbacks(tintRetry)
                handler.postDelayed(tintRetry, 400)
            }
            return
        }
        tintRetries = 0
        tintedItem = key
        onItemFocused(key, null, art)
    }

    private val tintRetry = Runnable {
        if (nowCard.isFocused || nowCard.hasFocus()) focusPlayingPalette()
    }

    // Media keys rather than MediaController commands: Spotify advertises the session actions
    // but ignores skipToPrevious(), while the platform media key works for every player.
    private fun skipPrevious() {
        if (playing == null) return
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }

    private fun skipNext() {
        if (playing == null) return
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val audio = getSystemService(android.media.AudioManager::class.java) ?: return
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun styleNowPlaying() {
        val bodyFocused = nowCard.isFocused
        nowShape.setColor(withAlpha(palette.container, 0xD9))
        if (bodyFocused) {
            nowShape.setStroke(dp(2f), palette.inverseSurface)
        } else {
            nowShape.setStroke(0, Color.TRANSPARENT)
        }

        val playFocused = nowButton.hasFocus()
        nowButtonShape.setColor(if (playFocused) palette.inverseSurface else palette.primary)
        nowButton.imageTintList =
            ColorStateList.valueOf(if (playFocused) palette.inverseOnSurface else palette.onPrimary)

        for ((view, shape) in arrayOf(nowPrev to nowPrevShape, nowNext to nowNextShape)) {
            val focused = view.hasFocus()
            shape.setColor(if (focused) palette.inverseSurface else withAlpha(palette.containerHigh, 0xE6))
            view.imageTintList =
                ColorStateList.valueOf(if (focused) palette.inverseOnSurface else palette.onSurfaceVariant)
        }

        nowLabel.setTextColor(palette.onSurfaceVariant)
        nowTitle.setTextColor(palette.onSurface)
        nowArtist.setTextColor(palette.onSurfaceVariant)
        nowProgress.setColors(palette.primary, withAlpha(palette.onSurfaceVariant, 0x55))
    }

    /** Dim the skip buttons when there is no live session to send the command to. */
    private fun updateTransportAvailability(st: PlaybackState?) {
        val live = playing != null && st != null
        nowPrev.alpha = if (live) 1f else 0.35f
        nowNext.alpha = if (live) 1f else 0.35f
    }

    private fun startNowPlaying() {
        try {
            if (sessions == null) {
                sessions = getSystemService(MediaSessionManager::class.java)
                mediaListener = ComponentName(this, MediaListener::class.java)
            }
            if (!listening) {
                sessions?.addOnActiveSessionsChangedListener(sessionsChanged, mediaListener)
                listening = true
            }
            pickSession()
        } catch (_: SecurityException) {
            nowCard.visibility = View.GONE
        }
    }

    private fun stopNowPlaying() {
        if (listening) {
            runCatching { sessions?.removeOnActiveSessionsChangedListener(sessionsChanged) }
            listening = false
        }
        playing?.unregisterCallback(mediaCallback)
        playing = null
        liveMeta = null
        liveState = null
    }

    private fun pickSession() {
        if (!listening) return
        var best: MediaController? = null
        var bestMeta: MediaMetadata? = null
        var bestState: PlaybackState? = null
        var bestScore = Long.MIN_VALUE
        try {
            // Any app that publishes a MediaSession counts (Spotify, YouTube Music, SoundCloud,
            // SmartTube, …). The winner is the playing session that was updated most recently, so
            // switching apps or tracks follows along; otherwise the most recent paused one.
            for (c in sessions?.getActiveSessions(mediaListener).orEmpty()) {
                val m = c.metadata ?: continue
                val st = c.playbackState
                val state = st?.state ?: PlaybackState.STATE_NONE
                val running = state == PlaybackState.STATE_PLAYING ||
                    state == PlaybackState.STATE_BUFFERING ||
                    state == PlaybackState.STATE_CONNECTING
                val updated = st?.lastPositionUpdateTime ?: 0L
                val score = (if (running) 1_000_000_000_000L else 0L) + updated
                if (best == null || score > bestScore) {
                    best = c
                    bestMeta = m
                    bestState = st
                    bestScore = score
                }
            }
        } catch (_: SecurityException) {
            best = null
        }
        val same = playing != null && best != null && best.sessionToken == playing!!.sessionToken
        if (same) {
            best = playing
        } else {
            playing?.unregisterCallback(mediaCallback)
            if (best != null) {
                best.registerCallback(mediaCallback, handler)
                sessionPlayFailed = false
            }
        }
        playing = best
        liveMeta = bestMeta
        liveState = bestState
        showNowPlaying()
    }

    private fun showDeviceState(inputId: String, state: Int) {
        val dot = deviceDots[inputId] ?: return
        val on = state == TvInputManager.INPUT_STATE_CONNECTED
        if (on == (dot.visibility == View.VISIBLE)) return
        if (on) {
            dot.scaleX = 0f
            dot.scaleY = 0f
            dot.visibility = View.VISIBLE
            dot.animate().scaleX(1f).scaleY(1f)
                .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
        } else {
            dot.animate().scaleX(0f).scaleY(0f)
                .setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.FAST_EFFECTS_MS)
                .withEndAction { dot.visibility = View.GONE }.start()
        }
    }

    private fun showNowPlaying() {
        val m = if (playing != null) liveMeta else null
        val st = if (playing != null) liveState else null
        val state = st?.state ?: PlaybackState.STATE_NONE
        val running = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
        val active = if (m != null && st != null && (running || state == PlaybackState.STATE_PAUSED)) {
            rememberMedia(m, st)
            true
        } else {
            false
        }
        if (!active && wasActive) freezeMedia()
        wasActive = active
        if (!foreground) return
        if (!active && !showingApps && lastPkg != null &&
            System.currentTimeMillis() - lastSeenAt < REMEMBER_MS && launchIntent(lastPkg!!) != null
        ) {
            showRemembered()
            return
        }
        showingRemembered = false
        if (!active || showingApps || st == null) {
            if (nowCard.visibility == View.VISIBLE) {
                nowCard.animate().alpha(0f).setDuration(200)
                    .withEndAction { nowCard.visibility = View.GONE }.start()
            }
            return
        }
        if (running) handler.removeCallbacks(checkResumed)
        nowTitle.text = lastTitle
        nowArtist.text = lastArtist
        showArt()
        nowProgress.visibility = if (lastDuration > 0) View.VISIBLE else View.GONE
        nowProgress.setState(st.position, st.lastPositionUpdateTime, st.playbackSpeed, lastDuration, running)
        nowButton.setImageResource(if (running) R.drawable.ic_pause else R.drawable.ic_play)
        updateTransportAvailability(st)
        styleNowPlaying()
        // A new track while the card is focused re-tints from the new cover.
        val nowKey = "now:${lastItem ?: lastPkg ?: "none"}"
        if ((nowCard.isFocused || nowCard.hasFocus()) && nowKey != tintedItem) focusPlayingPalette()
        nowCard.animate().cancel()
        if (nowCard.visibility != View.VISIBLE || nowCard.alpha < 1f) {
            nowCard.alpha = 0f
            nowCard.translationY = dp(10f).toFloat()
            nowCard.visibility = View.VISIBLE
            nowCard.animate().alpha(1f).translationY(0f)
                .setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start()
        }
    }

    private fun rememberMedia(m: MediaMetadata, st: PlaybackState) {
        val title = m.getText(MediaMetadata.METADATA_KEY_TITLE)
        val artist = m.getText(MediaMetadata.METADATA_KEY_ARTIST)
            ?: m.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        val pkg = playing?.packageName ?: return
        val item = "$pkg|${m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)}|$title|$artist|" +
            "${m.getText(MediaMetadata.METADATA_KEY_ALBUM)}"
        if (item != lastItem) {
            lastItem = item
            lastTitle = title ?: ""
            lastArtist = artist ?: appLabel(pkg)
            lastPkg = pkg
            lastSessionActivity = playing?.sessionActivity
            lastArt = null
            lastArtUri = null
            resolvedArt = null
            resolvedArtUri = null
        }
        if (lastArt == null) {
            lastArt = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART)
        }
        if (lastArt == null) {
            // Many apps (YouTube Music, SoundCloud, …) only publish a URI for the cover.
            lastArtUri = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: m.getString(MediaMetadata.METADATA_KEY_ART_URI)
        }
        lastMediaId = m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)
        lastMediaUri = m.getString(MediaMetadata.METADATA_KEY_MEDIA_URI)
        lastDuration = m.getLong(MediaMetadata.METADATA_KEY_DURATION)
        lastState = st.state
        lastPosition = st.position
        lastUpdateTime = st.lastPositionUpdateTime
        lastSpeed = st.playbackSpeed
        lastSeenAt = System.currentTimeMillis()
        if (lastState == PlaybackState.STATE_PLAYING || lastState == PlaybackState.STATE_BUFFERING) {
            sessionPlayFailed = false
        }
        handler.removeCallbacks(expire)
    }

    private fun freezeMedia() {
        lastPosition = rememberedPosition()
        lastState = PlaybackState.STATE_PAUSED
        lastSpeed = 0f
        lastUpdateTime = SystemClock.elapsedRealtime()
        lastSeenAt = System.currentTimeMillis()
        sessionPlayFailed = false
        handler.removeCallbacks(expire)
        handler.postDelayed(expire, REMEMBER_MS)
    }

    private fun rememberedPosition(): Long {
        var p = lastPosition
        if (lastState == PlaybackState.STATE_PLAYING) {
            p += ((SystemClock.elapsedRealtime() - lastUpdateTime) * lastSpeed).toLong()
        }
        if (lastDuration > 0) p = minOf(p, lastDuration)
        return maxOf(0L, p)
    }

    private fun forget() {
        lastPkg = null
        lastItem = null
        lastMediaId = null
        lastMediaUri = null
        lastTitle = null
        lastArtist = null
        lastArt = null
        lastArtUri = null
        resolvedArt = null
        resolvedArtUri = null
        shownArt = null
        nowArt.setImageBitmap(null)
        lastSessionActivity = null
        lastPosition = 0L
        lastDuration = 0L
        handler.removeCallbacks(expire)
    }

    private fun showArt() {
        val bmp = lastArt ?: resolvedArt?.takeIf { lastArtUri != null && resolvedArtUri == lastArtUri }
        if (shownArt !== bmp) {
            nowArt.setImageBitmap(bmp)
            shownArt = bmp
        }
        if (lastArt == null && lastArtUri != null && resolvedArtUri != lastArtUri) loadArtUri()
    }

    /** Cover art published as a URI instead of a bitmap (content:// or http(s)). */
    private fun loadArtUri() {
        val uri = lastArtUri ?: return
        resolvedArtUri = uri
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { runCatching { decodeArtUri(uri) }.getOrNull() }
            if (bmp != null && resolvedArtUri == uri && lastArt == null) {
                resolvedArt = bmp
                showArt()
            }
        }
    }

    private fun decodeArtUri(uri: String): Bitmap? {
        val parsed = Uri.parse(uri)
        return when (parsed.scheme) {
            "content", "file", "android.resource" ->
                contentResolver.openInputStream(parsed)?.use { BitmapFactory.decodeStream(it) }
            "http", "https" -> runBlocking { ImageCache.load(this@MainActivity, uri, 512, 512) }
            else -> null
        }
    }

    private fun showRemembered() {
        showingRemembered = true
        nowTitle.text = lastTitle ?: ""
        nowArtist.text = lastArtist ?: lastPkg?.let { appLabel(it) } ?: ""
        showArt()
        nowProgress.visibility = if (lastDuration > 0) View.VISIBLE else View.GONE
        nowProgress.setState(rememberedPosition(), SystemClock.elapsedRealtime(), 0f, lastDuration, false)
        nowButton.setImageResource(R.drawable.ic_play)
        updateTransportAvailability(playing?.playbackState)
        styleNowPlaying()
        nowCard.animate().cancel()
        if (nowCard.visibility != View.VISIBLE || nowCard.alpha < 1f) {
            nowCard.alpha = 1f
            nowCard.translationY = 0f
            nowCard.visibility = View.VISIBLE
        }
    }

    private fun togglePlayback() {
        if (showingRemembered) {
            resumeRemembered()
            return
        }
        val ctrl = playing ?: return
        val st = ctrl.playbackState
        val running = st != null &&
            (st.state == PlaybackState.STATE_PLAYING || st.state == PlaybackState.STATE_BUFFERING)
        if (running) ctrl.transportControls.pause() else resumeRemembered()
    }

    private fun resumeRemembered() {
        val pkg = lastPkg ?: return
        handler.removeCallbacks(checkResumed)
        val st = if (playing != null && pkg == playing!!.packageName) playing!!.playbackState else null
        if (!sessionPlayFailed && st != null && st.state != PlaybackState.STATE_PLAYING &&
            (st.actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)) != 0L
        ) {
            playing!!.transportControls.play()
            handler.postDelayed(checkResumed, RESUME_CHECK_MS)
            return
        }
        val deep = resumeIntent(pkg, lastMediaId, lastMediaUri, rememberedPosition())
        if (deep != null && pm.resolveActivity(deep, 0) != null) {
            launch(deep)
            return
        }
        lastSessionActivity?.let { pi ->
            try {
                prepareResume(pkg)
                pi.send()
                pendingResume?.start()
                return
            } catch (_: PendingIntent.CanceledException) {
                pendingResume?.cancel()
                lastSessionActivity = null
            }
        }
        launchIntent(pkg)?.let { back ->
            prepareResume(pkg)
            back.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            launch(back)
            pendingResume?.start()
        }
    }

    private fun prepareResume(pkg: String) {
        pendingResume?.cancel()
        pendingResume = MediaResume(this, handler, pkg, lastTitle, rememberedPosition())
    }

    private fun resumeIntent(pkg: String, mediaId: String?, mediaUri: String?, positionMs: Long): Intent? {
        for (k in arrayOf(mediaUri, mediaId)) {
            if (k != null && k.startsWith("spotify:")) return Intent(Intent.ACTION_VIEW, Uri.parse(k)).setPackage(pkg)
        }
        if (YOUTUBE == pkg) {
            val id = youtubeId(mediaUri) ?: youtubeId(mediaId)
            if (id != null) {
                var url = "https://www.youtube.com/watch?v=$id"
                if (positionMs > 0) url += "&t=${positionMs / 1000}"
                return Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg)
            }
        }
        for (k in arrayOf(mediaUri, mediaId)) {
            if (k != null && k.startsWith("https://")) return Intent(Intent.ACTION_VIEW, Uri.parse(k)).setPackage(pkg)
        }
        return null
    }

    private fun youtubeId(s: String?): String? {
        if (s.isNullOrEmpty()) return null
        val m = (if (s.contains("://")) YOUTUBE_URL_ID else YOUTUBE_BARE_ID).matcher(s)
        return if (m.find()) m.group(1) else null
    }

    // ---- Native Material Settings & Jellyfin Quick Connect Overlays ----

    private fun dismissOverlay(restoreFocus: Boolean = true) {
        qcJob?.cancel()
        qcJob = null
        overlayView?.let {
            root.removeView(it)
            overlayView = null
        }
        mainContent.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        val backTo = returnFocusView
        returnFocusView = null
        if (!restoreFocus) return
        if (backTo != null && backTo.isAttachedToWindow) {
            backTo.requestFocus()
        } else if (!showingApps && dock.childCount > 0) {
            dock.getChildAt(0).requestFocus()
        } else if (showingApps && appsGrid.childCount > 0) {
            appsGrid.getChildAt(0).requestFocus()
        }
    }

    private fun currentPinnedDock(): MutableList<String> =
        dockApps().filterNot { it.startsWith("input:") }.toMutableList()

    private fun persistDock(next: List<String>, focusPkg: String? = null) {
        ConfigLoader.saveDock(this, next)
        config = config.copy(dock = next)
        dockKey = ""
        fillDock(animate = false, focusPkg = focusPkg)
    }

    private fun startDockReorder(pkg: String) {
        movingDockPkg = pkg
        if (showingApps) showHome()
        dockCards[pkg]?.requestFocus()
        setDockCaptionVisible(pkg, true)
        refreshReorderCaption()
        Toast.makeText(this, getString(R.string.dock_move_toast), Toast.LENGTH_SHORT).show()
    }

    private fun stopDockReorder() {
        val pkg = movingDockPkg ?: return
        movingDockPkg = null
        dockCaptions[pkg]?.text = dockLabels[pkg] ?: appLabel(pkg)
        setDockCaptionVisible(pkg, false)
        dockCards[pkg]?.requestFocus()
    }

    private fun refreshReorderCaption() {
        val moving = movingDockPkg ?: return
        for ((pkg, tv) in dockCaptions) {
            val base = dockLabels[pkg] ?: appLabel(pkg)
            if (pkg == moving) {
                tv.text = getString(R.string.dock_move_hint, base)
                tv.visibility = View.VISIBLE
                tv.alpha = 1f
            } else {
                tv.text = base
            }
        }
    }

    private fun moveDockApp(pkg: String, delta: Int) {
        val list = currentPinnedDock()
        val idx = list.indexOf(pkg)
        if (idx < 0) {
            stopDockReorder()
            return
        }
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (target == idx) return
        list.removeAt(idx)
        list.add(target, pkg)
        persistDock(list, focusPkg = pkg)
    }

    private fun openAppOptionsOverlay(pkg: String, label: CharSequence, sourceCard: View, inDock: Boolean) {
        dismissOverlay(restoreFocus = false)
        returnFocusView = sourceCard
        mainContent.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28f), dp(26f), dp(28f), dp(26f))
            background = GradientDrawable().apply {
                cornerRadius = dp(28f).toFloat()
                setColor(palette.container)
            }
        }
        card.addView(
            text(label, 24f, palette.onSurface, 760).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8f), 0, 0, dp(14f))
            },
        )

        val pinned = currentPinnedDock()
        val isInDock = pkg in pinned
        val entries = mutableListOf<Pair<String, () -> Unit>>()

        if (inDock && pinned.size > 1) {
            entries.add(
                getString(R.string.app_reorder_dock) to {
                    dismissOverlay(restoreFocus = false)
                    startDockReorder(pkg)
                },
            )
        }
        if (isInDock) {
            entries.add(
                getString(R.string.app_remove_dock) to {
                    val idx = pinned.indexOf(pkg)
                    pinned.remove(pkg)
                    val nextFocus = if (inDock && pinned.isNotEmpty()) {
                        pinned[minOf(idx, pinned.lastIndex)]
                    } else {
                        null
                    }
                    dismissOverlay(restoreFocus = !inDock)
                    persistDock(pinned, focusPkg = nextFocus)
                    Toast.makeText(this, getString(R.string.dock_removed), Toast.LENGTH_SHORT).show()
                },
            )
        } else {
            entries.add(
                getString(R.string.app_add_dock) to {
                    pinned.add(pkg)
                    dismissOverlay(restoreFocus = true)
                    persistDock(pinned)
                    Toast.makeText(this, getString(R.string.dock_added), Toast.LENGTH_SHORT).show()
                },
            )
        }
        entries.add(
            getString(R.string.app_info) to {
                dismissOverlay(restoreFocus = false)
                openAppInfo(this, pkg)
            },
        )
        entries.add(
            getString(R.string.settings_close) to {
                dismissOverlay(restoreFocus = true)
            },
        )

        val rows = entries.map { (title, action) ->
            modalButton(title, action).apply { id = View.generateViewId() }
        }
        rows.forEachIndexed { idx, row ->
            row.nextFocusUpId = rows[maxOf(0, idx - 1)].id
            row.nextFocusDownId = rows[minOf(rows.lastIndex, idx + 1)].id
            row.nextFocusLeftId = row.id
            row.nextFocusRightId = row.id
            card.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4f)
                },
            )
        }

        scrim.addView(
            card,
            FrameLayout.LayoutParams(dp(440f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        root.addView(scrim, match())
        overlayView = scrim
        rows.firstOrNull()?.requestFocus()
    }

    private fun openSettingsOverlay() {
        dismissOverlay()
        mainContent.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28f), dp(26f), dp(28f), dp(26f))
            background = GradientDrawable().apply {
                cornerRadius = dp(28f).toFloat()
                setColor(palette.container)
            }
        }
        card.addView(
            text(getString(R.string.settings_title), 26f, palette.onSurface, 760).apply {
                setPadding(dp(8f), 0, 0, dp(14f))
            },
        )

        val entries = listOf(
            getString(R.string.settings_tv_settings) to {
                dismissOverlay()
                openTvSettings(this)
            },
            getString(R.string.settings_change_server) to {
                openSetupOverlay()
            },
            getString(R.string.settings_refresh) to {
                dismissOverlay()
                refreshJellyfin()
            },
            getString(R.string.settings_reload_apps) to {
                dismissOverlay()
                config = ConfigLoader.load(this)
                dockKey = ""
                appsKey = ""
                fillDock()
                if (showingApps) fillApps()
            },
            getString(R.string.settings_close) to {
                dismissOverlay()
            },
        )

        val rows = entries.map { (label, action) ->
            modalButton(label, action).apply { id = View.generateViewId() }
        }
        rows.forEachIndexed { idx, row ->
            row.nextFocusUpId = rows[maxOf(0, idx - 1)].id
            row.nextFocusDownId = rows[minOf(rows.lastIndex, idx + 1)].id
            row.nextFocusLeftId = row.id
            row.nextFocusRightId = row.id
            card.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4f)
                },
            )
        }

        scrim.addView(
            card,
            FrameLayout.LayoutParams(dp(440f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        root.addView(scrim, match())
        overlayView = scrim
        rows.firstOrNull()?.requestFocus()
    }

    private fun openSetupOverlay() {
        dismissOverlay()
        mainContent.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xCC000000.toInt())
            isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28f), dp(24f), dp(28f), dp(24f))
            background = GradientDrawable().apply {
                cornerRadius = dp(28f).toFloat()
                setColor(palette.container)
            }
        }
        card.addView(
            text(getString(R.string.setup_title), 26f, palette.onSurface, 760).apply {
                setPadding(0, 0, 0, dp(12f))
            },
        )

        val urlInput = modalField(
            hint = getString(R.string.setup_server),
            initial = config.jellyfinUrl ?: prefs.serverUrl ?: "",
            password = false,
        )
        val userInput = modalField(
            hint = getString(R.string.setup_user),
            initial = prefs.userName ?: "",
            password = false,
        )
        val passInput = modalField(
            hint = getString(R.string.setup_pass),
            initial = "",
            password = true,
        )
        val statusText = text("", 14f, palette.onSurfaceVariant, 500).apply {
            setPadding(dp(4f), dp(8f), dp(4f), dp(4f))
        }
        val codeText = text("", 48f, palette.primary, 760).apply {
            letterSpacing = 0.25f
            visibility = View.GONE
            setPadding(dp(4f), dp(8f), dp(4f), dp(8f))
        }

        card.addView(urlInput, fieldLp())
        card.addView(userInput, fieldLp())
        card.addView(passInput, fieldLp())
        card.addView(codeText)
        card.addView(statusText)

        if (urlInput.text.isNullOrBlank()) {
            statusText.text = getString(R.string.setup_searching)
            scope.launch {
                val found = discoverJellyfin()
                if (found != null && urlInput.text.isNullOrBlank()) {
                    urlInput.setText(found)
                    statusText.text = getString(R.string.setup_found, found)
                } else if (urlInput.text.isNullOrBlank()) {
                    statusText.text = getString(R.string.setup_none)
                }
            }
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12f), 0, 0)
        }
        val qcBtn = modalPillButton(getString(R.string.setup_quickconnect), primary = true) {
            val server = urlInput.text.toString().trim()
            if (server.isBlank()) return@modalPillButton
            qcJob?.cancel()
            statusText.text = getString(R.string.loading)
            qcJob = scope.launch {
                val client = JellyfinClient(server, null, prefs.deviceId)
                val enabled = runCatching { client.quickConnectEnabled() }
                if (enabled.isFailure) {
                    statusText.text = getString(R.string.setup_error, enabled.exceptionOrNull()?.message ?: "error")
                    return@launch
                }
                if (!enabled.getOrDefault(false)) {
                    statusText.text = getString(R.string.setup_qc_disabled)
                    return@launch
                }
                val qc = runCatching { client.quickConnectInitiate() }.getOrNull()
                if (qc == null) {
                    statusText.text = getString(R.string.setup_qc_failed)
                    return@launch
                }
                codeText.text = qc.code
                codeText.visibility = View.VISIBLE
                statusText.text = getString(R.string.setup_qc_instructions, server) + "\n" +
                    getString(R.string.setup_qc_waiting)
                while (isActive) {
                    delay(2500)
                    val approved = runCatching { client.quickConnectPoll(qc.secret) }.getOrDefault(false)
                    if (approved) {
                        val auth = runCatching { client.authenticateWithQuickConnect(qc.secret) }.getOrNull()
                        if (auth != null) {
                            prefs.serverUrl = server
                            prefs.token = auth.token
                            prefs.userId = auth.userId
                            prefs.userName = auth.userName
                            dismissOverlay()
                            refreshJellyfin()
                        } else {
                            statusText.text = getString(R.string.setup_qc_failed)
                        }
                        return@launch
                    }
                }
            }
        }
        val connectBtn = modalPillButton(getString(R.string.setup_connect), primary = false) {
            val server = urlInput.text.toString().trim()
            if (server.isBlank()) return@modalPillButton
            statusText.text = getString(R.string.loading)
            scope.launch {
                val res = runCatching {
                    JellyfinClient(server, null, prefs.deviceId)
                        .authenticate(userInput.text.toString().trim(), passInput.text.toString())
                }
                res.onSuccess { auth ->
                    prefs.serverUrl = server
                    prefs.token = auth.token
                    prefs.userId = auth.userId
                    prefs.userName = auth.userName
                    dismissOverlay()
                    refreshJellyfin()
                }.onFailure { err ->
                    statusText.text = getString(R.string.setup_error, err.message ?: err.javaClass.simpleName)
                }
            }
        }
        val backBtn = modalPillButton(getString(R.string.setup_back), primary = false) {
            dismissOverlay()
        }

        actions.addView(qcBtn)
        actions.addView(
            connectBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10f)
            },
        )
        actions.addView(
            backBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10f)
            },
        )
        card.addView(actions)

        scrim.addView(
            card,
            FrameLayout.LayoutParams(dp(560f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        root.addView(scrim, match())
        overlayView = scrim
        qcBtn.requestFocus()
    }

    private fun modalButton(label: String, onClick: () -> Unit): TextView {
        val bg = GradientDrawable().apply {
            cornerRadius = dp(16f).toFloat()
            setColor(Color.TRANSPARENT)
        }
        return text(label, 16f, palette.onSurface, 560).apply {
            setPadding(dp(18f), dp(14f), dp(18f), dp(14f))
            isFocusable = true
            isClickable = true
            background = bg
            setOnFocusChangeListener { _, focused ->
                bg.setColor(if (focused) palette.inverseSurface else Color.TRANSPARENT)
                setTextColor(if (focused) palette.inverseOnSurface else palette.onSurface)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun modalPillButton(label: String, primary: Boolean, onClick: () -> Unit): TextView {
        val restBg = if (primary) palette.primary else palette.containerHigh
        val restInk = if (primary) palette.onPrimary else palette.onSurface
        val bg = GradientDrawable().apply {
            cornerRadius = dp(24f).toFloat()
            setColor(restBg)
        }
        return text(label, 15f, restInk, 600).apply {
            setPadding(dp(20f), dp(12f), dp(20f), dp(12f))
            isFocusable = true
            isClickable = true
            background = bg
            setOnFocusChangeListener { v, focused ->
                v.animate().scaleX(if (focused) 1.06f else 1f).scaleY(if (focused) 1.06f else 1f)
                    .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()
                bg.setColor(if (focused) palette.inverseSurface else restBg)
                setTextColor(if (focused) palette.inverseOnSurface else restInk)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun modalField(hint: String, initial: String, password: Boolean): EditText {
        val bg = GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            setColor(palette.containerHigh)
            setStroke(dp(1f), withAlpha(palette.onSurfaceVariant, 0x44))
        }
        return EditText(this).apply {
            setText(initial)
            setHint(hint)
            setHintTextColor(withAlpha(palette.onSurfaceVariant, 0x99))
            setTextColor(palette.onSurface)
            typeface = font(500)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            isSingleLine = true
            inputType = if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            imeOptions = EditorInfo.IME_ACTION_NEXT
            setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            background = bg
            setOnFocusChangeListener { _, focused ->
                bg.setStroke(dp(if (focused) 2f else 1f), if (focused) palette.inverseSurface else withAlpha(palette.onSurfaceVariant, 0x44))
            }
        }
    }

    private fun fieldLp() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8f)
        }

    // ---- Clock Typography & Motion ----

    private fun clockWeight(): Int {
        val cal = Calendar.getInstance()
        val h = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
        val keys = arrayOf(
            floatArrayOf(0f, 250f),
            floatArrayOf(5f, 250f),
            floatArrayOf(9f, 430f),
            floatArrayOf(17f, 430f),
            floatArrayOf(21f, 300f),
            floatArrayOf(24f, 250f),
        )
        for (i in 0 until keys.size - 1) {
            if (h >= keys[i][0] && h <= keys[i + 1][0]) {
                val t = (h - keys[i][0]) / (keys[i + 1][0] - keys[i][0])
                return Math.round(keys[i][1] + (keys[i + 1][1] - keys[i][1]) * t)
            }
        }
        return 300
    }

    private fun clockFont(weight: Int): Typeface {
        val w = Math.round(weight / 10f) * 10
        return clockFonts.getOrPut(w) {
            runCatching {
                Typeface.Builder(assets, "fonts/GoogleSansFlex.ttf")
                    .setFontVariationSettings("'wght' $w, 'opsz' 48, 'ROND' 0")
                    .build()
            }.getOrElse { font(300) }
        }
    }

    private fun changeClock(time: String) {
        val base = clockWeight()
        clock.animate().alpha(0f).translationY(-dp(6f).toFloat())
            .setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.FAST_EFFECTS_MS)
            .withEndAction {
                clock.text = time
                clock.translationY = dp(8f).toFloat()
                clock.animate().alpha(1f).translationY(0f)
                    .setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start()
                ValueAnimator.ofInt(base + 320, base).apply {
                    duration = 700
                    interpolator = Motion.DEFAULT_SPATIAL
                    addUpdateListener { a -> clock.typeface = clockFont(a.animatedValue as Int) }
                    start()
                }
            }.start()
    }

    private fun arrive(v: View, index: Int) {
        v.alpha = 0f
        v.translationY = dp(18f).toFloat()
        v.animate().alpha(1f).translationY(0f).setStartDelay(40L * index)
            .setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start()
    }

    // ---- Helpers ----

    private fun font(requested: Int): Typeface {
        val weight = when {
            requested <= 400 -> 300
            requested <= 650 -> 560
            requested <= 790 -> 760
            else -> 820
        }
        return fonts.getOrPut(weight) {
            runCatching {
                Typeface.Builder(assets, "fonts/GoogleSansFlex.ttf")
                    .setFontVariationSettings("'wght' $weight, 'opsz' 24, 'ROND' 0")
                    .build()
            }.getOrNull() ?: Typeface.create("sans-serif", if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun text(value: CharSequence, sp: Float, color: Int, weight: Int): TextView =
        TextView(this).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            typeface = font(weight)
        }

    private fun appLabel(pkg: String): CharSequence =
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)) }.getOrDefault("")

    private fun launchIntent(pkg: String): Intent? =
        pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)

    private fun launch(intent: Intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    private fun match() =
        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun dp(value: Float): Int =
        Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics))
}

/* ------------------------------------------------------------- Utilities */

private fun formatDuration(ms: Long): String {
    val minutes = (ms / 60_000L).coerceAtLeast(1)
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

private suspend fun discoverJellyfin(): String? = withContext(Dispatchers.IO) {
    runCatching {
        val query = "who is JellyfinServer?"
        val socket = DatagramSocket()
        socket.broadcast = true
        socket.soTimeout = 2500
        socket.send(
            DatagramPacket(
                query.toByteArray(),
                query.length,
                InetAddress.getByName("255.255.255.255"),
                7359,
            ),
        )
        val buf = ByteArray(4096)
        val reply = DatagramPacket(buf, buf.size)
        socket.receive(reply)
        socket.close()
        val o = JSONObject(String(reply.data, 0, reply.length))
        val address = o.optString("Address", "")
        val port = o.optInt("Port", 8096)
        if (address.isBlank()) null else "http://$address:$port"
    }.getOrNull()
}

private const val WHOLPHIN_PKG = "com.github.damontecres.wholphin"
private const val JELLYFIN_TV_PKG = "org.jellyfin.androidtv"

/** Player configured in config.json ("player"), else Wholphin, else Jellyfin for Android TV. */
private fun playerPackage(context: Context, preferred: String?): String? {
    val pm = context.packageManager
    fun installed(pkg: String): Boolean =
        pm.getLeanbackLaunchIntentForPackage(pkg) != null || pm.getLaunchIntentForPackage(pkg) != null
    if (preferred != null && installed(preferred)) return preferred
    if (installed(WHOLPHIN_PKG)) return WHOLPHIN_PKG
    if (installed(JELLYFIN_TV_PKG)) return JELLYFIN_TV_PKG
    return null
}

private fun preferredPlayer(context: Context): String? =
    playerPackage(context, ConfigLoader.load(context).playerPackage)

private fun playInPlayer(context: Context, itemId: String, positionMs: Long?) {
    if (preferredPlayer(context) == WHOLPHIN_PKG) {
        val explicit = Intent("com.github.damontecres.wholphin.PLAYBACK")
            .setComponent(ComponentName(WHOLPHIN_PKG, "$WHOLPHIN_PKG.MainActivity"))
            .putExtra("itemId", itemId)
            .apply { if (positionMs != null && positionMs > 0L) putExtra("position", positionMs) }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(explicit) }.isSuccess) return

        val uri = buildString {
            append("wholphin://play?itemId=").append(itemId)
            if (positionMs != null && positionMs > 0L) append("&position=").append(positionMs)
        }
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(view) }.isSuccess) return
    }
    openPlayer(context)
}

private fun viewInPlayer(context: Context, itemId: String) {
    if (preferredPlayer(context) == WHOLPHIN_PKG) {
        val explicit = Intent(Intent.ACTION_VIEW)
            .setComponent(ComponentName(WHOLPHIN_PKG, "$WHOLPHIN_PKG.MainActivity"))
            .putExtra("itemId", itemId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(explicit) }.isSuccess) return

        val uri = Intent(Intent.ACTION_VIEW, Uri.parse("wholphin://view?itemId=$itemId"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(uri) }.isSuccess) return
    }
    openPlayer(context)
}

/** Opens the Jellyfin player app. Jellyfin for Android TV has no per-item deep link, so this only launches it. */
private fun openPlayer(context: Context) {
    val pkg = preferredPlayer(context)
    if (pkg == null) {
        Toast.makeText(context, R.string.player_missing, Toast.LENGTH_LONG).show()
        return
    }
    val launch = context.packageManager.getLeanbackLaunchIntentForPackage(pkg)
        ?: context.packageManager.getLaunchIntentForPackage(pkg)
    if (launch != null) {
        runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Toast.makeText(context, R.string.player_missing, Toast.LENGTH_LONG).show() }
    } else {
        Toast.makeText(context, R.string.player_missing, Toast.LENGTH_LONG).show()
    }
}

private fun openAppInfo(context: Context, pkg: String) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun openTvSettings(context: Context) {
    val intent = Intent()
        .setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.MainSettings"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure {
        val fallback = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(fallback) }
    }
}

private fun launchPackage(context: Context, pkg: String) {
    val intent = context.packageManager.getLeanbackLaunchIntentForPackage(pkg)
        ?: context.packageManager.getLaunchIntentForPackage(pkg)
        ?: return
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
