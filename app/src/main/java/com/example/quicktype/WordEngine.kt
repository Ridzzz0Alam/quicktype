package com.example.quicktype

import android.content.Context
import java.util.Arrays
import java.util.concurrent.ConcurrentSkipListSet

/**
 * Offline autocorrect, word suggestions and next-word guesses, for English and for Banglish
 * (Bangla written in English letters). An engine made for another [language] ("de", "es") uses
 * that language's dict_<code>.txt and next_<code>.txt instead (tools/build_european.py).
 *
 * Word lists (built by tools/build_dictionary.py and tools/build_wordlists.py):
 * - assets/dict_en.txt, assets/dict_banglish.txt: "word<TAB>score" per line, sorted by the
 *   lowercase word, so they can be binary-searched without sorting on the phone.
 * - assets/next_en.txt, assets/next_banglish.txt: "word<TAB>next:score next:score ...", the
 *   most likely words to follow each word.
 * Scores run from about 300 (rare) to 1000 (most common). Everything runs on the phone.
 *
 * The word before the one being typed decides the language: after a Banglish word, Banglish
 * words rank first and may be put in by autocorrect; otherwise English does, and Banglish words
 * are only suggested. Common Banglish words are never "corrected" into English.
 *
 * [analyze] can take a few milliseconds (more with [deep]), so the keyboard calls it on a
 * background thread while typing and only does the quick version on the UI thread at space.
 */
class WordEngine(context: Context, private val language: String = "en") {

    /** What the keyboard shows and does for one typed word. */
    class Result(
        val typed: String,
        /** Best first; never contains [typed] itself. */
        val suggestions: List<String>,
        /** Replace [typed] with this at space, or null to leave it. */
        val autocorrect: String?,
    )

    /** A candidate word. [auto]: autocorrect may put it in (not just suggest it). */
    private class Cand(val form: String, val value: Int, val auto: Boolean = true)

    /** One sorted word list. */
    private class Lexicon(
        val keys: Array<String> = emptyArray(),
        /** Only set when the word isn't all lowercase ("I", "Monday", "I'm"). */
        val forms: Array<String?> = emptyArray(),
        val scores: IntArray = IntArray(0),
    ) {
        fun indexOf(key: String): Int {
            val i = Arrays.binarySearch(keys, key)
            return if (i >= 0) i else -1
        }
        fun formAt(i: Int): String = forms[i] ?: keys[i]
    }

    /** "word -> likely next words", kept as the raw text of each line until it's asked for. */
    private class NextTable(val keys: Array<String> = emptyArray(), val values: Array<String> = emptyArray()) {
        /** The words that follow [prev], most likely first, with their scores. */
        fun lookup(prev: String): List<Pair<String, Int>> {
            val i = Arrays.binarySearch(keys, prev)
            if (i < 0) return emptyList()
            return values[i].split(' ').mapNotNull { item ->
                val colon = item.lastIndexOf(':')
                if (colon <= 0) null else item.substring(0, colon) to (item.substring(colon + 1).toIntOrNull() ?: 0)
            }
        }
        fun score(prev: String, next: String): Int = lookup(prev).firstOrNull { it.first == next }?.second ?: 0
    }

    /** Which language the sentence is in, judged from the previous word. */
    private enum class Lang { NONE, ENGLISH, BANGLISH }

    private val appContext = context.applicationContext

    /** English also knows Banglish; another language ("de", "es") has only its own words in [en]. */
    private val english = language == "en"

    /** Letters besides a-z this language's words use, tried when fixing typos. */
    private val extraLetters: CharArray = when (language) {
        "de" -> charArrayOf('ä', 'ö', 'ü', 'ß')
        "es" -> charArrayOf('á', 'é', 'í', 'ó', 'ú', 'ü', 'ñ')
        else -> CharArray(0)
    }

    /** Neighbouring keys on this language's layout (German swaps y and z; both have extra keys). */
    private val nearTable: Array<BooleanArray> = when (language) {
        "de" -> buildNear(listOf("qwertzuiopü", "asdfghjklöä", "yxcvbnm"))
        "es" -> buildNear(listOf("qwertyuiop", "asdfghjklñ", "zxcvbnm"))
        else -> NEAR
    }

    private fun near(a: Char, b: Char): Boolean =
        a.code < NEAR_SIZE && b.code < NEAR_SIZE && nearTable[a.code][b.code]

    @Volatile private var en = Lexicon()
    @Volatile private var bn = Lexicon()
    @Volatile private var nextEn = NextTable()
    @Volatile private var nextBn = NextTable()
    @Volatile var ready = false
        private set

    /** The user's own words (kept after a correction, or typed often): never corrected, also suggested. */
    private val learned = ConcurrentSkipListSet<String>()

    init {
        Thread({ load() }, "QuickType-dictionary").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun load() {
        if (!english) {
            runCatching {
                en = readLexicon("dict_$language.txt")
                ready = true
            }
            runCatching { nextEn = readNext("next_$language.txt") }
            return
        }
        runCatching {
            en = readLexicon(DICT_EN)
            ready = true // English first: autocorrect works while the rest loads
        }
        runCatching { bn = readLexicon(DICT_BANGLISH) }
        runCatching { nextEn = readNext(NEXT_EN) }
        runCatching { nextBn = readNext(NEXT_BANGLISH) }
    }

    private fun readLexicon(asset: String): Lexicon {
        val k = ArrayList<String>(70_000)
        val f = ArrayList<String?>(70_000)
        var s = IntArray(70_000)
        appContext.assets.open(asset).bufferedReader().useLines { lines ->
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
        return Lexicon(keyArr, formArr, scoreArr)
    }

    private fun readNext(asset: String): NextTable {
        val k = ArrayList<String>(70_000)
        val v = ArrayList<String>(70_000)
        appContext.assets.open(asset).bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val tab = line.indexOf('\t')
                if (tab > 0) {
                    k += line.substring(0, tab)
                    v += line.substring(tab + 1)
                }
            }
        }
        val keyArr = k.toTypedArray()
        val sorted = (1 until keyArr.size).all { keyArr[it - 1] <= keyArr[it] }
        if (sorted) return NextTable(keyArr, v.toTypedArray())
        val order = keyArr.indices.sortedBy { keyArr[it] }
        return NextTable(Array(order.size) { keyArr[order[it]] }, Array(order.size) { v[order[it]] })
    }

    fun setLearned(words: Set<String>) {
        learned.retainAll(words)
        learned.addAll(words)
    }

    /** True if [word] (any case) is an English or Banglish word, or one the user added. */
    fun isKnown(word: String): Boolean {
        val key = word.lowercase()
        return en.indexOf(key) >= 0 || bn.indexOf(key) >= 0 || learned.contains(key)
    }

    /** [word] with its usual capitals ("i" -> "I", "monday" -> "Monday"). */
    fun properForm(word: String): String {
        val i = en.indexOf(word.lowercase())
        return if (i >= 0) en.formAt(i) else word
    }

    /** True if [word] is more likely Banglish than English ("ami", "kemon", "valo"; not "to"). */
    fun isBanglish(word: String): Boolean {
        val key = word.lowercase()
        val b = bn.indexOf(key)
        if (b < 0) return false
        val e = en.indexOf(key)
        return e < 0 || bn.scores[b] > en.scores[e] + 50
    }

    private fun langOf(prev: String?): Lang = when {
        prev.isNullOrEmpty() -> Lang.NONE
        isBanglish(prev) -> Lang.BANGLISH
        else -> Lang.ENGLISH
    }

    /**
     * The words most likely to come after [prev] (any case), best first, at most [max].
     * Empty if there's no guess.
     */
    fun predict(prev: String?, max: Int = 3): List<String> {
        if (!ready || prev.isNullOrEmpty()) return emptyList()
        val key = prev.lowercase()
        val table = if (langOf(key) == Lang.BANGLISH) nextBn else nextEn
        return table.lookup(key).take(max).map { (w, _) ->
            val i = en.indexOf(w)
            if (i >= 0) en.formAt(i) else w
        }
    }

    // ---------------------------------------------------------------- analysis

    /** [prev]: the word before this one in the sentence, if any (picks language and context). */
    fun analyze(typed: String, deep: Boolean, prev: String? = null): Result {
        val none = Result(typed, emptyList(), null)
        if (!ready || typed.isEmpty() || typed.length > MAX_WORD) return none
        if (!typed.all { it.isLetter() || it == '\'' } || typed.startsWith('\'')) return none

        val allCaps = typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() }
        val mixedCase = !allCaps && typed.drop(1).any { it.isUpperCase() }
        val key = typed.lowercase()
        val ctx = Ctx(langOf(prev), prev?.lowercase())
        val idx = en.indexOf(key)
        val b = bn.indexOf(key)
        val bnKnown = b >= 0 && (ctx.lang == Lang.BANGLISH || bn.scores[b] >= BANGLISH_KNOWN_SCORE)
        val known = idx >= 0 || bnKnown || learned.contains(key)

        val corrections = if (known || key.length < 2) emptyList() else corrections(key, deep, ctx)
        val completions = completions(key, ctx)

        var autocorrect: String? = null
        val split = if (english) SPLITS[key] else null
        if (split != null && !allCaps && !mixedCase && !learned.contains(key)) {
            autocorrect = applyCase(typed, split)
        } else if (!allCaps && !mixedCase && !learned.contains(key)) {
            if (idx >= 0 && !bnKnown) {
                // A real word that is normally capitalised: "i" -> "I", "monday" -> "Monday".
                val form = en.formAt(idx)
                if (form != key && typed == key && en.scores[idx] >= MIN_CAPITALIZE_SCORE) autocorrect = form
                sharpSForm(key, idx)?.let { autocorrect = applyCase(typed, it) }
            } else if (!known) {
                val best = corrections.firstOrNull { it.first.auto }
                if (best != null) {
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

    /**
     * "strasse" -> "Straße", "gross" -> "groß": the ss spelling is in the German word list too
     * (it's common online), so it counts as known. It is fixed only if the ß spelling is far more
     * common; pairs that are both real words ("Masse" / "Maße", "Busse" / "Buße") score close.
     */
    private fun sharpSForm(key: String, idx: Int): String? {
        if (language != "de") return null
        var at = key.indexOf("ss")
        while (at >= 0) {
            val i = en.indexOf(key.replaceRange(at, at + 2, "ß"))
            if (i >= 0 && en.scores[i] - en.scores[idx] >= SHARP_S_MARGIN) return en.formAt(i)
            at = key.indexOf("ss", at + 1)
        }
        return null
    }

    private class Ctx(val lang: Lang, val prev: String?)

    /** Extra points when [key] often follows the previous word ("how" -> "many"). */
    private fun nextBonus(key: String, ctx: Ctx): Int {
        val prev = ctx.prev ?: return 0
        val table = if (ctx.lang == Lang.BANGLISH) nextBn else nextEn
        val s = table.score(prev, key)
        return if (s <= NEXT_MIN) 0 else (s - NEXT_MIN) / 3
    }

    private fun englishValue(i: Int, key: String, ctx: Ctx): Int =
        en.scores[i] + nextBonus(key, ctx) - (if (ctx.lang == Lang.BANGLISH) ENGLISH_IN_BANGLISH_PENALTY else 0)

    private fun banglishValue(i: Int, key: String, ctx: Ctx): Int =
        bn.scores[i] + nextBonus(key, ctx) +
            (if (ctx.lang == Lang.BANGLISH) BANGLISH_IN_BANGLISH_BONUS else -BANGLISH_IN_ENGLISH_PENALTY)

    /** Words starting with [prefix], most likely first. */
    private fun completions(prefix: String, ctx: Ctx): List<Cand> {
        val top = ArrayList<Cand>(MAX_SUGGESTIONS + 1)
        fun scan(lex: Lexicon, value: (Int) -> Int) {
            val k = lex.keys
            var i = Arrays.binarySearch(k, prefix)
            if (i < 0) i = -i - 1
            var scanned = 0
            while (i < k.size && scanned < MAX_PREFIX_SCAN && k[i].startsWith(prefix)) {
                if (k[i].length > prefix.length) {
                    // Small penalty per extra letter: "the" before "these" when typing "th".
                    val v = value(i) - COMPLETION_PENALTY - (k[i].length - prefix.length) * 6
                    insertTop(top, Cand(lex.formAt(i), v))
                }
                i++
                scanned++
            }
        }
        scan(en) { englishValue(it, en.keys[it], ctx) }
        scan(bn) { banglishValue(it, bn.keys[it], ctx) }
        learned.subSet(prefix, true, prefix + '\uFFFF', true).forEach { w ->
            if (w.length > prefix.length) {
                insertTop(top, Cand(w, LEARNED_SCORE - COMPLETION_PENALTY - (w.length - prefix.length) * 6))
            }
        }
        return top
    }

    private fun insertTop(top: ArrayList<Cand>, c: Cand) {
        if (top.any { it.form.equals(c.form, ignoreCase = true) && it.value >= c.value }) return
        top.removeAll { it.form.equals(c.form, ignoreCase = true) }
        if (top.size == MAX_SUGGESTIONS && top.last().value >= c.value) return
        var pos = top.indexOfFirst { it.value < c.value }
        if (pos < 0) pos = top.size
        top.add(pos, c)
        if (top.size > MAX_SUGGESTIONS) top.removeAt(top.size - 1)
    }

    /** Known words one (or, with [deep], two) typing mistakes away, best first, with their cost. */
    private fun corrections(key: String, deep: Boolean, ctx: Ctx): List<Pair<Cand, Int>> {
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
        val out = ArrayList<Pair<Cand, Int>>()
        for ((w, cost) in best) {
            // Only a missing apostrophe ("youre" -> "you're"): almost certainly what was meant.
            val bonus = if (cost == 0) APOSTROPHE_BONUS else 0
            val i = en.indexOf(w)
            val b = bn.indexOf(w)
            val candidates = buildList {
                if (i >= 0) add(Cand(en.formAt(i), englishValue(i, w, ctx) - cost + bonus))
                // Banglish words are put in by autocorrect only in a Banglish sentence.
                if (b >= 0) add(Cand(w, banglishValue(b, w, ctx) - cost, auto = ctx.lang == Lang.BANGLISH))
                if (learned.contains(w)) add(Cand(w, LEARNED_SCORE - cost + bonus))
            }
            candidates.maxByOrNull { it.value }?.let { out += it to cost }
            // Keep an English option too, so autocorrect can still use it in English.
            if (i >= 0 && candidates.maxByOrNull { it.value }?.auto == false) {
                out += Cand(en.formAt(i), englishValue(i, w, ctx) - cost + bonus) to cost
            }
        }
        return out.sortedByDescending { it.first.value }.take(MAX_SUGGESTIONS * 2)
    }

    private fun isCandidate(v: String) = en.indexOf(v) >= 0 || bn.indexOf(v) >= 0 || learned.contains(v)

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
        // ss typed for ß ("draussen" -> "draußen").
        if (language == "de" && ACCENT_COST <= maxCost) {
            for (i in 0 until n - 1) {
                if (w[i] == 's' && w[i + 1] == 's') emit(w.substring(0, i) + 'ß' + w.substring(i + 2), ACCENT_COST)
            }
        }
        val chars = w.toCharArray()
        for (i in 0 until n) {
            val orig = w[i]
            for (k in 0 until 26 + extraLetters.size) {
                val c = if (k < 26) 'a' + k else extraLetters[k - 26]
                if (c == orig) continue
                var cost = when {
                    // A missing accent or umlaut ("fur" for "für", "manana" for "mañana"): very likely.
                    plainLetter(c) == plainLetter(orig) -> ACCENT_COST
                    near(orig, c) -> 110
                    isVowel(orig) && isVowel(c) -> 170
                    else -> 250
                }
                if (i == 0 && cost != ACCENT_COST) cost += FIRST_LETTER_PENALTY
                if (cost > maxCost) continue
                chars[i] = c
                emit(String(chars), cost)
            }
            chars[i] = orig
        }
        val apostrophe = english && '\'' !in w
        for (i in 0..n) {
            for (k in 0 until 26 + extraLetters.size) {
                val c = if (k < 26) 'a' + k else extraLetters[k - 26]
                var cost = if ((i > 0 && w[i - 1] == c) || (i < n && w[i] == c)) 110 else 170
                if (i == 0) cost += FIRST_LETTER_PENALTY
                if (cost <= maxCost) emit(w.substring(0, i) + c + w.substring(i), cost)
            }
            if (apostrophe && i in 1 until n) emit(w.substring(0, i) + "'" + w.substring(i), 0) // dont -> don't
        }
    }

    companion object {
        private const val DICT_EN = "dict_en.txt"
        private const val DICT_BANGLISH = "dict_banglish.txt"
        private const val NEXT_EN = "next_en.txt"
        private const val NEXT_BANGLISH = "next_banglish.txt"
        /** A Banglish word this common is never autocorrected, even in an English sentence. */
        private const val BANGLISH_KNOWN_SCORE = 520
        private const val BANGLISH_IN_BANGLISH_BONUS = 60
        private const val BANGLISH_IN_ENGLISH_PENALTY = 180
        private const val ENGLISH_IN_BANGLISH_PENALTY = 120
        /** Next-word scores above this add points to a candidate. */
        private const val NEXT_MIN = 300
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

        /** A missing accent costs about as little as a missing apostrophe in English. */
        private const val ACCENT_COST = 40
        /** How much more common the ß spelling must be to replace a known ss spelling. */
        private const val SHARP_S_MARGIN = 100

        private fun isVowel(c: Char) = plainLetter(c) in "aeiouy"

        /** The letter without its accent or umlaut: á -> a, ö -> o, ñ -> n. */
        private fun plainLetter(c: Char): Char = when (c) {
            'á', 'à', 'â', 'ä' -> 'a'
            'é', 'è', 'ê' -> 'e'
            'í', 'ì', 'î' -> 'i'
            'ó', 'ò', 'ô', 'ö' -> 'o'
            'ú', 'ù', 'û', 'ü' -> 'u'
            'ñ' -> 'n'
            'ß' -> 's'
            else -> c
        }

        /** Two words typed as one. */
        private val SPLITS = mapOf(
            "alot" to "a lot", "thankyou" to "thank you", "ofcourse" to "of course",
            "infront" to "in front", "aswell" to "as well", "incase" to "in case",
            "atleast" to "at least", "eachother" to "each other", "noone" to "no one",
        )

        /** Covers a-z and the accented letters on the German and Spanish keys (ñ ä ö ü). */
        private const val NEAR_SIZE = 256
        private val NEAR = buildNear(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"))

        private fun buildNear(rows: List<String>): Array<BooleanArray> {
            val near = Array(NEAR_SIZE) { BooleanArray(NEAR_SIZE) }
            fun link(a: Char, b: Char) {
                near[a.code][b.code] = true
                near[b.code][a.code] = true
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
            return near
        }

        /** Matches the typed word's capitals: "Teh" -> "The", "TEH" -> "THE", "i" -> "I". */
        fun applyCase(typed: String, word: String): String = when {
            typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> word.uppercase()
            typed.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar { it.uppercaseChar() }
            else -> word
        }
    }
}
