package com.youssef.snap

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.util.LruCache
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.concurrent.thread
import kotlin.math.max

enum class VaultType { PHOTO, VIDEO, AUDIO }

data class VaultItem(
    val id: String,
    val type: VaultType,
    val name: String,
    val storedName: String,
    val size: Long,
    val addedAt: Long,
    val durationMs: Long = 0L,
    val mime: String = ""
)

/**
 * Hidden files live in Android/media/<package>/vault, which survives an uninstall.
 * A .nomedia file keeps gallery and music apps from listing them.
 */
object Vault {
    private const val PREFS = "snap_vault"
    private const val FREE_TRIES = 5

    var hasPin by mutableStateOf(false)
        private set
    var unlocked by mutableStateOf(false)
        private set

    /** True while an older vault is being moved to the new location. */
    var migrating by mutableStateOf(false)
        private set

    /** True while a system screen (file picker, delete confirmation) is open, so the vault stays unlocked. */
    @Volatile var suppressLock = false

    val items = mutableStateListOf<VaultItem>()   // newest first

    private lateinit var prefs: SharedPreferences
    private lateinit var app: Context
    private val indexLock = Any()
    private var cachedDir: File? = null

    fun init(context: Context) {
        app = context.applicationContext
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dir = vaultDir(app)

        // older versions kept the PIN in app preferences: copy it next to the files
        if (!pinFile(app).exists()) {
            val s = prefs.getString("salt", null)
            val h = prefs.getString("hash", null)
            if (s != null && h != null) {
                try {
                    writePinRaw(s, h)
                } catch (e: Exception) {
                    // ignore
                }
            }
        }
        hasPin = pinFile(app).exists()

        // older versions kept the files in private storage: move them
        val oldDir = File(app.filesDir, "vault")
        val oldIndex = File(oldDir, "index.json")
        if (oldIndex.exists() && oldDir.absolutePath != dir.absolutePath) {
            migrating = true
            thread(name = "vault-migrate") {
                try {
                    migrate(app, oldDir)
                } catch (e: Exception) {
                    // the old copy stays and the move is tried again next start
                }
                migrating = false
            }
        } else {
            loadIndex(app)
            thread(name = "vault-rescan") { rescan(app) }
        }
    }

    // ---------------------------------------------------------------- PIN

    private fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 60_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun writePinRaw(saltB64: String, hashB64: String) {
        pinFile(app).writeText(JSONObject().put("salt", saltB64).put("hash", hashB64).toString())
    }

    private fun readPin(): Pair<ByteArray, ByteArray>? = try {
        val o = JSONObject(pinFile(app).readText())
        Pair(
            Base64.decode(o.getString("salt"), Base64.NO_WRAP),
            Base64.decode(o.getString("hash"), Base64.NO_WRAP)
        )
    } catch (e: Exception) {
        null
    }

    fun createPin(pin: String) {
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)
        writePinRaw(
            Base64.encodeToString(salt, Base64.NO_WRAP),
            Base64.encodeToString(hashPin(pin, salt), Base64.NO_WRAP)
        )
        prefs.edit().putInt("fails", 0).putLong("lock_until", 0L).apply()
        hasPin = true
        unlocked = true
    }

    /** Seconds the user still has to wait before trying again (0 = can try). */
    fun waitSeconds(): Int {
        val left = prefs.getLong("lock_until", 0L) - System.currentTimeMillis()
        return if (left > 0) ((left + 999) / 1000).toInt() else 0
    }

    /** Tries before a waiting delay starts. */
    fun triesLeft(): Int = (FREE_TRIES - prefs.getInt("fails", 0)).coerceAtLeast(0)

    /** Returns true (and unlocks) if the PIN is right. */
    fun tryUnlock(pin: String): Boolean {
        if (waitSeconds() > 0) return false
        val stored = readPin() ?: return false
        if (MessageDigest.isEqual(hashPin(pin, stored.first), stored.second)) {
            prefs.edit().putInt("fails", 0).putLong("lock_until", 0L).apply()
            unlocked = true
            return true
        }
        val fails = prefs.getInt("fails", 0) + 1
        var until = 0L
        if (fails >= FREE_TRIES) {
            val seconds = minOf(900L, 30L shl (fails - FREE_TRIES).coerceAtMost(5))
            until = System.currentTimeMillis() + seconds * 1000
        }
        prefs.edit().putInt("fails", fails).putLong("lock_until", until).apply()
        return false
    }

    fun lock() {
        unlocked = false
    }

    /** Erases everything in the vault and removes the PIN. */
    fun resetAll(context: Context) {
        synchronized(indexLock) {
            items.clear()
            vaultDir(context).deleteRecursively()
            File(context.filesDir, "vault_thumbs").deleteRecursively()
        }
        cachedDir = null
        prefs.edit().clear().apply()
        hasPin = false
        unlocked = false
    }

    // ---------------------------------------------------------------- storage

    /** Android/media/<package>/vault, or private storage if shared storage is not available. */
    private fun vaultDir(context: Context): File {
        cachedDir?.let { if (it.exists()) return it }
        val media = try {
            context.externalMediaDirs.firstOrNull { it != null }
        } catch (e: Exception) {
            null
        }
        val dir = if (media != null) File(media, "vault") else File(context.filesDir, "vault")
        dir.mkdirs()
        try {
            File(dir, ".nomedia").createNewFile()   // hides everything below from gallery and music apps
        } catch (e: Exception) {
            // ignore
        }
        cachedDir = dir
        return dir
    }

    private fun filesDir(context: Context): File = File(vaultDir(context), "files").apply { mkdirs() }

    fun fileOf(context: Context, item: VaultItem): File = File(filesDir(context), item.storedName)

    /** Thumbnails stay private and are rebuilt when missing. */
    fun thumbFile(context: Context, item: VaultItem): File =
        File(File(context.filesDir, "vault_thumbs").apply { mkdirs() }, item.id + ".jpg")

    private fun indexFile(context: Context): File = File(vaultDir(context), "index.json")

    private fun pinFile(context: Context): File = File(vaultDir(context), "pin.json")

    private fun safeName(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().trimStart('.')
        return cleaned.ifEmpty { "file" }.take(100)
    }

    private fun withExtension(name: String, mime: String): String {
        if (name.contains('.') || mime.isEmpty()) return name
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: return name
        return "$name.$ext"
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) {
            f = File(dir, if (ext.isEmpty()) "$base ($i)" else "$base ($i).$ext")
            i++
        }
        return f
    }

    private fun loadIndex(context: Context) {
        synchronized(indexLock) {
            items.clear()
            try {
                val f = indexFile(context)
                if (f.exists()) {
                    val arr = JSONArray(f.readText())
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        items.add(
                            VaultItem(
                                id = o.getString("id"),
                                type = try { VaultType.valueOf(o.getString("type")) } catch (e: Exception) { VaultType.PHOTO },
                                name = o.optString("name"),
                                storedName = o.getString("file"),
                                size = o.optLong("size"),
                                addedAt = o.optLong("addedAt"),
                                durationMs = o.optLong("duration"),
                                mime = o.optString("mime")
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                // unreadable index: start empty, rescan will pick the files up
            }
        }
    }

    private fun saveIndex(context: Context) {
        synchronized(indexLock) {
            try {
                val arr = JSONArray()
                items.forEach { item ->
                    arr.put(
                        JSONObject().apply {
                            put("id", item.id)
                            put("type", item.type.name)
                            put("name", item.name)
                            put("file", item.storedName)
                            put("size", item.size)
                            put("addedAt", item.addedAt)
                            put("duration", item.durationMs)
                            put("mime", item.mime)
                        }
                    )
                }
                indexFile(context).writeText(arr.toString())
            } catch (e: Exception) {
                // best effort
            }
        }
    }

    /** Adds files that are in the folder but missing from the list (for example after a reinstall). */
    private fun rescan(context: Context) {
        try {
            val known = synchronized(indexLock) { items.map { it.storedName }.toHashSet() }
            val files = filesDir(context).listFiles() ?: return
            var changed = false
            for (f in files) {
                if (!f.isFile || f.name in known || f.name.startsWith(".")) continue
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: continue
                val type = when {
                    mime.startsWith("image/") -> VaultType.PHOTO
                    mime.startsWith("video/") -> VaultType.VIDEO
                    mime.startsWith("audio/") -> VaultType.AUDIO
                    else -> continue
                }
                var duration = 0L
                if (type != VaultType.PHOTO) {
                    try {
                        val r = MediaMetadataRetriever()
                        r.setDataSource(f.absolutePath)
                        duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        r.release()
                    } catch (e: Exception) {
                        // keep 0
                    }
                }
                synchronized(indexLock) {
                    items.add(
                        VaultItem(UUID.randomUUID().toString(), type, f.name, f.name, f.length(), f.lastModified(), duration, mime)
                    )
                }
                changed = true
            }
            if (changed) {
                synchronized(indexLock) {
                    val sorted = items.sortedByDescending { it.addedAt }
                    items.clear()
                    items.addAll(sorted)
                }
                saveIndex(context)
            }
        } catch (e: Exception) {
            // best effort
        }
    }

    /** Moves an older private-storage vault to the new folder, file by file. */
    private fun migrate(context: Context, oldDir: File) {
        loadIndex(context)   // whatever is already in the new place (an interrupted earlier move)
        val oldFiles = File(oldDir, "files")
        val dest = filesDir(context)
        var allMoved = true

        val arr = JSONArray(File(oldDir, "index.json").readText())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.getString("id")
            val old = File(oldFiles, o.getString("file"))

            val already = synchronized(indexLock) { items.any { it.id == id } }
            if (already) {
                old.delete()
                continue
            }
            if (!old.exists()) continue

            val name = o.optString("name").ifEmpty { old.name }
            val target = uniqueFile(dest, withExtension(safeName(name), o.optString("mime")))
            try {
                old.inputStream().use { src -> target.outputStream().use { out -> src.copyTo(out) } }
            } catch (e: Exception) {
                target.delete()
                allMoved = false
                continue
            }
            if (target.length() != old.length()) {
                target.delete()
                allMoved = false
                continue
            }

            val type = try { VaultType.valueOf(o.getString("type")) } catch (e: Exception) { VaultType.PHOTO }
            synchronized(indexLock) {
                items.add(
                    VaultItem(
                        id, type, name, target.name, target.length(),
                        o.optLong("addedAt"), o.optLong("duration"), o.optString("mime")
                    )
                )
            }
            old.delete()
            saveIndex(context)   // after every file, so an interruption loses nothing
        }
        saveIndex(context)
        if (allMoved) oldDir.deleteRecursively()
    }

    // ---------------------------------------------------------------- adding, removing, restoring

    /** Copies one picked file into the vault. Returns null if it could not be read. */
    suspend fun importUri(context: Context, uri: Uri, fallback: VaultType): VaultItem? =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            var name = "file"
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ni >= 0) name = c.getString(ni) ?: name
                }
            }
            val mime = resolver.getType(uri) ?: ""
            val type = when {
                mime.startsWith("image/") -> VaultType.PHOTO
                mime.startsWith("video/") -> VaultType.VIDEO
                mime.startsWith("audio/") -> VaultType.AUDIO
                else -> fallback
            }

            val dest = uniqueFile(filesDir(context), withExtension(safeName(name), mime))
            try {
                val input = resolver.openInputStream(uri) ?: return@withContext null
                input.use { src -> dest.outputStream().use { out -> src.copyTo(out) } }
            } catch (e: Exception) {
                dest.delete()
                return@withContext null
            }

            var duration = 0L
            if (type != VaultType.PHOTO) {
                try {
                    val r = MediaMetadataRetriever()
                    r.setDataSource(dest.absolutePath)
                    duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    r.release()
                } catch (e: Exception) {
                    // keep 0
                }
            }

            val item = VaultItem(
                UUID.randomUUID().toString(), type, name, dest.name,
                dest.length(), System.currentTimeMillis(), duration, mime
            )
            synchronized(indexLock) { items.add(0, item) }
            saveIndex(context)
            item
        }

    /** If a picked document comes from the phone's media library, returns its gallery entry. */
    fun mediaStoreUri(uri: Uri): Uri? {
        if (uri.authority != "com.android.providers.media.documents") return null
        return try {
            val docId = DocumentsContract.getDocumentId(uri)   // for example image:1234
            val kind = docId.substringBefore(':')
            val id = docId.substringAfter(':').toLong()
            val base = when (kind) {
                "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                else -> return null
            }
            ContentUris.withAppendedId(base, id)
        } catch (e: Exception) {
            null
        }
    }

    /** For files that do not come from the media library (a folder, for example). */
    suspend fun tryDeleteDocument(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            false
        }
    }

    fun remove(context: Context, item: VaultItem) {
        fileOf(context, item).delete()
        thumbFile(context, item).delete()
        synchronized(indexLock) { items.removeAll { it.id == item.id } }
        saveIndex(context)
    }

    /** Copies the item back to the gallery / music library and removes it from the vault. */
    suspend fun restore(context: Context, item: VaultItem): Boolean = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val (collection, folder) = when (item.type) {
            VaultType.PHOTO ->
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Pictures/Snap Vault"
            VaultType.VIDEO ->
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Movies/Snap Vault"
            VaultType.AUDIO ->
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Music/Snap Vault"
        }
        val fallbackMime = when (item.type) {
            VaultType.PHOTO -> "image/jpeg"
            VaultType.VIDEO -> "video/mp4"
            VaultType.AUDIO -> "audio/mpeg"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mime.ifEmpty { fallbackMime })
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return@withContext false
        try {
            resolver.openOutputStream(uri)!!.use { out ->
                fileOf(context, item).inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            return@withContext false
        }
        remove(context, item)
        true
    }
}

/** Thumbnails and full-size images, decoded from the vault files. */
object VaultImages {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun orientationDegrees(file: File): Int = try {
        when (ExifInterface(file.absolutePath)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } catch (e: Exception) {
        0
    }

    private fun decode(file: File, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null

        val degrees = orientationDegrees(file)
        if (degrees == 0) return bmp
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    private fun scaleDown(b: Bitmap, maxSide: Int): Bitmap {
        val longest = max(b.width, b.height)
        if (longest <= maxSide) return b
        val f = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(
            b,
            (b.width * f).toInt().coerceAtLeast(1),
            (b.height * f).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun videoFrame(file: File, maxSide: Int): Bitmap? = try {
        val r = MediaMetadataRetriever()
        r.setDataSource(file.absolutePath)
        val frame = r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: r.getFrameAtTime(0)
        r.release()
        if (frame == null) null else scaleDown(frame, maxSide)
    } catch (e: Exception) {
        null
    }

    suspend fun thumbnail(context: Context, item: VaultItem): ImageBitmap? = withContext(Dispatchers.IO) {
        cache.get(item.id)?.let { return@withContext it.asImageBitmap() }

        val thumbFile = Vault.thumbFile(context, item)
        var result: Bitmap? = if (thumbFile.exists()) BitmapFactory.decodeFile(thumbFile.absolutePath) else null

        if (result == null) {
            val source = Vault.fileOf(context, item)
            val made: Bitmap? = when (item.type) {
                VaultType.PHOTO -> decode(source, 320)?.let { scaleDown(it, 320) }
                VaultType.VIDEO -> videoFrame(source, 320)
                VaultType.AUDIO -> null
            }
            if (made != null) {
                try {
                    thumbFile.outputStream().use { made.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                } catch (e: Exception) {
                    // not cached on disk: fine
                }
            }
            result = made
        }
        result?.let { cache.put(item.id, it) }
        result?.asImageBitmap()
    }

    suspend fun full(context: Context, item: VaultItem): ImageBitmap? = withContext(Dispatchers.IO) {
        decode(Vault.fileOf(context, item), 2048)?.asImageBitmap()
    }
}