#!/usr/bin/env python3
"""Builds the German and Spanish word data for autocorrect and suggestions.

    python3 tools/build_european.py DATA_DIR

DATA_DIR must hold (see tools/DATA-SOURCES.md for where each comes from and its licence):
    de_50k.txt, es_50k.txt                       FrequencyWords, OpenSubtitles 2018: "word count"
    deu_sentences.tsv.bz2, spa_sentences.tsv.bz2 Tatoeba sentences: "id<TAB>lang<TAB>text"

It writes, in app/src/main/assets/:
    dict_de.txt, dict_es.txt   "word<TAB>score", same scale as dict_en.txt (300 rare ... 1000)
    next_de.txt, next_es.txt   "word<TAB>next:score next:score ..." most likely next words

The usage list gives the words and how common they are. Tatoeba sentences give the next words
and the capitals: a word written with a capital in the middle of sentences most of the time
("Haus", "Madrid") is stored with it, so the keyboard puts the capital in.
"""
import bz2
import collections
import os
import re
import sys

sys.path.insert(0, os.path.dirname(__file__))
from build_wordlists import ASSETS, usage_score, write_dict, write_next  # noqa: E402

LANGS = {
    # code: (usage file, Tatoeba file, letters a word may use)
    "de": ("de_50k.txt", "deu_sentences.tsv.bz2", "a-zäöüß"),
    "es": ("es_50k.txt", "spa_sentences.tsv.bz2", "a-záéíóúüñ"),
}
MIN_COUNT = 20      # seen fewer times in the subtitles: more likely a typo or a name
MIN_CAPS_SEEN = 3   # mid-sentence sightings needed before trusting a capital
TWIN_RATIO = 8      # an accented twin this many times more common replaces the plain spelling
CAPS_SHARE = 0.7    # share of mid-sentence sightings with a capital that makes it a capital word


def build(code, data_dir):
    usage_file, sentences_file, letters = LANGS[code]
    word_re = re.compile(f"^[{letters}]+$")
    token_re = re.compile(f"[{letters}A-ZÄÖÜÁÉÍÓÚÑ]+", re.IGNORECASE)

    usage = {}
    with open(os.path.join(data_dir, usage_file), encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) == 2 and parts[1].isdigit() and int(parts[1]) >= MIN_COUNT:
                w = parts[0].lower()
                if word_re.match(w) and (len(w) > 1 or w in "aeoyu"):
                    usage[w] = usage.get(w, 0) + int(parts[1])

    # Subtitles often leave accents out ("fur" for "für"). A plain spelling far rarer than its
    # accented twin is dropped, so autocorrect puts the accent in instead of keeping the typo.
    plain = str.maketrans("áéíóúüñäöü", "aeiouunaou")
    best_twin = collections.Counter()
    for w, count in usage.items():
        if w.translate(plain) != w:
            best_twin[w.translate(plain)] = max(best_twin[w.translate(plain)], count)
    dropped = [w for w in usage if best_twin[w] >= TWIN_RATIO * usage[w]]
    for w in dropped:
        del usage[w]

    caps = collections.Counter()
    seen = collections.Counter()
    pairs = collections.defaultdict(collections.Counter)
    with bz2.open(os.path.join(data_dir, sentences_file), "rt", encoding="utf-8") as f:
        for line in f:
            text = line.rstrip("\n").split("\t")[-1]
            for part in re.split(r"[.,!?;:\"()¿¡«»„“”]+", text):
                tokens = token_re.findall(part)
                for i, t in enumerate(tokens):
                    low = t.lower()
                    if i > 0:  # the first word of a sentence is capitalised anyway
                        seen[low] += 1
                        if t[0].isupper() and not t.isupper():
                            caps[low] += 1
                low_tokens = [t.lower() for t in tokens]
                for a, b in zip(low_tokens, low_tokens[1:]):
                    pairs[a][b] += 1

    entries = []
    capital = set()
    for w, count in usage.items():
        form = w
        if seen[w] >= MIN_CAPS_SEEN and caps[w] >= CAPS_SHARE * seen[w]:
            form = w[0].upper() + w[1:]
            capital.add(w)
        entries.append((form, usage_score(count)))
    write_dict(os.path.join(ASSETS, f"dict_{code}.txt"), entries)

    # Next-word guesses only among words the dictionary has; names ("Tom", "Maria") are left out.
    names = {"tom", "mary", "maria", "john", "alice", "bob", "juan"}
    vocabulary = set(usage) - names
    if code != "de":
        vocabulary -= capital  # in Spanish only names and places have capitals; German nouns do too
    write_next(os.path.join(ASSETS, f"next_{code}.txt"), pairs, vocabulary)
    print(f"{code}: {len(entries)} words ({len(capital)} with a capital, {len(dropped)} accentless typos dropped), {len(pairs)} words with next words")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    for c in LANGS:
        build(c, sys.argv[1])
