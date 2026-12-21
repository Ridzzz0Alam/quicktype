# Word data sources

`tools/build_wordlists.py` builds `app/src/main/assets/dict_en.txt` (scores), `next_en.txt`,
`dict_banglish.txt` and `next_banglish.txt` from the data below. The downloads are not kept in the
repository; fetch them into one folder and pass it to the script.

| Data | Used for | Where | Licence |
|---|---|---|---|
| SCOWL word lists | English words (`tools/build_dictionary.py`) | http://wordlist.aspell.net/ | see `assets/SCOWL-LICENSE.txt` |
| FrequencyWords, `en_50k.txt` (OpenSubtitles 2018), by Hermit Dave | How common each English word is | https://github.com/hermitdave/FrequencyWords | data CC BY-SA 4.0 |
| Tatoeba English sentences (`eng_sentences.tsv.bz2`) | English next-word guesses | https://tatoeba.org/en/downloads | CC BY 2.0 FR |
| Dakshina dataset v1.0, Bengali (`bn/lexicons`, `bn/romanized`), Google Research | Banglish words and next words | https://github.com/google-research-datasets/dakshina | CC BY-SA 4.0 |
| FrequencyWords, `de_50k.txt` and `es_50k.txt` (OpenSubtitles 2018), by Hermit Dave | German and Spanish words and how common they are (`tools/build_european.py`) | https://github.com/hermitdave/FrequencyWords | data CC BY-SA 4.0 |
| Tatoeba German and Spanish sentences (`deu_sentences.tsv.bz2`, `spa_sentences.tsv.bz2`) | German and Spanish next-word guesses and capitals | https://tatoeba.org/en/downloads | CC BY 2.0 FR |
| Dakshina dataset v1.0, Bengali (`bn/lexicons`, `bn/native_script_wikipedia`) | Phonetic Bangla spellings and Bangla next words (`tools/build_bangla.py`) | same | CC BY-SA 4.0 |

The everyday chat Banglish words and phrases listed in `build_wordlists.py` were written for this app.

`tools/build_bangla.py` builds `bn_translit.txt` and `next_bn.txt`; its everyday chat words were
written for this app.

`tools/build_european.py` builds `dict_de.txt`, `next_de.txt`, `dict_es.txt` and `next_es.txt`.

`dict_en.txt` scores, `next_en.txt`, `dict_banglish.txt`, `next_banglish.txt`, `bn_translit.txt`,
`next_bn.txt` and the German and Spanish files are derived from
the CC BY-SA 4.0 and CC BY 2.0 FR data above, and are shared under CC BY-SA 4.0.
