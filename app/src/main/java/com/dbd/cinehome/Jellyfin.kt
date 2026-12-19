package com.dbd.cinehome

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class MediaItem(
    val id: String,
    val title: String,
    val subtitle: String?,
    val year: Int?,
    val runtimeMs: Long?,
    val positionMs: Long?,
    val progress: Float?,
    val overview: String?,
    val genres: List<String>,
    val rating: Double?,
    val officialRating: String?,
    val posterUrl: String?,
    val cardUrl: String?,
    val backdropUrl: String?,
    val type: String,
)

data class AuthResult(val token: String, val userId: String, val userName: String)

data class QuickConnect(val secret: String, val code: String)

/**
 * The only network code in the app: three Jellyfin reads plus sign-in. No analytics, no
 * crash reporting, no other host. Images are fetched from the same server by ImageCache.
 */
class JellyfinClient(
    private val baseUrl: String,
    private val token: String?,
    private val deviceId: String,
) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun authHeader(): String = buildString {
        append("MediaBrowser Client=\"CineHome\", Device=\"Android TV\", DeviceId=\"")
        append(deviceId)
        append("\", Version=\"1.0\"")
        if (!token.isNullOrBlank()) append(", Token=\"").append(token).append("\"")
    }

    private fun url(path: String): String = baseUrl.trimEnd('/') + path

    suspend fun authenticate(username: String, password: String): AuthResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("Username", username).put("Pw", password).toString()
        val req = Request.Builder()
            .url(url("/Users/AuthenticateByName"))
            .addHeader("Authorization", authHeader())
            .post(body.toRequestBody(jsonType))
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            parseAuth(JSONObject(resp.body!!.string()), username)
        }
    }

    /** True when the server has Quick Connect enabled (Dashboard → General). */
    suspend fun quickConnectEnabled(): Boolean = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url("/QuickConnect/Enabled"))
            .addHeader("Authorization", authHeader())
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            resp.body!!.string().trim().toBoolean()
        }
    }

    suspend fun quickConnectInitiate(): QuickConnect = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url("/QuickConnect/Initiate"))
            .addHeader("Authorization", authHeader())
            .post("".toRequestBody(jsonType))
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val o = JSONObject(resp.body!!.string())
            QuickConnect(o.getString("Secret"), o.getString("Code"))
        }
    }

    /** Polled until the user approves the code on the server. */
    suspend fun quickConnectPoll(secret: String): Boolean = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url("/QuickConnect/Connect?secret=$secret"))
            .addHeader("Authorization", authHeader())
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            JSONObject(resp.body!!.string()).optBoolean("Authenticated", false)
        }
    }

    suspend fun authenticateWithQuickConnect(secret: String): AuthResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("Secret", secret).toString()
        val req = Request.Builder()
            .url(url("/Users/AuthenticateWithQuickConnect"))
            .addHeader("Authorization", authHeader())
            .post(body.toRequestBody(jsonType))
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            parseAuth(JSONObject(resp.body!!.string()), "")
        }
    }

    private fun parseAuth(o: JSONObject, fallbackName: String): AuthResult {
        val user = o.getJSONObject("User")
        return AuthResult(
            token = o.getString("AccessToken"),
            userId = user.getString("Id"),
            userName = user.optString("Name", fallbackName),
        )
    }

    private suspend fun items(path: String): JSONArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(path)).addHeader("Authorization", authHeader()).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            JSONObject(resp.body!!.string()).getJSONArray("Items")
        }
    }

    suspend fun continueWatching(userId: String): List<MediaItem> = parse(
        items("/Users/$userId/Items/Resume?Limit=24&MediaTypes=Video&$FIELDS&$IMAGES&SortBy=DatePlayed&SortOrder=Descending"),
    )

    suspend fun nextUp(userId: String): List<MediaItem> =
        parse(items("/Shows/NextUp?UserId=$userId&Limit=24&$FIELDS&$IMAGES"))

    suspend fun recentlyAdded(userId: String): List<MediaItem> = parse(
        items("/Users/$userId/Items?SortBy=DateCreated&SortOrder=Descending&IncludeItemTypes=Movie,Series&Recursive=true&Limit=10&$FIELDS&$IMAGES"),
    )

    private fun parse(arr: JSONArray): List<MediaItem> {
        val out = ArrayList<MediaItem>(arr.length())
        for (i in 0 until arr.length()) out.add(parseItem(arr.getJSONObject(i)))
        return out
    }

    private fun parseItem(o: JSONObject): MediaItem {
        val id = o.getString("Id")
        val type = o.optString("Type")
        val tags = o.optJSONObject("ImageTags")
        val backdropTags = o.optJSONArray("BackdropImageTags")
        val hasPrimary = tags?.has("Primary") == true
        val hasThumb = tags?.has("Thumb") == true
        val hasBackdrop = (backdropTags?.length() ?: 0) > 0
        val backdropTag = if (hasBackdrop) backdropTags!!.optString(0).takeIf { it.isNotBlank() } else null
        // Episodes/seasons have no own backdrop; Jellyfin points to the series (or ancestor) that does.
        val parentBackdropId = o.optStringOrNull("ParentBackdropItemId")
        val parentBackdropTags = o.optJSONArray("ParentBackdropImageTags")
        val parentBackdropTag = parentBackdropTags?.optString(0)?.takeIf { it.isNotBlank() }
        val seriesId = o.optStringOrNull("SeriesId")

        val ud = o.optJSONObject("UserData")
        val posTicks = ud?.optLong("PlaybackPositionTicks", 0L) ?: 0L
        val runTicks = o.optLong("RunTimeTicks", 0L)
        val pct = ud?.optDouble("PlayedPercentage", -1.0) ?: -1.0
        val progress = when {
            pct > 0 -> (pct / 100.0).toFloat().coerceIn(0f, 1f)
            runTicks > 0 && posTicks > 0 -> (posTicks.toDouble() / runTicks).toFloat().coerceIn(0f, 1f)
            else -> null
        }

        val season = o.optInt("ParentIndexNumber", -1)
        val episode = o.optInt("IndexNumber", -1)
        val series = o.optStringOrNull("SeriesName")
        val subtitle = when {
            type == "Episode" && season > 0 && episode > 0 ->
                "S$season · E$episode" + (series?.let { "  ·  $it" } ?: "")
            series != null -> series
            else -> null
        }

        val genres = mutableListOf<String>()
        o.optJSONArray("Genres")?.let { for (i in 0 until it.length()) genres.add(it.getString(i)) }

        return MediaItem(
            id = id,
            title = o.optString("Name"),
            subtitle = subtitle,
            year = o.optInt("ProductionYear", 0).takeIf { it > 0 },
            runtimeMs = (runTicks / 10_000L).takeIf { it > 0 },
            positionMs = (posTicks / 10_000L).takeIf { it > 0 },
            progress = progress,
            overview = o.optStringOrNull("Overview"),
            genres = genres,
            rating = o.optDouble("CommunityRating", 0.0).takeIf { it > 0.0 },
            officialRating = o.optStringOrNull("OfficialRating"),
            posterUrl = if (hasPrimary) image(id, "Primary", null, 400, 600) else null,
            cardUrl = when {
                hasThumb -> image(id, "Thumb", null, 640, 360)
                hasBackdrop -> image(id, "Backdrop", 0, 640, 360, backdropTag)
                parentBackdropId != null -> image(parentBackdropId, "Backdrop", 0, 640, 360, parentBackdropTag)
                seriesId != null -> image(seriesId, "Backdrop", 0, 640, 360)
                hasPrimary -> image(id, "Primary", null, 400, 600)
                else -> null
            },
            // Own Backdrop -> ancestor/series Backdrop (episodes/seasons) -> landscape Thumb -> Primary only as last resort.
            backdropUrl = when {
                hasBackdrop -> image(id, "Backdrop", 0, 1920, 1080, backdropTag)
                parentBackdropId != null -> image(parentBackdropId, "Backdrop", 0, 1920, 1080, parentBackdropTag)
                seriesId != null -> image(seriesId, "Backdrop", 0, 1920, 1080)
                hasThumb -> image(id, "Thumb", null, 1920, 1080)
                hasPrimary -> image(id, "Primary", null, 1920, 1080)
                else -> null
            },
            type = type,
        )
    }

    fun image(itemId: String, type: String, index: Int?, maxW: Int, maxH: Int, tag: String? = null): String {
        val path = "/Items/$itemId/Images/$type" + (index?.let { "/$it" } ?: "")
        val q = StringBuilder("?maxWidth=$maxW&maxHeight=$maxH&quality=85")
        if (!tag.isNullOrBlank()) q.append("&tag=").append(tag)
        if (!token.isNullOrBlank()) q.append("&api_key=").append(token)
        return url(path) + q
    }

    companion object {
        private const val FIELDS =
            "Fields=PrimaryImageAspectRatio,Overview,ProductionYear,RunTimeTicks,SeriesInfo,Genres,CommunityRating,OfficialRating,UserData,ParentId"
        private const val IMAGES = "ImageTypeLimit=2&EnableImageTypes=Primary,Backdrop,Thumb"
    }
}
