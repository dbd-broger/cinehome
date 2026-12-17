package com.dbd.cinehome

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File

/** One Moonlight shortcut. uuid + appId are what com.limelight.ShortcutTrampoline expects. */
data class GameEntry(
    val name: String,
    val uuid: String?,
    val appId: String?,
    val host: String?,
    val poster: String?,
)

data class AppConfig(
    val jellyfinUrl: String?,
    val dock: List<String>,
    val games: List<GameEntry>,
    val hiddenApps: Set<String>,
    val keys: Map<Int, String>,
    val backdropBlurDp: Float,
)

/**
 * Optional settings, read from <external files dir>/config.json so they can be edited from a
 * computer without rebuilding. Either push the file:
 *
 *   adb push config.json /sdcard/Android/data/com.dbd.cinehome/files/config.json
 *
 * or send it as a broadcast (base64 avoids shell quoting problems):
 *
 *   adb shell am broadcast -a com.dbd.cinehome.CONFIG --es b64 "$(base64 -w0 config.json)"
 *
 * Shape:
 *   {
 *     "jellyfin": { "url": "http://192.168.1.50:8096" },
 *     "dock": ["com.github.damontecres.wholphin", "com.limelight", "org.smarttube.stable"],
 *     "games": [ { "name": "Steam", "uuid": "<pc uuid>", "appId": "<app id>", "host": "<pc name>" } ],
 *     "hidden_apps": ["com.simplekeyboardtv.ime"]
 *   }
 */
object ConfigLoader {

    val defaultDock = listOf(
        "com.github.damontecres.wholphin",
        "com.limelight",
        "org.smarttube.stable",
        "com.spotify.tv.android",
        "com.android.vending",
    )

    /** What the remote's Netflix button opens once CineHome claims the vendor's intent. */
    const val netflixButtonTarget = "com.github.damontecres.wholphin"

    /** Backdrop blur radius in dp; 0 is completely sharp and costs nothing. */
    const val DEFAULT_BLUR_DP = 0f

    /**
     * Remote buttons the launcher takes over, by Android keycode name. Actions: row_up, row_down,
     * settings (CineHome menu), tv_settings, moonlight, wholphin, none, or app:<package>.
     */
    val defaultKeys: Map<Int, String> = mapOf(
        android.view.KeyEvent.KEYCODE_CHANNEL_UP to "row_up",
        android.view.KeyEvent.KEYCODE_CHANNEL_DOWN to "row_down",
        android.view.KeyEvent.KEYCODE_BOOKMARK to "settings",
        android.view.KeyEvent.KEYCODE_STEM_1 to "app:com.github.damontecres.wholphin",
        android.view.KeyEvent.KEYCODE_TV_INPUT to "tv_settings",
    )

    private const val UI_PREFS = "cinehome_ui"
    private const val KEY_DOCK = "dock_override"

    fun file(context: Context): File = File(context.getExternalFilesDir(null), "config.json")

    fun load(context: Context): AppConfig {
        val text = runCatching { file(context).takeIf { it.exists() }?.readText() }.getOrNull()
        val base = parse(text) ?: AppConfig(
            jellyfinUrl = null,
            dock = defaultDock,
            games = emptyList(),
            hiddenApps = setOf("com.simplekeyboardtv.ime"),
            keys = defaultKeys,
            backdropBlurDp = DEFAULT_BLUR_DP,
        )
        val savedDock = loadSavedDock(context)
        return if (savedDock != null) base.copy(dock = savedDock) else base
    }

    private fun loadSavedDock(context: Context): List<String>? {
        val sp = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_DOCK, null) ?: return null
        return runCatching {
            val arr = org.json.JSONArray(raw)
            List(arr.length()) { i -> arr.getString(i) }
        }.getOrNull()
    }

    fun clearSavedDock(context: Context) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().remove(KEY_DOCK).apply()
    }

    fun parse(text: String?): AppConfig? {
        if (text.isNullOrBlank()) return null
        return runCatching {
            val o = JSONObject(text)
            val jf = o.optJSONObject("jellyfin")
            val hasDock = o.has("dock") && !o.isNull("dock")
            val dock = o.stringList("dock")
            val games = mutableListOf<GameEntry>()
            o.optJSONArray("games")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val g = arr.getJSONObject(i)
                    games.add(
                        GameEntry(
                            name = g.optString("name", "Game"),
                            uuid = g.optStringOrNull("uuid"),
                            appId = g.optStringOrNull("appId"),
                            host = g.optStringOrNull("host"),
                            poster = g.optStringOrNull("poster"),
                        ),
                    )
                }
            }
            val keys = defaultKeys.toMutableMap()
            o.optJSONObject("keys")?.let { ko ->
                val names = ko.keys()
                while (names.hasNext()) {
                    val name = names.next()
                    val code = name.toIntOrNull()
                        ?: android.view.KeyEvent.keyCodeFromString(name)
                    if (code > 0) keys[code] = ko.getString(name)
                }
            }
            AppConfig(
                jellyfinUrl = jf?.optStringOrNull("url"),
                dock = if (hasDock) dock else defaultDock,
                games = games,
                hiddenApps = o.stringList("hidden_apps").toSet(),
                keys = keys,
                backdropBlurDp = o.optDouble("backdrop_blur_dp", DEFAULT_BLUR_DP.toDouble()).toFloat(),
            )
        }.getOrNull()
    }

    /** Persists the user's dock order in app-private storage (always writable) and mirrors to config.json when possible. */
    fun saveDock(context: Context, dock: List<String>) {
        val arr = org.json.JSONArray()
        for (pkg in dock) arr.put(pkg)
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DOCK, arr.toString())
            .apply()
        runCatching {
            val f = file(context)
            val root = if (f.exists()) runCatching { JSONObject(f.readText()) }.getOrElse { JSONObject() }
            else JSONObject()
            root.put("dock", arr)
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "config.json.tmp")
            tmp.writeText(root.toString(2))
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }

    private fun JSONObject.stringList(key: String): List<String> {
        val arr = optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) out.add(arr.getString(i))
        return out
    }
}

internal fun JSONObject.optStringOrNull(key: String): String? =
    if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null

/** Writes config.json from a broadcast and brings Home back to the front so it reloads. */
class ConfigReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val json = intent.getStringExtra("json")
            ?: intent.getStringExtra("b64")?.let {
                runCatching { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT)) }.getOrNull()
            }
            ?: return
        runCatching {
            ConfigLoader.file(context).writeText(json)
            ConfigLoader.clearSavedDock(context)
        }
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }
}
