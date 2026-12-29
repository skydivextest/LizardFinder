package com.local.lizardfinder.ai

import android.content.Context
import org.json.JSONObject

/**
 * Gerçek OpenAI CLIP BPE Tokenizer (vocab.json + merges.txt).
 * Cihaz içinde tamamen çevrimdışı çalışır.
 */
class ClipBpeTokenizer(context: Context) {

    private val encoder: Map<String, Long>
    private val bpeRanks: Map<Pair<String, String>, Int>
    private val byteEncoder: Map<Int, String>
    private val cache = mutableMapOf<String, String>()

    private val sotToken = 49406L
    private val eotToken = 49407L
    private val contextLength = 77

    private val tokenRegex = Regex(
        "<\\|startoftext\\|>|<\\|endoftext\\|>|'s|'t|'re|'ve|'m|'ll|'d|[\\p{L}]+|[\\p{N}]+|[^\\s\\p{L}\\p{N}]+",
        RegexOption.IGNORE_CASE
    )

    init {
        byteEncoder = buildByteEncoder()

        val vocabJson = context.assets.open("vocab.json").bufferedReader().use { it.readText() }
        val jsonObj = JSONObject(vocabJson)
        val encMap = HashMap<String, Long>(jsonObj.length())
        val keys = jsonObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            encMap[k] = jsonObj.getLong(k)
        }
        encoder = encMap

        val ranks = HashMap<Pair<String, String>, Int>()
        context.assets.open("merges.txt").bufferedReader().useLines { lines ->
            var rank = 0
            lines.drop(1).forEach { line ->
                val parts = line.trim().split(" ")
                if (parts.size == 2) {
                    ranks[Pair(parts[0], parts[1])] = rank++
                }
            }
        }
        bpeRanks = ranks
    }

    fun tokenize(text: String): LongArray {
        val cleaned = text.trim().lowercase().replace(Regex("\\s+"), " ")
        val result = LongArray(contextLength)
        val tokens = mutableListOf(sotToken)

        for (match in tokenRegex.findAll(cleaned)) {
            val encodedBytes = match.value.toByteArray(Charsets.UTF_8)
                .joinToString("") { byteEncoder[it.toInt() and 0xFF] ?: "" }
            val bpePieces = bpe(encodedBytes).split(" ")
            for (piece in bpePieces) {
                encoder[piece]?.let { tokens.add(it) }
            }
        }
        tokens.add(eotToken)

        val copyCount = minOf(tokens.size, contextLength)
        for (i in 0 until copyCount) {
            result[i] = tokens[i]
        }
        if (tokens.size > contextLength) {
            result[contextLength - 1] = eotToken
        }
        return result
    }

    private fun bpe(token: String): String {
        cache[token]?.let { return it }
        if (token.isEmpty()) return ""

        var word = token.dropLast(1).map { it.toString() } + listOf("\${token.last()}</w>")
        if (word.size == 1) {
            val single = word[0]
            cache[token] = single
            return single
        }

        while (true) {
            val pairs = getPairs(word)
            val bestPair = pairs.minByOrNull { bpeRanks[it] ?: Int.MAX_VALUE } ?: break
            if (bestPair !in bpeRanks) break

            val (first, second) = bestPair
            val newWord = mutableListOf<String>()
            var i = 0
            while (i < word.size) {
                if (i < word.size - 1 && word[i] == first && word[i + 1] == second) {
                    newWord.add(first + second)
                    i += 2
                } else {
                    newWord.add(word[i])
                    i += 1
                }
            }
            word = newWord
            if (word.size == 1) break
        }

        val joined = word.joinToString(" ")
        cache[token] = joined
        return joined
    }

    private fun getPairs(word: List<String>): Set<Pair<String, String>> {
        val pairs = mutableSetOf<Pair<String, String>>()
        for (i in 0 until word.size - 1) {
            pairs.add(Pair(word[i], word[i + 1]))
        }
        return pairs
    }

    private fun buildByteEncoder(): Map<Int, String> {
        val bs = mutableListOf<Int>()
        for (i in '!'.code..'~'.code) bs.add(i)
        for (i in '¡'.code..'¬'.code) bs.add(i)
        for (i in '®'.code..'ÿ'.code) bs.add(i)
        val cs = bs.toMutableList()
        var n = 0
        for (b in 0..255) {
            if (b !in bs) {
                bs.add(b)
                cs.add(256 + n)
                n++
            }
        }
        return bs.indices.associate { i -> bs[i] to cs[i].toChar().toString() }
    }
}
