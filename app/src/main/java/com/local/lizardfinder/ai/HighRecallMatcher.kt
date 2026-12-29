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
        if (clean.isEmpty()) return emptyList()
        return if (clean in setOf("lizard", "kertenkele", "gecko", "reptile")) {
            listOf(
                "a real photograph of a lizard",
                "a real lizard on rocks, ground, or wall",
                "a close-up photograph of a gecko or lizard"
            )
        } else {
            listOf(
                "a real photograph of $clean",
                "a close-up photo of $clean"
            )
        }
    }

    val defaultNegativePrompts = listOf(
        "a photo of a person or face",
        "a portrait of a man",
        "a selfie",
        "a black and white drawing or historical portrait",
        "a meme with text on a white background",
        "black text on a white background",
        "a screenshot of a phone or chat",
        "a 3d render or cartoon dinosaur",
        "an illustration or drawing",
        "a green drawing on a white background",
        "a donkey, horse, or farm animal",
        "a cat or dog",
        "a bird or insect",
        "a landscape without reptiles",
        "empty rocks without any animal",
        "a building or city street",
        "food on a plate",
        "a car or vehicle"
    )

    /**
     * Scores each image against the mean positive prompt and the hardest negative prompt.
     * A sigmoid of the cosine-similarity margin avoids the old softmax's dependence on
     * how many negative prompts happen to be present.
     */
    fun findAllMatches(
        photos: List<PhotoEmbeddingEntity>,
        positiveEmbeddings: List<FloatArray>,
        negativeEmbeddings: List<FloatArray>,
        threshold: Float = 0.50f,
        temperature: Float = 12f
    ): List<SearchMatch> {
        if (positiveEmbeddings.isEmpty()) return emptyList()

        return photos.mapNotNull { photo ->
            val imgVec = photo.toFloatArray()
            val validPositive = positiveEmbeddings.filter { it.size == imgVec.size }
            if (validPositive.isEmpty()) return@mapNotNull null

            val posScore = validPositive
                .map { ClipEngine.cosineSimilarity(imgVec, it) }
                .average()
                .toFloat()

            val hardestNegative = negativeEmbeddings
                .asSequence()
                .filter { it.size == imgVec.size }
                .map { ClipEngine.cosineSimilarity(imgVec, it) }
                .maxOrNull()

            val margin = if (hardestNegative == null) posScore else posScore - hardestNegative
            val scaled = (margin * temperature).coerceIn(-30f, 30f)
            val probability = (1.0 / (1.0 + exp(-scaled.toDouble()))).toFloat()

            if (probability >= threshold) SearchMatch(photo, probability) else null
        }.sortedByDescending { it.probability }
    }
}
