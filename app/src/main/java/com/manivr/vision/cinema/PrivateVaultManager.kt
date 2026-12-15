package com.manivr.vision.cinema

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.manivr.vision.engine.VrPrefs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

data class VaultVideoItem(
    val file: File,
    val title: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
) {
    val uri: Uri get() = Uri.fromFile(file)
}

/**
 * PIN-protected private vault stored in app-private storage (filesDir/vault)
 * with a .nomedia marker so Android Gallery and MediaStore never index its contents.
 */
class PrivateVaultManager(
    private val context: Context,
    private val vrPrefs: VrPrefs
) {
    val vaultDir: File by lazy {
        File(context.filesDir, "vault").apply {
            if (!exists()) mkdirs()
            val nomedia = File(this, ".nomedia")
            if (!nomedia.exists()) {
                runCatching { nomedia.createNewFile() }
            }
        }
    }

    @Volatile
    var isUnlocked: Boolean = false
        private set

    fun hasPin(): Boolean = !vrPrefs.getVaultPinHash().isNullOrBlank()

    fun setPin(pin: String): Boolean {
        if (!isValidPin(pin)) return false
        vrPrefs.saveVaultPinHash(hashPin(pin))
        isUnlocked = true
        return true
    }

    fun verifyPin(pin: String): Boolean {
        if (!isValidPin(pin)) return false
        val saved = vrPrefs.getVaultPinHash() ?: return false
        val ok = saved == hashPin(pin)
        if (ok) isUnlocked = true
        return ok
    }

    fun lock() {
        isUnlocked = false
    }

    fun resetPin(currentPin: String): Boolean {
        if (!verifyPin(currentPin)) return false
        vrPrefs.saveVaultPinHash(null)
        isUnlocked = false
        return true
    }

    fun listVaultVideos(): List<VaultVideoItem> {
        if (!isUnlocked) return emptyList()
        ensureNomedia()
        val files = vaultDir.listFiles()?.filter {
            it.isFile && it.name != ".nomedia" && it.length() > 0L
        }.orEmpty()
        return files.sortedByDescending { it.lastModified() }
            .map { VaultVideoItem(it, it.name, it.length(), it.lastModified()) }
    }

    fun importVideoFromUri(
        uri: Uri,
        explicitName: String? = null,
        moveIfPossible: Boolean = false
    ): VaultVideoItem? {
        if (!isUnlocked) return null
        ensureNomedia()
        val rawName = explicitName ?: resolveDisplayName(uri) ?: "vault_${System.currentTimeMillis()}.mp4"
        val destFile = uniqueVaultFile(sanitizeFileName(rawName))
        val copied = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            } != null
        } catch (_: Exception) {
            runCatching { destFile.delete() }
            false
        }
        if (!copied || !destFile.exists() || destFile.length() <= 0L) {
            runCatching { destFile.delete() }
            return null
        }
        if (moveIfPossible) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            if (uri.scheme == "file") {
                uri.path?.let { runCatching { File(it).delete() } }
            }
        }
        return VaultVideoItem(destFile, destFile.name, destFile.length(), destFile.lastModified())
    }

    fun exportVideoOut(item: VaultVideoItem): Boolean {
        if (!isUnlocked || !item.file.exists()) return false
        val exported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, item.file.name)
                    put(MediaStore.Video.Media.MIME_TYPE, guessVideoMime(item.file.name))
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/ManiVRVision")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val destUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                val ok = resolver.openOutputStream(destUri)?.use { out ->
                    FileInputStream(item.file).use { input ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                        out.flush()
                    }
                } != null
                if (ok) {
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(destUri, values, null, null)
                    true
                } else {
                    resolver.delete(destUri, null, null)
                    false
                }
            } catch (_: Exception) {
                false
            }
        } else {
            try {
                val outDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
                if (!outDir.exists()) outDir.mkdirs()
                val outFile = File(outDir, item.file.name)
                item.file.copyTo(outFile, overwrite = true)
                true
            } catch (_: Exception) {
                false
            }
        }
        if (exported) {
            runCatching { item.file.delete() }
        }
        return exported
    }

    fun deleteVaultVideo(item: VaultVideoItem): Boolean {
        if (!isUnlocked) return false
        return item.file.exists() && item.file.delete()
    }

    private fun ensureNomedia() {
        if (!vaultDir.exists()) vaultDir.mkdirs()
        val nomedia = File(vaultDir, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
    }

    private fun isValidPin(pin: String): Boolean =
        pin.length == 4 && pin.all { it.isDigit() }

    private fun hashPin(pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest("manivr_vault_v1:$pin".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") {
            return uri.lastPathSegment
        }
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    private fun uniqueVaultFile(name: String): File {
        val base = name.substringBeforeLast('.', name)
        val ext = if ('.' in name) "." + name.substringAfterLast('.') else ".mp4"
        var candidate = File(vaultDir, "$base$ext")
        var idx = 1
        while (candidate.exists()) {
            candidate = File(vaultDir, "${base}_$idx$ext")
            idx++
        }
        return candidate
    }

    private fun sanitizeFileName(raw: String): String {
        val clean = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._\\-() ]"), "_")
            .trim()
        return if (clean.isEmpty() || clean == "." || clean == "..") "vault_${System.currentTimeMillis()}.mp4" else clean
    }

    private fun guessVideoMime(name: String): String {
        val low = name.lowercase()
        return when {
            low.endsWith(".mkv") -> "video/x-matroska"
            low.endsWith(".webm") -> "video/webm"
            low.endsWith(".mov") -> "video/quicktime"
            else -> "video/mp4"
        }
    }
}
