package com.soundhoreg.player

import android.app.SearchManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.json.JSONArray
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * ContentProvider saran pencarian (searchable.xml) untuk pencarian global / suara TV.
 * Hasil = riwayat tontonan yang cocok + pencarian cepat YouTube (batas waktu 2,5 detik).
 */
class SearchSuggestionProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? = SearchManager.SUGGEST_MIME_TYPE

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?
    ): Cursor? {
        val q = (selectionArgs?.firstOrNull() ?: uri.lastPathSegment ?: "").trim()
        val cursor = MatrixCursor(
            arrayOf(
                "_id", "suggest_text_1", "suggest_text_2", "suggest_result_card_image",
                "suggest_intent_action", "suggest_intent_data", "suggest_content_type"
            )
        )
        if (q.length < 2) return cursor
        val items = ArrayList<StreamItem>()
        items.addAll(historyMatches(q))
        val ex = Executors.newSingleThreadExecutor()
        val f = ex.submit<List<StreamItem>> { StreamEngine.search(q).take(8) }
        try {
            items.addAll(f.get(2500, TimeUnit.MILLISECONDS))
        } catch (e: Exception) {
            f.cancel(true)
        } finally {
            ex.shutdownNow()
        }
        var n = 0L
        for (s in items.distinctBy { it.url }) {
            val id = YouTubeHelper.extractVideoId(s.url) ?: continue
            cursor.addRow(
                arrayOf<Any?>(
                    n++, s.title, s.channel, s.thumb,
                    Intent.ACTION_VIEW, "soundhoreg://watch/$id", "video/mp4"
                )
            )
        }
        return cursor
    }

    private fun historyMatches(q: String): List<StreamItem> {
        val ctx: Context = context ?: return emptyList()
        val out = ArrayList<StreamItem>()
        try {
            val sp = ctx.getSharedPreferences("soundhoreg_ui", Context.MODE_PRIVATE)
            val arr = JSONArray(sp.getString("stream_hist", "[]"))
            val needle = q.lowercase(Locale.ROOT)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val title = o.optString("title")
                if (title.lowercase(Locale.ROOT).contains(needle)) {
                    out.add(
                        StreamItem(
                            o.getString("url"), title, o.optString("channel"),
                            o.optLong("dur", 0L), o.optLong("views", -1L), o.optString("thumb")
                        )
                    )
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0
}
