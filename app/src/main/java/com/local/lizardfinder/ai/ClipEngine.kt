```kotlin
package com.local.lizardfinder.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.sqrt

class ClipEngine(private val context: Context) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private var visionSession: OrtSession? = null
    private var textSession: OrtSession? = null

    val isReady: Boolean
        get() = visionSession != null && textSession != null

    suspend fun initialize(): Boolean = withContext(Dispatchers.IO) {
        if (isReady) return@withContext true
        return@withContext try {
            val visionFile = copyAssetToCacheIfNeeded("vision_encoder.onnx")
            val textFile = copyAssetToCacheIfNeeded("text_encoder.onnx")

            val cpuThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)

            // Vision modeli: önce NNAPI + çok çekirdekli optimizasyon dene, olmazsa CPU'ya düş
            visionSession = createOptimizedSession(
                modelPath = visionFile.absolutePath,
                threads = cpuThreads,
                useNnapi = true
            ) ?: createOptimizedSession(
                modelPath = visionFile.absolutePath,
                threads = cpuThreads,
                useNnapi = false
            )

            // Text modeli çok küçük olduğu için optimize CPU oturumu hızlı ve kararlıdır
            textSession = createOptimizedSession(
                modelPath = textFile.absolutePath,
                threads = cpuThreads,
                useNnapi = false
            )

            isReady
        } catch (_: Exception) {
            false
        }
    }

    private fun createOptimizedSession(
        modelPath: String,
        threads: Int,
        useNnapi: Boolean
    ): OrtSession? {
        return try {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threads)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                if (useNnapi) {
                    addNnapi()
                }
            }
            env.createSession(modelPath, opts)
        } catch (_: Exception) {
            null
        }
    }

    private fun copyAssetToCacheIfNeeded(assetName: String): File {
        val outFile = File(context.filesDir, assetName)
        if (!outFile.exists() || outFile.length() == 0L) {
            context.assets.open(assetName).use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
        return outFile
    }

    suspend fun encodeImage(uri: Uri): FloatArray? = withContext(Dispatchers.IO) {
        val session = visionSession ?: return@withContext null
        val bitmap = loadFastThumbnailOrDecode(uri, 224) ?: return@withContext null
        val inputBuffer = bitmapToNormalizedCHW(bitmap)
        bitmap.recycle()

        val shape = longArrayOf(1, 3, 224, 224)
        val inputName = session.inputNames.first()
        OnnxTensor.createTensor(env, inputBuffer, shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val raw = extractFirstFloatArray(results[0].value) ?: return@withContext null
                l2Normalize(raw)
            }
        }
    }

    suspend fun encodeText(tokenIds: LongArray): FloatArray? = withContext(Dispatchers.IO) {
        val session = textSession ?: return@withContext null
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
    }

    /**
     * Android 10+ (API 29+) cihazlarda sistemin hazır önizlemesini (loadThumbnail) kullanır;
     * bu sayede yüksek çözünürlüklü JPEG çözme maliyeti ortadan kalkar.
     * Hata olursa veya eski sürümde standart BitmapFactory yöntemine düşer.
     */
    private fun loadFastThumbnailOrDecode(uri: Uri, targetSize: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val thumb = context.contentResolver.loadThumbnail(
                    uri,
                    Size(targetSize, targetSize),
                    null
                )
                return ensureExactSize(thumb, targetSize)
            } catch (_: Exception) {
                // Fallback'e geç
            }
        }
        return decodeScaledBitmap(uri, targetSize)
    }

    private fun ensureExactSize(bitmap: Bitmap, targetSize: Int): Bitmap {
        if (bitmap.width == targetSize && bitmap.height == targetSize) {
            return bitmap
        }
        val scaled = Bitmap.createScaledBitmap(bitmap, targetSize, targetSize, true)
        if (scaled != bitmap) bitmap.recycle()
        return scaled
    }

    private fun decodeScaledBitmap(uri: Uri, targetSize: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            while (bounds.outWidth / sample > targetSize * 2 && bounds.outHeight / sample > targetSize * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null
            ensureExactSize(decoded, targetSize)
        } catch (_: Exception) {
            null
        }
    }

    private fun bitmapToNormalizedCHW(bitmap: Bitmap): FloatBuffer {
        val size = 224
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)

        val mean = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
        val std = floatArrayOf(0.26862954f, 0.2613026f, 0.27577711f)

        val buffer = FloatBuffer.allocate(3 * size * size)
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
        is Array<*> -> (output.firstOrNull() as? FloatArray)
        is FloatArray -> output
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
```
