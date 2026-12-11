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

/** Hidden files live in the app's private storage, which gallery apps and file managers cannot see. */
object Vault {
    private const val PREFS = "snap_vault"
    private const val FREE_TRIES = 5

    var hasPin by mutableStateOf(false)
        private set
    var unlocked by mutableStateOf(false)
        private set

    /** True while a system screen (file picker, delete confirmation) is open, so the vault stays unlocked. */
    @Volatile var suppressLock = false

    val items = mutableStateListOf<VaultItem>()   // newest first

    private lateinit var prefs: SharedPreferences
    private val indexLock = Any()

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        hasPin = prefs.getString("hash", null) != null
        loadIndex(context)
    }

    // ---------------------------------------------------------------- PIN

    private fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 60_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    fun createPin(pin: String) {
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)
        prefs.edit()
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("hash", Base64.encodeToString(hashPin(pin, salt), Base64.NO_WRAP))
            .putInt("fails", 0)
            .putLong("lock_until", 0L)
            .apply()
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
        val salt = Base64.decode(prefs.getString("salt", "") ?: "", Base64.NO_WRAP)
        val expected = Base64.decode(prefs.getString("hash", "") ?: "", Base64.NO_WRAP)
        if (MessageDigest.isEqual(hashPin(pin, salt), expected)) {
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
        }
        prefs.edit().clear().apply()
        hasPin = false
        unlocked = false
    }

    // ---------------------------------------------------------------- storage

    private fun vaultDir(context: Context): File = File(context.filesDir, "vault").apply { mkdirs() }

    private fun filesDir(context: Context): File = File(vaultDir(context), "files").apply { mkdirs() }

    fun fileOf(context: Context, item: VaultItem): File = File(filesDir(context), item.storedName)

    fun thumbFile(context: Context, item: VaultItem): File =
        File(File(vaultDir(context), "thumbs").apply { mkdirs() }, item.id + ".jpg")

    private fun indexFile(context: Context): File = File(vaultDir(context), "index.json")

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
                // unreadable index: start empty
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

            val id = UUID.randomUUID().toString()
            val ext = name.substringAfterLast('.', "").lowercase().takeIf { it.length in 1..5 } ?: "bin"
            val storedName = "$id.$ext"
            val dest = File(filesDir(context), storedName)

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

            val item = VaultItem(id, type, name, storedName, dest.length(), System.currentTimeMillis(), duration, mime)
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

/** Thumbnails and full-size images, decoded from the private files. */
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