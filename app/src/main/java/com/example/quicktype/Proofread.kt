package com.example.quicktype

/**
 * Turns a corrected text into single fixes the user can take one by one: compares it with the
 * original word by word. Differences in spaces and line breaks only are ignored.
 */
object Proofread {
    /** Replace [old], which starts at [start] in the text, with [new]. */
    data class Fix(val start: Int, val old: String, val new: String) {
        val end get() = start + old.length
    }

    private class Token(val start: Int, val end: Int, val text: String)

    /** A run of changed words: a0 until a1 in the original became b0 until b1. */
    private class Hunk(var a0: Int, var a1: Int, var b0: Int, var b1: Int)

    private val WORD = Regex("\\S+")

    private fun tokens(text: String) = WORD.findAll(text).map { Token(it.range.first, it.range.last + 1, it.value) }.toList()

    /** The fixes, first to last, never overlapping. Null if [corrected] is a different text, not a correction. */
    fun fixes(original: String, corrected: String): List<Fix>? {
        val a = tokens(original)
        val b = tokens(corrected)
        if (a.isEmpty() || b.isEmpty()) return null
        var head = 0
        while (head < a.size && head < b.size && a[head].text == b[head].text) head++
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail].text == b[b.size - 1 - tail].text) tail++
        val n = a.size - head - tail
        val m = b.size - head - tail
        if (n.toLong() * m > MAX_CELLS) return null

        // Longest common run of words, for the middle part only.
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            lcs[i][j] = if (a[head + i].text == b[head + j].text) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
        val hunks = mutableListOf<Hunk>()
        var i = 0
        var j = 0
        while (i < n || j < m) {
            if (i < n && j < m && a[head + i].text == b[head + j].text) {
                i++; j++
                continue
            }
            val h = Hunk(head + i, 0, head + j, 0)
            while ((i < n || j < m) && !(i < n && j < m && a[head + i].text == b[head + j].text)) {
                if (j >= m || (i < n && lcs[i + 1][j] >= lcs[i][j + 1])) i++ else j++
            }
            h.a1 = head + i
            h.b1 = head + j
            hunks += h
        }
        // A long text with hardly a word left in place was rewritten or answered, not corrected.
        val kept = a.size - hunks.sumOf { it.a1 - it.a0 }
        if (a.size >= 8 && kept * 4 < a.size) return null

        val parts = mutableListOf<Hunk>()
        for (h in hunks) {
            if (h.a1 - h.a0 == h.b1 - h.b0) { // "he dont" -> "He doesn't": one fix per word
                for (k in 0 until h.a1 - h.a0) parts += Hunk(h.a0 + k, h.a0 + k + 1, h.b0 + k, h.b0 + k + 1)
                continue
            }
            // Only added or only removed words: take a neighbour along, so there is something to show
            // and replace ("went home" -> "went back home" shows as went / went back).
            if (h.a0 == h.a1 || h.b0 == h.b1) {
                if (h.a0 > 0 && h.b0 > 0) { h.a0--; h.b0-- } else if (h.a1 < a.size && h.b1 < b.size) { h.a1++; h.b1++ }
            }
            val prev = parts.lastOrNull()
            if (prev != null && h.a0 < prev.a1) { // both took the same neighbour
                prev.a1 = h.a1
                prev.b1 = h.b1
            } else {
                parts += h
            }
        }
        return parts.filter { it.a1 > it.a0 && it.b1 > it.b0 }.map { h ->
            val start = a[h.a0].start
            Fix(start, original.substring(start, a[h.a1 - 1].end), corrected.substring(b[h.b0].start, b[h.b1 - 1].end))
        }
    }

    /** [text] with all [fixes] made. */
    fun apply(text: String, fixes: List<Fix>): String {
        val sb = StringBuilder(text)
        fixes.sortedByDescending { it.start }.forEach { sb.replace(it.start, it.end, it.new) }
        return sb.toString()
    }

    private const val MAX_CELLS = 4_000_000L
}
