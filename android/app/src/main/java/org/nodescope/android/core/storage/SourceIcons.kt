package org.nodescope.android.core.storage

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.nodescope.android.core.model.AnalyzerSource

const val REGISTRY_BASE_URL = "https://raw.githubusercontent.com/anieto/corescope-mobile/main/CommunitySources/"
private const val MAX_BYTES = 512 * 1024
private const val MAX_FRAMES = 120
private const val MAX_DECODED = 8 * 1024 * 1024
private val iconPath = Regex("icons/[a-z0-9][a-z0-9-]*\\.(png|gif|webp)")

fun sourceIconPath(icon: String?, format: String = "png"): String? =
    icon?.trim()?.takeIf { iconPath.matches(it) && it.endsWith(".$format") }

internal fun AnalyzerSource.iconCandidates(dark: Boolean, animate: Boolean): List<String> {
    val theme = if (dark) "dark" else "light"
    val formats = iconAnimation?.get(theme)
    val animated = if (animate) listOf("webp", "gif").mapNotNull { sourceIconPath(formats?.get(it), it) } else emptyList()
    return (animated + listOfNotNull(sourceIconPath(iconVariants?.get(theme)), sourceIconPath(icon))).distinct()
}

class SourceIcons(private val context: Context, client: OkHttpClient) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val static = object : LruCache<String, Drawable>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Drawable) = (value as BitmapDrawable).bitmap.byteCount
    }
    private val encoded = object : LruCache<String, ByteArray>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }
    private val lock = Mutex()
    private val failed = LruCache<String, Long>(128)
    private val directory get() = File(context.cacheDir, "source-icons")

    /** Each animated row owns its own drawable; downloaded and bundled bytes are shared. */
    internal suspend fun loadDrawable(path: String): Drawable? {
        val format = path.substringAfterLast('.')
        if (sourceIconPath(path, format) != path) return null
        return withContext(Dispatchers.IO) {
            lock.withLock {
                static.get(path)?.let { return@withLock it.constantState?.newDrawable() }
                encoded.get(path)?.let { return@withLock decode(it, format) }
                if ((failed.get(path) ?: 0) > android.os.SystemClock.elapsedRealtime()) return@withLock null
                val file = File(directory, path.substringAfter('/'))
                val bundled = runCatching { context.assets.open(path).use { it.boundedBytes() } }.getOrNull()
                val saved = runCatching { file.inputStream().use { it.boundedBytes() } }.getOrNull()
                // A failed bundled or disk decode must not prevent trying the next location.
                for (candidate in listOfNotNull(bundled, saved)) {
                    val drawable = decode(candidate, format) ?: continue
                    return@withLock remember(path, drawable, candidate)
                }
                if (saved != null) file.delete()
                val bytes = download(path)
                val drawable = bytes?.let { decode(it, format) }
                if (bytes == null || drawable == null) {
                    failed.put(path, android.os.SystemClock.elapsedRealtime() + 60_000)
                    return@withLock null
                }
                runCatching {
                    directory.mkdirs()
                    val temp = File.createTempFile("icon-", ".tmp", directory)
                    try {
                        temp.writeBytes(bytes)
                        temp.renameTo(file)
                        trimSourceIconCache(directory)
                    } finally {
                        temp.delete()
                    }
                }
                remember(path, drawable, bytes)
            }
        }
    }

    private fun remember(path: String, drawable: Drawable, bytes: ByteArray): Drawable {
        if (drawable is BitmapDrawable) {
            static.put(path, drawable)
            return drawable.constantState?.newDrawable() ?: drawable
        }
        encoded.put(path, bytes)
        return drawable
    }

    private fun download(path: String): ByteArray? = try {
        client.newCall(Request.Builder().url(REGISTRY_BASE_URL + path).build()).execute().use { response ->
            response.body?.takeIf { response.isSuccessful && it.contentLength() <= MAX_BYTES }
                ?.byteStream()?.boundedBytes()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun decode(bytes: ByteArray, format: String): Drawable? = runCatching {
        if (format == "png") {
            val metadata = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, metadata)
            if (metadata.outMimeType != "image/png" || metadata.outWidth !in 1..1024 || metadata.outHeight !in 1..1024) return null
            val options = BitmapFactory.Options()
            while (maxOf(metadata.outWidth, metadata.outHeight) / options.inSampleSize.coerceAtLeast(1) > 264) {
                options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { BitmapDrawable(context.resources, it) }
        } else if (Build.VERSION.SDK_INT >= 28) {
            val frames = animationFrameCount(bytes, format) ?: return null
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                require(info.isAnimated && width in 1..256 && height in 1..256 &&
                    width * height * frames * 4 <= MAX_DECODED)
                val scale = minOf(1.0, 132.0 / maxOf(width, height))
                decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
            } as? AnimatedImageDrawable
        } else null
    }.getOrNull()
}

private fun InputStream.boundedBytes(): ByteArray? {
    val data = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val count = read(buffer)
        if (count < 0) return data.toByteArray()
        if (data.size() + count > MAX_BYTES) return null
        data.write(buffer, 0, count)
    }
}

private fun trimSourceIconCache(directory: File) {
    var remaining = 24 * 1024 * 1024L
    directory.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }
        ?.sortedByDescending(File::lastModified)?.forEach {
            remaining -= it.length()
            if (remaining < 0) it.delete()
        }
}

/** Count frames without inflating pixels. Every offset is bounded by the encoded input. */
internal fun animationFrameCount(bytes: ByteArray, format: String): Int? {
    if (bytes.size !in 13..MAX_BYTES) return null
    fun byte(i: Int) = bytes[i].toInt() and 255
    fun tag(i: Int, size: Int) = String(bytes, i, size, Charsets.US_ASCII)
    var count = 0
    if (format == "webp") {
        if (tag(0, 4) != "RIFF" || tag(8, 4) != "WEBP") return null
        var offset = 12
        while (offset <= bytes.size - 8) {
            val length = (0..3).sumOf { byte(offset + 4 + it).toLong() shl (8 * it) }
            val end = offset + 8L + length + length % 2
            if (end > bytes.size) return null
            if (tag(offset, 4) == "ANMF" && ++count > MAX_FRAMES) return null
            offset = end.toInt()
        }
        if (offset != bytes.size) return null
    } else if (format == "gif") {
        if (tag(0, 6) !in listOf("GIF87a", "GIF89a")) return null
        fun paletteSize(flags: Int) = if (flags and 128 != 0) 3 shl ((flags and 7) + 1) else 0
        var offset = 13 + paletteSize(byte(10))
        while (offset < bytes.size) {
            when (byte(offset++)) {
                0x3B -> return count.takeIf { it >= 2 }
                0x21 -> offset += 1 // Extension label, followed by sub-blocks.
                0x2C -> {
                    if (offset > bytes.size - 9 || ++count > MAX_FRAMES) return null
                    offset += 9 + paletteSize(byte(offset + 8)) + 1 // Image descriptor, palette and LZW size.
                }
                else -> return null
            }
            while (offset < bytes.size) {
                val length = byte(offset++)
                if (length == 0) break
                offset += length
            }
        }
        return null
    } else return null
    return count.takeIf { it >= 2 }
}
