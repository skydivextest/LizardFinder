package com.local.lizardfinder.ai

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

object HighRecallMatcher {

    fun expandPositivePrompts(query: String): List<String> {
        val clean = query.trim().lowercase()
        if (clean.isEmpty()) return emptyList()
        return if (clean in setOf("lizard", "kertenkele", "gecko", "reptile")) {
            listOf(
                "a real photograph of a lizard",
                "a lizard on rocks, ground, or wall",
                "a close-up photo of a gecko or lizard",
                "a photo of a reptile"
            )
        } else {
            listOf(
                "a real photograph of $clean",
                "a close-up photo of $clean"
            )
        }
    }

    // Dış mekân / taş / manzara ile çakışan sert negatifler yumuşatıldı.
    val defaultNegativePrompts = listOf(
        "a selfie or close-up portrait of a person",
        "a black and white drawing or historical portrait",
        "a meme with text on a white background",
        "black text on a white background",
        "a screenshot of a phone or chat",
        "a 3d render or cartoon dinosaur",
        "an illustration or drawing",
        "a donkey, horse, or farm animal",
        "a cat or dog",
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
        temperature: Float = 20f
    ): List<SearchMatch> {
        return findAllMatchesWithDiagnostics(
            photos, positiveEmbeddings, negativeEmbeddings, threshold, temperature
        ).first
    }

    fun findAllMatchesWithDiagnostics(
        photos: List<PhotoEmbeddingEntity>,
        positiveEmbeddings: List<FloatArray>,
        negativeEmbeddings: List<FloatArray>,
        threshold: Float = 0.50f,
        temperature: Float = 20f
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

        var sizeMismatch = 0
        var nanOrZero = 0
        var maxPosSeen = Float.NEGATIVE_INFINITY
        var maxNegSeen = Float.NEGATIVE_INFINITY
        var maxProbSeen = 0f

        val results = photos.mapNotNull { photo ->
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

            // En iyi eşleşen pozitif promptu kullan (ortalama gerçek kertenkeleyi aşağı çekmesin).
            val posScore = validPositive
                .maxOf { ClipEngine.cosineSimilarity(imgVec, it) }
            if (posScore > maxPosSeen) maxPosSeen = posScore

            val negScores = negativeEmbeddings
                .asSequence()
                .filter { it.size == imgVec.size && !isInvalidVector(it) }
                .map { ClipEngine.cosineSimilarity(imgVec, it) }
                .sortedDescending()
                .take(2)
                .toList()

            val negBaseline = if (negScores.isEmpty()) {
                0f
            } else {
                val hardest = negScores.first()
                if (hardest > maxNegSeen) maxNegSeen = hardest
                negScores.average().toFloat()
            }

            val margin = posScore - negBaseline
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