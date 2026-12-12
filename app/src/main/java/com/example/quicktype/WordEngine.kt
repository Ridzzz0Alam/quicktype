package com.example.quicktype

import android.content.Context
import java.util.Arrays
import java.util.concurrent.ConcurrentSkipListSet

/**
 * Offline English autocorrect and word suggestions.
 *
 * The word list is assets/dict_en.txt (built from SCOWL by tools/build_dictionary.py): one
 * "word<TAB>score" per line, sorted by the lowercase word. Everything runs on the phone.
 *
 * [analyze] can take a few milliseconds (more with [deep]), so the keyboard calls it on a
 * background thread while typing and only does the quick version on the UI thread at space.
 */
class WordEngine(context: Context) {

    /** What the keyboard shows and does for one typed word. */
    class Result(
        val typed: String,
        /** Best first; never contains [typed] itself. */
        val suggestions: List<String>,
        /** Replace [typed] with this at space, or null to leave it. */
        val autocorrect: String?,
    )

    private class Cand(val form: String, val value: Int)

    private val appContext = context.applicationContext

    @Volatile private var keys: Array<String> = emptyArray()
    /** Only set when the word isn't all lowercase ("I", "Monday", "I'm"). */
    @Volatile private var forms: Array<String?> = emptyArray()
    @Volatile private var scores: IntArray = IntArray(0)
    @Volatile var ready = false
        private set

    /** The user's own words (kept after a correction, or typed often): never corrected, also suggested. */
    private val learned = ConcurrentSkipListSet<String>()

    init {
        Thread({ load() }, "QuickType-dictionary").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun load() {
        runCatching {
            val k = ArrayList<String>(70_000)
            val f = ArrayList<String?>(70_000)
            var s = IntArray(70_000)
            appContext.assets.open(DICT_ASSET).bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val tab = line.indexOf('\t')
                    if (tab <= 0) return@forEach
                    val word = line.substring(0, tab)
                    val key = word.lowercase()
                    if (k.size == s.size) s = s.copyOf(s.size * 2)
                    s[k.size] = line.substring(tab + 1).trim().toIntOrNull() ?: 0
                    k += key
                    f += if (word == key) null else word
                }
            }
            var keyArr = k.toTypedArray()
            var formArr = f.toTypedArray()
            var scoreArr = s.copyOf(k.size)
            // The file is pre-sorted; re-sort only if this phone's lowercase rules differ.
            val sorted = (1 until keyArr.size).all { keyArr[it - 1] <= keyArr[it] }
            if (!sorted) {
                val order = keyArr.indices.sortedBy { keyArr[it] }
                keyArr = Array(order.size) { keyArr[order[it]] }
                formArr = Array(order.size) { formArr[order[it]] }
                scoreArr = IntArray(order.size) { scoreArr[order[it]] }
            }
            forms = formArr
            scores = scoreArr
            keys = keyArr // published last: the other arrays are ready when this is
            ready = true
        }
    }

    fun setLearned(words: Set<String>) {
        learned.retainAll(words)
        learned.addAll(words)
    }

    /** True if [word] (any case) is in the dictionary or was learned. */
    fun isKnown(word: String): Boolean {
        val key = word.lowercase()
        return indexOf(key) >= 0 || learned.contains(key)
    }

    private fun indexOf(key: String): Int {
        val k = keys
        val i = Arrays.binarySearch(k, key)
        return if (i >= 0) i else -1
    }

    private fun formAt(i: Int): String = forms[i] ?: keys[i]

    // ---------------------------------------------------------------- analysis

    fun analyze(typed: String, deep: Boolean): Result {
        val none = Result(typed, emptyList(), null)
        if (!ready || typed.isEmpty() || typed.length > MAX_WORD) return none
        if (!typed.all { it.isLetter() || it == '\'' } || typed.startsWith('\'')) return none

        val allCaps = typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() }
        val mixedCase = !allCaps && typed.drop(1).any { it.isUpperCase() }
        val key = typed.lowercase()
        val idx = indexOf(key)
        val known = idx >= 0 || learned.contains(key)

        val corrections = if (known || key.length < 2) emptyList() else corrections(key, deep)
        val completions = completions(key)

        var autocorrect: String? = null
        val split = SPLITS[key]
        if (split != null && !allCaps && !mixedCase && !learned.contains(key)) {
            autocorrect = applyCase(typed, split)
        } else if (!allCaps && !mixedCase && !learned.contains(key)) {
            if (idx >= 0) {
                // A real word that is normally capitalised: "i" -> "I", "monday" -> "Monday".
                val form = formAt(idx)
                if (form != key && typed == key && scores[idx] >= MIN_CAPITALIZE_SCORE) autocorrect = form
            } else if (corrections.isNotEmpty()) {
                val best = corrections[0]
                val cost = best.second
                val score = best.first.value + cost
                val ok = when {
                    key.length == 2 -> cost <= 130 && score >= 500
                    else -> cost <= (if (key.length >= 6) 300 else 280) && best.first.value >= MIN_AUTOCORRECT_VALUE
                }
                // "tomo" could be "too" or the start of "tomorrow": too close to call, so leave it.
                val longer = completions.firstOrNull()
                val ambiguous = longer != null && longer.form != best.first.form &&
                    longer.value >= best.first.value - AMBIGUOUS_MARGIN
                if (ok && !ambiguous) autocorrect = applyCase(typed, best.first.form)
            }
        }

        val merged = LinkedHashMap<String, Int>()
        corrections.forEach { (c, _) -> merged.merge(c.form, c.value, ::maxOf) }
        completions.forEach { c -> merged.merge(c.form, c.value, ::maxOf) }
        val ranked = merged.entries.sortedByDescending { it.value }.map { applyCase(typed, it.key) }
        val suggestions = buildList {
            autocorrect?.let { add(it) }
            ranked.forEach { w -> if (w != typed && w !in this) add(w) }
        }.take(MAX_SUGGESTIONS)
        return Result(typed, suggestions, autocorrect)
    }

    /** Words starting with [prefix], most common first. */
    private fun completions(prefix: String): List<Cand> {
        val k = keys
        var i = Arrays.binarySearch(k, prefix)
        if (i < 0) i = -i - 1
        val top = ArrayList<Cand>(MAX_SUGGESTIONS + 1)
        var scanned = 0
        while (i < k.size && scanned < MAX_PREFIX_SCAN && k[i].startsWith(prefix)) {
            if (k[i].length > prefix.length) {
                // Small penalty per extra letter: "the" before "these" when typing "th".
                val value = scores[i] - COMPLETION_PENALTY - (k[i].length - prefix.length) * 6
                insertTop(top, Cand(formAt(i), value))
            }
            i++
            scanned++
        }
        learned.subSet(prefix, true, prefix + '￿', true).forEach { w ->
            if (w.length > prefix.length) {
                insertTop(top, Cand(w, LEARNED_SCORE - COMPLETION_PENALTY - (w.length - prefix.length) * 6))
            }
        }
        return top
    }

    private fun insertTop(top: ArrayList<Cand>, c: Cand) {
        if (top.size == MAX_SUGGESTIONS && top.last().value >= c.value) return
        var pos = top.indexOfFirst { it.value < c.value }
        if (pos < 0) pos = top.size
        top.add(pos, c)
        if (top.size > MAX_SUGGESTIONS) top.removeAt(top.size - 1)
    }

    /** Known words one (or, with [deep], two) typing mistakes away, best first, with their cost. */
    private fun corrections(key: String, deep: Boolean): List<Pair<Cand, Int>> {
        val best = HashMap<String, Int>() // word key -> lowest cost
        val firstEdits = HashMap<String, Int>()
        forEachEdit(key, MAX_TOTAL_COST) { v, cost ->
            val prev = firstEdits[v]
            if (prev == null || cost < prev) firstEdits[v] = cost
        }
        for ((v, cost) in firstEdits) if (isCandidate(v)) best.merge(v, cost, ::minOf)
        if (deep && key.length >= 4) {
            for ((v1, c1) in firstEdits) {
                // Only build second edits that can still fit the budget: that keeps this fast.
                val budget = MAX_TOTAL_COST - SECOND_EDIT_PENALTY - c1
                if (budget < 0) continue
                forEachEdit(v1, budget) { v2, c2 ->
                    val total = c1 + c2 + SECOND_EDIT_PENALTY
                    if (total <= MAX_TOTAL_COST && v2 != key && isCandidate(v2)) best.merge(v2, total, ::minOf)
                }
            }
        }
        return best.map { (w, cost) ->
            val i = indexOf(w)
            val score = if (i >= 0) scores[i] else LEARNED_SCORE
            val form = if (i >= 0) formAt(i) else w
            // Only a missing apostrophe ("youre" -> "you're"): almost certainly what was meant.
            val bonus = if (cost == 0) APOSTROPHE_BONUS else 0
            Cand(form, score - cost + bonus) to cost
        }.sortedByDescending { it.first.value }.take(MAX_SUGGESTIONS)
    }

    private fun isCandidate(v: String) = indexOf(v) >= 0 || learned.contains(v)

    /**
     * Every string one typing mistake away from [w], with how likely that mistake is (lower
     * cost = more likely). Hitting a neighbouring key, swapping two letters or missing an
     * apostrophe are cheap; random letters are expensive. Edits costing more than [maxCost]
     * are skipped before their string is built.
     */
    private inline fun forEachEdit(w: String, maxCost: Int, emit: (String, Int) -> Unit) {
        val n = w.length
        for (i in 0 until n) {
            // The user typed an extra letter at i.
            val c = w[i]
            var cost = when {
                (i > 0 && w[i - 1] == c) || (i < n - 1 && w[i + 1] == c) -> 100
                (i > 0 && near(w[i - 1], c)) || (i < n - 1 && near(w[i + 1], c)) -> 130
                else -> 180
            }
            if (i == 0) cost += FIRST_LETTER_PENALTY
            if (cost <= maxCost) emit(w.removeRange(i, i + 1), cost)
        }
        if (TRANSPOSE_COST <= maxCost) {
            for (i in 0 until n - 1) {
                if (w[i] == w[i + 1]) continue
                val chars = w.toCharArray()
                chars[i] = w[i + 1]
                chars[i + 1] = w[i]
                emit(String(chars), TRANSPOSE_COST)
            }
        }
        val chars = w.toCharArray()
        for (i in 0 until n) {
            val orig = w[i]
            for (c in 'a'..'z') {
                if (c == orig) continue
                var cost = when {
                    near(orig, c) -> 110
                    isVowel(orig) && isVowel(c) -> 170
                    else -> 250
                }
                if (i == 0) cost += FIRST_LETTER_PENALTY
                if (cost > maxCost) continue
                chars[i] = c
                emit(String(chars), cost)
            }
            chars[i] = orig
        }
        val apostrophe = '\'' !in w
        for (i in 0..n) {
            for (c in 'a'..'z') {
                var cost = if ((i > 0 && w[i - 1] == c) || (i < n && w[i] == c)) 110 else 170
                if (i == 0) cost += FIRST_LETTER_PENALTY
                if (cost <= maxCost) emit(w.substring(0, i) + c + w.substring(i), cost)
            }
            if (apostrophe && i in 1 until n) emit(w.substring(0, i) + "'" + w.substring(i), 0) // dont -> don't
        }
    }

    companion object {
        private const val DICT_ASSET = "dict_en.txt"
        private const val MAX_WORD = 30
        private const val MAX_SUGGESTIONS = 4
        private const val MAX_PREFIX_SCAN = 25_000
        private const val COMPLETION_PENALTY = 40
        /** Words the user typed often or kept: ranked like common dictionary words. */
        private const val LEARNED_SCORE = 820
        private const val FIRST_LETTER_PENALTY = 50
        private const val SECOND_EDIT_PENALTY = 80
        private const val TRANSPOSE_COST = 120
        private const val MAX_TOTAL_COST = 300
        private const val APOSTROPHE_BONUS = 300
        /** Rare words ("lug") are suggested but never put in automatically. */
        private const val MIN_AUTOCORRECT_VALUE = 330
        private const val MIN_CAPITALIZE_SCORE = 380
        private const val AMBIGUOUS_MARGIN = 150

        private fun isVowel(c: Char) = c in "aeiouy"

        /** Two words typed as one. */
        private val SPLITS = mapOf(
            "alot" to "a lot", "thankyou" to "thank you", "ofcourse" to "of course",
            "infront" to "in front", "aswell" to "as well", "incase" to "in case",
            "atleast" to "at least", "eachother" to "each other", "noone" to "no one",
        )

        private val NEAR = Array(26) { BooleanArray(26) }

        init {
            val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            fun link(a: Char, b: Char) {
                NEAR[a - 'a'][b - 'a'] = true
                NEAR[b - 'a'][a - 'a'] = true
            }
            rows.forEachIndexed { r, row ->
                row.forEachIndexed { j, c ->
                    if (j + 1 < row.length) link(c, row[j + 1])
                    if (r + 1 < rows.size) {
                        // Each lower row sits half a key to the right of the one above.
                        val below = rows[r + 1]
                        if (j - 1 in below.indices) link(c, below[j - 1])
                        if (j in below.indices) link(c, below[j])
                    }
                }
            }
        }

        /** True if [a] and [b] are next to each other on the QWERTY layout. */
        fun near(a: Char, b: Char): Boolean =
            a in 'a'..'z' && b in 'a'..'z' && NEAR[a - 'a'][b - 'a']

        /** Matches the typed word's capitals: "Teh" -> "The", "TEH" -> "THE", "i" -> "I". */
        fun applyCase(typed: String, word: String): String = when {
            typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> word.uppercase()
            typed.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar { it.uppercaseChar() }
            else -> word
        }
    }
}
