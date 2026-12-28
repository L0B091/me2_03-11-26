package com.me2.android.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Helper de imágenes del chat principal:
 * - Redimensiona y comprime fotos salientes (máx 1024px, JPEG <= ~600 KB) antes de enviar a /chat.
 * - Persiste archivos en filesDir/chat_images/ para que SharedPreferences nunca se infle.
 * - Guarda imágenes generadas en la galería del teléfono (MediaStore en API 29+).
 */
object ChatImageHelper {
    private const val DIR_NAME = "chat_images"
    private const val MAX_SIDE_PX = 1024
    private const val MAX_BYTES = 600_000

    data class PreparedImage(
        val localPath: String,
        val base64: String,
        val mimeType: String,
        val sizeBytes: Int
    )

    fun imagesDir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    fun prepareOutgoingImage(context: Context, uri: Uri): PreparedImage? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > MAX_SIDE_PX * 2 || bounds.outHeight / sampleSize > MAX_SIDE_PX * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return null

        val scaled = scaleDownIfNeeded(decoded, MAX_SIDE_PX)
        if (scaled !== decoded) decoded.recycle()

        var quality = 82
        var bytes: ByteArray
        do {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            bytes = out.toByteArray()
            quality -= 10
        } while (bytes.size > MAX_BYTES && quality >= 42)
        scaled.recycle()

        val file = File(imagesDir(context), "user_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg")
        FileOutputStream(file).use { it.write(bytes) }
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        return PreparedImage(file.absolutePath, b64, "image/jpeg", bytes.size)
    }

    fun saveIncomingImage(context: Context, bytes: ByteArray, mimeType: String = "image/png"): String {
        val ext = when (mimeType.lowercase()) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            else -> "png"
        }
        val file = File(imagesDir(context), "me2_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$ext")
        FileOutputStream(file).use { it.write(bytes) }
        return file.absolutePath
    }

    fun loadBitmap(path: String, maxSide: Int = 1024): Bitmap? {
        val file = File(path)
        if (!file.exists() || !file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxSide * 2 || bounds.outHeight / sample > maxSide * 2) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun saveToDeviceGallery(context: Context, localPath: String, displayName: String = "ME2_${System.currentTimeMillis()}.png"): Boolean {
        val src = File(localPath)
        if (!src.exists()) return false
        val mime = when (src.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "image/png"
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ME2")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    src.inputStream().use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                true
            } else {
                @Suppress("DEPRECATION")
                val pictures = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "ME2")
                if (!pictures.exists()) pictures.mkdirs()
                val dst = File(pictures, displayName)
                src.copyTo(dst, overwrite = true)
                true
            }
        }.getOrDefault(false)
    }

    private fun scaleDownIfNeeded(src: Bitmap, maxSide: Int): Bitmap {
        val w = src.width
        val h = src.height
        val longest = maxOf(w, h)
        if (longest <= maxSide) return src
        val ratio = maxSide.toFloat() / longest.toFloat()
        val nw = maxOf(1, (w * ratio).toInt())
        val nh = maxOf(1, (h * ratio).toInt())
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }
}
