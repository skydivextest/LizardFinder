package com.local.lizardfinder.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.sqrt

class ClipEngine(private val context: Context) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private var visionSession: OrtSession? = null
    private var textSession: OrtSession? = null

    @Volatile
    var lastError: String? = null
        private set

    val isReady: Boolean
        get() = visionSession != null && textSession != null

    suspend fun initialize(): Boolean = withContext(Dispatchers.IO) {
        if (isReady) return@withContext true
        return@withContext try {
            val visionFile = copyAssetToFilesIfNeeded("vision_encoder.onnx")
            val textFile = copyAssetToFilesIfNeeded("text_encoder.onnx")

            val opts = OrtSession.SessionOptions()
            visionSession = env.createSession(visionFile.absolutePath, opts)
            textSession = env.createSession(textFile.absolutePath, opts)
            lastError = null
            true
        } catch (e: Exception) {
            lastError = "Init hatası: " + (e.message ?: e.javaClass.simpleName)
            false
        }
    }

    private fun copyAssetToFilesIfNeeded(assetName: String): File {
        val outFile = File(context.filesDir, assetName)
        val expectedLength = try {
            context.assets.openFd(assetName).use { it.length }
        } catch (_: Exception) {
            -1L
        }

        val needsCopy = if (expectedLength > 0L) {
            !outFile.exists() || outFile.length() != expectedLength
        } else {
            !outFile.exists() || outFile.length() == 0L
        }

        if (needsCopy) {
            val tmpFile = File(context.filesDir, assetName + ".tmp")
            context.assets.open(assetName).use { input ->
                tmpFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (outFile.exists()) outFile.delete()
            tmpFile.renameTo(outFile)
        }
        return outFile
    }

    suspend fun prepareImageBuffer(uri: Uri): FloatBuffer? = withContext(Dispatchers.IO) {
        try {
            val bitmap = decodeScaledBitmap(uri, 224)
            if (bitmap == null) {
                lastError = "Bitmap çözülemedi"
                return@withContext null
            }
            val buffer = bitmapToNormalizedCHW(bitmap)
            bitmap.recycle()
            buffer
        } catch (e: Exception) {
            lastError = "Prepare hatası: " + (e.message ?: e.javaClass.simpleName)
            null
        }
    }

    suspend fun encodePreparedBuffer(inputBuffer: FloatBuffer): FloatArray? = withContext(Dispatchers.IO) {
        val session = visionSession
        if (session == null) {
            lastError = "visionSession null"
            return@withContext null
        }
        try {
            inputBuffer.rewind()
            val shape = longArrayOf(1, 3, 224, 224)
            val inputName = session.inputNames.first()
            OnnxTensor.createTensor(env, inputBuffer, shape).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { results ->
                    val firstVal = results[0].value
                    val raw = extractFirstFloatArray(firstVal)
                    if (raw == null) {
                        lastError = "Çıktı tipi tanınmadı: " + (firstVal?.javaClass?.name ?: "null")
                        return@withContext null
                    }
                    lastError = null
                    l2Normalize(raw)
                }
            }
        } catch (e: Exception) {
            lastError = "ONNX run hatası: " + (e.message ?: e.javaClass.simpleName)
            null
        }
    }

    suspend fun encodeText(tokenIds: LongArray): FloatArray? = withContext(Dispatchers.IO) {
        val session = textSession ?: return@withContext null
        try {
            val padded = LongArray(77)
            val copyLen = minOf(tokenIds.size, 77)
            System.arraycopy(tokenIds, 0, padded, 0, copyLen)

            val shape = longArrayOf(1, 77)
            val inputName = session.inputNames.first()
            OnnxTensor.createTensor(env, LongBuffer.wrap(padded), shape).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { results ->
                    val raw = extractFirstFloatArray(results[0].value) ?: return@withContext null
                    l2Normalize(raw)
                }
            }
        } catch (e: Exception) {
            lastError = "Text run hatası: " + (e.message ?: e.javaClass.simpleName)
            null
        }
    }

    private fun decodeScaledBitmap(uri: Uri, targetSize: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            // Decode near the target size first to avoid allocating a full-resolution bitmap.
            var sample = 1
            val shortestSide = minOf(bounds.outWidth, bounds.outHeight)
            while (shortestSide / (sample * 2) >= targetSize * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null

            // CLIP expects the shortest edge resized to 224, followed by a centered square crop.
            val scale = targetSize.toFloat() / minOf(decoded.width, decoded.height).toFloat()
            val scaledWidth = (decoded.width * scale).toInt().coerceAtLeast(targetSize)
            val scaledHeight = (decoded.height * scale).toInt().coerceAtLeast(targetSize)
            val scaled = Bitmap.createScaledBitmap(decoded, scaledWidth, scaledHeight, true)
            if (scaled !== decoded) decoded.recycle()

            val left = (scaled.width - targetSize) / 2
            val top = (scaled.height - targetSize) / 2
            val cropped = Bitmap.createBitmap(scaled, left, top, targetSize, targetSize)
            if (cropped !== scaled) scaled.recycle()
            cropped
        } catch (e: Exception) {
            lastError = "Decode hatası: " + (e.message ?: e.javaClass.simpleName)
            null
        }
    }

    private fun bitmapToNormalizedCHW(bitmap: Bitmap): FloatBuffer {
        val size = 224
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)

        val mean = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
        val std = floatArrayOf(0.26862954f, 0.2613026f, 0.27577711f)

        val byteBuf = ByteBuffer.allocateDirect(3 * size * size * 4)
            .order(ByteOrder.nativeOrder())
        val buffer = byteBuf.asFloatBuffer()
        val planeSize = size * size
        for (i in 0 until planeSize) {
            val px = pixels[i]
            val r = ((px shr 16) and 0xFF) / 255f
            val g = ((px shr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            buffer.put(i, (r - mean[0]) / std[0])
            buffer.put(planeSize + i, (g - mean[1]) / std[1])
            buffer.put(2 * planeSize + i, (b - mean[2]) / std[2])
        }
        buffer.rewind()
        return buffer
    }

    private fun extractFirstFloatArray(output: Any?): FloatArray? = when (output) {
        is FloatArray -> output
        is Array<*> -> {
            val first = output.firstOrNull()
            when (first) {
                is FloatArray -> first
                is Array<*> -> (first.firstOrNull() as? FloatArray)
                else -> null
            }
        }
        is FloatBuffer -> {
            output.rewind()
            val arr = FloatArray(output.remaining())
            output.get(arr)
            arr
        }
        else -> null
    }

    companion object {
        fun l2Normalize(vec: FloatArray): FloatArray {
            var sum = 0f
            for (v in vec) sum += v * v
            val norm = sqrt(sum).coerceAtLeast(1e-8f)
            return FloatArray(vec.size) { i -> vec[i] / norm }
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size) return 0f
            var dot = 0f
            for (i in a.indices) dot += a[i] * b[i]
            return dot
        }
    }
}