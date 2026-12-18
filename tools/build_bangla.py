#!/usr/bin/env python3
"""Builds the data for phonetic Bangla typing (Banglish in, Bangla script out).

    python3 tools/build_bangla.py DATA_DIR

DATA_DIR must hold the Dakshina dataset's Bengali folder (see tools/DATA-SOURCES.md):
    dakshina_dataset_v1.0/bn/lexicons/bn.translit.sampled.{train,dev,test}.tsv
        "native word<TAB>romanization<TAB>how many people typed it that way"
    dakshina_dataset_v1.0/bn/native_script_wikipedia/bn.wiki-filt.train.text.shuf.txt[.gz]
        Bengali Wikipedia sentences, for how common each word is and which words follow which

It writes, in app/src/main/assets/:
    bn_translit.txt   "roman<TAB>বাংলা:score বাংলা:score ...", sorted by roman, best word first
                      ("_" stands for a space, for the few two-word entries)
    next_bn.txt       "বাংলা<TAB>next:score next:score ...", sorted, most likely next word first
"""
import collections
import gzip
import math
import os
import re
import sys

ASSETS = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets")
BN_WORD = re.compile(r"[\u0980-\u09FF\u200C\u200D]+")

MAX_WORDS_PER_ROMAN = 6
MAX_NEXT = 6
MIN_PAIR = 4
NEXT_VOCAB = 40000

# Everyday chat words and the spellings people type for them (written for this app).
# Wikipedia is formal, so chat words are rare there; these rank first for their spellings.
CHAT = """
ami amii=আমি; amra=আমরা; amar amr=আমার; amader amder=আমাদের; amake amk amake=আমাকে
tumi tmi=তুমি; tomra=তোমরা; tomar tmr=তোমার; tomader=তোমাদের; tomake tmk tomay=তোমাকে
apni=আপনি; apnara=আপনারা; apnar=আপনার; apnake=আপনাকে; se she=সে; o=ও; ora=ওরা; tara=তারা
tar=তার; take=তাকে; oke=ওকে; ke=কে; kar=কার; ki kii=কি; keno kno=কেন; kothay kothai koi=কোথায়
kobe=কবে; kokhon=কখন; kivabe kibhabe=কিভাবে; koto=কত; kon=কোন; konta=কোনটা; kemon kmn kamon=কেমন
acho aco=আছো; achen asen=আছেন; achi aci achhi=আছি; ache ase achhe=আছে; chilam=ছিলাম; chilo=ছিল
nai nei=নেই; na naa=না; ha haa hae=হ্যাঁ; hm hmm=হুম; accha acha achha=আচ্ছা; thik=ঠিক
valo bhalo balo vlo=ভালো; valoi bhaloi=ভালোই; kharap=খারাপ; onek onk=অনেক; beshi besi=বেশি
kom=কম; ektu aktu=একটু; ekdom=একদম; shob sob=সব; sobai shobai=সবাই; kichu kisu=কিছু; keu=কেউ
kotha=কথা; kaj=কাজ; khub=খুব; aj aaj=আজ; ajke aajke=আজকে; kal kaal=কাল; kalke=কালকে
ekhon akhon=এখন; ekhuni=এখনই; pore=পরে; age=আগে; tarpor=তারপর; tokhon=তখন; shokal sokal=সকাল
bikal bikel=বিকাল; rat raat=রাত; dupur=দুপুর; din=দিন; khabo=খাবো; kheyecho khaicho khaiso=খেয়েছো
kheyechi khaichi khaisi=খেয়েছি; khawa khaoa=খাওয়া; jabo=যাবো; jaccho=যাচ্ছো; jacchi=যাচ্ছি
jao=যাও; jai=যাই; asbo ashbo=আসবো; aso asho=আসো; asen ashen=আসেন; korbo=করবো; korcho korso=করছো
korchi korsi=করছি; kori=করি; koro=করো; koren=করেন; korte=করতে; korechi=করেছি; kore=করে
bolbo=বলবো; bolo=বলো; bolen=বলেন; dekhbo=দেখবো; dekho=দেখো; dekhi=দেখি; jani=জানি; jano=জানো
janina=জানি না; bujhi=বুঝি; bujhlam=বুঝলাম; parbo=পারবো; pari=পারি; hobe=হবে; hoy=হয়
hoyeche hoiche hoise=হয়েছে; hocche=হচ্ছে; lagbe=লাগবে; lage=লাগে; dorkar=দরকার; chai=চাই
dao=দাও; dibo=দিবো; nibo=নিবো; nao=নাও; ghum=ঘুম; bhai vai=ভাই; bhaiya vaiya=ভাইয়া; apu=আপু
bon=বোন; baba=বাবা; ma=মা; ammu=আম্মু; abbu=আব্বু; bondhu=বন্ধু; bari=বাড়ি; basa basay=বাসা
taka=টাকা; bhalobashi valobashi=ভালোবাসি; bhalobasha valobasha=ভালোবাসা; shundor sundor=সুন্দর
darun=দারুণ; moja=মজা; dhonnobad dhonnobaad dhonyobad=ধন্যবাদ; inshallah=ইনশাআল্লাহ
alhamdulillah=আলহামদুলিল্লাহ; mashallah=মাশাআল্লাহ; assalamualaikum=আসসালামু আলাইকুম
allah=আল্লাহ; hafez=হাফেজ; khoda=খোদা; bangla=বাংলা; bangladesh=বাংলাদেশ; dhaka=ঢাকা
"""


def read_lines(path):
    if os.path.exists(path):
        return open(path, encoding="utf-8")
    return gzip.open(path + ".gz", "rt", encoding="utf-8")


def score(count, freq):
    """How likely a word is for a spelling: how many typed it that way, and how common it is."""
    return round(300 + 140 * math.log10(1 + count) + 60 * math.log10(1 + freq))


def pair_score(count, total):
    return max(100, min(1000, round(1000 + 300 * math.log10(count / total))))


def main(data_dir):
    bn = os.path.join(data_dir, "dakshina_dataset_v1.0", "bn")

    # How common each Bangla word is, and which words follow which, from Wikipedia sentences.
    freq = collections.Counter()
    pairs = collections.defaultdict(collections.Counter)
    with read_lines(os.path.join(bn, "native_script_wikipedia", "bn.wiki-filt.train.text.shuf.txt")) as f:
        for line in f:
            for part in re.split(r"[।,!?;:\"()|.\-]+", line):
                tokens = BN_WORD.findall(part)
                freq.update(tokens)
                for a, b in zip(tokens, tokens[1:]):
                    pairs[a][b] += 1

    # Spelling -> Bangla words, from how people really typed each word.
    translit = collections.defaultdict(collections.Counter)
    for name in ("train", "dev", "test"):
        with open(os.path.join(bn, "lexicons", f"bn.translit.sampled.{name}.tsv"), encoding="utf-8") as f:
            for line in f:
                parts = line.rstrip("\n").split("\t")
                if len(parts) == 3 and parts[2].isdigit():
                    native, roman = parts[0], parts[1].lower()
                    if roman.isascii() and roman.isalpha():
                        translit[roman][native] += int(parts[2])

    scored = collections.defaultdict(dict)
    for roman, natives in translit.items():
        for native, count in natives.items():
            scored[roman][native] = score(count, freq[native])
    top = max(score(5, max(freq.values())), 1000)
    for entry in CHAT.replace("\n", ";").split(";"):
        romans, _, native = entry.partition("=")
        native = native.strip()
        for rank, roman in enumerate(romans.split()):
            scored[roman][native] = top + 100 - rank  # chat words first for their spellings

    with open(os.path.join(ASSETS, "bn_translit.txt"), "w", encoding="utf-8") as f:
        for roman in sorted(scored):
            best = sorted(scored[roman].items(), key=lambda e: -e[1])[:MAX_WORDS_PER_ROMAN]
            f.write(roman + "\t" + " ".join(f"{w.replace(' ', '_')}:{s}" for w, s in best) + "\n")

    vocab = {w for w, _ in freq.most_common(NEXT_VOCAB)}
    written = 0
    with open(os.path.join(ASSETS, "next_bn.txt"), "w", encoding="utf-8") as f:
        for prev in sorted(pairs):
            if prev not in vocab:
                continue
            nexts = pairs[prev]
            total = sum(nexts.values())
            best = [(w, c) for w, c in nexts.most_common() if c >= MIN_PAIR and w in vocab][:MAX_NEXT]
            if best:
                f.write(prev + "\t" + " ".join(f"{w}:{pair_score(c, total)}" for w, c in best) + "\n")
                written += 1
    print(f"Bangla: {len(scored)} spellings, {written} words with next words")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
