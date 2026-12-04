package com.soundhoreg.player

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import java.util.Locale

/** FrameLayout dengan rasio 16:9 (untuk thumbnail). */
class ThumbFrame(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(w * 9 / 16, MeasureSpec.EXACTLY))
    }
}

enum class CardMode { GRID, LIST, STRIP }

enum class HeaderKind { SEARCH, LOCAL, TV }

fun durationText(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

private fun trimDecimal(d: Double): String {
    val s = String.format(Locale.US, "%.1f", d)
    return if (s.endsWith(".0")) s.dropLast(2) else s
}

fun viewsText(v: Long): String? = when {
    v < 0 -> null
    v < 1000 -> "$v x ditonton"
    v < 1_000_000 -> trimDecimal(v / 1000.0) + " rb x ditonton"
    v < 1_000_000_000 -> trimDecimal(v / 1_000_000.0) + " jt x ditonton"
    else -> trimDecimal(v / 1_000_000_000.0) + " M x ditonton"
}

/** Kartu: grid (hasil/beranda), list (saran & media lokal), strip (video berikutnya). */
class VideoAdapter(
    private val visual: ThemeAndVisualManager,
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<VideoAdapter.VH>() {

    class VH(
        val root: LinearLayout,
        val thumb: ImageView,
        val badge: TextView,
        val title: TextView,
        val meta: TextView
    ) : RecyclerView.ViewHolder(root)

    var items: List<StreamItem> = emptyList()
        private set
    var mode = CardMode.GRID
        private set

    /** Untuk navigasi remote: baris pertama -> fokus ke atas, kolom pertama -> fokus ke sidebar. */
    var upTargetId = View.NO_ID
    var leftTargetId = View.NO_ID
    var spanCount = 1

    fun submit(list: List<StreamItem>, m: CardMode) {
        items = list
        mode = m
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = mode.ordinal
    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val m = CardMode.values()[viewType]
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        val root = LinearLayout(ctx)
        root.orientation = if (m == CardMode.LIST) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        root.isFocusable = true
        root.isClickable = true
        root.setPadding(dp(6), dp(6), dp(6), dp(6))
        val rlp = if (m == CardMode.STRIP) RecyclerView.LayoutParams(dp(190), wrap)
        else RecyclerView.LayoutParams(match, wrap)
        rlp.setMargins(dp(4), dp(4), dp(4), dp(4))
        root.layoutParams = rlp

        val frame = ThumbFrame(ctx)
        val thumb = ImageView(ctx)
        thumb.setBackgroundColor(0xFF222222.toInt())
        frame.addView(thumb, FrameLayout.LayoutParams(match, match))

        val badge = TextView(ctx)
        badge.textSize = 12f
        badge.setTextColor(Color.WHITE)
        badge.tag = "keep"
        badge.setPadding(dp(5), dp(1), dp(5), dp(1))
        badge.background = GradientDrawable().apply {
            setColor(0xCC000000.toInt())
            cornerRadius = dp(4).toFloat()
        }
        val blp = FrameLayout.LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.END)
        blp.setMargins(0, 0, dp(6), dp(6))
        frame.addView(badge, blp)

        val flp = if (m == CardMode.LIST) LinearLayout.LayoutParams(dp(170), wrap)
        else LinearLayout.LayoutParams(match, wrap)
        root.addView(frame, flp)

        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        val title = TextView(ctx)
        title.textSize = if (m == CardMode.STRIP) 13f else 15f
        title.maxLines = 2
        title.ellipsize = TextUtils.TruncateAt.END
        title.setTypeface(null, Typeface.BOLD)
        val meta = TextView(ctx)
        meta.textSize = 12f
        meta.maxLines = 1
        meta.ellipsize = TextUtils.TruncateAt.END
        col.addView(title, LinearLayout.LayoutParams(match, wrap))
        col.addView(meta, LinearLayout.LayoutParams(match, wrap))

        val clp = if (m == CardMode.LIST) {
            val l = LinearLayout.LayoutParams(0, wrap, 1f)
            l.marginStart = dp(10)
            l.gravity = Gravity.CENTER_VERTICAL
            l
        } else {
            val l = LinearLayout.LayoutParams(match, wrap)
            l.topMargin = dp(6)
            l
        }
        root.addView(col, clp)

        val vh = VH(root, thumb, badge, title, meta)
        root.setOnClickListener {
            val p = vh.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(p)
        }
        return vh
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = items[position]
        val t = visual.theme
        h.title.setTextColor(t.text)
        h.meta.setTextColor(t.textDim)
        h.title.text = if (item.title.isNotEmpty()) item.title else item.url
        val parts = ArrayList<String>()
        if (item.channel.isNotEmpty()) parts.add(item.channel)
        viewsText(item.views)?.let { parts.add(it) }
        h.meta.text = parts.joinToString(" • ")
        if (item.durationSec > 0) {
            h.badge.text = durationText(item.durationSec)
            h.badge.visibility = View.VISIBLE
        } else {
            h.badge.visibility = View.GONE
        }
        h.thumb.scaleType = if (item.contain) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        if (item.thumb.isEmpty()) h.thumb.setImageDrawable(null)
        else h.thumb.load(item.thumb) { crossfade(true) }
        h.root.background = visual.controlDrawable()

        val cols = if (spanCount < 1) 1 else spanCount
        h.root.nextFocusUpId = if (position < cols) upTargetId else View.NO_ID
        h.root.nextFocusLeftId = if (position % cols == 0) leftTargetId else View.NO_ID
    }
}

/**
 * Layar bergaya YouTube TV (dipakai bersama oleh Beranda/Stream, Lokal, YouTube, dan TV):
 *  - [browse]: header (pencarian + mic / tombol file lokal / pilihan negara TV) dan daftar kartu bergambar.
 *  - [osd]: tampilan di atas video layar penuh: judul + info di kiri atas; waktu, bar seek, tombol
 *    sebelumnya / putar-jeda / berikutnya di bawah; baris "video lain" yang muncul saat menekan atas/bawah.
 */
class StreamScreen(
    private val ctx: Context,
    private val visual: ThemeAndVisualManager,
    onResultClick: (Int) -> Unit,
    onStripClick: (Int) -> Unit
) {
    // ---- layar telusur
    val browse = LinearLayout(ctx)
    val searchRow = LinearLayout(ctx)
    val etSearch = EditText(ctx)
    val btnSearch = Button(ctx)
    val btnMic = SideIconView(ctx)
    val localRow = LinearLayout(ctx)
    val btnPick = Button(ctx)
    val btnScan = Button(ctx)
    val tvRowScroll = HorizontalScrollView(ctx)
    val tvRow = LinearLayout(ctx)
    val tvButtons = ArrayList<Button>()
    val tvBrowseTitle = TextView(ctx)
    val rv = RecyclerView(ctx)

    // ---- OSD
    val osd = LinearLayout(ctx)
    val osdTitle = TextView(ctx)
    val osdMeta = TextView(ctx)
    val seekRow = LinearLayout(ctx)
    val osdSeek = SeekBar(ctx)
    val osdTimeLeft = TextView(ctx)
    val osdTimeRight = TextView(ctx)
    val btnChannel = Button(ctx)
    val btnDesc = Button(ctx)
    val btnMore = Button(ctx)
    val btnResults = Button(ctx)
    val btnPrev = SideIconView(ctx)
    val btnPlay = SideIconView(ctx)
    val btnNext = SideIconView(ctx)
    val btnAutoplay = Button(ctx)
    val btnQuality = Button(ctx)
    val btnSettings = Button(ctx)
    val strip = RecyclerView(ctx)

    val adapter = VideoAdapter(visual, onResultClick)
    val stripAdapter = VideoAdapter(visual, onStripClick)
    var stripAllowed = true

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    init {
        build()
    }

    private fun pill(b: Button, label: String) {
        b.text = label
        b.isAllCaps = false
        b.textSize = 14f
        b.minHeight = dp(46)
        b.minWidth = dp(0)
        b.isFocusable = true
    }

    private fun build() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        etSearch.id = View.generateViewId()
        btnSearch.id = View.generateViewId()
        btnMic.id = View.generateViewId()
        btnPick.id = View.generateViewId()
        btnScan.id = View.generateViewId()
        rv.id = View.generateViewId()
        osdSeek.id = View.generateViewId()
        btnPlay.id = View.generateViewId()
        strip.id = View.generateViewId()

        // ======================= layar telusur =======================
        browse.orientation = LinearLayout.VERTICAL
        browse.tag = "browse"
        browse.isClickable = true
        browse.setPadding(dp(14), dp(10), dp(14), dp(6))
        browse.visibility = View.GONE

        // header pencarian: [mic] [kolom pencarian] [Cari]
        searchRow.orientation = LinearLayout.HORIZONTAL
        searchRow.gravity = Gravity.CENTER_VERTICAL
        btnMic.kind = IconKind.MIC
        searchRow.addView(btnMic, LinearLayout.LayoutParams(dp(56), dp(56)))
        etSearch.hint = "Penelusuran"
        etSearch.setSingleLine(true)
        etSearch.textSize = 18f
        etSearch.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        etSearch.inputType = InputType.TYPE_CLASS_TEXT
        etSearch.minHeight = dp(54)
        etSearch.setPadding(dp(18), dp(8), dp(18), dp(8))
        val elp = LinearLayout.LayoutParams(0, wrap, 1f)
        elp.marginStart = dp(8)
        searchRow.addView(etSearch, elp)
        pill(btnSearch, "Cari")
        btnSearch.minHeight = dp(54)
        val slp = LinearLayout.LayoutParams(wrap, wrap)
        slp.marginStart = dp(8)
        searchRow.addView(btnSearch, slp)
        browse.addView(searchRow, LinearLayout.LayoutParams(match, wrap))

        // header lokal
        localRow.orientation = LinearLayout.HORIZONTAL
        localRow.gravity = Gravity.CENTER_VERTICAL
        localRow.visibility = View.GONE
        pill(btnPick, "Pilih File")
        pill(btnScan, "Pindai Memori/USB")
        for (b in listOf(btnPick, btnScan)) {
            val lp = LinearLayout.LayoutParams(wrap, wrap)
            lp.marginEnd = dp(8)
            localRow.addView(b, lp)
        }
        browse.addView(localRow, LinearLayout.LayoutParams(match, wrap))

        // header TV
        tvRowScroll.isHorizontalScrollBarEnabled = false
        tvRowScroll.visibility = View.GONE
        tvRow.orientation = LinearLayout.HORIZONTAL
        tvRowScroll.addView(tvRow, FrameLayout.LayoutParams(wrap, wrap))
        browse.addView(tvRowScroll, LinearLayout.LayoutParams(match, wrap))

        tvBrowseTitle.tag = "title"
        tvBrowseTitle.textSize = 16f
        tvBrowseTitle.setTypeface(null, Typeface.BOLD)
        tvBrowseTitle.setPadding(dp(4), dp(12), dp(4), dp(6))
        browse.addView(tvBrowseTitle, LinearLayout.LayoutParams(match, wrap))

        rv.layoutManager = GridLayoutManager(ctx, 3)
        rv.adapter = adapter
        rv.clipToPadding = false
        rv.itemAnimator = null
        browse.addView(rv, LinearLayout.LayoutParams(match, 0, 1f))

        adapter.leftTargetId = R.id.tab_stream
        stripAdapter.leftTargetId = View.NO_ID
        stripAdapter.upTargetId = btnPlay.id
        stripAdapter.spanCount = 100000

        // jalur fokus remote (atas-bawah-kiri-kanan) pada header
        btnMic.nextFocusRightId = etSearch.id
        btnMic.nextFocusLeftId = R.id.tab_stream
        btnMic.nextFocusDownId = rv.id
        etSearch.nextFocusLeftId = btnMic.id
        etSearch.nextFocusRightId = btnSearch.id
        etSearch.nextFocusDownId = rv.id
        btnSearch.nextFocusLeftId = etSearch.id
        btnSearch.nextFocusDownId = rv.id
        btnPick.nextFocusRightId = btnScan.id
        btnPick.nextFocusLeftId = R.id.tab_stream
        btnPick.nextFocusDownId = rv.id
        btnScan.nextFocusLeftId = btnPick.id
        btnScan.nextFocusDownId = rv.id

        // ======================= OSD di atas video =======================
        osd.orientation = LinearLayout.VERTICAL
        osd.tag = "osd"
        osd.visibility = View.GONE

        val top = LinearLayout(ctx)
        top.orientation = LinearLayout.VERTICAL
        top.setPadding(dp(28), dp(22), dp(28), dp(44))
        top.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xB3000000.toInt(), 0x00000000)
        )
        osdTitle.tag = "keep"
        osdTitle.setTextColor(Color.WHITE)
        osdTitle.textSize = 22f
        osdTitle.setTypeface(null, Typeface.BOLD)
        osdTitle.maxLines = 2
        osdTitle.ellipsize = TextUtils.TruncateAt.END
        osdTitle.setShadowLayer(8f, 0f, 2f, Color.BLACK)
        osdMeta.tag = "keep"
        osdMeta.setTextColor(0xFFE0E0E0.toInt())
        osdMeta.textSize = 14f
        osdMeta.maxLines = 1
        osdMeta.ellipsize = TextUtils.TruncateAt.END
        osdMeta.setShadowLayer(6f, 0f, 1f, Color.BLACK)
        top.addView(osdTitle, LinearLayout.LayoutParams(match, wrap))
        top.addView(osdMeta, LinearLayout.LayoutParams(match, wrap))
        osd.addView(top, LinearLayout.LayoutParams(match, wrap))

        osd.addView(View(ctx), LinearLayout.LayoutParams(match, 0, 1f))

        val bottom = LinearLayout(ctx)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.setPadding(dp(28), dp(44), dp(28), dp(14))
        bottom.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x00000000, 0xE6000000.toInt())
        )

        // waktu kiri - bar seek - waktu kanan
        seekRow.orientation = LinearLayout.HORIZONTAL
        seekRow.gravity = Gravity.CENTER_VERTICAL
        for (tv in listOf(osdTimeLeft, osdTimeRight)) {
            tv.tag = "keep"
            tv.setTextColor(Color.WHITE)
            tv.textSize = 13f
            tv.text = "0:00"
        }
        osdSeek.max = 1000
        osdSeek.keyProgressIncrement = 10
        osdSeek.isFocusable = true
        osdSeek.setPadding(dp(14), dp(10), dp(14), dp(10))
        seekRow.addView(osdTimeLeft, LinearLayout.LayoutParams(wrap, wrap))
        seekRow.addView(osdSeek, LinearLayout.LayoutParams(0, wrap, 1f))
        seekRow.addView(osdTimeRight, LinearLayout.LayoutParams(wrap, wrap))
        bottom.addView(seekRow, LinearLayout.LayoutParams(match, wrap))

        // baris tombol: kiri (channel, deskripsi, video lain, daftar) | tengah (prev, play, next) | kanan
        val hsv = HorizontalScrollView(ctx)
        hsv.isHorizontalScrollBarEnabled = false
        hsv.isFillViewport = true
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL

        val left = LinearLayout(ctx)
        left.orientation = LinearLayout.HORIZONTAL
        left.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        pill(btnChannel, "")
        pill(btnDesc, "Deskripsi")
        pill(btnMore, "Video lain")
        pill(btnResults, "Daftar")
        btnChannel.visibility = View.GONE
        for (b in listOf(btnChannel, btnDesc, btnMore, btnResults)) {
            val lp = LinearLayout.LayoutParams(wrap, wrap)
            lp.marginEnd = dp(6)
            left.addView(b, lp)
        }

        val center = LinearLayout(ctx)
        center.orientation = LinearLayout.HORIZONTAL
        center.gravity = Gravity.CENTER
        btnPrev.kind = IconKind.PREV
        btnPrev.onVideo = true
        btnPlay.kind = IconKind.PAUSE
        btnPlay.onVideo = true
        btnPlay.filled = true
        btnNext.kind = IconKind.NEXT
        btnNext.onVideo = true
        val c1 = LinearLayout.LayoutParams(dp(58), dp(58))
        c1.setMargins(dp(8), 0, dp(8), 0)
        val c2 = LinearLayout.LayoutParams(dp(72), dp(72))
        c2.setMargins(dp(8), 0, dp(8), 0)
        val c3 = LinearLayout.LayoutParams(dp(58), dp(58))
        c3.setMargins(dp(8), 0, dp(8), 0)
        center.addView(btnPrev, c1)
        center.addView(btnPlay, c2)
        center.addView(btnNext, c3)

        val right = LinearLayout(ctx)
        right.orientation = LinearLayout.HORIZONTAL
        right.gravity = Gravity.CENTER_VERTICAL or Gravity.END
        pill(btnAutoplay, "Autoplay: ON")
        pill(btnQuality, "1080p")
        pill(btnSettings, "Pengaturan")
        for (b in listOf(btnAutoplay, btnQuality, btnSettings)) {
            val lp = LinearLayout.LayoutParams(wrap, wrap)
            lp.marginStart = dp(6)
            right.addView(b, lp)
        }

        row.addView(left, LinearLayout.LayoutParams(0, wrap, 1f))
        row.addView(center, LinearLayout.LayoutParams(wrap, wrap))
        row.addView(right, LinearLayout.LayoutParams(0, wrap, 1f))
        hsv.addView(row, FrameLayout.LayoutParams(match, wrap))
        bottom.addView(hsv, LinearLayout.LayoutParams(match, wrap))

        strip.layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
        strip.adapter = stripAdapter
        strip.itemAnimator = null
        strip.visibility = View.GONE
        val stlp = LinearLayout.LayoutParams(match, wrap)
        stlp.topMargin = dp(8)
        bottom.addView(strip, stlp)

        osd.addView(bottom, LinearLayout.LayoutParams(match, wrap))

        osdSeek.nextFocusDownId = btnPlay.id
        btnPlay.nextFocusUpId = osdSeek.id
    }

    /** Memilih baris header yang tampil di layar telusur. */
    fun setHeader(kind: HeaderKind) {
        searchRow.visibility = if (kind == HeaderKind.SEARCH) View.VISIBLE else View.GONE
        localRow.visibility = if (kind == HeaderKind.LOCAL) View.VISIBLE else View.GONE
        tvRowScroll.visibility = if (kind == HeaderKind.TV) View.VISIBLE else View.GONE
        adapter.upTargetId = when (kind) {
            HeaderKind.SEARCH -> etSearch.id
            HeaderKind.LOCAL -> btnPick.id
            HeaderKind.TV -> tvButtons.firstOrNull()?.id ?: View.NO_ID
        }
    }

    /** Tombol pilihan siaran TV (negara + tuner). */
    fun setTvOptions(labels: List<String>, onClick: (Int) -> Unit) {
        tvRow.removeAllViews()
        tvButtons.clear()
        for ((i, label) in labels.withIndex()) {
            val b = Button(ctx)
            b.id = View.generateViewId()
            pill(b, label)
            b.setOnClickListener { onClick(i) }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = dp(8)
            tvRow.addView(b, lp)
            tvButtons.add(b)
        }
        for ((i, b) in tvButtons.withIndex()) {
            b.nextFocusDownId = rv.id
            if (i == 0) b.nextFocusLeftId = R.id.tab_stream else b.nextFocusLeftId = tvButtons[i - 1].id
            if (i < tvButtons.size - 1) b.nextFocusRightId = tvButtons[i + 1].id
        }
    }

    /** Menampilkan daftar kartu pada layar telusur. */
    fun showItems(list: List<StreamItem>, mode: CardMode, title: String, span: Int) {
        adapter.spanCount = if (mode == CardMode.LIST) 1 else span
        adapter.submit(list, mode)
        rv.layoutManager = if (mode == CardMode.LIST) LinearLayoutManager(ctx) else GridLayoutManager(ctx, span)
        tvBrowseTitle.text = title
    }

    /** Daftar "video lain / berikutnya" pada OSD. */
    fun showStrip(list: List<StreamItem>) {
        stripAdapter.submit(list, CardMode.STRIP)
    }

    fun refreshAdapters() {
        adapter.notifyDataSetChanged()
        stripAdapter.notifyDataSetChanged()
    }
}
