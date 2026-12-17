package com.dbd.cinehome

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.UUID

/**
 * Server address, access token and user id. The token is encrypted with an Android Keystore key,
 * so a backup or a file dump does not hand it over. If the keystore is unusable on some firmware
 * the app falls back to private SharedPreferences rather than refusing to start.
 */
class Prefs(context: Context) {

    private val sp: SharedPreferences = try {
        val key = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "cinehome_secure",
            key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (t: Throwable) {
        context.getSharedPreferences("cinehome_plain", Context.MODE_PRIVATE)
    }

    var serverUrl: String?
        get() = sp.getString("server_url", null)
        set(v) { sp.edit().putString("server_url", v).apply() }

    var token: String?
        get() = sp.getString("token", null)
        set(v) { sp.edit().putString("token", v).apply() }

    var userId: String?
        get() = sp.getString("user_id", null)
        set(v) { sp.edit().putString("user_id", v).apply() }

    var userName: String?
        get() = sp.getString("user_name", null)
        set(v) { sp.edit().putString("user_name", v).apply() }

    val deviceId: String
        get() {
            var d = sp.getString("device_id", null)
            if (d == null) {
                d = UUID.randomUUID().toString()
                sp.edit().putString("device_id", d).apply()
            }
            return d
        }

    fun signedIn(): Boolean =
        !serverUrl.isNullOrBlank() && !token.isNullOrBlank() && !userId.isNullOrBlank()

    fun signOut() {
        sp.edit().remove("server_url").remove("token").remove("user_id").remove("user_name").apply()
    }
}
