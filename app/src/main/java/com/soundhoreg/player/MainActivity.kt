package com.soundhoreg.player

import android.Manifest
import android.annotation.SuppressLint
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

    private enum class Tab { LOCAL, STREAM, YOUTUBE, THEATER }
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

    // Stream DSP (NewPipeExtractor -> ExoPlayer)
    private var playerMode = Tab.LOCAL          // konten yang sedang dipegang ExoPlayer
    private var localResumeIndex = 0
    private var localResumePos = 0L
    private val streamQueue = ArrayList<StreamItem>()
    private val streamTitles = ArrayList<String>()
    private var streamIndex = -1
    private var resolveToken = 0
    private var streamRetries = 0
    private var streamQuality = 1080
    private val qualityOptions = intArrayOf(360, 480, 720, 1080, 0)
    private lateinit var streamAdapter: ArrayAdapter<String>
    private lateinit var ui: StreamScreen
    private var browseVisible = true
    private var autoplay = true
    private var gridSpan = 3
    private var suppressSuggest = false
    private var suggestToken = 0
    private var resultItems: List<StreamItem> = emptyList()
    private val streamHistory = ArrayList<StreamItem>()
    private val suggestRunnable = Runnable { runSuggest() }
    private lateinit var stageFrame: FrameLayout
    private lateinit var swAutoPlay: SwitchCompat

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
    private lateinit var tabLocal: Button
    private lateinit var tabStream: Button
    private lateinit var tabYoutube: Button
    private lateinit var tabTheater: Button
    private lateinit var btnMic: Button
    private lateinit var btnMute: Button
    private lateinit var btnPanel: Button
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

        bindViews()
        setupPlayer()
        setupTopBar()
        setupLocalPanel()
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
        selectTab(Tab.LOCAL)
        handleShareIntent(intent)
        enterImmersive()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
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
        controlScroll = findViewById(R.id.control_scroll)
        controlsContainer = findViewById(R.id.controls_container)
        vizStrip = findViewById(R.id.viz_strip)
        panelLocal = findViewById(R.id.panel_local)
        panelYoutube = findViewById(R.id.panel_youtube)
        panelTheater = findViewById(R.id.panel_theater)
        tabLocal = findViewById(R.id.tab_local)
        tabStream = findViewById(R.id.tab_stream)
        tabYoutube = findViewById(R.id.tab_youtube)
        tabTheater = findViewById(R.id.tab_theater)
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
        stageFrame = findViewById(R.id.stage_frame)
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
                btnPlay.text = if (isPlaying) "Pause" else "Play"
                if (::ui.isInitialized) ui.btnPlay.text = if (isPlaying) "Pause" else "Play"
                updateKeepScreenOn()
                scheduleHudHide()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && playerMode == Tab.STREAM && currentTab == Tab.STREAM) {
                    if (autoplay && streamIndex + 1 < streamQueue.size) playStreamAt(streamIndex + 1)
                    else setHud(true)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (playerMode != Tab.LOCAL) return
                currentIndex = player.currentMediaItemIndex
                tvNowPlaying.text = entries.getOrNull(currentIndex)?.title ?: "—"
                playlistAdapter.notifyDataSetChanged()
            }

            override fun onTracksChanged(tracks: Tracks) {
                hasVideo = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
                updateStreamUi()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (playerMode == Tab.STREAM && streamIndex >= 0 && streamRetries < 1) {
                    streamRetries++
                    setStatus("Stream terputus, mengambil ulang…")
                    playStreamAt(streamIndex, player.currentPosition, true)
                } else {
                    setStatus("Gagal memutar: " + (error.message ?: "format tidak didukung"))
                }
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
    }

    /** Mute hanya memutus volume pemutar; pengaturan DSP/LUFS tidak disentuh. */
    private fun setMuted(m: Boolean) {
        muted = m
        applyVolume()
        badgeMuted.visibility = if (m) View.VISIBLE else View.GONE
        btnMute.text = if (m) "UNMUTE" else "MUTE"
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

    // ================================================================== tabs / top bar
    private fun setupTopBar() {
        tabLocal.setOnClickListener { selectTab(Tab.LOCAL) }
        tabStream.setOnClickListener {
            if (currentTab == Tab.STREAM) showBrowse(!browseVisible) else selectTab(Tab.STREAM)
        }
        tabYoutube.setOnClickListener { selectTab(Tab.YOUTUBE) }
        tabTheater.setOnClickListener { selectTab(Tab.THEATER) }
        btnMic.setOnClickListener { startVoice() }
        btnMute.setOnClickListener { toggleMute() }
        btnPanel.setOnClickListener { setPanel(!panelVisible) }
        btnPanel.isSelected = panelVisible
    }

    /** Panel pengaturan mengambang di atas video. */
    private fun setPanel(show: Boolean) {
        panelVisible = show
        controlScroll.visibility = if (show && hudVisible) View.VISIBLE else View.GONE
        btnPanel.isSelected = show
        if (show) presetButtons.values.firstOrNull()?.requestFocus()
    }

    private fun selectTab(t: Tab) {
        val prev = currentTab
        currentTab = t
        val playerPanel = t == Tab.LOCAL || t == Tab.STREAM
        panelLocal.visibility = if (playerPanel) View.VISIBLE else View.GONE
        panelYoutube.visibility = if (t == Tab.YOUTUBE) View.VISIBLE else View.GONE
        panelTheater.visibility = if (t == Tab.THEATER) View.VISIBLE else View.GONE
        tabLocal.isSelected = t == Tab.LOCAL
        tabStream.isSelected = t == Tab.STREAM
        tabYoutube.isSelected = t == Tab.YOUTUBE
        tabTheater.isSelected = t == Tab.THEATER

        val switchingContent = playerPanel && prev != t && (prev == Tab.LOCAL || prev == Tab.STREAM)
        if (!playerPanel || switchingContent) player.pause()

        if (t == Tab.LOCAL) {
            if (playerMode == Tab.STREAM) restoreLocalPlayer()
            listPlaylist.adapter = playlistAdapter
            tvNowPlaying.text = entries.getOrNull(currentIndex)?.title
                ?: "Belum ada media. Tekan Pilih File atau Pindai."
        } else if (t == Tab.STREAM) {
            listPlaylist.adapter = streamAdapter
            if (prev != Tab.STREAM) browseVisible = !(playerMode == Tab.STREAM && streamIndex >= 0)
            if (browseVisible && resultItems.isEmpty()) showHome()
            val st = streamQueue.getOrNull(streamIndex)?.title
            tvNowPlaying.text = if (!st.isNullOrEmpty()) st else "Ketik URL, ID, atau judul YouTube lalu tekan Putar."
        }
        if (t != Tab.YOUTUBE) ytPlayer?.pause()
        if (t != Tab.THEATER) webPause()
        if (t == Tab.YOUTUBE || t == Tab.THEATER) startTapIfAllowed() else globalTap.stop()
        if (t == Tab.THEATER && webView.url == null) loadWeb("https://m.youtube.com")
        updateStreamUi()
        scheduleHudHide()
    }

    private fun needsTap(): Boolean = currentTab == Tab.YOUTUBE || currentTab == Tab.THEATER

    private fun updateStreamUi() {
        if (!::ui.isInitialized) return
        val stream = currentTab == Tab.STREAM
        val local = currentTab == Tab.LOCAL
        localControls.visibility = if (local && hudVisible) View.VISIBLE else View.GONE
        tvNowPlaying.visibility = if (local && hudVisible) View.VISIBLE else View.GONE
        localButtonsRow.visibility = if (local && hudVisible) View.VISIBLE else View.GONE
        ui.browse.visibility = if (stream && browseVisible) View.VISIBLE else View.GONE
        ui.osd.visibility = if (stream && !browseVisible && hudVisible) View.VISIBLE else View.GONE
        vizStrip.visibility = when {
            !hudVisible -> View.GONE
            stream && !browseVisible && hasVideo -> View.GONE
            else -> View.VISIBLE
        }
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
        listPlaylist.setOnItemClickListener { _, _, position, _ ->
            if (currentTab == Tab.STREAM) playStreamAt(position) else playIndex(position)
        }

        btnPlay.setOnClickListener {
            if (player.isPlaying) {
                player.pause()
            } else if (player.mediaItemCount == 0) {
                setStatus("Playlist kosong. Tekan Pilih File atau Pindai Memori/USB.")
            } else {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0, 0L)
                player.play()
            }
        }
        btnPrev.setOnClickListener { prevTrack() }
        btnNext.setOnClickListener { nextTrack() }
        btnPick.setOnClickListener {
            try {
                pickMedia.launch(arrayOf("video/*", "audio/*"))
            } catch (e: Exception) {
                setStatus("Pemilih file tidak tersedia di perangkat ini. Gunakan Pindai Memori/USB.")
            }
        }
        btnScan.setOnClickListener {
            ensureStorage {
                setStatus("Memindai memori/USB…")
                scanDevice { list ->
                    deviceIndex = list
                    if (list.isEmpty()) {
                        setStatus("Tidak ada file audio/video ditemukan.")
                    } else {
                        setPlaylist(list, 0, false)
                        setStatus("${list.size} file ditemukan.")
                    }
                }
            }
        }

        sbSeek.keyProgressIncrement = 10
        sbSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser && player.duration > 0) {
                    player.seekTo(player.duration * progress / 1000L)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                seeking = false
            }
        })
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

    // ================================================================== Stream DSP (NewPipeExtractor)
    private fun qualityLabel(h: Int): String = if (h == 0) "Audio" else "${h}p"

    private fun setupStreamPanel() {
        streamQuality = prefs.getInt("stream_q", 1080)
        autoplay = prefs.getBoolean("autoplay", true)
        streamAdapter = themedAdapter(streamTitles) { streamIndex }
        loadStreamHistory()

        ui = StreamScreen(
            this, visual,
            onResultClick = { pos -> if (pos in resultItems.indices) startStreamQueue(resultItems, pos) },
            onStripClick = { pos -> playStreamAt(streamIndex + 1 + pos) }
        )
        stageFrame.addView(ui.browse, FrameLayout.LayoutParams(MATCH, MATCH))
        stageFrame.addView(ui.osd, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))

        ui.btnQuality.text = qualityLabel(streamQuality)
        setAutoplay(autoplay)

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

        ui.btnPrev.setOnClickListener { prevTrack() }
        ui.btnNext.setOnClickListener { nextTrack() }
        ui.btnPlay.setOnClickListener {
            if (player.isPlaying) player.pause()
            else if (playerMode == Tab.STREAM && player.mediaItemCount > 0) {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                player.play()
            }
        }
        ui.btnAutoplay.setOnClickListener { setAutoplay(!autoplay) }
        ui.btnResults.setOnClickListener { showBrowse(true) }
        ui.btnQuality.setOnClickListener {
            val i = qualityOptions.indexOf(streamQuality)
            streamQuality = qualityOptions[(i + 1) % qualityOptions.size]
            prefs.edit().putInt("stream_q", streamQuality).apply()
            ui.btnQuality.text = qualityLabel(streamQuality)
            if (playerMode == Tab.STREAM && streamIndex >= 0 && currentTab == Tab.STREAM) {
                playStreamAt(streamIndex, player.currentPosition)
            }
        }
        ui.osdSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser && player.duration > 0) player.seekTo(player.duration * progress / 1000L)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                seeking = false
            }
        })
        ui.stripAllowed = resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels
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

    private fun showBrowse(show: Boolean) {
        browseVisible = show
        if (show) {
            if (resultItems.isEmpty()) showHome()
            if (!hudVisible) setHud(true) else updateStreamUi()
            ui.etSearch.requestFocus()
        } else {
            updateStreamUi()
        }
    }

    private fun showHome() {
        resultItems = streamHistory.toList()
        ui.showItems(
            resultItems, CardMode.GRID,
            if (resultItems.isEmpty()) "Telusuri video atau ucapkan lewat MIC untuk mulai menonton" else "Terakhir ditonton",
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
            id != null -> startStreamQueue(listOf(StreamItem(StreamEngine.watchUrl(id), "")), 0)
            YouTubeHelper.isPlaylist(text) -> loadStreamPlaylist(text)
            else -> streamSearch(text, false)
        }
    }

    private fun onSearchTextChanged(text: String) {
        if (suppressSuggest) return
        handler.removeCallbacks(suggestRunnable)
        if (text.trim().length < 2) {
            if (text.trim().isEmpty()) showHome()
            return
        }
        handler.postDelayed(suggestRunnable, 450)
    }

    /** Saran dengan thumbnail saat mengetik (hasil pencarian cepat). */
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
                ui.showItems(items, CardMode.LIST, "Saran untuk \"$q\"", gridSpan)
            }
        }.start()
    }

    private fun refreshStrip() {
        val from = streamIndex + 1
        val up: List<StreamItem> = if (from in 0 until streamQueue.size)
            streamQueue.subList(from, minOf(streamQueue.size, from + 12)).toList()
        else emptyList()
        ui.showStrip(up)
    }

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
        streamHistory.removeAll { it.url == item.url }
        streamHistory.add(0, item)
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

    private fun refreshStreamTitles() {
        streamTitles.clear()
        for (q in streamQueue) streamTitles.add(if (q.title.isNotEmpty()) q.title else q.url)
        streamAdapter.notifyDataSetChanged()
    }

    private fun startStreamQueue(items: List<StreamItem>, start: Int) {
        streamQueue.clear()
        streamQueue.addAll(items)
        refreshStreamTitles()
        playStreamAt(start)
    }

    private fun playStreamAt(i: Int, resumeMs: Long = 0L, isRetry: Boolean = false) {
        if (i !in streamQueue.indices) return
        if (!isRetry) streamRetries = 0
        selectTab(Tab.STREAM)
        streamIndex = i
        streamAdapter.notifyDataSetChanged()
        val item = streamQueue[i]
        browseVisible = false
        ui.osdTitle.text = item.title
        refreshStrip()
        if (!hudVisible) setHud(true) else updateStreamUi()
        val token = ++resolveToken
        val quality = streamQuality
        setStatus("Mengambil stream…")
        Thread {
            val result = StreamEngine.resolve(item.url, quality)
            handler.post {
                if (token != resolveToken) return@post
                val err = result.error
                if (err != null) {
                    onStreamFailed(item, err)
                    return@post
                }
                try {
                    val src = StreamEngine.buildMediaSource(result)
                    if (playerMode == Tab.LOCAL) saveLocalPosition()
                    playerMode = Tab.STREAM
                    player.setMediaSource(src, resumeMs)
                    player.prepare()
                    player.play()
                    streamQueue[i] = item.copy(title = result.title)
                    streamTitles[i] = result.title
                    streamAdapter.notifyDataSetChanged()
                    tvNowPlaying.text = result.title
                    ui.osdTitle.text = result.title
                    addStreamHistory(streamQueue[i])
                    refreshStrip()
                    setStatus("Stream DSP: " + result.title + " (" + result.label + ")")
                } catch (e: Exception) {
                    onStreamFailed(item, e.message ?: "gagal menyiapkan stream")
                }
            }
        }.start()
    }

    private fun onStreamFailed(item: StreamItem, error: String) {
        val id = YouTubeHelper.extractVideoId(item.url)
        if (id != null) {
            setStatus("Stream gagal ($error). Memakai pemutar resmi (tanpa DSP).")
            playYoutube(id)
        } else {
            setStatus("Stream gagal: $error")
            showBrowse(true)
        }
    }

    private fun streamSearch(query: String, play: Boolean) {
        selectTab(Tab.STREAM)
        suppressSuggest = true
        ui.etSearch.setText(query)
        suppressSuggest = false
        suggestToken++
        handler.removeCallbacks(suggestRunnable)
        browseVisible = true
        updateStreamUi()
        ui.showItems(emptyList(), CardMode.GRID, "Mencari \"$query\"…", gridSpan)
        setStatus("Mencari: $query")
        val token = ++resolveToken
        Thread {
            val items: List<StreamItem> = try {
                StreamEngine.search(query)
            } catch (e: Throwable) {
                emptyList()
            }
            handler.post {
                if (token != resolveToken) return@post
                if (items.isEmpty()) {
                    setStatus("Pencarian stream gagal, memakai cara cadangan.")
                    youtubeSearch(query)
                } else {
                    resultItems = items
                    ui.showItems(items, CardMode.GRID, "Hasil untuk \"$query\"", gridSpan)
                    if (play) startStreamQueue(items, 0) else setStatus("${items.size} video ditemukan.")
                }
            }
        }.start()
    }

    private fun loadStreamPlaylist(url: String) {
        selectTab(Tab.STREAM)
        setStatus("Memuat playlist…")
        val token = ++resolveToken
        Thread {
            val items: List<StreamItem> = try {
                StreamEngine.playlist(url)
            } catch (e: Throwable) {
                emptyList()
            }
            handler.post {
                if (token != resolveToken) return@post
                if (items.isEmpty()) {
                    setStatus("Playlist gagal dimuat, dibuka di mode Theater.")
                    selectTab(Tab.THEATER)
                    loadWeb(url)
                } else {
                    resultItems = items
                    ui.showItems(items, CardMode.GRID, "Playlist", gridSpan)
                    startStreamQueue(items, 0)
                }
            }
        }.start()
    }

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

    private fun nextTrack() {
        if (currentTab == Tab.STREAM) {
            if (streamIndex + 1 < streamQueue.size) playStreamAt(streamIndex + 1)
        } else if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
        }
    }

    private fun prevTrack() {
        if (currentTab == Tab.STREAM) {
            if (streamIndex > 0) playStreamAt(streamIndex - 1)
            else if (playerMode == Tab.STREAM) player.seekTo(0L)
        } else if (player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
        }
    }

    // ---- cek pembaruan dari GitHub Releases milik repo Anda
    private fun checkUpdate() {
        val repo = BuildConfig.GITHUB_REPO
        if (repo.isEmpty()) {
            setStatus("Repo GitHub belum diatur (build lokal). Pembaruan hanya tersedia dari build GitHub Actions.")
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
                    msg = "Versi baru tersedia: build $n (terpasang: build ${BuildConfig.VERSION_CODE})."
                } else {
                    msg = "Sudah versi terbaru (build ${BuildConfig.VERSION_CODE})."
                }
            } catch (e: Exception) {
                msg = "Gagal memeriksa pembaruan (repo harus publik): " + (e.message ?: "")
            }
            handler.post {
                setStatus(msg)
                if (!dl.isNullOrEmpty()) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(dl)))
                    } catch (e: Exception) {
                        setStatus("$msg Unduh: $dl")
                    }
                }
            }
        }.start()
    }

    // ================================================================== YouTube resmi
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
                updateKeepScreenOn()
                scheduleHudHide()
            }
        })

        loadHistory()
        historyAdapter = themedAdapter(historyLabels) { -1 }
        listHistory.adapter = historyAdapter
        listHistory.setOnItemClickListener { _, _, position, _ ->
            history.getOrNull(position)?.let { playYoutube(it.id) }
        }

        btnYtPlay.setOnClickListener { submitYoutube() }
        etYt.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                submitYoutube()
                true
            } else false
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun submitYoutube() {
        hideKeyboard()
        val text = etYt.text.toString().trim()
        if (text.isEmpty()) {
            setStatus("Isi URL / ID video atau judul terlebih dahulu.")
            return
        }
        val id = YouTubeHelper.extractVideoId(text)
        when {
            id != null -> playYoutube(id)
            YouTubeHelper.isPlaylist(text) -> {
                selectTab(Tab.THEATER)
                loadWeb(text)
            }
            else -> youtubeSearch(text)
        }
    }

    private fun playYoutube(id: String) {
        selectTab(Tab.YOUTUBE)
        etYt.setText(id)
        addHistory(id)
        val p = ytPlayer
        if (p != null) p.loadVideo(id, 0f) else pendingYtId = id
        setStatus("YouTube: $id")
    }

    private fun youtubeSearch(query: String) {
        selectTab(Tab.YOUTUBE)
        setStatus("Mencari di YouTube: $query")
        Thread {
            val id = YouTubeHelper.firstVideoId(query)
            handler.post {
                if (id != null) {
                    playYoutube(id)
                } else {
                    selectTab(Tab.THEATER)
                    loadWeb("https://m.youtube.com/results?search_query=" + Uri.encode(query))
                    setStatus("Pilih hasil pencarian di mode Theater.")
                }
            }
        }.start()
    }

    private fun loadHistory() {
        history.clear()
        try {
            val arr = JSONArray(prefs.getString("yt_history", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                history.add(HistoryItem(o.getString("id"), o.optString("title", "")))
            }
        } catch (e: Exception) {
        }
        refreshHistoryLabels()
    }

    private fun refreshHistoryLabels() {
        historyLabels.clear()
        for (h in history) historyLabels.add(if (h.title.isNotEmpty()) h.title else "ID: " + h.id)
        if (::historyAdapter.isInitialized) historyAdapter.notifyDataSetChanged()
    }

    private fun saveHistory() {
        val arr = JSONArray()
        for (h in history) arr.put(JSONObject().put("id", h.id).put("title", h.title))
        prefs.edit().putString("yt_history", arr.toString()).apply()
    }

    private fun addHistory(id: String) {
        val existing = history.firstOrNull { it.id == id }
        val item = existing ?: HistoryItem(id, "")
        history.remove(item)
        history.add(0, item)
        while (history.size > 25) history.removeAt(history.size - 1)
        saveHistory()
        refreshHistoryLabels()
        if (item.title.isEmpty()) {
            Thread {
                val title = YouTubeHelper.fetchTitle(id)
                if (!title.isNullOrEmpty()) {
                    handler.post {
                        item.title = title
                        saveHistory()
                        refreshHistoryLabels()
                    }
                }
            }.start()
        }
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
        btnWebHome.setOnClickListener { loadWeb("https://m.youtube.com") }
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
            s.contains(".") && !s.contains(" ") -> "https://$s"
            else -> "https://m.youtube.com/results?search_query=" + Uri.encode(s)
        }
        webView.loadUrl(url)
    }

    // ================================================================== berbagi link (ACTION_SEND)
    private fun handleShareIntent(i: Intent?) {
        if (i == null || i.action != Intent.ACTION_SEND) return
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val url = Regex("https?://\\S+").find(text)?.value ?: text
        val id = YouTubeHelper.extractVideoId(url)
        when {
            id != null -> startStreamQueue(listOf(StreamItem(StreamEngine.watchUrl(id), "")), 0)
            YouTubeHelper.isPlaylist(url) -> loadStreamPlaylist(url)
            else -> {
                selectTab(Tab.YOUTUBE)
                etYt.setText(text)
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

    /** Pencarian ganda: lokal dulu (jika di tab Lokal), lalu YouTube. */
    private fun smartSearch(query: String, play: Boolean) {
        if (currentTab == Tab.STREAM) {
            streamSearch(query, play)
            return
        }
        if (currentTab != Tab.LOCAL) {
            youtubeSearch(query)
            return
        }
        if (deviceIndex == null && hasStoragePermission()) {
            setStatus("Memindai file lokal…")
            scanDevice {
                deviceIndex = it
                finishLocalSearch(query)
            }
        } else finishLocalSearch(query)
    }

    private fun finishLocalSearch(query: String) {
        val candidates = ArrayList<MediaEntry>(entries)
        deviceIndex?.let { candidates.addAll(it) }
        val match = bestTitleMatch(query, candidates) { it.title }
        if (match != null) {
            playEntry(match)
            setStatus("Lokal: " + match.title)
        } else {
            streamSearch(query, true)
        }
    }

    // ================================================================== HUD auto-hide
    private val hudHide = Runnable {
        if (hudVisible && visual.autoHide && isVideoActive()) setHud(false)
    }

    private fun isVideoActive(): Boolean = when (currentTab) {
        Tab.LOCAL -> player.isPlaying && hasVideo
        Tab.STREAM -> !browseVisible && player.isPlaying && hasVideo
        Tab.YOUTUBE -> ytPlaying
        Tab.THEATER -> false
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
        ytInputRow.visibility = vis
        tvHistoryTitle.visibility = vis
        listHistory.visibility = vis
        updateStreamUi()
        controlScroll.visibility = if (show && panelVisible) View.VISIBLE else View.GONE
        if (show) {
            scheduleHudHide()
            val target: View = when (currentTab) {
                Tab.LOCAL -> btnPlay
                Tab.STREAM -> if (browseVisible) ui.etSearch else ui.btnPlay
                else -> tabLocal
            }
            target.requestFocus()
        }
    }

    // ================================================================== key / touch handling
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
                    if (player.isPlaying) player.pause() else if (player.mediaItemCount > 0) player.play()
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
            val nav = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN ||
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
                code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
            if (!hudVisible && nav) {
                setHud(true)
                return true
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
                    currentTab == Tab.STREAM -> {
                        val hasMedia = playerMode == Tab.STREAM && streamIndex >= 0
                        when {
                            !browseVisible -> showBrowse(true)
                            hasMedia -> showBrowse(false)
                            else -> selectTab(Tab.LOCAL)
                        }
                    }
                    currentTab != Tab.LOCAL -> selectTab(Tab.LOCAL)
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
            (currentTab == Tab.LOCAL || currentTab == Tab.STREAM) && player.isPlaying -> {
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
            if (!seeking && player.duration > 0) {
                sbSeek.progress = (player.currentPosition * 1000L / player.duration).toInt()
            }
            tvTime.text = fmtTime(player.currentPosition) + " / " + fmtTime(player.duration.coerceAtLeast(0L))
            if (::ui.isInitialized && currentTab == Tab.STREAM) {
                if (!seeking && player.duration > 0) {
                    ui.osdSeek.progress = (player.currentPosition * 1000L / player.duration).toInt()
                }
                ui.osdTime.text = tvTime.text
            }
            if (::tvLoudness.isInitialized) {
                val l = processor.measuredLufs
                tvLoudness.text = if (!player.isPlaying || l < -90f) "Terukur: — | Gain: —"
                else String.format(Locale.US, "Terukur: %.1f LUFS | Gain: %+.1f dB", l, processor.normGainDb)
            }
            if (muted && currentTab == Tab.THEATER) webMute(true)
            handler.postDelayed(this, 400)
        }
    }

    // ================================================================== DSP controls
    private fun applyDsp() {
        val p = store.effective()
        processor.updateParams(p)
        hardwareFx.apply(p)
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
            store.normalizerEnabled = it
            applyDsp()
        }
        rowLufs = addSlider("Target loudness", -24f, -9f, 0.5f,
            { String.format(Locale.US, "%.1f LUFS", it) }) {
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
                historyAdapter.notifyDataSetChanged()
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
