package com.dbd.cinehome

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File

data class AppConfig(
    val jellyfinUrl: String?,
    val dock: List<String>,
    val hiddenApps: Set<String>,
    val keys: Map<Int, String>,
    val playerPackage: String?,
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
 *     "dock": ["org.example.player", "com.example.tv"],
 *     "hidden_apps": ["com.example.unwanted"]
 *   }
 */
object ConfigLoader {

    /** Empty means: build the dock from the installed TV apps (recent use first, when allowed). */
    val defaultDock: List<String> = emptyList()

    /**
     * Remote buttons the launcher takes over, by Android keycode name. Actions: row_up, row_down,
     * settings (CineHome menu), tv_settings, player (open the Jellyfin player app), none, or
     * app:<package>.
     */
    val defaultKeys: Map<Int, String> = mapOf(
        android.view.KeyEvent.KEYCODE_CHANNEL_UP to "row_up",
        android.view.KeyEvent.KEYCODE_CHANNEL_DOWN to "row_down",
        android.view.KeyEvent.KEYCODE_BOOKMARK to "settings",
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
            hiddenApps = emptySet(),
            keys = defaultKeys,
            playerPackage = null,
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
                hiddenApps = o.stringList("hidden_apps").toSet(),
                keys = keys,
                playerPackage = o.optStringOrNull("player"),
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
