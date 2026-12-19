package com.dbd.cinehome

import android.content.Context
import android.util.Log
import java.io.File
import java.security.MessageDigest

/**
 * Persistent backdrop cache in app-private storage (`files/backdrops`). Keeps the JPEG bytes
 * received from Jellyfin per item, keyed by item id plus a hash of the image URL with the
 * access token stripped: a changed image (new tag) gets a new file, an old one is never
 * mistaken for it, and no credential ever appears in a file name or on disk in clear text.
 *
 * Independent of the server's HTTP cache headers, so the art is there after a reboot and when
 * the server is unreachable. All functions are blocking; call them from a background thread.
 */
object BackdropStore {

    private const val DIR = "backdrops"
    private const val TAG = "CineHome"
    /** Upper bound for the directory; the current 12 row items normally use well under half. */
    private const val MAX_BYTES = 30L * 1024 * 1024
    private const val HASH_LEN = 12

    private fun dir(context: Context) = File(context.filesDir, DIR)

    private fun safeId(itemId: String): String = itemId.replace(Regex("[^A-Za-z0-9]"), "_")

    /** Short hash of the URL without `api_key`, so a changed image URL maps to a new file. */
    private fun key(url: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(JellyfinCache.stripToken(url).toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(HASH_LEN)

    private fun file(context: Context, itemId: String, url: String): File =
        File(dir(context), "${safeId(itemId)}-${key(url)}.jpg")

    /** Returns the stored backdrop bytes for this item/url, or null when there is none. */
    fun read(context: Context, itemId: String, url: String): ByteArray? = runCatching {
        val f = file(context, itemId, url)
        if (f.isFile) f.readBytes().takeIf { it.isNotEmpty() } else null
    }.getOrNull()

    /** Writes the bytes atomically (temp file + rename). Returns true when the file is in place. */
    fun write(context: Context, itemId: String, url: String, bytes: ByteArray): Boolean = runCatching {
        val f = file(context, itemId, url)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(bytes)
        if (tmp.renameTo(f)) {
            true
        } else {
            f.delete()
            tmp.renameTo(f)
        }
    }.getOrDefault(false)

    fun delete(context: Context, itemId: String, url: String) {
        runCatching { file(context, itemId, url).delete() }
    }

    /**
     * Drops files that do not belong to the current row items, deletes leftover temp files and
     * caps the directory at [MAX_BYTES] (oldest first). Only call after a successful live
     * refresh — never on a failure or offline start, where the stored art is all we have.
     */
    fun prune(context: Context, keepIds: Set<String>) {
        runCatching {
            val d = dir(context)
            val files = d.listFiles()?.filter { it.isFile } ?: return
            val keepPrefixes = keepIds.map { safeId(it) + "-" }
            var removed = 0
            var freed = 0L
            val remaining = ArrayList<File>()
            for (f in files) {
                val name = f.name
                if (name.endsWith(".tmp")) {
                    if (f.delete()) removed++
                    continue
                }
                if (keepPrefixes.none { name.startsWith(it) }) {
                    val len = f.length()
                    if (f.delete()) {
                        removed++
                        freed += len
                    }
                } else {
                    remaining.add(f)
                }
            }
            var total = remaining.sumOf { it.length() }
            if (total > MAX_BYTES) {
                for (f in remaining.sortedBy { it.lastModified() }) {
                    if (total <= MAX_BYTES) break
                    val len = f.length()
                    if (f.delete()) {
                        total -= len
                        removed++
                        freed += len
                    }
                }
            }
            if (removed > 0) {
                Log.d(TAG, "backdrop disk prune: removed $removed files, freed ${freed / 1024} KB, kept ${keepIds.size} items")
            }
        }
    }

    /** Removes the whole store (sign-out / server change). */
    fun clear(context: Context) {
        runCatching { dir(context).deleteRecursively() }
    }
}
