package com.soundhoreg.player

import android.Manifest
import android.annotation.SuppressLint
import android.app.SearchManager
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.media3.common.MimeTypes
import java.io.File
import java.io.FileOutputStream
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.TextUtils
import android.text.Editable
import android.text.TextWatcher
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.load
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.sin

@androidx.annotation.OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private enum class Tab { LOCAL, STREAM, YOUTUBE, THEATER, TV }
    private enum class Engine { EXO, YT, TUNER, NONE }
    private data class MediaEntry(val uri: Uri, val title: String)
    private data class HistoryItem(val id: String, var title: String)

    private class SliderRow(
        val seek: SeekBar,
        val label: TextView,
        val title: String,
        val lo: Float,
        val step: Float,
        val fmt: (Float) -> String
    ) {
        fun value(): Float = lo + seek.progress * step
        fun refresh() {
            label.text = title + ": " + fmt(value())
        }

        fun set(v: Float) {
            seek.progress = Math.round((v - lo) / step)
            refresh()
        }
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val HUD_HIDE_MS = 5000L
    }

    // ------------------------------------------------------------------ state
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private lateinit var store: DspStore
    private lateinit var visual: ThemeAndVisualManager
    private val visualData = VisualData()
    private val processor = HoregAudioProcessor()
    private val hardwareFx = HardwareFx()
    private val globalTap = GlobalAudioTap()
    private lateinit var player: ExoPlayer
    private lateinit var voice: VoiceSearchManager

    private var currentTab = Tab.LOCAL
    private var muted = false
    private var ducked = false
    private var uiSyncing = false
    private var hudVisible = true
    private var panelVisible = false
    private var hasVideo = false
    private var ytPlaying = false
    private var ytPlayer: YouTubePlayer? = null
    private var pendingYtId: String? = null
    private var seeking = false
    private var currentIndex = -1
    private var deviceIndex: List<MediaEntry>? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var pendingMicAction: (() -> Unit)? = null
    private var pendingStorageAction: (() -> Unit)? = null

    // Mode pemutar: ExoPlayer dipakai bersama oleh Lokal, Stream DSP, dan TV internet
    private var playerMode = Tab.LOCAL
    private var localResumeIndex = 0
    private var localResumePos = 0L
    private val started = BooleanArray(Tab.values().size)
    private lateinit var ui: StreamScreen
    private lateinit var stageFrame: FrameLayout
    private lateinit var tuner: TunerController
    private lateinit var tunerHost: FrameLayout
    private var tunerActive = false
    private var tunerChannels: List<TunerController.Channel> = emptyList()
    private var tunerIndex = -1
    private var tvChannels: List<StreamItem> = emptyList()
    private var tvIndex = -1
    private var tvCountryIdx = 0
    private var tvListIsTuner = false
    private var browseKind: HeaderKind? = null
    private var browseVisible = true
    private var osdExpanded = false
    private var searchFocused = false
    private var showViz = true
    private var autoplay = true
    private var gridSpan = 3
    private var suppressSuggest = false
    private var suggestToken = 0
    private var searchToken = 0
    private var resultItems: List<StreamItem> = emptyList()
    private val streamHistory = ArrayList<StreamItem>()
    private val suggestRunnable = Runnable { runSuggest() }
    private lateinit var swAutoPlay: SwitchCompat
    private lateinit var swShowViz: SwitchCompat

    // Stream: video berikutnya = video terkait YouTube (bukan hasil pencarian yang sama)
    private var current: StreamItem? = null
    private val backStack = ArrayList<StreamItem>()
    private var upNext: List<StreamItem> = emptyList()
    private val playedUrls = HashSet<String>()
    private var playlistQueue: List<StreamItem>? = null
    private var playlistPos = 0
    private var lastResolved: ResolvedStream? = null
    private var resolveToken = 0
    private var streamRetries = 0
    private var streamQuality = 1080
    private val qualityOptions = intArrayOf(360, 480, 720, 1080, 0)
    private var ytPosSec = 0f
    private var ytDurSec = 0f

    private val entries = ArrayList<MediaEntry>()
    private val playlistTitles = ArrayList<String>()
    private val history = ArrayList<HistoryItem>()
    private val historyLabels = ArrayList<String>()
    private lateinit var playlistAdapter: ArrayAdapter<String>
    private lateinit var historyAdapter: ArrayAdapter<String>

    // ------------------------------------------------------------------ views
    private lateinit var root: FrameLayout
    private lateinit var bgImage: ImageView
    private lateinit var bgDim: View
    private lateinit var bgEffect: BackgroundEffectView
    private lateinit var topBar: View
    private lateinit var tvStatus: TextView
    private lateinit var contentRow: LinearLayout
    private lateinit var stageColumn: LinearLayout
    private lateinit var controlScroll: ScrollView
    private lateinit var controlsContainer: LinearLayout
    private lateinit var vizStrip: View
    private lateinit var panelLocal: View
    private lateinit var panelYoutube: View
    private lateinit var panelTheater: View
    private lateinit var navSearch: SideIconView
    private lateinit var tabLocal: SideIconView
    private lateinit var tabStream: SideIconView
    private lateinit var tabYoutube: SideIconView
    private lateinit var tabTheater: SideIconView
    private lateinit var tabTv: SideIconView
    private lateinit var btnMic: SideIconView
    private lateinit var btnMute: SideIconView
    private lateinit var btnPanel: SideIconView
    private lateinit var playerView: PlayerView
    private lateinit var tvNowPlaying: TextView
    private lateinit var localControls: View
    private lateinit var sbSeek: SeekBar
    private lateinit var tvTime: TextView
    private lateinit var btnPrev: Button
    private lateinit var btnPlay: Button
    private lateinit var btnNext: Button
    private lateinit var btnPick: Button
    private lateinit var btnScan: Button
    private lateinit var listPlaylist: ListView
    private lateinit var localButtonsRow: View
    private lateinit var ytInputRow: View
    private lateinit var etYt: EditText
    private lateinit var btnYtPlay: Button
    private lateinit var ytView: YouTubePlayerView
    private lateinit var tvHistoryTitle: View
    private lateinit var listHistory: ListView
    private lateinit var webRow: View
    private lateinit var etWeb: EditText
    private lateinit var btnWebGo: Button
    private lateinit var btnWebBack: Button
    private lateinit var btnWebHome: Button
    private lateinit var webView: WebView
    private lateinit var vizView: VisualizerView
    private lateinit var subView: SubwooferView
    private lateinit var vuView: VuMeterView
    private lateinit var badgeMuted: TextView
    private lateinit var listenOverlay: View
    private lateinit var listenWave: ListeningWaveView
    private lateinit var tvListen: TextView
    private lateinit var fullscreenContainer: FrameLayout

    // kontrol panel DSP (dibuat lewat kode)
    private val presetButtons = LinkedHashMap<PresetId, Button>()
    private val themeButtons = ArrayList<Button>()
    private val effectButtons = ArrayList<Button>()
    private lateinit var swNorm: SwitchCompat
    private lateinit var rowLufs: SliderRow
    private lateinit var tvLoudness: TextView
    private lateinit var swXo: SwitchCompat
    private lateinit var rowHp: SliderRow
    private lateinit var rowLp: SliderRow
    private lateinit var rowSub: SliderRow
    private val eqRows = ArrayList<SliderRow>()
    private lateinit var swComp: SwitchCompat
    private lateinit var rowThr: SliderRow
    private lateinit var rowRatio: SliderRow
    private lateinit var rowMakeup: SliderRow
    private lateinit var swHwEq: SwitchCompat
    private lateinit var rowBass: SliderRow
    private lateinit var rowVirt: SliderRow
    private lateinit var swAutoHide: SwitchCompat
    private lateinit var rowPanelAlpha: SliderRow
    private lateinit var rowBgDark: SliderRow

    private val imageLoader: ImageLoader by lazy {
        ImageLoader.Builder(this)
            .components {
                if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
            }
            .build()
    }

    // ------------------------------------------------------------------ activity result
    private val pickMedia =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
            onMediaPicked(uris)
            refreshBrowse()
        }
    private val pickBackground =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) {
                }
                setBackgroundUri(uri)
            }
        }
    private val micLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted: Boolean ->
            val action = pendingMicAction
            pendingMicAction = null
            if (granted) {
                action?.invoke()
                if (needsTap()) startTapIfAllowed()
            } else {
                setStatus("Izin mikrofon ditolak: perintah suara dan visualizer YouTube tidak aktif.")
            }
        }
    private val storageLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res: Map<String, Boolean> ->
            val action = pendingStorageAction
            pendingStorageAction = null
            if (res.values.all { it }) action?.invoke()
            else setStatus("Izin penyimpanan ditolak. Gunakan tombol Pilih File (tanpa izin khusus).")
        }

    // ================================================================== lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("soundhoreg_ui", MODE_PRIVATE)
        store = DspStore(this)
        visual = ThemeAndVisualManager(this)
        showViz = prefs.getBoolean("show_viz", true)

        bindViews()
        setupPlayer()
        setupTopBar()
        setupLocalPanel()
        setupTuner()
        setupStreamPanel()
        setupYoutubePanel()
        setupTheaterPanel()
        buildControls()
        setupVoice()
        setupBackPress()

        vizView.data = visualData
        vuView.data = visualData
        subView.data = visualData

        badgeMuted.background = GradientDrawable().apply {
            setColor(0xDDD50000.toInt())
            cornerRadius = dp(12).toFloat()
        }

        restoreBackground()
        applyResponsiveLayout()
        visual.applyAll(root)
        bgEffect.effect = visual.effect
        applyDsp()
        syncControls()
        updateThemeButtons()
        updateEffectButtons()
        selectTab(Tab.STREAM)
        handleExternalIntent(intent)
        enterImmersive()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternalIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        Choreographer.getInstance().postFrameCallback(frameCallback)
        handler.post(ticker)
        if (needsTap()) startTapIfAllowed()
    }

    override fun onPause() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onStop() {
        if (hasVideo) player.pause()
        globalTap.stop()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersive()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        voice.destroy()
        globalTap.stop()
        hardwareFx.release()
        player.release()
        if (::tuner.isInitialized) tuner.stop()
        webView.destroy()
        super.onDestroy()
    }

    private fun enterImmersive() {
        val c = WindowInsetsControllerCompat(window, root)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun setStatus(s: String) {
        tvStatus.text = s
    }

    // ================================================================== view binding
    private fun bindViews() {
        root = findViewById(R.id.root)
        bgImage = findViewById(R.id.bg_image)
        bgDim = findViewById(R.id.bg_dim)
        bgEffect = findViewById(R.id.bg_effect)
        topBar = findViewById(R.id.top_bar)
        tvStatus = findViewById(R.id.tv_status)
        contentRow = findViewById(R.id.content_row)
        stageColumn = findViewById(R.id.stage_column)
        stageFrame = findViewById(R.id.stage_frame)
        controlScroll = findViewById(R.id.control_scroll)
        controlsContainer = findViewById(R.id.controls_container)
        vizStrip = findViewById(R.id.viz_strip)
        panelLocal = findViewById(R.id.panel_local)
        panelYoutube = findViewById(R.id.panel_youtube)
        panelTheater = findViewById(R.id.panel_theater)
        navSearch = findViewById(R.id.nav_search)
        tabLocal = findViewById(R.id.tab_local)
        tabStream = findViewById(R.id.tab_stream)
        tabYoutube = findViewById(R.id.tab_youtube)
        tabTheater = findViewById(R.id.tab_theater)
        tabTv = findViewById(R.id.tab_tv)
        btnMic = findViewById(R.id.btn_mic)
        btnMute = findViewById(R.id.btn_mute)
        btnPanel = findViewById(R.id.btn_panel)
        playerView = findViewById(R.id.player_view)
        tvNowPlaying = findViewById(R.id.tv_now_playing)
        localControls = findViewById(R.id.local_controls)
        sbSeek = findViewById(R.id.sb_seek)
        tvTime = findViewById(R.id.tv_time)
        btnPrev = findViewById(R.id.btn_prev)
        btnPlay = findViewById(R.id.btn_play)
        btnNext = findViewById(R.id.btn_next)
        btnPick = findViewById(R.id.btn_pick)
        btnScan = findViewById(R.id.btn_scan)
        listPlaylist = findViewById(R.id.list_playlist)
        localButtonsRow = findViewById(R.id.local_buttons_row)
        ytInputRow = findViewById(R.id.yt_input_row)
        etYt = findViewById(R.id.et_yt)
        btnYtPlay = findViewById(R.id.btn_yt_play)
        ytView = findViewById(R.id.youtube_player_view)
        tvHistoryTitle = findViewById(R.id.tv_history_title)
        listHistory = findViewById(R.id.list_history)
        webRow = findViewById(R.id.web_row)
        etWeb = findViewById(R.id.et_web)
        btnWebGo = findViewById(R.id.btn_web_go)
        btnWebBack = findViewById(R.id.btn_web_back)
        btnWebHome = findViewById(R.id.btn_web_home)
        webView = findViewById(R.id.webview_theater)
        vizView = findViewById(R.id.visualizer_view)
        subView = findViewById(R.id.subwoofer_view)
        vuView = findViewById(R.id.vu_meter_view)
        badgeMuted = findViewById(R.id.badge_muted)
        listenOverlay = findViewById(R.id.listen_overlay)
        listenWave = findViewById(R.id.listen_wave)
        tvListen = findViewById(R.id.tv_listen)
        fullscreenContainer = findViewById(R.id.fullscreen_container)
    }

    // ================================================================== responsive layout
    private fun applyResponsiveLayout() {
        val dm = resources.displayMetrics
        val wide = dm.widthPixels > dm.heightPixels
        contentRow.orientation = LinearLayout.VERTICAL
        stageColumn.layoutParams = LinearLayout.LayoutParams(MATCH, MATCH)
        // Panel pengaturan MENGAMBANG di atas video (video tetap layar penuh)
        if (wide) {
            val w = minOf(dp(440), (dm.widthPixels * 0.46f).toInt())
            val lp = FrameLayout.LayoutParams(w, MATCH, Gravity.END)
            lp.topMargin = dp(70)
            lp.bottomMargin = dp(12)
            lp.marginEnd = dp(12)
            controlScroll.layoutParams = lp
        } else {
            val lp = FrameLayout.LayoutParams(MATCH, (dm.heightPixels * 0.62f).toInt(), Gravity.BOTTOM)
            lp.setMargins(dp(8), 0, dp(8), dp(8))
            controlScroll.layoutParams = lp
        }
        gridSpan = if (wide) 3 else 2
        if (::ui.isInitialized) ui.stripAllowed = wide
    }

    // ================================================================== player
    private fun setupPlayer() {
        val renderers = object : DefaultRenderersFactory(this@MainActivity) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf<AudioProcessor>(processor))
                    .build()
            }
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)

        player = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        playerView.player = player
        hardwareFx.attach(player.audioSessionId)

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncPlayIcon()
                updateKeepScreenOn()
                scheduleHudHide()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) onPlaybackEnded()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (playerMode != Tab.LOCAL) return
                currentIndex = player.currentMediaItemIndex
                playlistAdapter.notifyDataSetChanged()
                if (::ui.isInitialized) updateOsdLocal()
            }

            override fun onTracksChanged(tracks: Tracks) {
                hasVideo = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
                updateStreamUi()
            }

            override fun onPlayerError(error: PlaybackException) {
                onExoError(error)
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                hardwareFx.attach(audioSessionId)
                hardwareFx.apply(store.effective())
            }
        })
    }

    private fun updateKeepScreenOn() {
        if (player.isPlaying || ytPlaying) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ================================================================== volume / mute
    private fun applyVolume() {
        val v = when {
            muted -> 0f
            ducked -> 0.2f
            else -> 1f
        }
        player.volume = v
        ytPlayer?.let {
            if (muted) it.mute() else {
                it.unMute()
                it.setVolume(if (ducked) 20 else 100)
            }
        }
        webMute(muted)
        if (::tuner.isInitialized) tuner.setVolume(if (muted) 0f else if (ducked) 0.2f else 1f)
    }

    /** Mute hanya memutus volume pemutar; pengaturan DSP/LUFS tidak disentuh. */
    private fun setMuted(m: Boolean) {
        muted = m
        applyVolume()
        badgeMuted.visibility = if (m) View.VISIBLE else View.GONE
        btnMute.muted = m
        btnMute.isSelected = m
        setStatus(if (m) "MUTED" else "Suara dinyalakan")
    }

    private fun toggleMute() = setMuted(!muted)

    private fun webMute(m: Boolean) {
        val js = "(function(){var v=document.querySelectorAll('video,audio');" +
            "for(var i=0;i<v.length;i++){v[i].muted=" + m + ";}})();"
        try {
            webView.evaluateJavascript(js, null)
        } catch (e: Exception) {
        }
    }

    private fun webPause() {
        try {
            webView.evaluateJavascript(
                "(function(){var v=document.querySelectorAll('video,audio');for(var i=0;i<v.length;i++){v[i].pause();}})();",
                null
            )
        } catch (e: Exception) {
        }
    }

    // ================================================================== sidebar / tab
    private fun setupTopBar() {
        navSearch.kind = IconKind.SEARCH
        tabStream.kind = IconKind.HOME
        tabLocal.kind = IconKind.LOCAL
        tabYoutube.kind = IconKind.YOUTUBE
        tabTheater.kind = IconKind.WEB
        tabTv.kind = IconKind.TV
        btnMic.kind = IconKind.MIC
        btnMute.kind = IconKind.SPEAKER
        btnPanel.kind = IconKind.SETTINGS

        navSearch.setOnClickListener { openSearch() }
        tabStream.setOnClickListener { onTabClick(Tab.STREAM) }
        tabLocal.setOnClickListener { onTabClick(Tab.LOCAL) }
        tabYoutube.setOnClickListener { onTabClick(Tab.YOUTUBE) }
        tabTheater.setOnClickListener { selectTab(Tab.THEATER) }
        tabTv.setOnClickListener { onTabClick(Tab.TV) }
        btnMic.setOnClickListener { startVoice() }
        btnMute.setOnClickListener { toggleMute() }
        btnPanel.setOnClickListener { setPanel(!panelVisible) }
        btnPanel.isSelected = panelVisible
    }

    /** Menyentuh ikon yang sama: bolak-balik antara daftar dan video. */
    private fun onTabClick(t: Tab) {
        if (currentTab == t) showBrowse(!browseVisible) else selectTab(t)
    }

    private fun openSearch() {
        if (currentTab != Tab.STREAM && currentTab != Tab.YOUTUBE) selectTab(Tab.STREAM)
        showBrowse(true)
        ui.etSearch.requestFocus()
    }

    /** Panel pengaturan mengambang di atas video. */
    private fun setPanel(show: Boolean) {
        panelVisible = show
        controlScroll.visibility = if (show && hudVisible) View.VISIBLE else View.GONE
        btnPanel.isSelected = show
        if (show) presetButtons.values.firstOrNull()?.requestFocus()
        updateFocusLinks()
    }

    private fun selectTab(t: Tab) {
        val prev = currentTab
        currentTab = t
        val exoish = { x: Tab -> x == Tab.LOCAL || x == Tab.STREAM || x == Tab.TV }
        if (t == Tab.YOUTUBE || t == Tab.THEATER) player.pause()
        if (exoish(t) && prev != t && exoish(prev)) player.pause()
        if (t != Tab.YOUTUBE) ytPlayer?.pause()
        if (t != Tab.THEATER) webPause()
        if (t != Tab.TV && tunerActive) {
            tuner.stop()
            tunerActive = false
        }
        if (t == Tab.LOCAL && playerMode != Tab.LOCAL) restoreLocalPlayer()
        if ((t == Tab.STREAM || t == Tab.TV) && playerMode != t) started[t.ordinal] = false
        if (prev != t) {
            browseVisible = !started[t.ordinal]
            osdExpanded = false
        }
        for ((tab, b) in listOf(
            Tab.STREAM to tabStream, Tab.LOCAL to tabLocal, Tab.YOUTUBE to tabYoutube,
            Tab.THEATER to tabTheater, Tab.TV to tabTv
        )) b.isSelected = tab == t

        updateSurfaces()
        if (t == Tab.YOUTUBE || t == Tab.THEATER) startTapIfAllowed() else globalTap.stop()
        if (t == Tab.THEATER && webView.url == null) loadWeb("https://www.google.com")
        refreshBrowse()
        refreshStrip()
        updateFocusLinks()
        updateStreamUi()
        scheduleHudHide()
    }

    private fun updateSurfaces() {
        val t = currentTab
        val exoVisible = t == Tab.LOCAL || t == Tab.STREAM || (t == Tab.TV && !tunerActive)
        panelLocal.visibility = if (exoVisible) View.VISIBLE else View.GONE
        panelYoutube.visibility = if (t == Tab.YOUTUBE) View.VISIBLE else View.GONE
        panelTheater.visibility = if (t == Tab.THEATER) View.VISIBLE else View.GONE
        tunerHost.visibility = if (t == Tab.TV && tunerActive) View.VISIBLE else View.GONE
    }

    private fun needsTap(): Boolean = currentTab == Tab.YOUTUBE || currentTab == Tab.THEATER

    private fun engine(): Engine = when (currentTab) {
        Tab.LOCAL, Tab.STREAM -> Engine.EXO
        Tab.TV -> if (tunerActive) Engine.TUNER else Engine.EXO
        Tab.YOUTUBE -> Engine.YT
        Tab.THEATER -> Engine.NONE
    }

    private fun isPlayingNow(): Boolean = when (engine()) {
        Engine.EXO -> player.isPlaying
        Engine.YT -> ytPlaying
        Engine.TUNER -> true
        Engine.NONE -> false
    }

    private fun togglePlay() {
        when (engine()) {
            Engine.EXO -> {
                if (player.isPlaying) {
                    player.pause()
                } else if (player.mediaItemCount > 0) {
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                    player.play()
                }
            }
            Engine.YT -> {
                if (ytPlaying) ytPlayer?.pause() else ytPlayer?.play()
            }
            else -> {}
        }
    }

    private fun positionMs(): Long = when (engine()) {
        Engine.EXO -> player.currentPosition.coerceAtLeast(0L)
        Engine.YT -> (ytPosSec * 1000f).toLong()
        else -> 0L
    }

    private fun durationMs(): Long = when (engine()) {
        Engine.EXO -> player.duration.coerceAtLeast(0L)
        Engine.YT -> (ytDurSec * 1000f).toLong()
        else -> 0L
    }

    private fun seekFraction(f: Float) {
        when (engine()) {
            Engine.EXO -> {
                val d = player.duration
                if (d > 0) player.seekTo((d * f).toLong())
            }
            Engine.YT -> ytPlayer?.seekTo(ytDurSec * f)
            else -> {}
        }
    }

    private fun syncPlayIcon() {
        if (::ui.isInitialized) ui.btnPlay.kind = if (isPlayingNow()) IconKind.PAUSE else IconKind.PLAY
    }

    private fun isLiveNow(): Boolean =
        currentTab == Tab.TV || (engine() == Engine.EXO && player.isCurrentMediaItemLive)

    /** Isi layar telusur sesuai menu yang aktif. */
    private fun refreshBrowse() {
        if (!::ui.isInitialized) return
        when (currentTab) {
            Tab.LOCAL -> {
                ui.setHeader(HeaderKind.LOCAL)
                browseKind = HeaderKind.LOCAL
                resultItems = entries.map { StreamItem(it.uri.toString(), it.title, "Media lokal") }
                ui.showItems(
                    resultItems, CardMode.LIST,
                    if (entries.isEmpty()) "Belum ada media. Tekan Pilih File atau Pindai Memori/USB."
                    else "Media lokal (" + entries.size + ")",
                    gridSpan
                )
            }
            Tab.TV -> {
                ui.setHeader(HeaderKind.TV)
                if (browseKind != HeaderKind.TV) {
                    if (tvListIsTuner || tvChannels.isNotEmpty()) showTvList() else loadTvCountry(tvCountryIdx)
                }
            }
            Tab.STREAM, Tab.YOUTUBE -> {
                ui.setHeader(HeaderKind.SEARCH)
                if (browseKind != HeaderKind.SEARCH || resultItems.isEmpty()) showHome()
            }
            Tab.THEATER -> {}
        }
    }

    private fun contentFocusView(): View = when {
        currentTab == Tab.THEATER -> etWeb
        browseVisible -> when (currentTab) {
            Tab.LOCAL -> ui.btnPick
            Tab.TV -> ui.tvButtons.firstOrNull() ?: tabTv
            else -> ui.btnMic
        }
        else -> ui.btnPlay
    }

    private fun defaultFocusView(): View =
        if (panelVisible) (presetButtons.values.firstOrNull() ?: btnPanel) else contentFocusView()

    /** Tombol sidebar mengarah ke konten dengan panah kanan (navigasi remote). */
    private fun updateFocusLinks() {
        if (!::ui.isInitialized) return
        val id = contentFocusView().id
        for (b in listOf(navSearch, tabStream, tabLocal, tabYoutube, tabTheater, tabTv, btnMic, btnMute, btnPanel)) {
            b.nextFocusRightId = id
        }
    }

    private fun updateStreamUi() {
        if (!::ui.isInitialized) return
        val overlayTab = currentTab != Tab.THEATER
        val playback = overlayTab && !browseVisible
        val stripHas = ui.stripAdapter.itemCount > 0
        ui.browse.visibility = if (overlayTab && browseVisible) View.VISIBLE else View.GONE
        ui.osd.visibility = if (playback && hudVisible) View.VISIBLE else View.GONE
        ui.strip.visibility = if (playback && hudVisible && osdExpanded && stripHas) View.VISIBLE else View.GONE
        ui.seekRow.visibility = if (isLiveNow()) View.GONE else View.VISIBLE
        ui.btnMore.visibility = if (stripHas) View.VISIBLE else View.GONE
        val yt = currentTab == Tab.STREAM || currentTab == Tab.YOUTUBE
        ui.btnAutoplay.visibility = if (yt) View.VISIBLE else View.GONE
        ui.btnDesc.visibility = if (yt) View.VISIBLE else View.GONE
        ui.btnQuality.visibility = if (currentTab == Tab.STREAM) View.VISIBLE else View.GONE
        val videoVisible = playback && when (engine()) {
            Engine.EXO -> hasVideo
            Engine.YT -> true
            Engine.TUNER -> true
            Engine.NONE -> false
        }
        vizStrip.visibility = when {
            !hudVisible || !showViz || searchFocused || videoVisible || currentTab == Tab.THEATER -> View.GONE
            else -> View.VISIBLE
        }
        // widget lama (tersembunyi, dipertahankan hanya demi kompatibilitas)
        localControls.visibility = View.GONE
        tvNowPlaying.visibility = View.GONE
        ytInputRow.visibility = View.GONE
        tvHistoryTitle.visibility = View.GONE
        listHistory.visibility = View.GONE
    }

    // ================================================================== local panel
    private fun themedAdapter(items: MutableList<String>, selected: () -> Int): ArrayAdapter<String> =
        object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_list_item_1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(visual.theme.text)
                v.textSize = 15f
                v.maxLines = 1
                v.ellipsize = TextUtils.TruncateAt.END
                v.setBackgroundColor(
                    if (position == selected()) ColorUtils.setAlphaComponent(visual.theme.accent, 0x55)
                    else Color.TRANSPARENT
                )
                return v
            }
        }

    private fun setupLocalPanel() {
        playlistAdapter = themedAdapter(playlistTitles) { currentIndex }
        listPlaylist.adapter = playlistAdapter
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrEmpty()) return n
                }
            }
        } catch (e: Exception) {
        }
        return uri.lastPathSegment ?: "Media"
    }

    private fun onMediaPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val list = uris.map { u ->
            try {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
            }
            MediaEntry(u, displayName(u))
        }
        if (player.mediaItemCount == 0) setPlaylist(list, 0, true) else appendEntries(list)
        setStatus("${list.size} file ditambahkan.")
    }

    private fun toItem(e: MediaEntry): MediaItem =
        MediaItem.Builder()
            .setUri(e.uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(e.title).build())
            .build()

    private fun refreshPlaylistUi() {
        playlistTitles.clear()
        for (e in entries) playlistTitles.add(e.title)
        playlistAdapter.notifyDataSetChanged()
    }

    private fun setPlaylist(list: List<MediaEntry>, startIndex: Int, autoPlay: Boolean) {
        entries.clear()
        entries.addAll(list)
        refreshPlaylistUi()
        player.setMediaItems(list.map { toItem(it) }, startIndex, 0L)
        player.prepare()
        currentIndex = startIndex
        tvNowPlaying.text = entries.getOrNull(startIndex)?.title ?: "—"
        if (autoPlay) player.play()
    }

    private fun appendEntries(list: List<MediaEntry>) {
        entries.addAll(list)
        refreshPlaylistUi()
        player.addMediaItems(list.map { toItem(it) })
    }

    private fun playIndex(i: Int) {
        if (i < 0 || i >= player.mediaItemCount) return
        player.seekTo(i, 0L)
        player.prepare()
        player.play()
    }

    private fun playEntry(e: MediaEntry) {
        val idx = entries.indexOfFirst { it.uri == e.uri }
        if (idx >= 0) {
            playIndex(idx)
        } else if (player.mediaItemCount == 0) {
            setPlaylist(listOf(e), 0, true)
        } else {
            appendEntries(listOf(e))
            playIndex(entries.size - 1)
        }
    }

    private fun fmtTime(ms: Long): String {
        if (ms < 0) return "00:00"
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    // ---- penyimpanan / MediaStore
    private fun storagePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private fun hasStoragePermission(): Boolean =
        storagePermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

    private fun ensureStorage(then: () -> Unit) {
        if (hasStoragePermission()) then()
        else {
            pendingStorageAction = then
            storageLauncher.launch(storagePermissions())
        }
    }

    private fun scanDevice(onDone: (List<MediaEntry>) -> Unit) {
        Thread {
            val list = ArrayList<MediaEntry>()
            queryStore(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.DURATION, list)
            queryStore(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.DURATION, list)
            list.sortBy { it.title.lowercase(Locale.ROOT) }
            handler.post { onDone(list) }
        }.start()
    }

    private fun queryStore(base: Uri, durationCol: String, out: MutableList<MediaEntry>) {
        try {
            contentResolver.query(
                base,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "$durationCol >= ?",
                arrayOf("20000"),
                null
            )?.use { c ->
                val idI = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nI = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (c.moveToNext()) {
                    out.add(MediaEntry(ContentUris.withAppendedId(base, c.getLong(idI)), c.getString(nI) ?: "Media"))
                }
            }
        } catch (e: Exception) {
            // izin belum diberikan / provider tidak tersedia
        }
    }

    // ================================================================== Stream DSP / YouTube / TV
    private fun qualityLabel(h: Int): String = if (h == 0) "Audio" else "" + h + "p"

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun setupTuner() {
        tuner = TunerController(this)
        tunerHost = FrameLayout(this)
        tunerHost.setBackgroundColor(Color.BLACK)
        tunerHost.visibility = View.GONE
        tunerHost.addView(tuner.tvView, FrameLayout.LayoutParams(MATCH, MATCH))
        stageFrame.addView(tunerHost, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun setupStreamPanel() {
        streamQuality = prefs.getInt("stream_q", 1080)
        autoplay = prefs.getBoolean("autoplay", true)
        loadStreamHistory()

        ui = StreamScreen(
            this, visual,
            onResultClick = { pos -> onResultClick(pos) },
            onStripClick = { pos -> onStripClick(pos) }
        )
        stageFrame.addView(ui.browse, FrameLayout.LayoutParams(MATCH, MATCH))
        stageFrame.addView(ui.osd, FrameLayout.LayoutParams(MATCH, MATCH))
        ui.btnQuality.text = qualityLabel(streamQuality)
        setAutoplay(autoplay)

        val tvLabels = TvBroadcast.countries.map { it.first } + "Tuner TV (DVB-T2/Analog)" + "Pindai saluran"
        ui.setTvOptions(tvLabels) { idx -> onTvOption(idx) }

        // pencarian
        ui.btnSearch.setOnClickListener { submitSearch() }
        ui.btnMic.setOnClickListener { startVoice() }
        ui.etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE
            ) {
                submitSearch()
                true
            } else false
        }
        ui.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                onSearchTextChanged(s?.toString() ?: "")
            }
        })
        ui.etSearch.setOnFocusChangeListener { _, has ->
            searchFocused = has
            updateStreamUi()
        }

        // media lokal
        ui.btnPick.setOnClickListener { pickFiles() }
        ui.btnScan.setOnClickListener { scanAndLoad() }

        // OSD
        ui.btnPrev.setOnClickListener { prevTrack() }
        ui.btnNext.setOnClickListener { nextTrack() }
        ui.btnPlay.setOnClickListener {
            togglePlay()
            syncPlayIcon()
        }
        ui.btnAutoplay.setOnClickListener { setAutoplay(!autoplay) }
        ui.btnResults.setOnClickListener { showBrowse(true) }
        ui.btnSettings.setOnClickListener { setPanel(true) }
        ui.btnDesc.setOnClickListener { openDescription() }
        ui.btnChannel.setOnClickListener {
            val name = current?.channel ?: ""
            if (name.isNotEmpty()) streamSearch(name, false)
        }
        ui.btnMore.setOnClickListener {
            osdExpanded = !osdExpanded
            updateStreamUi()
            if (osdExpanded) focusStrip()
        }
        ui.btnQuality.setOnClickListener {
            val i = qualityOptions.indexOf(streamQuality)
            streamQuality = qualityOptions[(i + 1) % qualityOptions.size]
            prefs.edit().putInt("stream_q", streamQuality).apply()
            ui.btnQuality.text = qualityLabel(streamQuality)
            val c = current
            if (c != null && playerMode == Tab.STREAM && currentTab == Tab.STREAM) {
                playItem(c, false, player.currentPosition)
            }
        }
        ui.osdSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) seekFraction(progress / 1000f)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                seeking = false
            }
        })
    }

    private fun setAutoplay(v: Boolean) {
        autoplay = v
        prefs.edit().putBoolean("autoplay", v).apply()
        if (::ui.isInitialized) {
            ui.btnAutoplay.text = "Autoplay: " + (if (v) "ON" else "OFF")
            ui.btnAutoplay.isSelected = v
        }
        if (::swAutoPlay.isInitialized) {
            val old = uiSyncing
            uiSyncing = true
            swAutoPlay.isChecked = v
            uiSyncing = old
        }
    }

    // ------------------------------------------------------------------ daftar / pencarian
    private fun showBrowse(show: Boolean) {
        if (currentTab == Tab.THEATER) return
        if (!show && !started[currentTab.ordinal]) return
        browseVisible = show
        osdExpanded = false
        refreshBrowse()
        if (!hudVisible) setHud(true) else updateStreamUi()
        updateFocusLinks()
        defaultFocusView().requestFocus()
    }

    private fun showHome() {
        resultItems = streamHistory.toList()
        browseKind = HeaderKind.SEARCH
        ui.showItems(
            resultItems, CardMode.GRID,
            if (resultItems.isEmpty()) "Telusuri video, atau ucapkan lewat ikon mic untuk mulai menonton"
            else "Terakhir ditonton",
            gridSpan
        )
    }

    private fun submitSearch() {
        hideKeyboard()
        handler.removeCallbacks(suggestRunnable)
        val text = ui.etSearch.text.toString().trim()
        if (text.isEmpty()) {
            showHome()
            return
        }
        val id = YouTubeHelper.extractVideoId(text)
        when {
            id != null -> startSingle(id)
            YouTubeHelper.isPlaylist(text) -> loadStreamPlaylist(text)
            else -> streamSearch(text, false)
        }
    }

    private fun startSingle(id: String) {
        playlistQueue = null
        backStack.clear()
        playedUrls.clear()
        playItem(StreamItem(StreamEngine.watchUrl(id), ""), false)
    }

    private fun onSearchTextChanged(text: String) {
        if (suppressSuggest) return
        handler.removeCallbacks(suggestRunnable)
        if (text.trim().length < 2) {
            if (text.trim().isEmpty() && browseKind == HeaderKind.SEARCH) showHome()
            return
        }
        handler.postDelayed(suggestRunnable, 450)
    }

    /** Saran dengan thumbnail saat mengetik. */
    private fun runSuggest() {
        val q = ui.etSearch.text.toString().trim()
        if (q.length < 2) return
        val tk = ++suggestToken
        Thread {
            val items: List<StreamItem> = try {
                StreamEngine.search(q).take(8)
            } catch (e: Throwable) {
                emptyList()
            }
            handler.post {
                if (tk != suggestToken || items.isEmpty()) return@post
                if (ui.etSearch.text.toString().trim() != q) return@post
                resultItems = items
                browseKind = HeaderKind.SEARCH
                ui.showItems(items, CardMode.LIST, "Saran untuk \"" + q + "\"", gridSpan)
            }
        }.start()
    }

    private fun onResultClick(pos: Int) {
        when (currentTab) {
            Tab.LOCAL -> playLocalAt(pos)
            Tab.TV -> playTvAt(pos)
            else -> {
                if (pos !in resultItems.indices) return
                playlistQueue = null
                backStack.clear()
                playedUrls.clear()
                playItem(resultItems[pos], false)
            }
        }
    }

    private fun onStripClick(pos: Int) {
        when (currentTab) {
            Tab.LOCAL -> playLocalAt(currentIndex + 1 + pos)
            Tab.TV -> playTvAt((if (tunerActive) tunerIndex else tvIndex) + 1 + pos)
            Tab.STREAM, Tab.YOUTUBE -> upNext.getOrNull(pos)?.let { playItem(it, true) }
            Tab.THEATER -> {}
        }
    }

    private fun streamSearch(query: String, play: Boolean) {
        if (currentTab != Tab.STREAM && currentTab != Tab.YOUTUBE) selectTab(Tab.STREAM)
        suppressSuggest = true
        ui.etSearch.setText(query)
        suppressSuggest = false
        suggestToken++
        handler.removeCallbacks(suggestRunnable)
        browseVisible = true
        browseKind = HeaderKind.SEARCH
        ui.setHeader(HeaderKind.SEARCH)
        updateStreamUi()
        ui.showItems(emptyList(), CardMode.GRID, "Mencari \"" + query + "\"…", gridSpan)
        setStatus("Mencari: $query")
        val token = ++searchToken
        Thread {
            val items: List<StreamItem> = try {
                StreamEngine.search(query)
            } catch (e: Throwable) {
                emptyList()
            }
            handler.post {
                if (token != searchToken) return@post
                if (items.isEmpty()) {
                    ui.showItems(emptyList(), CardMode.GRID, "Tidak ada hasil / pencarian gagal (butuh internet)", gridSpan)
                    setStatus("Pencarian gagal.")
                } else {
                    resultItems = items
                    ui.showItems(items, CardMode.GRID, "Hasil untuk \"" + query + "\"", gridSpan)
                    setStatus(items.size.toString() + " video ditemukan.")
                    if (play) onResultClick(0)
                }
            }
        }.start()
    }

    private fun loadStreamPlaylist(url: String) {
        if (currentTab != Tab.STREAM && currentTab != Tab.YOUTUBE) selectTab(Tab.STREAM)
        setStatus("Memuat playlist…")
        val token = ++searchToken
        Thread {
            val items: List<StreamItem> = try {
                StreamEngine.playlist(url)
            } catch (e: Throwable) {
                emptyList()
            }
            handler.post {
                if (token != searchToken) return@post
                if (items.isEmpty()) {
                    setStatus("Playlist gagal dimuat, dibuka di menu Web.")
                    selectTab(Tab.THEATER)
                    loadWeb(url)
                } else {
                    resultItems = items
                    browseKind = HeaderKind.SEARCH
                    ui.showItems(items, CardMode.GRID, "Playlist", gridSpan)
                    playlistQueue = items
                    playlistPos = 0
                    backStack.clear()
                    playedUrls.clear()
                    playItem(items[0], false)
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------ pemutaran Stream DSP / YouTube resmi
    private fun metaOf(s: StreamItem, date: String = ""): String {
        val parts = ArrayList<String>()
        if (s.channel.isNotEmpty()) parts.add(s.channel)
        viewsText(s.views)?.let { parts.add(it) }
        if (date.isNotEmpty()) parts.add(date)
        return parts.joinToString(" • ")
    }

    private fun updateOsdInfo(title: String, meta: String, channel: String) {
        ui.osdTitle.text = title
        ui.osdMeta.text = meta
        ui.btnChannel.text = channel
        ui.btnChannel.visibility = if (channel.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun playItem(item: StreamItem, pushCurrent: Boolean = true, resumeMs: Long = 0L, isRetry: Boolean = false) {
        if (!isRetry) streamRetries = 0
        val tab = if (currentTab == Tab.YOUTUBE) Tab.YOUTUBE else Tab.STREAM
        val prevCur = current
        if (pushCurrent && prevCur != null && prevCur.url != item.url) {
            backStack.add(prevCur)
            while (backStack.size > 50) backStack.removeAt(0)
        }
        current = item
        playedUrls.add(item.url)
        playlistQueue?.let { q ->
            val i = q.indexOfFirst { it.url == item.url }
            if (i >= 0) playlistPos = i
        }
        selectTab(tab)
        started[tab.ordinal] = true
        browseVisible = false
        osdExpanded = false
        updateOsdInfo(item.title, metaOf(item), item.channel)
        upNext = emptyList()
        refreshStrip()
        if (!hudVisible) setHud(true) else updateStreamUi()
        updateFocusLinks()
        setStatus("Mengambil stream…")

        val id = YouTubeHelper.extractVideoId(item.url)
        if (tab == Tab.YOUTUBE && id != null) {
            // pemutar resmi mulai segera; ekstraktor hanya untuk info dan video terkait
            val p = ytPlayer
            if (p != null) p.loadVideo(id, 0f) else pendingYtId = id
        }
        val quality = streamQuality
        val token = ++resolveToken
        Thread {
            val result = StreamEngine.resolve(item.url, quality)
            handler.post {
                if (token != resolveToken) return@post
                onResolved(item, tab, result, resumeMs)
            }
        }.start()
    }

    private fun onResolved(item: StreamItem, tab: Tab, r: ResolvedStream, resumeMs: Long) {
        lastResolved = r
        val err = r.error
        if (err != null) {
            if (tab == Tab.YOUTUBE) setStatus("Info video tidak tersedia ($err); pemutar resmi tetap berjalan.")
            else onStreamFailed(item, err)
            return
        }
        val shown = item.copy(
            title = if (r.title.isNotEmpty()) r.title else item.title,
            channel = if (r.channel.isNotEmpty()) r.channel else item.channel,
            views = if (r.views >= 0) r.views else item.views
        )
        current = shown
        updateOsdInfo(shown.title, metaOf(shown, r.dateText), shown.channel)
        addStreamHistory(shown)
        upNext = computeUpNext(r.related)
        refreshStrip()
        updateStreamUi()
        if (tab == Tab.STREAM) {
            try {
                val src = StreamEngine.buildMediaSource(r)
                if (playerMode == Tab.LOCAL) saveLocalPosition()
                playerMode = Tab.STREAM
                player.setMediaSource(src, resumeMs)
                player.prepare()
                player.play()
                setStatus("Stream DSP: " + shown.title + " (" + r.label + ")")
            } catch (e: Exception) {
                onStreamFailed(item, e.message ?: "gagal menyiapkan stream")
            }
        } else {
            setStatus("Pemutar resmi: " + shown.title)
        }
    }

    private fun onStreamFailed(item: StreamItem, error: String) {
        val id = YouTubeHelper.extractVideoId(item.url)
        if (id != null) {
            setStatus("Stream gagal ($error). Memakai pemutar resmi YouTube (dengan iklan, tanpa DSP).")
            selectTab(Tab.YOUTUBE)
            playItem(item, false)
        } else {
            setStatus("Stream gagal: $error")
            showBrowse(true)
        }
    }

    /** Video berikutnya = video terkait YouTube (bukan hasil pencarian yang sama); playlist mengikuti urutannya. */
    private fun computeUpNext(related: List<StreamItem>): List<StreamItem> {
        val q = playlistQueue
        if (q != null) {
            return if (playlistPos + 1 < q.size) q.subList(playlistPos + 1, q.size).toList() else emptyList()
        }
        val cur = current?.url
        return related.filter { it.url != cur && it.url !in playedUrls }.take(15)
    }

    private fun refreshStrip() {
        if (!::ui.isInitialized) return
        val list: List<StreamItem> = when (currentTab) {
            Tab.LOCAL -> entries.drop(currentIndex + 1).take(12).map { StreamItem(it.uri.toString(), it.title, "Media lokal") }
            Tab.TV -> if (tunerActive) tunerChannels.drop(tunerIndex + 1).take(12).map { tunerItem(it) }
            else tvChannels.drop(tvIndex + 1).take(12)
            Tab.STREAM, Tab.YOUTUBE -> upNext.take(12)
            Tab.THEATER -> emptyList()
        }
        ui.showStrip(list)
    }

    private fun nextTrack() {
        when (currentTab) {
            Tab.LOCAL -> if (player.hasNextMediaItem()) player.seekToNextMediaItem()
            Tab.TV -> playTvAt((if (tunerActive) tunerIndex else tvIndex) + 1)
            Tab.STREAM, Tab.YOUTUBE -> {
                val n = upNext.firstOrNull()
                if (n != null) playItem(n, true) else setStatus("Tidak ada video berikutnya.")
            }
            Tab.THEATER -> {}
        }
    }

    private fun prevTrack() {
        when (currentTab) {
            Tab.LOCAL -> if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem()
            Tab.TV -> playTvAt((if (tunerActive) tunerIndex else tvIndex) - 1)
            Tab.STREAM, Tab.YOUTUBE -> {
                if (backStack.isNotEmpty()) {
                    val p = backStack.removeAt(backStack.size - 1)
                    playItem(p, false)
                } else seekFraction(0f)
            }
            Tab.THEATER -> {}
        }
    }

    private fun onPlaybackEnded() {
        if (playerMode == Tab.STREAM && currentTab == Tab.STREAM) {
            if (autoplay) nextTrack() else setHud(true)
        }
    }

    private fun onExoError(error: PlaybackException) {
        when (playerMode) {
            Tab.STREAM -> {
                val c = current
                if (c != null && streamRetries < 1) {
                    streamRetries++
                    setStatus("Stream terputus, mengambil ulang…")
                    playItem(c, false, player.currentPosition, true)
                } else {
                    setStatus("Gagal memutar: " + (error.message ?: "format tidak didukung"))
                }
            }
            Tab.TV -> {
                setStatus("Saluran tidak dapat diputar (offline atau diblokir wilayah).")
                showBrowse(true)
            }
            else -> setStatus("Gagal memutar: " + (error.message ?: "format tidak didukung"))
        }
    }

    private fun openDescription() {
        val c = current
        val text = lastResolved?.description?.trim().orEmpty()
        AlertDialog.Builder(this)
            .setTitle(c?.title ?: "Deskripsi")
            .setMessage(if (text.isEmpty()) "(Tidak ada deskripsi untuk video ini)" else text)
            .setPositiveButton("Tutup", null)
            .show()
    }

    // ------------------------------------------------------------------ riwayat
    private fun loadStreamHistory() {
        streamHistory.clear()
        try {
            val arr = JSONArray(prefs.getString("stream_hist", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                streamHistory.add(
                    StreamItem(
                        o.getString("url"), o.optString("title"), o.optString("channel"),
                        o.optLong("dur", 0L), o.optLong("views", -1L), o.optString("thumb")
                    )
                )
            }
        } catch (e: Exception) {
        }
    }

    private fun addStreamHistory(item: StreamItem) {
        val withThumb = if (item.thumb.isEmpty()) {
            val id = YouTubeHelper.extractVideoId(item.url)
            if (id != null) item.copy(thumb = "https://i.ytimg.com/vi/$id/mqdefault.jpg") else item
        } else item
        streamHistory.removeAll { it.url == withThumb.url }
        streamHistory.add(0, withThumb)
        while (streamHistory.size > 40) streamHistory.removeAt(streamHistory.size - 1)
        val arr = JSONArray()
        for (h in streamHistory) {
            arr.put(
                JSONObject().put("url", h.url).put("title", h.title).put("channel", h.channel)
                    .put("dur", h.durationSec).put("views", h.views).put("thumb", h.thumb)
            )
        }
        prefs.edit().putString("stream_hist", arr.toString()).apply()
    }

    // ------------------------------------------------------------------ media lokal
    private fun saveLocalPosition() {
        localResumeIndex = player.currentMediaItemIndex.coerceAtLeast(0)
        localResumePos = player.currentPosition.coerceAtLeast(0L)
    }

    private fun restoreLocalPlayer() {
        playerMode = Tab.LOCAL
        resolveToken++
        if (entries.isEmpty()) {
            player.clearMediaItems()
        } else {
            val idx = localResumeIndex.coerceIn(0, entries.size - 1)
            player.setMediaItems(entries.map { toItem(it) }, idx, localResumePos)
            player.prepare()
            currentIndex = idx
        }
    }

    private fun pickFiles() {
        try {
            pickMedia.launch(arrayOf("video/*", "audio/*"))
        } catch (e: Exception) {
            setStatus("Pemilih file tidak tersedia di perangkat ini. Gunakan Pindai Memori/USB.")
        }
    }

    private fun scanAndLoad() {
        ensureStorage {
            setStatus("Memindai memori/USB…")
            scanDevice { list ->
                deviceIndex = list
                if (list.isEmpty()) {
                    setStatus("Tidak ada file audio/video ditemukan.")
                } else {
                    setPlaylist(list, 0, false)
                    setStatus(list.size.toString() + " file ditemukan.")
                    refreshBrowse()
                }
            }
        }
    }

    private fun playLocalAt(pos: Int) {
        if (pos !in entries.indices) return
        playIndex(pos)
        started[Tab.LOCAL.ordinal] = true
        browseVisible = false
        osdExpanded = false
        updateOsdLocal()
        updateStreamUi()
        updateFocusLinks()
        defaultFocusView().requestFocus()
    }

    private fun updateOsdLocal() {
        val e = entries.getOrNull(currentIndex)
        updateOsdInfo(e?.title ?: "Media lokal", "Media lokal • " + entries.size + " file", "")
        refreshStrip()
    }

    // ------------------------------------------------------------------ siaran TV
    private fun onTvOption(idx: Int) {
        val n = TvBroadcast.countries.size
        when {
            idx < n -> loadTvCountry(idx)
            idx == n -> openTuner()
            else -> scanTunerChannels()
        }
    }

    private fun tunerItem(ch: TunerController.Channel): StreamItem =
        StreamItem("tuner:" + ch.id, (ch.number + " " + ch.name).trim(), "Tuner DVB-T2 / Analog", contain = true)

    private fun loadTvCountry(idx: Int) {
        tvCountryIdx = idx
        tvListIsTuner = false
        val name = TvBroadcast.countries[idx].first
        val code = TvBroadcast.countries[idx].second
        browseKind = HeaderKind.TV
        ui.showItems(emptyList(), CardMode.GRID, "Memuat saluran $name…", gridSpan)
        val token = ++searchToken
        Thread {
            val list: List<StreamItem> = try {
                TvBroadcast.fetchChannels(code)
            } catch (e: Throwable) {
                emptyList()
            }
            handler.post {
                if (token != searchToken) return@post
                tvChannels = list
                showTvList()
                setStatus(
                    if (list.isEmpty()) "Daftar saluran $name gagal dimuat (butuh internet)."
                    else list.size.toString() + " saluran " + name + " (internet)."
                )
            }
        }.start()
    }

    private fun showTvList() {
        resultItems = if (tvListIsTuner) tunerChannels.map { tunerItem(it) } else tvChannels
        browseKind = HeaderKind.TV
        val title = if (tvListIsTuner) "Saluran tuner TV (" + resultItems.size + ")"
        else "Saluran " + TvBroadcast.countries[tvCountryIdx].first + " (" + resultItems.size + ")"
        ui.showItems(resultItems, CardMode.GRID, title, gridSpan)
    }

    private fun openTuner() {
        if (!tuner.available()) {
            setStatus("Perangkat ini tidak memiliki tuner TV (DVB-T2/analog) yang bisa diakses.")
            return
        }
        tunerChannels = tuner.channels()
        tvListIsTuner = true
        showTvList()
        setStatus(
            if (tunerChannels.isEmpty()) "Belum ada saluran tuner. Tekan \"Pindai saluran\" (DVB-T2 / analog)."
            else tunerChannels.size.toString() + " saluran tuner."
        )
    }

    private fun scanTunerChannels() {
        val intents = tuner.setupIntents()
        if (intents.isEmpty()) {
            setStatus("Pemindaian saluran tidak tersedia. Lakukan di Pengaturan TV > Saluran > Pindai.")
            return
        }
        try {
            startActivity(intents[0])
        } catch (e: Exception) {
            setStatus("Tidak bisa membuka pemindaian saluran. Gunakan Pengaturan TV.")
        }
    }

    private fun playTvAt(i: Int) {
        if (tvListIsTuner) {
            playTunerAt(i)
            return
        }
        if (i !in tvChannels.indices) return
        val ch = tvChannels[i]
        tvIndex = i
        if (tunerActive) {
            tuner.stop()
            tunerActive = false
        }
        if (currentTab != Tab.TV) selectTab(Tab.TV)
        if (playerMode == Tab.LOCAL) saveLocalPosition()
        playerMode = Tab.TV
        val b = MediaItem.Builder().setUri(ch.url)
        if (ch.url.contains(".m3u8")) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        player.setMediaItem(b.build())
        player.prepare()
        player.play()
        started[Tab.TV.ordinal] = true
        browseVisible = false
        osdExpanded = false
        updateSurfaces()
        updateOsdInfo(ch.title, "TV • " + ch.channel, "")
        refreshStrip()
        updateStreamUi()
        updateFocusLinks()
        setStatus("TV: " + ch.title)
        defaultFocusView().requestFocus()
    }

    private fun playTunerAt(i: Int) {
        if (i !in tunerChannels.indices) return
        val ch = tunerChannels[i]
        tunerIndex = i
        player.pause()
        if (currentTab != Tab.TV) selectTab(Tab.TV)
        tunerActive = true
        updateSurfaces()
        tuner.tune(ch)
        tuner.setVolume(if (muted) 0f else 1f)
        started[Tab.TV.ordinal] = true
        browseVisible = false
        osdExpanded = false
        updateOsdInfo((ch.number + " " + ch.name).trim(), "Tuner DVB-T2 / Analog (suara tidak melewati DSP)", "")
        refreshStrip()
        updateStreamUi()
        updateFocusLinks()
        setStatus("Tuner: " + ch.name)
        defaultFocusView().requestFocus()
    }

    // ------------------------------------------------------------------ pembaruan aplikasi
    private fun checkUpdate() {
        val repo = BuildConfig.GITHUB_REPO
        if (repo.isEmpty()) {
            setStatus("Repo GitHub belum diatur (build lokal). Pembaruan hanya dari build GitHub Actions.")
            return
        }
        setStatus("Memeriksa pembaruan…")
        Thread {
            var msg = ""
            var dl: String? = null
            try {
                val conn = URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                val o = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val n = o.optString("tag_name").removePrefix("build-").toIntOrNull() ?: 0
                if (n > BuildConfig.VERSION_CODE) {
                    dl = o.optJSONArray("assets")?.optJSONObject(0)?.optString("browser_download_url")
                    msg = "Versi baru tersedia: build $n (terpasang: build " + BuildConfig.VERSION_CODE + ")."
                } else {
                    msg = "Sudah versi terbaru (build " + BuildConfig.VERSION_CODE + ")."
                }
            } catch (e: Exception) {
                msg = "Gagal memeriksa pembaruan (repo harus publik): " + (e.message ?: "")
            }
            handler.post {
                setStatus(msg)
                val url = dl
                if (!url.isNullOrEmpty()) downloadAndInstall(url)
            }
        }.start()
    }

    private fun downloadAndInstall(url: String) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            setStatus("Izinkan \"Instal aplikasi tidak dikenal\" untuk SoundHoreg Player, lalu tekan Cek Pembaruan lagi.")
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
            }
            return
        }
        setStatus("Mengunduh pembaruan…")
        Thread {
            try {
                val dir = File(cacheDir, "update")
                dir.mkdirs()
                val f = File(dir, "SoundHoregPlayer.apk")
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.inputStream.use { input -> FileOutputStream(f).use { out -> input.copyTo(out) } }
                handler.post { installApk(f) }
            } catch (e: Exception) {
                handler.post { setStatus("Unduhan gagal: " + (e.message ?: "")) }
            }
        }.start()
    }

    private fun installApk(f: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            val i = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
            setStatus("Konfirmasi pemasangan di layar untuk menyelesaikan pembaruan.")
        } catch (e: Exception) {
            setStatus("Tidak bisa membuka pemasang: " + (e.message ?: ""))
        }
    }

    // ================================================================== YouTube resmi (cadangan, dengan iklan)
    private fun setupYoutubePanel() {
        lifecycle.addObserver(ytView)
        ytView.addYouTubePlayerListener(object : AbstractYouTubePlayerListener() {
            override fun onReady(youTubePlayer: YouTubePlayer) {
                ytPlayer = youTubePlayer
                pendingYtId?.let {
                    youTubePlayer.loadVideo(it, 0f)
                    pendingYtId = null
                }
                applyVolume()
            }

            override fun onStateChange(youTubePlayer: YouTubePlayer, state: PlayerConstants.PlayerState) {
                ytPlaying = state == PlayerConstants.PlayerState.PLAYING
                if (ytPlaying && muted) youTubePlayer.mute()
                if (state == PlayerConstants.PlayerState.ENDED && currentTab == Tab.YOUTUBE) {
                    if (autoplay) nextTrack() else setHud(true)
                }
                syncPlayIcon()
                updateKeepScreenOn()
                scheduleHudHide()
            }

            override fun onCurrentSecond(youTubePlayer: YouTubePlayer, second: Float) {
                ytPosSec = second
            }

            override fun onVideoDuration(youTubePlayer: YouTubePlayer, duration: Float) {
                ytDurSec = duration
            }
        })
    }

    // ================================================================== YouTube Theater (web)
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupTheaterPanel() {
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        webView.settings.loadWithOverviewMode = true
        webView.settings.useWideViewPort = true
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (muted) webMute(true)
                if (url != null) etWeb.setText(url)
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
                if (view == null) return
                customView = view
                customViewCallback = callback
                fullscreenContainer.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
                fullscreenContainer.visibility = View.VISIBLE
            }

            override fun onHideCustomView() {
                exitCustomView()
            }
        }
        btnWebGo.setOnClickListener {
            hideKeyboard()
            loadWeb(etWeb.text.toString())
        }
        btnWebBack.setOnClickListener { if (webView.canGoBack()) webView.goBack() }
        btnWebHome.setOnClickListener { loadWeb("https://www.google.com") }
        etWeb.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard()
                loadWeb(etWeb.text.toString())
                true
            } else false
        }
    }

    private fun exitCustomView() {
        val v = customView ?: return
        fullscreenContainer.removeView(v)
        fullscreenContainer.visibility = View.GONE
        customViewCallback?.onCustomViewHidden()
        customView = null
        customViewCallback = null
    }

    private fun loadWeb(input: String) {
        val s = input.trim()
        if (s.isEmpty()) return
        val url = when {
            s.startsWith("http://") || s.startsWith("https://") -> s
            s.startsWith("file://") || s.startsWith("about:") -> s
            s.contains(".") && !s.contains(" ") -> "https://$s"
            else -> "https://www.google.com/search?q=" + Uri.encode(s)
        }
        webView.loadUrl(url)
    }

    // ================================================================== intent eksternal (bagikan, suara, pencarian)
    private fun handleExternalIntent(i: Intent?) {
        if (i == null) return
        when (i.action) {
            Intent.ACTION_SEND -> handleShare(i)
            Intent.ACTION_SEARCH, "android.media.action.MEDIA_PLAY_FROM_SEARCH",
            "com.google.android.gms.actions.SEARCH_ACTION" -> {
                var q = i.getStringExtra(SearchManager.QUERY) ?: ""
                if (q.isBlank()) q = i.getStringExtra("android.intent.extra.title") ?: ""
                if (q.isBlank()) q = i.getStringExtra("android.intent.extra.artist") ?: ""
                if (q.isNotBlank()) {
                    streamSearch(q.trim(), i.action == "android.media.action.MEDIA_PLAY_FROM_SEARCH")
                } else {
                    openSearch()
                }
            }
            Intent.ACTION_VIEW -> {
                val d = i.data
                if (d != null && d.scheme == "soundhoreg") {
                    val id = d.lastPathSegment
                    if (id != null) startSingle(id)
                }
            }
            Intent.ACTION_ASSIST -> handler.postDelayed({ startVoice() }, 400)
        }
    }

    private fun handleShare(i: Intent) {
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val url = Regex("https?://\\S+").find(text)?.value ?: text
        val id = YouTubeHelper.extractVideoId(url)
        when {
            id != null -> startSingle(id)
            YouTubeHelper.isPlaylist(url) -> loadStreamPlaylist(url)
            else -> {
                openSearch()
                suppressSuggest = true
                ui.etSearch.setText(text)
                suppressSuggest = false
                setStatus("Link tidak dikenali sebagai video YouTube.")
            }
        }
    }

    // ================================================================== suara
    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun setupVoice() {
        voice = VoiceSearchManager(this, object : VoiceSearchManager.Listener {
            override fun onListening() {
                listenWave.clear()
                tvListen.text = "Mendengarkan…"
                listenOverlay.visibility = View.VISIBLE
                btnMic.isSelected = true
                ducked = true
                applyVolume()
            }

            override fun onRms(level: Float) {
                listenWave.pushLevel(level)
            }

            override fun onPartial(text: String) {
                tvListen.text = text
            }

            override fun onCommand(command: VoiceCommand, heard: String) {
                setStatus("Suara: \"$heard\"")
                handleVoice(command)
            }

            override fun onError(message: String) {
                setStatus(message)
            }

            override fun onFinished() {
                listenOverlay.visibility = View.GONE
                btnMic.isSelected = false
                ducked = false
                applyVolume()
            }
        })
    }

    private fun startVoice() {
        if (hasMic()) {
            voice.start()
        } else {
            pendingMicAction = { voice.start() }
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun handleVoice(cmd: VoiceCommand) {
        when (cmd) {
            VoiceCommand.Mute -> setMuted(true)
            VoiceCommand.Unmute -> setMuted(false)
            is VoiceCommand.Preset -> selectPreset(cmd.id)
            is VoiceCommand.Search -> smartSearch(cmd.query, cmd.play)
        }
    }

    /** Pencarian suara: di menu Lokal cari file lokal dulu; menu lain langsung ke YouTube / Web. */
    private fun smartSearch(query: String, play: Boolean) {
        when (currentTab) {
            Tab.LOCAL -> {
                if (deviceIndex == null && hasStoragePermission()) {
                    setStatus("Memindai file lokal…")
                    scanDevice {
                        deviceIndex = it
                        finishLocalSearch(query)
                    }
                } else finishLocalSearch(query)
            }
            Tab.THEATER -> loadWeb(query)
            else -> streamSearch(query, play)
        }
    }

    private fun finishLocalSearch(query: String) {
        val candidates = ArrayList<MediaEntry>(entries)
        deviceIndex?.let { candidates.addAll(it) }
        val match = bestTitleMatch(query, candidates) { it.title }
        if (match != null) {
            playEntry(match)
            started[Tab.LOCAL.ordinal] = true
            browseVisible = false
            updateOsdLocal()
            updateStreamUi()
            setStatus("Lokal: " + match.title)
        } else {
            streamSearch(query, true)
        }
    }

    // ================================================================== HUD auto-hide
    private val hudHide = Runnable {
        if (hudVisible && visual.autoHide && isVideoActive()) setHud(false)
    }

    private fun isVideoActive(): Boolean {
        if (currentTab == Tab.THEATER || browseVisible || panelVisible) return false
        return when (engine()) {
            Engine.EXO -> player.isPlaying && hasVideo
            Engine.YT -> ytPlaying
            Engine.TUNER -> true
            Engine.NONE -> false
        }
    }

    private fun scheduleHudHide() {
        handler.removeCallbacks(hudHide)
        if (visual.autoHide && hudVisible) handler.postDelayed(hudHide, HUD_HIDE_MS)
    }

    private fun setHud(show: Boolean) {
        hudVisible = show
        val vis = if (show) View.VISIBLE else View.GONE
        topBar.visibility = vis
        tvStatus.visibility = vis
        controlScroll.visibility = if (show && panelVisible) View.VISIBLE else View.GONE
        updateStreamUi()
        if (show) {
            scheduleHudHide()
            if (currentFocus == null) defaultFocusView().requestFocus()
        }
    }

    // ================================================================== key / touch handling
    private fun inPlayback(): Boolean = ::ui.isInitialized && currentTab != Tab.THEATER && !browseVisible

    private fun isNavKey(code: Int): Boolean =
        code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN ||
            code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
            code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER

    private fun isDescendantOf(v: View, parent: View): Boolean {
        if (v === parent) return true
        var p = v.parent
        while (p != null) {
            if (p === parent) return true
            p = p.parent
        }
        return false
    }

    private fun focusStrip() {
        ui.strip.post {
            val first = ui.strip.getChildAt(0)
            if (first != null) first.requestFocus() else ui.strip.requestFocus()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val isVoiceKey = code == KeyEvent.KEYCODE_VOICE_ASSIST || code == KeyEvent.KEYCODE_SEARCH ||
            code == KeyEvent.KEYCODE_ASSIST
        if (code == KeyEvent.KEYCODE_VOLUME_MUTE || isVoiceKey) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (code == KeyEvent.KEYCODE_VOLUME_MUTE) toggleMute() else startVoice()
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    togglePlay()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    togglePlay()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    nextTrack()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    prevTrack()
                    return true
                }
            }
            if (isNavKey(code)) {
                if (!hudVisible) {
                    // HUD tersembunyi: tombol atas membuka daftar "video lain", tombol lain membuka kontrol
                    setHud(true)
                    if (code == KeyEvent.KEYCODE_DPAD_UP && inPlayback() && ui.stripAdapter.itemCount > 0) {
                        osdExpanded = true
                        updateStreamUi()
                        focusStrip()
                    } else {
                        defaultFocusView().requestFocus()
                    }
                    return true
                }
                if (currentFocus == null) {
                    defaultFocusView().requestFocus()
                    return true
                }
                if (inPlayback() && code == KeyEvent.KEYCODE_DPAD_DOWN && !osdExpanded &&
                    ui.stripAdapter.itemCount > 0 && !panelVisible
                ) {
                    val f = currentFocus
                    if (f != null && !isDescendantOf(f, ui.strip)) {
                        osdExpanded = true
                        updateStreamUi()
                        focusStrip()
                        return true
                    }
                }
            }
            scheduleHudHide()
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            if (!hudVisible) {
                setHud(true)
                return true
            }
            scheduleHudHide()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun setupBackPress() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> exitCustomView()
                    panelVisible -> setPanel(false)
                    !hudVisible -> setHud(true)
                    currentTab == Tab.THEATER && webView.canGoBack() -> webView.goBack()
                    currentTab == Tab.THEATER -> selectTab(Tab.STREAM)
                    osdExpanded -> {
                        osdExpanded = false
                        updateStreamUi()
                        defaultFocusView().requestFocus()
                    }
                    !browseVisible -> showBrowse(true)
                    currentTab != Tab.STREAM -> selectTab(Tab.STREAM)
                    else -> finish()
                }
            }
        })
    }

    // ================================================================== background foto / GIF
    private fun restoreBackground() {
        val s = prefs.getString("bg_uri", null)
        if (s != null) setBackgroundUri(Uri.parse(s)) else setBackgroundUri(null)
    }

    private fun setBackgroundUri(uri: Uri?) {
        if (uri == null) {
            bgImage.visibility = View.GONE
            bgImage.setImageDrawable(null)
            prefs.edit().remove("bg_uri").apply()
            visual.hasBackground = false
        } else {
            bgImage.visibility = View.VISIBLE
            bgImage.load(uri, imageLoader) { crossfade(true) }
            prefs.edit().putString("bg_uri", uri.toString()).apply()
            visual.hasBackground = true
        }
        applyDim()
    }

    private fun applyDim() {
        bgDim.alpha = if (visual.hasBackground) visual.bgDark else 0f
    }

    // ================================================================== visualizer driver
    private fun startTapIfAllowed() {
        if (hasMic()) globalTap.start()
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        private var n = 0
        override fun doFrame(frameTimeNanos: Long) {
            n++
            updateVisualData(frameTimeNanos / 1_000_000_000.0)
            bgEffect.level = visualData.bass
            vizView.invalidate()
            vuView.invalidate()
            subView.invalidate()
            if (n % 2 == 0) bgEffect.invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun updateVisualData(t: Double) {
        val d = visualData
        when {
            muted -> d.clear()
            engine() == Engine.EXO && player.isPlaying -> {
                processor.readSpectrum(d.spectrum)
                d.peakL = processor.peakL
                d.peakR = processor.peakR
                d.bass = processor.bass
            }
            needsTap() && globalTap.fresh() -> {
                System.arraycopy(globalTap.spectrum, 0, d.spectrum, 0, SPECTRUM_BANDS)
                d.peakL = globalTap.peak
                d.peakR = globalTap.peak
                d.bass = globalTap.bass
            }
            currentTab == Tab.YOUTUBE && ytPlaying -> simulate(t, d)
            else -> d.clear()
        }
    }

    /** Cadangan visual (bukan data audio asli) bila audio global tidak bisa ditangkap. */
    private fun simulate(t: Double, d: VisualData) {
        val beat = Math.pow(Math.max(0.0, sin(t * Math.PI * 4.0)), 3.0).toFloat()
        for (i in 0 until SPECTRUM_BANDS) {
            val base = 0.30f + 0.25f * sin(t * (1.5 + i * 0.37) + i).toFloat()
            val tilt = 1f - i / (SPECTRUM_BANDS * 1.6f)
            val kick = if (i < 8) beat * 0.5f else 0f
            d.spectrum[i] = ((base * tilt) + kick).coerceIn(0f, 1f)
        }
        d.bass = (0.3f + beat * 0.6f).coerceIn(0f, 1f)
        d.peakL = (0.25f + 0.5f * d.bass).coerceIn(0f, 1f)
        d.peakR = (0.22f + 0.5f * d.bass).coerceIn(0f, 1f)
    }

    // ================================================================== ticker (progress, LUFS)
    private val ticker = object : Runnable {
        override fun run() {
            updateOsdProgress()
            if (::tvLoudness.isInitialized) {
                val l = processor.measuredLufs
                tvLoudness.text = if (!player.isPlaying || l < -90f) "Terukur: — | Gain: —"
                else String.format(Locale.US, "Terukur: %.1f LUFS | Gain: %+.1f dB", l, processor.normGainDb)
            }
            if (muted && currentTab == Tab.THEATER) webMute(true)
            handler.postDelayed(this, 400)
        }
    }

    private fun updateOsdProgress() {
        if (!::ui.isInitialized || browseVisible || currentTab == Tab.THEATER) return
        val dur = durationMs()
        val pos = positionMs()
        if (!seeking && dur > 0) ui.osdSeek.progress = (pos * 1000L / dur).toInt()
        ui.osdTimeLeft.text = fmtTime(pos)
        ui.osdTimeRight.text = fmtTime(dur)
        syncPlayIcon()
    }

    // ================================================================== DSP controls
    private fun applyDsp() {
        val p = store.effective()
        processor.updateParams(p)
        hardwareFx.apply(p)
    }

    /** Mengubah LUFS saat preset Normal aktif = keluar dari Normal ke preset Flat. */
    private fun leaveNormalPreset() {
        if (store.presetId == PresetId.NORMAL) {
            store.presetId = PresetId.STUDIO
            updatePresetButtons()
        }
    }

    private fun selectPreset(id: PresetId) {
        store.presetId = id
        applyDsp()
        syncControls()
        setStatus("Preset suara: " + id.label)
    }

    private fun manual(change: (DspParams) -> DspParams) {
        store.modify(change)
        applyDsp()
        updatePresetButtons()
    }

    private fun updatePresetButtons() {
        for ((id, b) in presetButtons) b.isSelected = id == store.presetId
    }

    private fun updateThemeButtons() {
        themeButtons.forEachIndexed { i, b -> b.isSelected = Themes.all[i].id == visual.theme.id }
    }

    private fun updateEffectButtons() {
        val all = BgEffect.values()
        effectButtons.forEachIndexed { i, b -> b.isSelected = all[i] == visual.effect }
    }

    private fun makeButton(text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.isAllCaps = false
        b.textSize = 14f
        b.minHeight = dp(48)
        b.isFocusable = true
        b.setOnClickListener { onClick() }
        return b
    }

    private fun addTitle(text: String) {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 15f
        tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
        tv.tag = "title"
        tv.setPadding(dp(4), dp(16), dp(4), dp(2))
        controlsContainer.addView(tv, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun addNote(text: String) {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 12f
        tv.tag = "dim"
        tv.setPadding(dp(4), dp(4), dp(4), dp(4))
        controlsContainer.addView(tv, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun addButtonRows(buttons: List<Button>, perRow: Int) {
        for (chunk in buttons.chunked(perRow)) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            for (b in chunk) {
                val lp = LinearLayout.LayoutParams(0, WRAP, 1f)
                lp.setMargins(dp(3), dp(3), dp(3), dp(3))
                row.addView(b, lp)
            }
            for (k in chunk.size until perRow) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            }
            controlsContainer.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    private fun addSwitch(text: String, onChange: (Boolean) -> Unit): SwitchCompat {
        val sw = SwitchCompat(this)
        sw.text = text
        sw.textSize = 14f
        sw.isFocusable = true
        sw.setPadding(dp(10), dp(10), dp(10), dp(10))
        sw.setOnCheckedChangeListener { _, checked -> if (!uiSyncing) onChange(checked) }
        val lp = LinearLayout.LayoutParams(MATCH, WRAP)
        lp.topMargin = dp(4)
        controlsContainer.addView(sw, lp)
        return sw
    }

    private fun addSlider(
        title: String,
        lo: Float,
        hi: Float,
        step: Float,
        fmt: (Float) -> String,
        onChange: (Float) -> Unit
    ): SliderRow {
        val label = TextView(this)
        label.textSize = 13f
        label.tag = "dim"
        label.setPadding(dp(4), dp(8), dp(4), 0)
        val seek = SeekBar(this)
        seek.max = Math.round((hi - lo) / step)
        seek.isFocusable = true
        seek.setPadding(dp(16), dp(10), dp(16), dp(10))
        val row = SliderRow(seek, label, title, lo, step, fmt)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                row.refresh()
                if (fromUser && !uiSyncing) onChange(row.value())
            }

            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        controlsContainer.addView(label, LinearLayout.LayoutParams(MATCH, WRAP))
        controlsContainer.addView(seek, LinearLayout.LayoutParams(MATCH, WRAP))
        row.refresh()
        return row
    }

    private fun db0(v: Float) = String.format(Locale.US, "%+.0f dB", v)
    private fun hz0(v: Float) = String.format(Locale.US, "%.0f Hz", v)

    private fun buildControls() {
        // ---- Preset
        addTitle("PRESET SUARA")
        val pb = ArrayList<Button>()
        for (id in PresetId.values()) {
            val b = makeButton(id.label) { selectPreset(id) }
            presetButtons[id] = b
            pb.add(b)
        }
        addButtonRows(pb, 2)

        // ---- Normalizer
        addTitle("LOUDNESS NORMALIZER (LUFS)")
        swNorm = addSwitch("Aktifkan normalizer otomatis") {
            leaveNormalPreset()
            store.normalizerEnabled = it
            applyDsp()
        }
        rowLufs = addSlider("Target loudness", -24f, -9f, 0.5f,
            { String.format(Locale.US, "%.1f LUFS", it) }) {
            leaveNormalPreset()
            store.targetLufs = it
            applyDsp()
        }
        tvLoudness = TextView(this)
        tvLoudness.textSize = 12f
        tvLoudness.tag = "dim"
        tvLoudness.text = "Terukur: — | Gain: —"
        tvLoudness.setPadding(dp(4), dp(2), dp(4), dp(2))
        controlsContainer.addView(tvLoudness, LinearLayout.LayoutParams(MATCH, WRAP))

        // ---- Crossover
        addTitle("ACTIVE CROSSOVER")
        swXo = addSwitch("Aktifkan crossover") { c -> manual { it.copy(crossoverEnabled = c) } }
        rowHp = addSlider("High-Pass (subsonic)", 20f, 150f, 5f, { hz0(it) }) { v -> manual { it.copy(highPassHz = v) } }
        rowLp = addSlider("Low-Pass (batas band sub)", 60f, 200f, 5f, { hz0(it) }) { v -> manual { it.copy(lowPassHz = v) } }
        rowSub = addSlider("Level band sub", -12f, 12f, 1f, { db0(it) }) { v -> manual { it.copy(subLevelDb = v) } }

        // ---- EQ
        addTitle("EQUALIZER 5 BAND")
        val names = listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz")
        for (i in 0 until 5) {
            eqRows.add(addSlider(names[i], -12f, 12f, 1f, { db0(it) }) { v ->
                manual { p ->
                    val l = p.eqGainsDb.toMutableList()
                    l[i] = v
                    p.copy(eqGainsDb = l)
                }
            })
        }

        // ---- Compressor + limiter
        addTitle("DYNAMICS COMPRESSOR")
        swComp = addSwitch("Aktifkan kompresor") { c -> manual { it.copy(compressorEnabled = c) } }
        rowThr = addSlider("Threshold", -40f, 0f, 1f, { db0(it) }) { v -> manual { it.copy(compThresholdDb = v) } }
        rowRatio = addSlider("Ratio", 1.5f, 10f, 0.5f, { String.format(Locale.US, "%.1f : 1", it) }) { v ->
            manual { it.copy(compRatio = v) }
        }
        rowMakeup = addSlider("Makeup gain", 0f, 12f, 1f, { db0(it) }) { v -> manual { it.copy(compMakeupDb = v) } }
        addNote("Brickwall Limiter 0 dB aktif permanen di akhir rantai agar bass tidak pecah (clipping).")

        // ---- Hardware
        addTitle("EFEK HARDWARE ANDROID")
        swHwEq = addSwitch("Pakai EQ hardware (EQ software dimatikan)") { c -> manual { it.copy(useHardwareEq = c) } }
        rowBass = addSlider("Bass Boost", 0f, 1000f, 50f, { String.format(Locale.US, "%.0f", it) }) { v ->
            manual { it.copy(bassBoostStrength = v.toInt()) }
        }
        rowVirt = addSlider("Virtualizer (surround)", 0f, 1000f, 50f, { String.format(Locale.US, "%.0f", it) }) { v ->
            manual { it.copy(virtualizerStrength = v.toInt()) }
        }
        addNote("Efek hardware hanya berlaku pada pemutar Lokal dan bergantung pada dukungan perangkat.")

        // ---- Tampilan
        addTitle("TEMA TAMPILAN")
        val tb = ArrayList<Button>()
        for (t in Themes.all) {
            val b = makeButton(t.label) {
                visual.setTheme(t.id)
                visual.applyAll(root)
                playlistAdapter.notifyDataSetChanged()
                ui.refreshAdapters()
                updateThemeButtons()
                updatePresetButtons()
                tabLocal.isSelected = currentTab == Tab.LOCAL
            }
            themeButtons.add(b)
            tb.add(b)
        }
        addButtonRows(tb, 2)

        addTitle("EFEK ANIMASI LATAR")
        val eb = ArrayList<Button>()
        for (e in BgEffect.values()) {
            val b = makeButton(e.label) {
                visual.setEffect(e)
                bgEffect.effect = e
                updateEffectButtons()
            }
            effectButtons.add(b)
            eb.add(b)
        }
        addButtonRows(eb, 2)

        addTitle("BACKGROUND FOTO / GIF")
        addButtonRows(
            listOf(
                makeButton("Pilih Foto / GIF") {
                    try {
                        pickBackground.launch(arrayOf("image/*"))
                    } catch (e: Exception) {
                        setStatus("Pemilih file tidak tersedia di perangkat ini.")
                    }
                },
                makeButton("Hapus Background") { setBackgroundUri(null) }
            ), 2
        )
        rowPanelAlpha = addSlider("Transparansi panel", 0f, 100f, 5f, { String.format(Locale.US, "%.0f%%", it) }) { v ->
            visual.panelAlpha = v / 100f
            visual.refreshPanels(root)
        }
        rowBgDark = addSlider("Kegelapan background", 0f, 90f, 5f, { String.format(Locale.US, "%.0f%%", it) }) { v ->
            visual.bgDark = v / 100f
            applyDim()
        }
        swAutoHide = addSwitch("Auto-Hide HUD (5 detik saat video diputar)") {
            visual.autoHide = it
            if (!it) setHud(true) else scheduleHudHide()
        }

        addTitle("STREAM YOUTUBE")
        swAutoPlay = addSwitch("Putar video berikutnya otomatis (Autoplay)") { setAutoplay(it) }
        swAutoPlay.isChecked = autoplay
        swShowViz = addSwitch("Tampilkan visualizer & VU meter") {
            showViz = it
            prefs.edit().putBoolean("show_viz", it).apply()
            updateStreamUi()
        }
        swShowViz.isChecked = showViz

        addTitle("TENTANG & PEMBARUAN")
        addNote("Versi: " + BuildConfig.VERSION_NAME + " (build " + BuildConfig.VERSION_CODE + "). " +
            "Mode Stream DSP memakai NewPipeExtractor; workflow GitHub Actions menarik versi terbarunya tiap minggu.")
        addButtonRows(listOf(makeButton("Cek Pembaruan") { checkUpdate() }), 1)
    }

    private fun syncControls() {
        uiSyncing = true
        val p = store.effective()
        swNorm.isChecked = p.normalizerEnabled
        rowLufs.set(p.targetLufs)
        swXo.isChecked = p.crossoverEnabled
        rowHp.set(p.highPassHz)
        rowLp.set(p.lowPassHz)
        rowSub.set(p.subLevelDb)
        for (i in 0 until 5) eqRows[i].set(p.eqGainsDb.getOrElse(i) { 0f })
        swComp.isChecked = p.compressorEnabled
        rowThr.set(p.compThresholdDb)
        rowRatio.set(p.compRatio)
        rowMakeup.set(p.compMakeupDb)
        swHwEq.isChecked = p.useHardwareEq
        rowBass.set(p.bassBoostStrength.toFloat())
        rowVirt.set(p.virtualizerStrength.toFloat())
        rowPanelAlpha.set(visual.panelAlpha * 100f)
        rowBgDark.set(visual.bgDark * 100f)
        swAutoHide.isChecked = visual.autoHide
        swAutoPlay.isChecked = autoplay
        swShowViz.isChecked = showViz
        updatePresetButtons()
        uiSyncing = false
    }
}

// ====================================================================== YouTube helper (lookup ringan)

internal object YouTubeHelper {
    private val idRegex = Regex("^[A-Za-z0-9_-]{11}$")
    private const val UA =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    fun extractVideoId(input: String): String? {
        val s = input.trim()
        if (idRegex.matches(s)) return s
        val uri = try {
            Uri.parse(s)
        } catch (e: Exception) {
            return null
        }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (!host.contains("youtube") && !host.contains("youtu.be")) return null
        val id: String? = when {
            host.contains("youtu.be") -> uri.pathSegments.firstOrNull()
            uri.getQueryParameter("v") != null -> uri.getQueryParameter("v")
            else -> {
                val segs = uri.pathSegments
                val i = segs.indexOfFirst { it == "shorts" || it == "embed" || it == "live" || it == "v" }
                if (i >= 0 && i + 1 < segs.size) segs[i + 1] else null
            }
        }
        return id?.takeIf { idRegex.matches(it) }
    }

    fun isPlaylist(input: String): Boolean = input.contains("list=") && input.contains("youtu")

    /** Mencari ID video hasil pertama (best-effort; harus dipanggil di thread latar). */
    fun firstVideoId(query: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(
                "https://www.youtube.com/results?search_query=" +
                    URLEncoder.encode(query, "UTF-8") + "&sp=EgIQAQ%3D%3D"
            )
            conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
            conn.setRequestProperty("Cookie", "CONSENT=YES+1; SOCS=CAI")
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            Regex("\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\"").find(html)?.groupValues?.get(1)
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun fetchTitle(id: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            val target = URLEncoder.encode("https://www.youtube.com/watch?v=$id", "UTF-8")
            val url = URL("https://www.youtube.com/oembed?format=json&url=$target")
            conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 6000
            conn.readTimeout = 6000
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(text).optString("title").takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
