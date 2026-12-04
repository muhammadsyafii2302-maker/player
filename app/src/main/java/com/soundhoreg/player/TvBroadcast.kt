package com.soundhoreg.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.media.tv.TvView
import java.net.HttpURLConnection
import java.net.URL

/** Siaran TV internasional lewat internet (daftar IPTV publik per negara, format M3U/HLS). */
object TvBroadcast {
    val countries = listOf(
        "Indonesia" to "id",
        "Jepang" to "jp",
        "China" to "cn",
        "Amerika" to "us",
        "Korea" to "kr"
    )

    private val logoRegex = Regex("tvg-logo=\"([^\"]*)\"")
    private val groupRegex = Regex("group-title=\"([^\"]*)\"")

    fun fetchChannels(code: String): List<StreamItem> {
        var conn: HttpURLConnection? = null
        try {
            val url = URL("https://iptv-org.github.io/iptv/countries/$code.m3u")
            conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return parseM3u(text)
        } finally {
            conn?.disconnect()
        }
    }

    fun parseM3u(text: String): List<StreamItem> {
        val out = ArrayList<StreamItem>()
        val seen = HashSet<String>()
        var name = ""
        var logo = ""
        var group = ""
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF")) {
                logo = logoRegex.find(line)?.groupValues?.get(1) ?: ""
                group = groupRegex.find(line)?.groupValues?.get(1) ?: ""
                name = line.substringAfterLast(',').trim()
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                if ((line.startsWith("http://") || line.startsWith("https://")) &&
                    name.isNotEmpty() && seen.add(line)
                ) {
                    out.add(
                        StreamItem(
                            url = line,
                            title = name,
                            channel = if (group.isNotEmpty()) group else "TV",
                            thumb = logo,
                            contain = true
                        )
                    )
                }
                name = ""
                logo = ""
                group = ""
            }
        }
        return out
    }
}

/**
 * Tuner TV bawaan perangkat (DVB-T2 / analog) lewat TV Input Framework Android.
 * Audionya diputar oleh sistem TV, jadi tidak melewati DSP aplikasi.
 */
class TunerController(private val activity: Activity) {

    class Channel(val id: Long, val number: String, val name: String, val inputId: String)

    val tvView = TvView(activity)

    private val manager: TvInputManager? =
        activity.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager

    init {
        tvView.isFocusable = false
    }

    fun available(): Boolean =
        manager != null && activity.packageManager.hasSystemFeature("android.software.live_tv")

    private fun tunerInputs(): List<TvInputInfo> = try {
        manager?.tvInputList?.filter { it.type == TvInputInfo.TYPE_TUNER } ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    fun channels(): List<Channel> {
        val list = ArrayList<Channel>()
        for (input in tunerInputs()) {
            try {
                activity.contentResolver.query(
                    TvContract.buildChannelsUriForInput(input.id),
                    arrayOf(
                        TvContract.Channels._ID,
                        TvContract.Channels.COLUMN_DISPLAY_NUMBER,
                        TvContract.Channels.COLUMN_DISPLAY_NAME
                    ),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        list.add(Channel(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", input.id))
                    }
                }
            } catch (e: Exception) {
                // izin EPG belum diberikan / input tidak mengizinkan
            }
        }
        return list.sortedBy { it.number.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    fun tune(ch: Channel) {
        tvView.tune(ch.inputId, TvContract.buildChannelUri(ch.id))
    }

    fun setVolume(v: Float) {
        try {
            tvView.setStreamVolume(v)
        } catch (e: Exception) {
        }
    }

    fun stop() {
        try {
            tvView.reset()
        } catch (e: Exception) {
        }
    }

    /** Intent pemindaian saluran milik tiap input tuner (untuk DVB-T2 Indonesia / analog). */
    fun setupIntents(): List<Intent> = tunerInputs().mapNotNull {
        try {
            it.createSetupIntent()
        } catch (e: Exception) {
            null
        }
    }
}
