package com.example.quicktype

import android.os.Handler

/**
 * Holding backspace, as on an iPhone: one letter at once, then letter by letter, and after
 * [LETTERS] letters whole words at a time until the finger lifts.
 */
class HoldToDelete(
    private val handler: Handler,
    private val deleteLetter: () -> Unit,
    private val deleteWord: () -> Unit,
    /** Called on press, before anything is deleted. */
    private val onStart: () -> Unit = {},
    /** Called when the finger lifts after whole words were deleted. */
    private val onWordsDeleted: () -> Unit = {},
) {
    private var letters = 0
    private var wordsDeleted = false

    private val step = object : Runnable {
        override fun run() {
            if (letters < LETTERS) {
                letters++
                deleteLetter()
                handler.postDelayed(this, if (letters < LETTERS) LETTER_MS else WORD_MS)
            } else {
                wordsDeleted = true
                deleteWord()
                handler.postDelayed(this, WORD_MS)
            }
        }
    }

    fun start() {
        stop()
        letters = 0
        onStart()
        deleteLetter()
        handler.postDelayed(step, DELAY_MS)
    }

    fun stop() {
        handler.removeCallbacks(step)
        if (!wordsDeleted) return
        wordsDeleted = false
        onWordsDeleted()
    }

    companion object {
        private const val DELAY_MS = 400L
        private const val LETTER_MS = 50L
        private const val WORD_MS = 150L
        /** Letters deleted one by one while holding (about a second) before words start. */
        private const val LETTERS = 20

        /** Letters read back to find the word; a longer run without spaces goes in pieces. */
        const val LOOK_BACK = 64

        /**
         * How many characters to delete from the end of [before] to remove the last word and the
         * spaces after it. A line break goes on its own, so a hold doesn't jump between lines.
         */
        fun wordLength(before: CharSequence): Int {
            var i = before.length
            while (i > 0 && before[i - 1].isWhitespace() && before[i - 1] != '\n') i--
            if (i > 0 && before[i - 1] == '\n') return if (i < before.length) before.length - i else 1
            while (i > 0 && !before[i - 1].isWhitespace()) i--
            // The look-back may have cut an emoji in half: leave that one for the next step.
            if (i == 0 && before.length > 1 && before[0].isLowSurrogate()) i = 1
            return before.length - i
        }
    }
}
