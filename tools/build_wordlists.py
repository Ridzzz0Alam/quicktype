#!/usr/bin/env python3
"""Builds the ranking, next-word and Banglish data for autocorrect and suggestions.

Run after tools/build_dictionary.py (which makes the SCOWL word list):

    python3 tools/build_wordlists.py DATA_DIR

DATA_DIR must hold (see tools/DATA-SOURCES.md for where each comes from and its licence):
    en_50k.txt                     FrequencyWords, OpenSubtitles 2018 English: "word count"
    eng_sentences.tsv.bz2          Tatoeba English sentences: "id<TAB>lang<TAB>text"
    dakshina_dataset_v1.0/bn/...   Dakshina Bengali lexicons and romanized sentences

It rewrites, in app/src/main/assets/:
    dict_en.txt         same words as before (plus a few common ones), scored by real usage
    next_en.txt         "word<TAB>next:score next:score ..." most likely next words
    dict_banglish.txt   Bangla written in English letters, "word<TAB>score"
    next_banglish.txt   next words for Banglish, same format as next_en.txt

Scores use the same scale as dict_en.txt (about 300 = rare ... 1000 = most common), so the
keyboard can compare them directly.
"""
import bz2
import collections
import math
import os
import re
import sys

ASSETS = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets")
WORD = re.compile(r"[a-z]+(?:'[a-z]+)?")

# Pieces of contractions that the subtitle counts treat as words ("don't" -> "don", "t").
# They keep their SCOWL score, so "dont" and "isnt" are still corrected to "don't", "isn't".
CONTRACTION_PIECES = {
    "don", "doesn", "didn", "isn", "aren", "wasn", "weren", "haven", "hasn", "hadn", "wouldn",
    "couldn", "shouldn", "mustn", "needn", "ain", "ll", "ve", "re", "s", "t", "d", "m", "o",
}
MAX_NEXT = 8        # next words kept per word
MIN_PAIR = 2        # a pair must be seen this often
# Everyday words SCOWL doesn't have. Hand-picked: adding words from the usage list brought in
# hundreds of film-subtitle names, and every extra "known" word is one autocorrect won't fix.
EXTRA_EN = """
wifi email emails emoji emojis selfie selfies app apps online offline smartphone laptop website
blog blogger vlog hashtag hashtags whatsapp youtube instagram facebook tiktok google googled
uber zoom covid podcast podcasts streaming livestream screenshot screenshots inbox username
password passwords login logout signup unfollow retweet bday lol omg btw idk tbh imo brb ttyl
gonna wanna gotta kinda sorta yeah yep yup nope okay ok hey hiya bye cuz coz pls plz thx
""".split()
# Proper nouns never become next-word guesses; Tatoeba's examples are full of "Tom" and "Mary".


# Everyday chat Banglish (written for this app). Dakshina's sentences are from Wikipedia, so
# chat words are rare or missing there; these get a high score. Common spellings are listed.
BANGLISH_CHAT = """
ami amra amar amader amake tumi tomra tomar tomader tomake apni apnara apnar apnake se o ora
tar tader take oke ora tara ke kar kake ki kii keno kno kothay kothai kobe kokhon kivabe kibhabe
kemne koto kotokhon konta kon kemon kmn acho aco achen achi aci achhi ache ase achhe asen chilam
chile chilo nai nei na naa hae ha haa hm hmm hu ji jee accha acha achha thik thikache okk
valo bhalo balo vlo valoi bhaloi kharap kharaf onek onk beshi besi kom ektu aktu ekdom shob sob
sobai shobai kichu kisu kicchu kisui kichui keu kew kotha kothaa kaj kam khub khubi
aj aaj ajke aajke kal kalke kaal porshu ekhon akhon ekhuni akhoni pore age agee tarpor tokhon
shokal sokal bikal bikel rat raat rate dupur shondha sondha din dine
khabo khaba khaiso khaicho kheyecho khaisi khaichi kheyechi khawa khaoa khete khai khay
jabo jaba jaccho jaccha jacchi jaitesi jaitechi jao jan jete jai jay asbo ashbo asba ashba
aso asho ashen asen ashchi aschi ashcho ascho ashte aste esho
korbo korba korcho korco korchi korsi korso korteso kortesi kori koro koren korte korechi
korlam korle koira kore koro korish bolbo bolba bolo bolen bolcho bolchi bolsi bolso bollam
dekhbo dekho dekhi dekhlam dekhechi dekhsi jani jano janen janina janish bujhi bujho bujhlam
bujhsi bujhte parbo parba pari paro parina parcho parchi hobe hoibo hoy hoye hoyeche hoise
hoiche hocche hoitese lagbe lage lagse lagche dorkar chai chaai chaitesi chaichi dao dite
diye dibo diba nibo niba nao niye pathao pathabo pathiye ghum ghumao ghumabo ghumai
bhai vai bhaiya vaiya apu apa bon baba ma ammu abbu amma abba nana nani dada dadi mama
khala chacha fupi bondhu dost bou jamai chele meye baccha manush lok
bari basa basay office school college versity class porikkha poriksha porashona pora
taka poisa kinte kinbo dam bazar rasta gari bus rickshaw cng
bhalobashi valobashi bhalobasha valobasha miss shundor sundor darun oshadharon moja mojar
dhonnobad dhonnobaad thanks shorry sorry maaf
inshallah insha inshaallah alhamdulillah mashallah mashaallah subhanallah assalamualaikum
salam walaikum allah hafez khoda
""".split()
BANGLISH_PAIRS = """
kemon acho|kemon achen|kemon aso|ki koro|ki korcho|ki korso|ki khobor|ki obostha|ki hoise
ki hoyeche|ki holo|valo achi|bhalo achi|valo aso|ami valo|ami bhalo|tumi kemon|apni kemon
kothay acho|kothay jaccho|kothay jao|kokhon asbe|kobe asbe|khaiso ki|khaicho ki|kheyecho ki
ami jani|ami janina|ami bujhi|ami bujhlam|ami korbo|ami jabo|ami asbo|ami khabo|ami chai
tumi ki|tumi koi|tumi kothay|apni ki|onek valo|onek bhalo|onek dhonnobad|khub valo|khub bhalo
thik ache|thik aache|accha thik|ekhon ki|ekhon kothay|pore kotha|pore bolbo|kal dekha
dekha hobe|kotha hobe|kotha bolbo|bhalo theko|valo theko|bhalo thakish|allah hafez|khoda hafez
assalamualaikum bhai|walaikum salam|inshallah hobe|miss korchi|miss kori|bhalobashi tomake
valobashi tomake|ami tomake|tomake bhalobashi|tomake valobashi|ghumao ekhon|ghumabo ekhon
""".replace("\n", "|").split("|")

# Words that are common in English too ("bus", "rate", "pray") count as English, so an English
# sentence doesn't switch to Banglish after them. These few are Banglish first all the same.
BANGLISH_OVER_ENGLISH = set("na ba se tara jan khan allah ki ami ar je ek".split())
COMMON_ENGLISH = 600


def usage_score(count):
    """Real-usage count -> dictionary score (count 10 -> 300, 1M -> 850, 30M -> ~1010)."""
    return max(300, min(990, round(300 + 110 * (math.log10(max(count, 1)) - 1))))


def pair_score(count, total):
    """How likely the next word is, 100..1000, from its share of everything after the word."""
    share = count / total
    return max(100, min(1000, round(1000 + 300 * math.log10(share))))


def read_dict(path):
    words = []  # (form, score), in file order
    with open(path, encoding="utf-8") as f:
        for line in f:
            form, _, score = line.rstrip("\n").partition("\t")
            if form:
                words.append((form, int(score or 0)))
    return words


def write_dict(path, entries):
    entries = sorted(entries, key=lambda e: (e[0].lower(), e[0]))
    with open(path, "w", encoding="utf-8") as f:
        for form, score in entries:
            f.write(f"{form}\t{score}\n")


def write_next(path, pairs, vocabulary, min_pair=MIN_PAIR):
    with open(path, "w", encoding="utf-8") as f:
        for prev in sorted(pairs):
            nexts = pairs[prev]
            total = sum(nexts.values())
            best = [(w, c) for w, c in nexts.most_common() if c >= min_pair and w in vocabulary][:MAX_NEXT]
            if best:
                f.write(prev + "\t" + " ".join(f"{w}:{pair_score(c, total)}" for w, c in best) + "\n")


def english(data_dir):
    dict_path = os.path.join(ASSETS, "dict_en.txt")
    old = read_dict(dict_path)
    keys = {form.lower() for form, _ in old}

    usage = {}
    with open(os.path.join(data_dir, "en_50k.txt"), encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) == 2 and parts[1].isdigit():
                usage[parts[0]] = int(parts[1])

    def apostrophe_form_exists(w):
        return any(w[:i] + "'" + w[i:] in keys for i in range(1, len(w)))

    entries = []
    for form, score in old:
        key = form.lower()
        if key in CONTRACTION_PIECES or key not in usage:
            # Not in everyday speech: still suggested, but rarely put in automatically.
            new = score if key in CONTRACTION_PIECES else min(score, 360)
        else:
            new = usage_score(usage[key])
        if score >= 700:  # the hand-ranked top words of build_dictionary.py stay on top
            new = max(new, score)
        entries.append((form, new))

    added = 0
    for w in EXTRA_EN:
        if w in keys or apostrophe_form_exists(w):
            continue
        entries.append((w, max(usage_score(usage.get(w, 0)), 560)))
        keys.add(w)
        added += 1
    write_dict(dict_path, entries)

    # Next-word guesses only among plain words: no names, places or months ("Tom", "Paris").
    proper = {form.lower() for form, _ in entries if form != form.lower() and not form.startswith("I")}
    proper |= {"tom", "mary", "john", "alice", "bob"}
    plain = keys - proper

    pairs = collections.defaultdict(collections.Counter)
    with bz2.open(os.path.join(data_dir, "eng_sentences.tsv.bz2"), "rt", encoding="utf-8") as f:
        for line in f:
            text = line.rstrip("\n").split("\t")[-1].lower().replace("’", "'")
            # Split at sentence punctuation so pairs never cross ". " or ", ".
            for part in re.split(r"[.,!?;:\"()]+", text):
                tokens = WORD.findall(part)
                for a, b in zip(tokens, tokens[1:]):
                    pairs[a][b] += 1
    write_next(os.path.join(ASSETS, "next_en.txt"), pairs, plain)
    print(f"English: {len(entries)} words ({added} added), {len(pairs)} words with next words")


def banglish(data_dir):
    bn = os.path.join(data_dir, "dakshina_dataset_v1.0", "bn")
    counts = collections.Counter()
    # Lexicon: native word, a romanization someone typed for it, how many people typed it.
    for name in ("train", "dev", "test"):
        with open(os.path.join(bn, "lexicons", f"bn.translit.sampled.{name}.tsv"), encoding="utf-8") as f:
            for line in f:
                parts = line.rstrip("\n").split("\t")
                if len(parts) == 3 and parts[2].isdigit():
                    counts[parts[1].lower()] += int(parts[2])
    # Romanized Wikipedia sentences as people typed them: real word use and word pairs.
    pairs = collections.defaultdict(collections.Counter)
    sentence_counts = collections.Counter()
    with open(os.path.join(bn, "romanized", "bn.romanized.rejoined.tsv"), encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 2:
                continue
            for part in re.split(r"[.,!?;:\"()|]+", parts[1].lower()):
                tokens = [t for t in WORD.findall(part) if "'" not in t]
                sentence_counts.update(tokens)
                for a, b in zip(tokens, tokens[1:]):
                    pairs[a][b] += 1

    for pair in BANGLISH_PAIRS:
        a, _, b = pair.strip().partition(" ")
        if a and b:
            pairs[a][b] += 50  # everyday phrases rank above the Wikipedia pairs
    entries = {}
    for w in BANGLISH_CHAT:
        entries[w] = 760
    for w in set(counts) | set(sentence_counts):
        if w in entries:
            continue
        if not (w.isascii() and w.isalpha() and 2 <= len(w) <= 20):
            continue
        n = counts[w] + 3 * sentence_counts[w]
        if n < 3:
            continue  # spelled this way only once or twice: too likely to be a typo
        entries[w] = max(300, min(900, round(300 + 170 * math.log10(n))))
    english_scores = {}
    for form, score in read_dict(os.path.join(ASSETS, "dict_en.txt")):
        english_scores[form.lower()] = max(english_scores.get(form.lower(), 0), score)
    for w, score in entries.items():
        e = english_scores.get(w, 0)
        if e >= COMMON_ENGLISH and w not in BANGLISH_OVER_ENGLISH:
            entries[w] = min(score, e)  # still suggested in Banglish, but no longer "more Banglish"
    write_dict(os.path.join(ASSETS, "dict_banglish.txt"), entries.items())
    write_next(os.path.join(ASSETS, "next_banglish.txt"), pairs, set(entries), min_pair=3)
    print(f"Banglish: {len(entries)} words, {len(pairs)} words with next words")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    english(sys.argv[1])
    banglish(sys.argv[1])
