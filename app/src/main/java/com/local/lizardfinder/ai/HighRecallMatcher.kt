package com.local.lizardfinder.ai

import android.content.Context
import com.local.lizardfinder.data.PhotoEmbeddingEntity
import kotlin.math.exp

data class SearchMatch(
    val photo: PhotoEmbeddingEntity,
    val probability: Float
)

data class SearchDiagnostics(
    val totalPhotos: Int,
    val imgDim: Int,
    val txtDim: Int,
    val sizeMismatchCount: Int,
    val nanOrZeroCount: Int,
    val maxPos: Float,
    val maxNeg: Float,
    val maxProb: Float
) {
    fun toShortText(): String {
        val posStr = "%.3f".format(maxPos)
        val negStr = "%.3f".format(maxNeg)
        val probPct = (maxProb * 100f).toInt()
        return "img=$imgDim txt=$txtDim uyumsuz=$sizeMismatchCount bozuk=$nanOrZeroCount maxPos=$posStr maxNeg=$negStr maxProb=%$probPct"
    }
}

object FeedbackStore {
    private const val PREFS_NAME = "lizardfinder_feedback"

    private fun keyFor(query: String): String {
        val normalized = query.trim().lowercase().ifEmpty { "default" }
        return "rejected_$normalized"
    }

    fun getRejectedIds(context: Context, query: String): Set<Long> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getStringSet(keyFor(query), emptySet()) ?: emptySet()
        return raw.mapNotNull { it.toLongOrNull() }.toSet()
    }

    fun addRejectedId(context: Context, query: String, mediaId: Long): Set<Long> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = (prefs.getStringSet(keyFor(query), emptySet()) ?: emptySet()).toMutableSet()
        current.add(mediaId.toString())
        prefs.edit().putStringSet(keyFor(query), current).apply()
        return current.mapNotNull { it.toLongOrNull() }.toSet()
    }

    fun clearRejected(context: Context, query: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(keyFor(query)).apply()
    }
}

object HighRecallMatcher {

    fun expandPositivePrompts(query: String): List<String> {
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) return emptyList()
        return if (clean in setOf("lizard", "kertenkele", "gecko", "reptile")) {
            listOf(
                "a lizard",
                "a gecko",
                "a chameleon",
                "a drawing of a lizard"
            )
        } else {
            listOf(
                "a $clean",
                "a drawing of a $clean"
            )
        }
    }

    val defaultNegativePrompts = listOf(
        "a human boy, kid, or baby wearing clothes",
        "a cat or cute white cat",
        "a dog",
        "a fish or catfish",
        "a frog or toad",
        "football or soccer players",
        "a selfie or human face",
        "words on a beach, sand, or island",
        "a title card, logo, or cave with text",
        "a screenshot of text, chat, or app interface",
        "a dinosaur",
        "a donkey, horse, or farm animal",
        "a bird",
        "food on a plate",
        "a car or vehicle"
    )

    private fun isInvalidVector(vec: FloatArray): Boolean {
        if (vec.isEmpty()) return true
        var sumSq = 0f
        for (v in vec) {
            if (v.isNaN() || v.isInfinite()) return true
            sumSq += v * v
        }
        return sumSq < 1e-8f
    }

    fun findAllMatches(
        photos: List<PhotoEmbeddingEntity>,
        positiveEmbeddings: List<FloatArray>,
        negativeEmbeddings: List<FloatArray>,
        threshold: Float = 0.50f,
        temperature: Float = 18f,
        minPosSimilarity: Float = 0.23f,
        rejectedIds: Set<Long> = emptySet(),
        rejectedVectors: List<FloatArray> = emptyList()
    ): List<SearchMatch> {
        return findAllMatchesWithDiagnostics(
            photos,
            positiveEmbeddings,
            negativeEmbeddings,
            threshold,
            temperature,
            minPosSimilarity,
            rejectedIds,
            rejectedVectors
        ).first
    }

    fun findAllMatchesWithDiagnostics(
        photos: List<PhotoEmbeddingEntity>,
        positiveEmbeddings: List<FloatArray>,
        negativeEmbeddings: List<FloatArray>,
        threshold: Float = 0.50f,
        temperature: Float = 18f,
        minPosSimilarity: Float = 0.23f,
        rejectedIds: Set<Long> = emptySet(),
        rejectedVectors: List<FloatArray> = emptyList()
    ): Pair<List<SearchMatch>, SearchDiagnostics> {
        val txtDim = positiveEmbeddings.firstOrNull()?.size ?: 0
        val imgDim = photos.firstOrNull()?.toFloatArray()?.size ?: 0
        if (positiveEmbeddings.isEmpty()) {
            return emptyList<SearchMatch>() to SearchDiagnostics(
                totalPhotos = photos.size,
                imgDim = imgDim,
                txtDim = txtDim,
                sizeMismatchCount = 0,
                nanOrZeroCount = 0,
                maxPos = 0f,
                maxNeg = 0f,
                maxProb = 0f
            )
        }

        val validVisualNegs = rejectedVectors.filter { !isInvalidVector(it) }
        var sizeMismatch = 0
        var nanOrZero = 0
        var maxPosSeen = Float.NEGATIVE_INFINITY
        var maxNegSeen = Float.NEGATIVE_INFINITY
        var maxProbSeen = 0f

        val results = photos.mapNotNull { photo ->
            if (photo.mediaId in rejectedIds) return@mapNotNull null

            val imgVec = photo.toFloatArray()
            if (isInvalidVector(imgVec)) {
                nanOrZero++
                return@mapNotNull null
            }

            val validPositive = positiveEmbeddings.filter { it.size == imgVec.size && !isInvalidVector(it) }
            if (validPositive.isEmpty()) {
                sizeMismatch++
                return@mapNotNull null
            }

            val posScore = validPositive.maxOf { ClipEngine.cosineSimilarity(imgVec, it) }
            if (posScore > maxPosSeen) maxPosSeen = posScore

            if (posScore < minPosSimilarity) return@mapNotNull null

            val hardestTextNegative = negativeEmbeddings
                .asSequence()
                .filter { it.size == imgVec.size && !isInvalidVector(it) }
                .map { ClipEngine.cosineSimilarity(imgVec, it) }
                .maxOrNull() ?: 0f

            // "Bu değil" olarak işaretlenen fotoğraflara görsel benzerlik kontrolü.
            val hardestVisualNegative = validVisualNegs
                .asSequence()
                .filter { it.size == imgVec.size }
                .map { ClipEngine.cosineSimilarity(imgVec, it) }
                .maxOrNull() ?: 0f

            if (hardestVisualNegative >= 0.80f) return@mapNotNull null

            val hardestNegative = maxOf(hardestTextNegative, hardestVisualNegative * 0.45f)
            if (hardestNegative > maxNegSeen) maxNegSeen = hardestNegative

            val margin = posScore - hardestNegative
            val scaled = (margin * temperature).coerceIn(-30f, 30f)
            val probability = (1.0 / (1.0 + exp(-scaled.toDouble()))).toFloat()
            if (probability > maxProbSeen) maxProbSeen = probability

            if (probability >= threshold) SearchMatch(photo, probability) else null
        }.sortedByDescending { it.probability }

        val diagnostics = SearchDiagnostics(
            totalPhotos = photos.size,
            imgDim = imgDim,
            txtDim = txtDim,
            sizeMismatchCount = sizeMismatch,
            nanOrZeroCount = nanOrZero,
            maxPos = if (maxPosSeen.isFinite()) maxPosSeen else 0f,
            maxNeg = if (maxNegSeen.isFinite()) maxNegSeen else 0f,
            maxProb = maxProbSeen
        )
        return results to diagnostics
    }
}
