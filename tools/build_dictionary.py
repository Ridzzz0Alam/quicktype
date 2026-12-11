#!/usr/bin/env python3
"""Builds app/src/main/assets/dict_en.txt, the word list for autocorrect and suggestions.

Usage:
    python3 tools/build_dictionary.py /path/to/scowl-2020.12.07/final

Input: SCOWL "final" word lists (http://wordlist.aspell.net/, see SCOWL-LICENSE.txt). The level
of each list (10 = most common ... 50 = less common) becomes the word's base score. On top of
that, TOP_WORDS (a hand-written list of the most used English and chat words, roughly in order)
gives the most common words higher scores, so suggestions show "the" before "thee".

Output: one word per line, "word<TAB>score", sorted by the lowercase word, so the keyboard can
binary-search it without sorting on the phone.
"""
import os
import sys

LEVEL_SCORE = {10: 600, 20: 500, 35: 420, 40: 340, 50: 260}
LISTS = ["english-words", "american-words", "british-words", "english-upper", "american-upper",
         "british-upper", "english-contractions"]
CONTRACTION_MAX_LEVEL = 35  # the rest are words like "ne'er" and "ha'penny"

# Most used words first. Written for this app; extra chat words keep them from being "corrected".
TOP_WORDS = """
the I to and a you it of is that in my me for this be have on not do so we with are but
just was your what like can all if know it's I'm don't get be at no yes he she they will
or up out how one about there go now good love think see time want then from them when
here would really because well her him his oh ok okay going more back got make day
right some been an too need come say only did why still very thanks thank who much
can't by our where tell even way people going something sure us its am had were today
yeah has let should could take never always also sorry work tomorrow please hey hi
hello again new any after over off home other first than give their these those wait
mean feel little many look next before into last same night down most life find nice
said doing great call talk soon maybe help long thing things week each better through
year lot every while try which last let's that's what's there's he's she's didn't
doesn't isn't won't wouldn't couldn't shouldn't wasn't weren't haven't hasn't I'll I've
I'd you're you've you'll they're we're we'll gonna wanna gotta lol haha hahaha hmm yep
nope yay wow omg btw idk tbh imo asap pls cool alright fine happy bad best done
someone everyone anything everything nothing message phone send sent meet meeting
later morning evening tonight weekend friend friends family school class exam study
""".split()

EXTRA_WORDS = """lol haha hahaha hmm yep nope yay omg btw idk tbh imo asap pls plz thx ty np ok okay
gonna wanna gotta email emails online app apps ur abt tmrw tmr nite luv gud rn bc cuz coz ngl fr
wyd hbu brb ttyl dm dms ig lmao lmk smh bro sis ya yh""".split()

# Typed without an apostrophe these are nearly always the contraction ("whats" -> "what's").
EXCLUDE = {"whats", "hes", "shes", "wheres", "hows"}


def read_list(path):
    with open(path, encoding="latin-1") as f:
        for line in f:
            w = line.strip()
            if w:
                yield w


def main(final_dir, out_path):
    words = {}  # canonical -> score

    def add(word, score):
        if words.get(word, -1) < score:
            words[word] = score

    for name in LISTS:
        for level, score in LEVEL_SCORE.items():
            path = os.path.join(final_dir, f"{name}.{level}")
            if not os.path.exists(path):
                continue
            if name == "english-contractions" and level > CONTRACTION_MAX_LEVEL:
                continue
            for w in read_list(path):
                if w.endswith("'s") or (len(w) > 1 and w.isupper()):
                    continue  # possessives and abbreviations
                if name != "english-contractions" and "'" in w:
                    continue
                # Shorter words are more common on average: a small tie-breaker inside a level.
                add(w, score - min(len(w), 15) * 4)

    for w in EXCLUDE:
        words.pop(w, None)
    for w in EXTRA_WORDS:
        add(w, 520)
    for rank, w in enumerate(TOP_WORDS):
        add(w, max(1000 - rank, 650))

    # One entry per lowercase key. If a word exists in lowercase ("polish" and "Polish"), the
    # lowercase one wins, so ordinary words are never capitalised by autocorrect.
    by_key = {}
    for w, score in words.items():
        key = w.lower()
        cur = by_key.get(key)
        if cur is None:
            by_key[key] = (w, score)
        else:
            best_form = key if key in (cur[0], w) else cur[0]
            by_key[key] = (best_form, max(cur[1], score))
    by_key["i"] = ("I", 1000)

    with open(out_path, "w", encoding="utf-8") as f:
        for key in sorted(by_key):
            w, score = by_key[key]
            f.write(f"{w}\t{score}\n")
    print(f"{len(by_key)} words -> {out_path}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    out = os.path.join(root, "app", "src", "main", "assets", "dict_en.txt")
    os.makedirs(os.path.dirname(out), exist_ok=True)
    main(sys.argv[1], out)
