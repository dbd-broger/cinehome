package com.dbd.cinehome

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Last successfully loaded Jellyfin rows, kept in app-private storage so the home screen shows
 * Weiterschauen and Zuletzt hinzugefügt immediately at boot (before Tailscale/Wi-Fi is up) and
 * keeps them when the server cannot be reached. The live fetch always replaces them right after.
 *
 * Only metadata is stored. Image URLs are written without the access token and re-signed with the
 * current token on load, so the file never contains a credential. A snapshot is tied to the server
 * address and user id it was fetched for; changing either makes it a miss.
 */
object JellyfinCache {

    private const val FILE = "jellyfin_cache.json"
    private const val VERSION = 2
    private const val TAG = "CineHome"

    data class Snapshot(
        val continueItems: List<MediaItem>,
        val recentItems: List<MediaItem>,
        val savedAt: Long,
    )

    private fun file(context: Context) = File(context.filesDir, FILE)

    /** Returns the stored rows for this server/user, or null when there is none (or it is unreadable). */
    suspend fun load(context: Context, server: String, userId: String, token: String?): Snapshot? =
        withContext(Dispatchers.IO) {
            val text = runCatching { file(context).takeIf { it.exists() }?.readText() }.getOrNull()
                ?: return@withContext null
            val snap = runCatching {
                val o = JSONObject(text)
                if (o.optInt("version", 0) != VERSION) return@runCatching null
                if (o.optString("server") != server.trimEnd('/')) return@runCatching null
                if (o.optString("user") != userId) return@runCatching null
                Snapshot(
                    continueItems = parseItems(o.optJSONArray("continue"), token),
                    recentItems = parseItems(o.optJSONArray("recent"), token),
                    savedAt = o.optLong("savedAt", 0L),
                )
            }.getOrNull()
            if (snap == null) {
                android.util.Log.d(TAG, "cache miss for $userId on ${server.trimEnd('/')}")
            } else {
                android.util.Log.d(
                    TAG,
                    "cache hit: ${snap.continueItems.size} continue, ${snap.recentItems.size} recent " +
                        "rows saved ${(System.currentTimeMillis() - snap.savedAt) / 1000}s ago",
                )
            }
            snap
        }

    /** Writes both rows as one atomic snapshot (temp file + rename). Never throws. */
    suspend fun save(
        context: Context,
        server: String,
        userId: String,
        token: String?,
        continueItems: List<MediaItem>,
        recentItems: List<MediaItem>,
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val o = JSONObject()
                .put("version", VERSION)
                .put("server", server.trimEnd('/'))
                .put("user", userId)
                .put("savedAt", System.currentTimeMillis())
                .put("continue", encodeItems(continueItems))
                .put("recent", encodeItems(recentItems))
            val target = file(context)
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "$FILE.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }.onSuccess {
            android.util.Log.d(TAG, "cache saved: ${continueItems.size} continue, ${recentItems.size} recent rows")
        }.onFailure {
            android.util.Log.w(TAG, "cache save failed", it)
        }
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }

    private fun encodeItems(items: List<MediaItem>): JSONArray {
        val arr = JSONArray()
        for (item in items) arr.put(encodeItem(item))
        return arr
    }

    private fun encodeItem(item: MediaItem): JSONObject {
        val o = JSONObject()
            .put("id", item.id)
            .put("title", item.title)
            .put("type", item.type)
        item.subtitle?.let { o.put("subtitle", it) }
        item.year?.let { o.put("year", it) }
        item.runtimeMs?.let { o.put("runtimeMs", it) }
        item.positionMs?.let { o.put("positionMs", it) }
        item.progress?.let { o.put("progress", it.toDouble()) }
        item.overview?.let { o.put("overview", it) }
        if (item.genres.isNotEmpty()) o.put("genres", JSONArray(item.genres))
        item.rating?.let { o.put("rating", it) }
        item.officialRating?.let { o.put("officialRating", it) }
        item.posterUrl?.let { o.put("posterUrl", stripToken(it)) }
        item.cardUrl?.let { o.put("cardUrl", stripToken(it)) }
        item.backdropUrl?.let { o.put("backdropUrl", stripToken(it)) }
        return o
    }

    private fun parseItems(arr: JSONArray?, token: String?): List<MediaItem> {
        if (arr == null) return emptyList()
        val out = ArrayList<MediaItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            parseItem(o, token)?.let { out.add(it) }
        }
        return out
    }

    private fun parseItem(o: JSONObject, token: String?): MediaItem? {
        val id = o.optString("id")
        if (id.isBlank()) return null
        val genres = ArrayList<String>()
        o.optJSONArray("genres")?.let { g -> for (i in 0 until g.length()) genres.add(g.getString(i)) }
        return MediaItem(
            id = id,
            title = o.optString("title"),
            subtitle = o.optStringOrNull("subtitle"),
            year = o.optInt("year", 0).takeIf { it > 0 },
            runtimeMs = o.optLong("runtimeMs", 0L).takeIf { it > 0 },
            positionMs = o.optLong("positionMs", 0L).takeIf { it > 0 },
            progress = if (o.has("progress") && !o.isNull("progress")) {
                o.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f)
            } else {
                null
            },
            overview = o.optStringOrNull("overview"),
            genres = genres,
            rating = o.optDouble("rating", 0.0).takeIf { it > 0.0 },
            officialRating = o.optStringOrNull("officialRating"),
            posterUrl = signToken(o.optStringOrNull("posterUrl"), token),
            cardUrl = signToken(o.optStringOrNull("cardUrl"), token),
            backdropUrl = signToken(o.optStringOrNull("backdropUrl"), token),
            type = o.optString("type"),
        )
    }

    private val TOKEN_PARAM = Regex("[?&]api_key=[^&]*")

    /** Drops `api_key` from a Jellyfin image URL so the cache file holds no credential. */
    internal fun stripToken(url: String): String = TOKEN_PARAM.replace(url, "")

    /** Re-adds the current token to a stored image URL (the token is hex, so no escaping needed). */
    internal fun signToken(url: String?, token: String?): String? {
        if (url == null || token.isNullOrBlank()) return url
        return url + (if (url.contains('?')) "&" else "?") + "api_key=" + token
    }
}
