package com.local.lizardfinder.ai

import com.local.lizardfinder.data.PhotoEmbeddingEntity
import kotlin.math.exp

data class SearchMatch(
    val photo: PhotoEmbeddingEntity,
    val probability: Float
)

object HighRecallMatcher {

    fun expandPositivePrompts(query: String): List<String> {
        val clean = query.trim().lowercase()
        return if (clean in setOf("lizard", "kertenkele", "gecko", "reptile")) {
            listOf(
                "a photo of a lizard",
                "a close-up photo of a lizard",
                "a lizard on a rock or wall",
                "a gecko or small reptile",
                "a wild lizard outdoors"
            )
        } else {
            listOf(
                "a photo of $clean",
                "a close-up of $clean",
                "$clean outdoors",
                "a clear picture of $clean"
            )
        }
    }

    val defaultNegativePrompts = listOf(
        "a photo of a person",
        "a selfie",
        "a landscape without animals",
        "a building or city street",
        "food on a plate",
        "a screenshot of a phone",
        "a car or vehicle",
        "a cat or dog"
    )

    fun findAllMatches(
        photos: List<PhotoEmbeddingEntity>,
        positiveEmbeddings: List<FloatArray>,
        negativeEmbeddings: List<FloatArray>,
        threshold: Float = 0.25f,
        temperature: Float = 100f
    ): List<SearchMatch> {
        if (positiveEmbeddings.isEmpty()) return emptyList()

        return photos.mapNotNull { photo ->
            val imgVec = photo.toFloatArray()
            val posScore = positiveEmbeddings.maxOf { ClipEngine.cosineSimilarity(imgVec, it) }
            val negScores = negativeEmbeddings.map { ClipEngine.cosineSimilarity(imgVec, it) }

            val prob = if (negScores.isEmpty()) {
                posScore
            } else {
                val maxScore = maxOf(posScore, negScores.max())
                val posExp = exp((posScore - maxScore) * temperature)
                val negExpSum = negScores.sumOf { exp((it - maxScore) * temperature).toDouble() }.toFloat()
                posExp / (posExp + negExpSum)
            }

            if (prob >= threshold) SearchMatch(photo, prob) else null
        }.sortedByDescending { it.probability }
    }
}
