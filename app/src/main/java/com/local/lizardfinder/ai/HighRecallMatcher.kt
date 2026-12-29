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
        // İnsan & portre
        "a photo of a person or face",
        "a portrait of a man",
        "a selfie",
        "a black and white drawing or historical portrait",
        // Metin, meme, ekran görüntüsü
        "a meme with text on a white background",
        "black text on a white background",
        "a screenshot of a phone or chat",
        // Çizim / 3D / oyuncak
        "a 3d render or cartoon dinosaur",
        "an illustration or drawing",
        "a green drawing on a white background",
        // Diğer hayvanlar
        "a donkey, horse, or farm animal",
        "a cat or dog",
        "a bird or insect",
        // Genel sahneler
        "a landscape without reptiles",
        "empty rocks without any animal",
        "a building or city street",
        "food on a plate",
        "a car or vehicle"
    )

    /**
     * Daha gerçekçi olasılık puanlaması:
     * - Pozitif ifadelerin ORTALAMASINI alır (tek bir genel ifadenin şişirmesini önler)
     * - Genişletilmiş negatif kategorilerle kıyaslar (meme, yazı, çizim, portre, diğer hayvanlar)
     * - Daha dengeli temperature (35f) kullanır
     */
    fun findAllMatches(
        photos: List<PhotoEmbeddingEntity>,
        positiveEmbeddings: List<FloatArray>,
        negativeEmbeddings: List<FloatArray>,
        threshold: Float = 0.50f,
        temperature: Float = 35f
    ): List<SearchMatch> {
        if (positiveEmbeddings.isEmpty()) return emptyList()

        return photos.mapNotNull { photo ->
            val imgVec = photo.toFloatArray()
            val posScore = positiveEmbeddings
                .map { ClipEngine.cosineSimilarity(imgVec, it) }
                .average()
                .toFloat()

            val negScores = negativeEmbeddings.map { ClipEngine.cosineSimilarity(imgVec, it) }

            val prob = if (negScores.isEmpty()) {
                posScore
            } else {
                val maxScore = maxOf(posScore, negScores.max())
                val posExp = exp((posScore - maxScore) * temperature)
                val negExpSum = negScores
                    .sumOf { exp((it - maxScore) * temperature).toDouble() }
                    .toFloat()
                posExp / (posExp + negExpSum)
            }

            if (prob >= threshold) SearchMatch(photo, prob) else null
        }.sortedByDescending { it.probability }
    }
}