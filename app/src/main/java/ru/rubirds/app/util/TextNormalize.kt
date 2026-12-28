package ru.rubirds.app.util

import java.util.Locale

object TextNormalize {
    fun norm(input: String?): String {
        if (input.isNullOrBlank()) return ""
        return input
            .trim()
            .lowercase(Locale("ru", "RU"))
            .replace('ё', 'е')
            .replace(Regex("[^a-zа-я0-9]+"), " ")
            .trim()
    }

    fun tokens(input: String?): List<String> =
        norm(input).split(' ').filter { it.isNotEmpty() }

    /**
     * S1: Word-prefix species search. Every query token must match the start of a word
     * in either the Russian or Latin name (free word order, distinct words when repeated).
     * Substring matches inside a word (e.g. "ца" in "синица") return 0.
     */
    fun matchScore(ru: String, lat: String, query: String): Int {
        val q = norm(query)
        if (q.isEmpty()) return 100
        val rNorm = norm(ru)
        val lNorm = norm(lat)
        if (rNorm == q || lNorm == q) return 1000
        val qTokens = q.split(' ').filter { it.isNotEmpty() }
        val rWords = rNorm.split(' ').filter { it.isNotEmpty() }
        val lWords = lNorm.split(' ').filter { it.isNotEmpty() }

        fun matchesDistinctPrefixes(words: List<String>): Boolean {
            if (qTokens.size > words.size) return false
            val used = BooleanArray(words.size)
            fun dfs(ti: Int): Boolean {
                if (ti == qTokens.size) return true
                val qt = qTokens[ti]
                for (wi in words.indices) {
                    if (!used[wi] && words[wi].startsWith(qt)) {
                        used[wi] = true
                        if (dfs(ti + 1)) return true
                        used[wi] = false
                    }
                }
                return false
            }
            return dfs(0)
        }

        val rHit = matchesDistinctPrefixes(rWords)
        val lHit = matchesDistinctPrefixes(lWords)
        if (!rHit && !lHit) return 0

        if ((rHit && rNorm.startsWith(q)) || (lHit && lNorm.startsWith(q))) return 700
        val firstWordHit = (rHit && rWords.firstOrNull()?.startsWith(qTokens.first()) == true) ||
            (lHit && lWords.firstOrNull()?.startsWith(qTokens.first()) == true)
        return if (firstWordHit) 400 + qTokens.size * 40 else 300 + qTokens.size * 40
    }

    /**
     * Bounded Levenshtein edit distance for offline Vosk bird name matching.
     */
    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in a.indices) {
            cur[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                cur[j + 1] = minOf(
                    cur[j] + 1,
                    prev[j + 1] + 1,
                    prev[j] + cost,
                )
            }
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[b.length]
    }
}
