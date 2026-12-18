package com.example.quicktype

import android.content.Context
import java.util.Arrays

/**
 * Phonetic Bangla: turns Bangla typed in English letters ("ami valo achi") into Bangla script
 * (আমি ভালো আছি).
 *
 * Two parts:
 * - A word list (assets/bn_translit.txt, built by tools/build_bangla.py from the Dakshina
 *   dataset): for each English-letter spelling people really type, the Bangla words they meant,
 *   most likely first. It gives the right spelling for common words ("achi" is আছি, not আচি).
 * - Spelling rules ([convert]) for anything not in the list, so every word still turns into
 *   Bangla. Capital letters pick the less common letters: T ট, D ড, N ণ, R ড়, Sh ষ, O ো, I ী, U ূ.
 *
 * Next-word guesses come from assets/next_bn.txt. The lookups are binary searches, quick enough
 * for the UI thread on every key; [completions] scans more and should run in the background.
 */
class BanglaPhonetic(context: Context) {

    private val appContext = context.applicationContext

    /** "roman<TAB>word:score word:score ..." lines, sorted by roman, values parsed on demand. */
    @Volatile private var keys: Array<String> = emptyArray()
    @Volatile private var values: Array<String> = emptyArray()
    @Volatile private var nextKeys: Array<String> = emptyArray()
    @Volatile private var nextValues: Array<String> = emptyArray()

    /** The user's own choices: roman spelling to the Bangla word picked for it last. */
    @Volatile private var picks: Map<String, String> = emptyMap()

    init {
        Thread({ load() }, "QuickType-bangla").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun load() {
        runCatching { readTable(TRANSLIT).let { (k, v) -> values = v; keys = k } }
        runCatching { readTable(NEXT).let { (k, v) -> nextValues = v; nextKeys = k } }
    }

    private fun readTable(asset: String): Pair<Array<String>, Array<String>> {
        val k = ArrayList<String>(100_000)
        val v = ArrayList<String>(100_000)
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
        if (sorted) return keyArr to v.toTypedArray()
        val order = keyArr.indices.sortedBy { keyArr[it] }
        return Array(order.size) { keyArr[order[it]] } to Array(order.size) { v[order[it]] }
    }

    fun setPicks(map: Map<String, String>) {
        picks = map
    }

    private fun parse(value: String): List<Pair<String, Int>> = value.split(' ').mapNotNull { item ->
        val colon = item.lastIndexOf(':')
        if (colon <= 0) null
        else item.substring(0, colon).replace('_', ' ') to (item.substring(colon + 1).toIntOrNull() ?: 0)
    }

    private fun lookup(roman: String): List<Pair<String, Int>> {
        val k = keys
        val i = Arrays.binarySearch(k, roman)
        return if (i >= 0) parse(values[i]) else emptyList()
    }

    /**
     * The Bangla words [roman] may mean, best first; never empty for a non-empty [roman]
     * (the spelling rules always give one). Quick: fine on the UI thread.
     */
    fun candidates(roman: String, max: Int = 6): List<String> {
        if (roman.isEmpty()) return emptyList()
        val key = roman.lowercase()
        val ruled = convert(roman)
        val out = LinkedHashSet<String>()
        picks[roman]?.let { out += it }
        // Capitals ask for particular letters: the rules follow them exactly, so they go first.
        if (roman != key) out += ruled
        lookup(key).forEach { out += it.first }
        out += ruled
        return out.take(max)
    }

    /**
     * Longer words that start like [roman] ("bhalob" gives ভালোবাসা), best first.
     * Scans part of the list: run it off the UI thread.
     */
    fun completions(roman: String, max: Int = 4): List<String> {
        val key = roman.lowercase()
        if (key.length < 2) return emptyList()
        val k = keys
        var i = Arrays.binarySearch(k, key)
        i = if (i >= 0) i + 1 else -i - 1
        val best = HashMap<String, Int>()
        var scanned = 0
        while (i < k.size && scanned < MAX_SCAN && k[i].startsWith(key)) {
            // A longer spelling is a guess at what's still to come: rank it a little lower.
            val penalty = (k[i].length - key.length) * 15
            parse(values[i]).take(3).forEach { (w, s) ->
                val v = s - penalty
                if (v > (best[w] ?: Int.MIN_VALUE)) best[w] = v
            }
            i++
            scanned++
        }
        return best.entries.sortedByDescending { it.value }.take(max).map { it.key }
    }

    /** The Bangla words most likely to follow [prev], best first. */
    fun predict(prev: String, max: Int = 3): List<String> {
        val i = Arrays.binarySearch(nextKeys, prev)
        return if (i >= 0) parse(nextValues[i]).take(max).map { it.first } else emptyList()
    }

    companion object {
        private const val TRANSLIT = "bn_translit.txt"
        private const val NEXT = "next_bn.txt"
        private const val MAX_SCAN = 4000

        private const val HASANTA = '\u09CD'

        private enum class Kind { START, CONSONANT, PHALA, VOWEL, SIGN }

        // Consonants, longest spellings first where they share a start.
        private val CONSONANTS: List<Pair<String, String>> = listOf(
            "kkh" to "ক্ষ", "kh" to "খ", "k" to "ক", "q" to "ক",
            "gh" to "ঘ", "g" to "গ", "Ng" to "ঙ",
            "chh" to "ছ", "ch" to "চ", "c" to "চ",
            "jh" to "ঝ", "j" to "জ", "J" to "জ", "z" to "য", "Z" to "য",
            "Th" to "ঠ", "T" to "ট", "Dh" to "ঢ", "D" to "ড", "N" to "ণ",
            "Rh" to "ঢ়", "R" to "ড়",
            "th" to "থ", "t" to "ত", "dh" to "ধ", "d" to "দ", "n" to "ন",
            "ph" to "ফ", "f" to "ফ", "F" to "ফ", "p" to "প", "P" to "প",
            "bh" to "ভ", "v" to "ভ", "V" to "ভ", "b" to "ব", "B" to "ব", "m" to "ম", "M" to "ম",
            "Y" to "য", "r" to "র", "l" to "ল", "L" to "ল",
            "Sh" to "ষ", "sh" to "শ", "S" to "শ", "s" to "স", "h" to "হ", "H" to "হ",
            "x" to "ক্স", "X" to "ক্স", "K" to "ক", "G" to "গ", "C" to "চ", "Q" to "ক",
        )

        /** Vowels: spelling to (letter on its own, sign after a consonant). */
        private val VOWELS: List<Triple<String, String, String>> = listOf(
            Triple("OI", "ঐ", "ৈ"), Triple("OU", "ঔ", "ৌ"),
            Triple("rri", "ঋ", "ৃ"),
            Triple("ee", "ঈ", "ী"), Triple("oo", "ঊ", "ূ"),
            Triple("a", "আ", "া"), Triple("A", "আ", "া"),
            Triple("O", "ও", "ো"),
            Triple("i", "ই", "ি"), Triple("I", "ঈ", "ী"),
            Triple("u", "উ", "ু"), Triple("U", "ঊ", "ূ"),
            Triple("e", "এ", "ে"), Triple("E", "এ", "ে"),
        )

        private val TOKENS: List<String> =
            (CONSONANTS.map { it.first } + VOWELS.map { it.first } + listOf("ng", "o", "y", "w", "W", "^"))
                .sortedByDescending { it.length }

        private val consonantOf = CONSONANTS.toMap()
        private val vowelOf = VOWELS.associate { it.first to (it.second to it.third) }

        /**
         * Spelling rules: [roman] in Bangla letters. Consonants next to each other join
         * (প্র, স্ত); "o" after a consonant is the built-in vowel, except at the end of a
         * word, where it is ো (ভালো). Anything that isn't a letter is kept as it is.
         */
        fun convert(roman: String): String {
            val out = StringBuilder(roman.length * 2)
            var kind = Kind.START
            var i = 0
            while (i < roman.length) {
                val tok = TOKENS.firstOrNull { roman.startsWith(it, i) }
                if (tok == null) {
                    out.append(roman[i])
                    kind = Kind.START
                    i++
                    continue
                }
                val last = i + tok.length >= roman.length
                when {
                    tok == "^" -> {
                        out.append('ঁ')
                    }
                    tok == "ng" -> {
                        out.append('ং')
                        kind = Kind.SIGN
                    }
                    tok == "y" -> if (kind == Kind.CONSONANT) {
                        out.append(HASANTA).append('য') // য-ফলা: ব্যাংক
                        kind = Kind.PHALA
                    } else {
                        out.append("য়")
                        kind = Kind.CONSONANT
                    }
                    tok == "w" || tok == "W" -> {
                        out.append('ও')
                        kind = Kind.VOWEL
                    }
                    tok == "o" -> {
                        if (kind == Kind.CONSONANT || kind == Kind.PHALA) {
                            if (last) out.append('ো')
                        } else {
                            out.append('অ')
                        }
                        kind = Kind.VOWEL
                    }
                    consonantOf.containsKey(tok) -> {
                        if (kind == Kind.CONSONANT) out.append(HASANTA)
                        out.append(consonantOf.getValue(tok))
                        kind = Kind.CONSONANT
                    }
                    else -> {
                        val (alone, sign) = vowelOf.getValue(tok)
                        out.append(if (kind == Kind.CONSONANT || kind == Kind.PHALA) sign else alone)
                        kind = Kind.VOWEL
                    }
                }
                i += tok.length
            }
            return out.toString()
        }
    }
}
