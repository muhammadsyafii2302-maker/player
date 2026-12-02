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

/** Kartu video: grid (hasil pencarian), list (saran saat mengetik), strip (berikutnya). */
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
        thumb.scaleType = ImageView.ScaleType.CENTER_CROP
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
        if (item.thumb.isEmpty()) h.thumb.setImageDrawable(null)
        else h.thumb.load(item.thumb) { crossfade(true) }
        h.root.background = visual.controlDrawable()
    }
}

/**
 * Layar Stream bergaya YouTube TV:
 *  - [browse]: kolom pencarian (dengan mic), saran dengan thumbnail saat mengetik, grid hasil / riwayat.
 *  - [osd]: kontrol di atas video layar penuh (judul, daftar "berikutnya", seek, prev/play/next, autoplay, kualitas).
 */
class StreamScreen(
    private val ctx: Context,
    private val visual: ThemeAndVisualManager,
    onResultClick: (Int) -> Unit,
    onStripClick: (Int) -> Unit
) {
    val browse = LinearLayout(ctx)
    val etSearch = EditText(ctx)
    val btnSearch = Button(ctx)
    val btnMic = Button(ctx)
    val tvBrowseTitle = TextView(ctx)
    val rv = RecyclerView(ctx)

    val osd = LinearLayout(ctx)
    val osdTitle = TextView(ctx)
    val osdSeek = SeekBar(ctx)
    val osdTime = TextView(ctx)
    val strip = RecyclerView(ctx)
    val btnPrev = Button(ctx)
    val btnPlay = Button(ctx)
    val btnNext = Button(ctx)
    val btnAutoplay = Button(ctx)
    val btnQuality = Button(ctx)
    val btnResults = Button(ctx)

    val adapter = VideoAdapter(visual, onResultClick)
    val stripAdapter = VideoAdapter(visual, onStripClick)
    var stripAllowed = true

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    init {
        build()
    }

    private fun build() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        // ---------------- layar telusur ----------------
        browse.orientation = LinearLayout.VERTICAL
        browse.tag = "browse"
        browse.isClickable = true
        browse.setPadding(dp(14), dp(10), dp(14), dp(6))
        browse.visibility = View.GONE

        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL

        etSearch.hint = "Telusuri YouTube"
        etSearch.setSingleLine(true)
        etSearch.textSize = 18f
        etSearch.imeOptions = EditorInfo.IME_ACTION_SEARCH
        etSearch.inputType = InputType.TYPE_CLASS_TEXT
        etSearch.minHeight = dp(54)
        etSearch.setPadding(dp(14), dp(8), dp(14), dp(8))
        row.addView(etSearch, LinearLayout.LayoutParams(0, wrap, 1f))

        for ((b, label) in listOf(btnSearch to "Cari", btnMic to "MIC")) {
            b.text = label
            b.isAllCaps = false
            b.textSize = 16f
            b.minHeight = dp(54)
            b.minWidth = dp(84)
            b.isFocusable = true
            val lp = LinearLayout.LayoutParams(wrap, wrap)
            lp.marginStart = dp(8)
            row.addView(b, lp)
        }
        browse.addView(row, LinearLayout.LayoutParams(match, wrap))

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

        // ---------------- OSD di atas video ----------------
        osd.orientation = LinearLayout.VERTICAL
        osd.tag = "osd"
        osd.setPadding(dp(16), dp(36), dp(16), dp(12))
        osd.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x00000000, 0xE6000000.toInt())
        )
        osd.visibility = View.GONE

        osdTitle.tag = "keep"
        osdTitle.setTextColor(Color.WHITE)
        osdTitle.textSize = 18f
        osdTitle.setTypeface(null, Typeface.BOLD)
        osdTitle.maxLines = 1
        osdTitle.ellipsize = TextUtils.TruncateAt.END
        osd.addView(osdTitle, LinearLayout.LayoutParams(match, wrap))

        strip.layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
        strip.adapter = stripAdapter
        strip.itemAnimator = null
        strip.visibility = View.GONE
        val slp = LinearLayout.LayoutParams(match, wrap)
        slp.topMargin = dp(6)
        osd.addView(strip, slp)

        val seekRow = LinearLayout(ctx)
        seekRow.orientation = LinearLayout.HORIZONTAL
        seekRow.gravity = Gravity.CENTER_VERTICAL
        osdSeek.max = 1000
        osdSeek.keyProgressIncrement = 10
        osdSeek.isFocusable = true
        osdSeek.setPadding(dp(16), dp(10), dp(16), dp(10))
        seekRow.addView(osdSeek, LinearLayout.LayoutParams(0, wrap, 1f))
        osdTime.tag = "keep"
        osdTime.setTextColor(Color.WHITE)
        osdTime.textSize = 12f
        osdTime.text = "00:00 / 00:00"
        seekRow.addView(osdTime, LinearLayout.LayoutParams(wrap, wrap))
        osd.addView(seekRow, LinearLayout.LayoutParams(match, wrap))

        val hsv = HorizontalScrollView(ctx)
        hsv.isHorizontalScrollBarEnabled = false
        val btnRow = LinearLayout(ctx)
        btnRow.orientation = LinearLayout.HORIZONTAL
        val labels = listOf(
            btnPrev to "Sebelumnya",
            btnPlay to "Pause",
            btnNext to "Berikutnya",
            btnAutoplay to "Autoplay: ON",
            btnQuality to "1080p",
            btnResults to "Hasil"
        )
        for ((b, label) in labels) {
            b.text = label
            b.isAllCaps = false
            b.textSize = 14f
            b.minHeight = dp(48)
            b.minWidth = dp(100)
            b.isFocusable = true
            val lp = LinearLayout.LayoutParams(wrap, wrap)
            lp.marginEnd = dp(6)
            btnRow.addView(b, lp)
        }
        hsv.addView(btnRow)
        osd.addView(hsv, LinearLayout.LayoutParams(match, wrap))
    }

    /** Menampilkan daftar video pada layar telusur. */
    fun showItems(list: List<StreamItem>, mode: CardMode, title: String, span: Int) {
        adapter.submit(list, mode)
        rv.layoutManager = if (mode == CardMode.LIST) LinearLayoutManager(ctx) else GridLayoutManager(ctx, span)
        tvBrowseTitle.text = title
    }

    /** Daftar "berikutnya" di OSD (hanya di layar lebar). */
    fun showStrip(list: List<StreamItem>) {
        stripAdapter.submit(list, CardMode.STRIP)
        strip.visibility = if (list.isNotEmpty() && stripAllowed) View.VISIBLE else View.GONE
    }

    fun refreshAdapters() {
        adapter.notifyDataSetChanged()
        stripAdapter.notifyDataSetChanged()
    }
}
