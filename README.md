<div align="center">

# QuickType

**An Android keyboard with an AI toolbar, offline autocorrect and phonetic Bangla, built with Kotlin.**

Type a rough message, tap ✨ Polish, and it comes back clear and correct. Check how a message sounds
before you send it, get quick reply ideas for a message you copied, translate, dictate, and type
Bangla on the normal keys. It works in any app.

![Kotlin](https://img.shields.io/badge/Kotlin-Android%20SDK%20only-7F52FF?logo=kotlin&logoColor=white)
![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-34A853?logo=android&logoColor=white)
![Dependencies](https://img.shields.io/badge/dependencies-none-2563EB)
![AI](https://img.shields.io/badge/AI-Ollama%20%C2%B7%20Claude%20%C2%B7%20Gemini%20%C2%B7%20GPT-FF7A2F)
![Release](https://img.shields.io/github/v/release/Ridzzz0Alam/quicktype?color=FF7A2F)

<img src="docs/screenshots/banner.png" alt="QuickType: Polish, Proofread, reply ideas and phonetic Bangla" width="100%" />

**[Download the latest APK](https://github.com/Ridzzz0Alam/quicktype/releases/latest)**

</div>

---

## Demo

<img src="docs/demo/quicktype-demo.gif" alt="QuickType demo: Polish, Tone check, reply ideas, and typing in Bangla, German and Spanish" width="100%" />

**Watch the full demo (1:36):** the main features, recorded on a real phone. Typing and waiting times are
shortened, and there is no sound.

https://github.com/user-attachments/assets/33bf9e86-11e3-40e1-9732-70c1ea35efcc

## Contents

- [Demo](#demo)
- [Overview](#overview)
- [Features](#features)
- [What every button does](#what-every-button-does)
- [Screenshots](#screenshots)
- [Install](#install)
- [Set up on the phone](#set-up-on-the-phone)
- [Privacy and cost](#privacy-and-cost)
- [Tech stack](#tech-stack)
- [How it works](#how-it-works)
- [Project structure](#project-structure)
- [Building from source](#building-from-source)
- [Word data and credits](#word-data-and-credits)
- [Limitations and roadmap](#limitations-and-roadmap)
- [Author](#author)

## Overview

QuickType is a complete keyboard (an Android input method), not an add-on. It is written in Kotlin
using only the Android SDK, with no third-party libraries. Typing, autocorrect, suggestions and
phonetic Bangla all run on the phone. The AI features call the provider you choose with your own API
key, and only when you tap an AI button.

Highlights:

- **AI toolbar:** Fix typos, Polish, Proofread, Translate, Reply, Tone check, Formal, Friendly, Shorter,
  Elaborate, Bullets, Emojify, Continue, plus your own buttons. Every result opens in a review card
  first, and Undo puts your original text back.
- **Reply ideas:** copy a message, tap **Ideas**, and pick one of three short replies.
- **Tone check:** hear how a message comes across ("sounds blunt") and **Soften** it in one tap.
- **Phonetic Bangla:** tap the globe under the keys, type `ami valo achi`, and get `আমি ভালো আছি`.
- **German and Spanish:** turn them on in Keyboard Settings, then the globe switches to QWERTZ with
  ü ö ä, or to the Spanish layout with ñ.
- **Offline autocorrect and suggestions** for English, Banglish, German and Spanish, including
  next-word guesses.
- **Voice:** dictation with AI clean-up, and Voice translate (speak, then get the translation).
- **Six AI providers:** Ollama Cloud (default), Anthropic, Gemini, GPT, OpenRouter and OpenCode.

## Features

### AI toolbar
- One row of AI buttons above the keys, each with an emoji: ✏️ Fix typos, ✨ Polish, 🔎 Proofread, 🌐 Translate,
  🎙 Voice translate, 💬 Reply, 🎭 Tone check, then your own buttons, then 👔 Formal, 😊 Friendly,
  ✂️ Shorter, 📝 Elaborate, 📃 Bullets, 🎉 Emojify and ✍️ Continue.
- Rewrites the **selected text**, or the **whole text box** when nothing is selected.
- The answer **streams** into a review card. You can **Insert** it, **Retry**, or close it. **Undo**
  then restores what you had.
- **🔎 Proofread:** finds typos, grammar slips and real words that don't fit ("this is a tests") and lists
  each fix above the keys. Tap the ones you want, or **Fix all**; **Undo** takes them back.
- **✨ Ask:** type any request ("make this funny", "write a birthday message") and the AI follows it.
- **Your AI buttons:** make one-tap buttons with your own instructions in the app.
- **Match the app:** rewrites read like a chat message in WhatsApp, an email in Gmail and a crisp
  note in Slack. Only the app's package name is used to decide this.
- **About you:** describe yourself once ("engineer, concise, friendly") to set the tone of
  every answer.

### Reply and tone
- **Reply:** copy a message in any chat, tap 💬 Reply, and get a reply in your language. If you've
  started a draft, it is improved into the reply and never translated. It only answers messages
  copied in the last 15 minutes.
- **Reply ideas:** a freshly copied message shows up above the keys with an **Ideas** chip. Tap it
  for three short replies (a yes, a no and a question). Tap one to put it in.
- **Tone check:** says in a sentence or two how your message will come across, with one tip if it
  could land badly. **Soften** rewrites it so it lands more gently.

### Translate and voice
- **Translate** from the AI bar or the globe button under the keys: Bangla, Hungarian, Arabic,
  German, Spanish and Finnish, with English too on the result card. Switch language right on the
  card, and 🔊 reads it aloud.
- Translate can use **its own provider, model and key**, for example Gemini for translation and
  Ollama for everything else.
- **Voice translate** (tap 🎙): speak, then get the translation. Gemini, GPT and
  OpenRouter receive the audio directly; the other providers use the phone's speech recognition first.
- **Voice typing** with an animated listening orb. **Smart voice cleanup** removes "um", adds
  punctuation and applies "Tuesday, no wait, Wednesday".

### Phonetic Bangla
- **Tap the globe** under the keys to go through the languages you have on (hold it for Translate languages). In Bangla mode the
  space bar says বাংলা and the period key on the 123 page types । (hold it for . ? ! ৳).
- Type Banglish on the normal keys. The word shows in Bangla script as you type and goes in at a
  space or punctuation mark. The suggestion row offers the English letters as typed, the best
  spelling and another spelling.
- Spellings come from what people actually typed for each word (the Dakshina dataset), plus spelling
  rules for anything else. Capital letters pick sounds: T ট, D ড, N ণ, R ড়, Sh ষ, O ো, I ী, U ূ.
- Bangla next-word guesses, learned from Bengali Wikipedia.
- **Bangla in AI answers:** a setting for the script the AI writes Bangla in: match your text,
  বাংলা, or Banglish.

### Typing
- **Autocorrect** fixes typos when you press space. Backspace right after it undoes the correction
  (your spelling is remembered once you finish the word).
- **Hold backspace** to delete letter by letter, then whole words after about a second. **Undo delete**
  shows for a few seconds after a long hold.
- **Word suggestions** and **next-word guesses** ("how" gives to, many, much), in English and Banglish.
  Common Banglish words like ami, valo and kemon are never "corrected" into English.
- Learns your words: a word you keep after a correction, or type five times, is never corrected
  again. **My dictionary** lets you view, add, edit or remove them.
- **Fast typing:** every touch goes to the nearest key, several fingers are tracked at once, and
  overlapping (rolling) taps all count.
- **Words to start with:** an empty text box offers three first words. It learns the ones you start with
  most, and the counts stay on the phone.
- **Symbols:** the `123` page and a second `#+=` page follow the iPhone layout, with `_ = [ ] { } < > \ | ~ ^`.
- Hold a top-row letter for its number (Q is 1, P is 0). Hold a letter for accents (é, ö, ő ...). Hold space, then slide, to move the cursor.
- **Saved emails:** in an email box, your saved emails show above the keys; tap one to fill it. A new email you type is saved by itself when you leave the box (or tap **+ Save email**). Manage them in the app under **Password vault**.
- **Password vault:** logins encrypted on the phone (Android Keystore) and unlocked with your fingerprint or screen lock. Tap **Passwords** in an email or username box or **Fill from vault** in a password box, or **hold the emoji key** in any box, then tap Username or Password to type it. Never copied, sent to the AI or learned. Manage it in the app under **Password vault**.
- **Save login?** After you type a password in an app or web page, a card above the keys offers to save the login (or update it if the password changed). **Never** stops asking for that app. On sign-up pages, **Strong password** types a strong random password for you.
- **Backup to Google Drive:** Keyboard Settings -> Backup. **Back up** makes one file (stickers, GIFs, saved emails, shortcuts, My dictionary and, locked with a passphrase you choose, your vault) and Android's save screen lets you put it on Google Drive. **Restore** adds it back on any phone; nothing already there is removed. API keys and clipboard history are never in it.
- **Email and web address boxes** get `@` (or `/`) and `.` keys beside the space bar. Elsewhere they are on the `123` page.
- **Number pad:** opens by itself in number and phone fields. Hold `123` to open it anywhere; `ABC` goes back.
- **Text shortcuts:** type `;` plus a shortcut, then space, to expand it.
- **One-handed mode** (left or right), adjustable **keyboard height** and **key letter size**, a
  letter pop-up on key press, and an optional number row.

### Emoji, clipboard, stickers and GIFs
- Emoji panel with categories and recently used emoji.
- **Clipboard history** of your last 25 copied texts, kept only on the phone. Recently copied text
  is offered as a one-tap paste. Text that looks like a password or key is never shown.
- **Stickers and GIFs:** import images or a whole folder (for example WhatsApp Stickers), with a
  "Most used" view. Animated stickers go to WhatsApp as real animated stickers.

### Look and sound
- **Light and dark themes**, or follow the phone.
- Three **key styles**: Default, Mechanical and Backlit.
- Seven **key sounds** (Classic, iPhone, Soft, Mechanical, Clicky, Razer, Silent), all synthesised in
  code, with a volume slider. Optional haptic feedback with adjustable strength.

## What every button does

A plain guide to each button, key and setting. The AI buttons work on the text you **selected**, or on the
**whole text box** if nothing is selected, and **Undo** brings your own words back.

### AI buttons (the row at the top)

Slide the row sideways to see them all.

| Button | What it does | Example |
|---|---|---|
| ✨ **Ask** | You type what you want, and the AI does it. Hold it to open the settings. | "make this funny" |
| ✏️ **Fix typos** | Corrects spelling, grammar and punctuation, and changes nothing else. | "i has a meeting" becomes "I have a meeting" |
| ✨ **Polish** | Makes your text clearer and smoother in the same tone. | "can u send report" becomes "Can you send me the report?" |
| 🔎 **Proofread** | Lists each mistake above the keys. You choose which ones to fix, or tap **Fix all**. | ~~tests~~ **test** |
| 🌐 **Translate** | Translates your text. Pick a language, and change it on the result. | "How are you?" becomes "Hogy vagy?" |
| 🎙 **Voice translate** | You speak in any language and get the translation as text. | Speak Bangla, get English |
| 💬 **Reply** | Writes a reply to the message you copied last. If you've started a draft, it builds on it. | Copy a message, then tap Reply |
| 🎭 **Tone check** | Tells you how your message sounds before you send it. **Soften** makes it gentler. | "Sounds blunt" |
| 👔 **Formal** | Makes it professional and polite. | For an email to your boss |
| 😊 **Friendly** | Makes it warm and casual. | For a message to a friend |
| ✂️ **Shorter** | Says the same in fewer words. | A long paragraph becomes a line or two |
| 📝 **Elaborate** | Expands short text into fuller sentences, without inventing facts. | A quick note becomes a proper message |
| 📃 **Bullets** | Turns your text into a short bullet list. | Meeting notes become a list |
| 🎉 **Emojify** | Keeps your words and adds a few fitting emoji. | "Happy birthday" becomes "Happy birthday 🎂🎉" |
| ✍️ **Continue** | Keeps your text and writes the next sentence or two for you. | When you don't know how to go on |
| **Your own buttons** | Buttons you make in **AI Settings**, each with your own instruction. | "Make it sound like a pirate" |
| ✋ **One-hand** | Not AI: moves the keys to one side, so your thumb reaches them all. The buttons beside the keys switch side or go back to full width. | Typing with one hand |
| **Undo** | Shows after an AI change and puts your original text back. | |
| 🎤 **Mic** (right) | Types what you say. | |

After most buttons, a card shows the result first: **Insert** uses it, **Retry** asks again, and the cross
closes it without changing anything.

### The row above the keys

| You see | What it does |
|---|---|
| Three words | Suggestions for the word you're typing, or for the next one. Tap to use it. Orange means space will put it in. |
| 📋 Copied text | Text you just copied. Tap to paste it, **Ideas** for three short replies, or **✨ Reply** for a full one. |
| Crossed-out words | Proofread fixes. Tap one to accept it. |
| **Undo delete** | Brings back what you removed by holding backspace. Shows for 6 seconds. |
| **Passwords**, saved emails | Shown in login and email boxes. Tap to fill them in. |

### Keys and gestures

| Do this | And you get |
|---|---|
| Hold a top-row letter | Its number: Q is 1, W is 2, up to P for 0. In German and Spanish the accents come first. |
| Hold another letter | Accents, such as é, ö or ñ |
| Hold backspace | Letters go one by one, then whole words |
| Backspace right after an autocorrect | Your own spelling back |
| Hold space, then slide | Moves the cursor |
| Tap space twice | A full stop and a space, if **Double-space period** is on |
| Double-tap shift | Capitals stay on |
| Tap `123`, then `#+=` | Numbers and symbols, then more symbols |
| Hold `123` | A big number pad |
| Hold a symbol | More like it: `-` gives `_`, `$` gives ৳ € £ |
| Tap the smiley | Emoji, clipboard, stickers and GIFs |
| Hold the smiley | Your saved passwords, in any box |
| Tap the globe | Your next language |
| Hold the globe | The Translate languages |
| Tap the down arrow | Hides the keyboard |
| Type `;` and a shortcut, then space | Your saved text, for example `;mail` for your email address |

### Settings

| Setting | What it does |
|---|---|
| **Show number row** | Keeps 1 to 0 above the letters all the time |
| **Autocorrect** | Fixes typos when you press space |
| **Word suggestions** / **Next-word suggestions** | Turn the suggested words above the keys on or off |
| **My dictionary** | Your own words, which are never corrected |
| **Clipboard history** | Remembers your last 25 copied texts, only on the phone |
| **Languages** | Choose which languages the globe goes through |
| **Text shortcuts** | Short codes that turn into longer text |
| **Keyboard height**, **Key letter size**, **Key press pop-up** | How big the keys and letters are, and the bubble when you press one |
| **Sound**, **Haptic feedback**, **Key style** | How the keys sound, feel and look |
| **Backup** | Saves your stickers, words, shortcuts and passwords to one file, to restore on another phone |
| **Provider**, **Model**, **API key** | Which AI does the work. Translate can use a different one. |
| **About you** | A short description of you, so the AI writes in your style |
| **Smart voice cleanup** | Removes "um" and adds punctuation to what you say |
| **Match the app** | Makes AI text fit the app: casual in WhatsApp, proper in Gmail |
| **Bangla output** | Whether the AI writes Bangla in বাংলা, in Banglish, or the way you typed it |

## Screenshots

> Taken on a OnePlus 7 (Android 12) in QuickType's own "Try your keyboard" box, with sample text.

### The keyboard

| Typing and suggestions | Symbols | ✏️ Fix typos | ✨ Polish |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/typing.png" width="200" /> | <img src="docs/screenshots/symbols.png" width="200" /> | <img src="docs/screenshots/fix-typos.png" width="200" /> | <img src="docs/screenshots/polish.png" width="200" /> |

| 🔎 Proofread | 🎭 Tone check | Soften | Voice typing |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/proofread.png" width="200" /> | <img src="docs/screenshots/tone-check.png" width="200" /> | <img src="docs/screenshots/soften.png" width="200" /> | <img src="docs/screenshots/voice.png" width="200" /> |

| Copied message | Reply ideas | Translate: pick a language | Translate: result |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/copied-message.png" width="200" /> | <img src="docs/screenshots/reply-ideas.png" width="200" /> | <img src="docs/screenshots/translate-languages.png" width="200" /> | <img src="docs/screenshots/translate.png" width="200" /> |

| Phonetic Bangla | Emoji | One-handed | Light theme |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/bangla.png" width="200" /> | <img src="docs/screenshots/emoji.png" width="200" /> | <img src="docs/screenshots/one-handed.png" width="200" /> | <img src="docs/screenshots/keyboard-light.png" width="200" /> |

### The app

| Home (dark) | Home (light) | AI Settings | AI behaviour |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/home.png" width="200" /> | <img src="docs/screenshots/home-light.png" width="200" /> | <img src="docs/screenshots/ai-provider.png" width="200" /> | <img src="docs/screenshots/ai-behavior.png" width="200" /> |

| Keyboard settings | Sounds and key style |
|:---:|:---:|
| <img src="docs/screenshots/keyboard-settings.png" width="200" /> | <img src="docs/screenshots/key-style.png" width="200" /> |

## Install

1. Download `QuickType-v1.2.apk` from the
   [latest release](https://github.com/Ridzzz0Alam/quicktype/releases/latest) on your phone.
2. Open it and allow your browser or file manager to install apps when Android asks.
3. Open **QuickType** and follow the setup steps below.

This page describes the current code. Proofread, holding letters for numbers, words to start with, the `#+=`
page and Undo delete came after v1.2 and will be in the next release; until then, build the app yourself to get them.

The APK is signed with a debug key, so Play Protect may warn about an unknown app. Updates install
over the top as long as they come from this repository's releases.

## Set up on the phone

The QuickType app walks you through it:

1. **Enable QuickType** in Android's keyboard settings. Android warns that a keyboard can see what you
   type; that warning appears for every keyboard.
2. **Switch** to QuickType as your active keyboard.
3. **Allow the microphone** if you want voice typing (optional).
4. Open **AI Settings**, pick a provider and paste your API key:

   | Provider | Get a key | Notes |
   |---|---|---|
   | Ollama Cloud (default) | [ollama.com/settings/keys](https://ollama.com/settings/keys) | Open models; tap **Model** to choose one |
   | Anthropic | [console.anthropic.com](https://console.anthropic.com) | Claude models |
   | Gemini | [aistudio.google.com](https://aistudio.google.com/apikey) | Strong multilingual; good for Translate |
   | GPT | [platform.openai.com](https://platform.openai.com/api-keys) | OpenAI models |
   | OpenRouter | [openrouter.ai](https://openrouter.ai/keys) | Hundreds of models behind one key |
   | OpenCode | [opencode.ai](https://opencode.ai) | Open models |

5. Optionally describe yourself under **About you**. Everything saves as you change it.
6. Try it in the **Try your keyboard** box.

Under the keys, the **globe** switches language (hold it for the Translate languages) and the **arrow**
hides the keyboard. Hold **Ask** to open the settings.

## Privacy and cost

- **Nothing leaves the phone until you tap an AI button.** Typing, autocorrect, suggestions,
  phonetic Bangla and the clipboard history all run on the phone.
- When you tap an AI button, only the text it works on (the selection or the text box, and for Reply
  or Ideas the copied message) is sent to **your** chosen provider, using **your** key.
- **AI is off in password fields.** Autocorrect and suggestions stay off in password, email and
  web-address fields, and copied text that looks like a password is never offered.
- API keys are stored on the phone in the app's private storage. That is fine for a personal app;
  if you share the app widely, move the AI calls to a small server of your own.
- **Cost:** each tap is one API call to your provider, billed to your key.

## Tech stack

| Area | Choice |
|---|---|
| Language | Kotlin (Android Gradle Plugin built-in Kotlin support) |
| UI | Android Views built in code, plus a few XML layouts; no Compose, no AppCompat |
| Keyboard | `InputMethodService` with a custom touch layer (`KeyTouchLayout`) |
| Networking | `HttpURLConnection`, streamed responses, `org.json` |
| Audio | `SoundPool` with WAV files synthesised in code; `AudioRecord` for voice translate |
| Speech | Android `SpeechRecognizer` and `TextToSpeech` |
| Storage | `SharedPreferences`; stickers in app storage, shared through a `ContentProvider` |
| Word data | Plain text assets built by Python scripts in `tools/` |
| Build | Gradle 9.9 (Kotlin DSL), Android Gradle Plugin 9.5.3 |
| Platform | `minSdk 26`, `targetSdk 35`, `compileSdk 35` |
| Dependencies | None beyond the Android SDK |

## How it works

```mermaid
flowchart TD
    keys["Key taps"] --> touch["KeyTouchLayout<br/>nearest key, multi-touch"]
    touch --> service["QuickTypeKeyboardService<br/>the keyboard"]
    service --> box["The app's text box"]

    subgraph offline["On the phone, no network"]
        words["WordEngine<br/>autocorrect, suggestions, next words"]
        bangla["BanglaPhonetic<br/>Banglish to Bangla script"]
        vault["Vault<br/>encrypted logins"]
    end
    service <--> words
    service <--> bangla
    service <--> vault

    service -- "AI button" --> ai["AiClient"]
    ai <-- "your key, streamed answer" --> provider["Your AI provider"]
    ai --> review["Review card<br/>Insert, Retry or Soften"]
    review -- "Insert (Undo brings your text back)" --> box
```

- **Fast typing.** `KeyTouchLayout` takes every touch for the key area. Each touch goes to the
  nearest key, fingers are tracked separately, and a new finger landing types the previous key at
  once. Key handling never waits on disk or the network.
- **Autocorrect.** `WordEngine` ranks candidates by edit distance, how common the word is and the
  word before it. Banglish words are recognised so they are never turned into English.
- **Phonetic Bangla.** `BanglaPhonetic` looks up each typed Banglish word in a table of real
  spellings (`bn_translit.txt`). For anything else it falls back to spelling rules. A spelling you
  pick is remembered and offered first next time.
- **AI calls.** `AiClient` builds a prompt from the button's instruction, your persona, the app
  type and the Bangla script setting. It sends the prompt to Ollama's API, Anthropic's Messages API
  or an OpenAI-compatible endpoint (GPT, Gemini, OpenRouter, OpenCode) and streams the answer back.
  Reasoning in `<think>` tags is hidden.
- **Safe inserts.** The review card remembers exactly which text was rewritten and where. If you
  leave the field or the text changes while the AI is writing, the result is discarded instead of
  overwriting the wrong text.

## Project structure

Who uses what (arrows point to the part being used):

```mermaid
flowchart LR
    subgraph keyboard["Keyboard"]
        service["QuickTypeKeyboardService"]
        touch["KeyTouchLayout"]
        media["MediaPanel"]
        voice["LiveTranslate, VoiceOrbView"]
    end
    subgraph app["App screens"]
        settings["SettingsActivity"]
        vaultui["VaultActivity,<br/>VaultUnlockActivity"]
        addsticker["StickerImportActivity"]
    end
    subgraph shared["Shared parts"]
        words["WordEngine, BanglaPhonetic"]
        ai["AiClient"]
        sounds["KeySounds"]
        stickers["StickerStore, StickerProvider"]
        vault["Vault"]
        backup["Backup"]
    end
    service --> touch
    service --> media
    service --> voice
    service --> words
    service --> ai
    service --> sounds
    service --> vault
    service --> stickers
    media --> stickers
    settings --> ai
    settings --> sounds
    settings --> vaultui
    settings --> backup
    vaultui --> vault
    addsticker --> stickers
    backup --> stickers
    backup --> vault
```

`Prefs` (settings) and `ThemePalette` (colours) are used almost everywhere, so they are left out of the
diagram.

| File (`app/src/main/java/com/example/quicktype/`) | What it does |
|---|---|
| `QuickTypeKeyboardService.kt` | The keyboard: keys, AI bar, suggestion row, review card, voice, login chips |
| `HoldToDelete.kt`, `Proofread.kt`, `CornerHint.kt` | Holding backspace, comparing text for Proofread, the small numbers on keys |
| `KeyTouchLayout.kt` | Touch handling: nearest key, multi-touch, rolling taps, hold and slide |
| `WordEngine.kt` | Offline autocorrect, suggestions and next-word guesses |
| `BanglaPhonetic.kt` | Banglish to Bangla script, plus spelling rules |
| `AiClient.kt` | AI providers, rewrite styles, Reply, ideas, tone check, translate |
| `LiveTranslate.kt` | Voice translate: recording, reading aloud and languages |
| `VoiceOrbView.kt` | Voice listening animation |
| `MediaPanel.kt`, `EmojiData.kt` | Emoji, clipboard, stickers and GIFs panel |
| `StickerStore.kt`, `StickerProvider.kt`, `StickerImportActivity.kt` | Sticker storage, sharing and import |
| `Vault.kt` | Encrypted logins, locked with the phone's fingerprint or screen lock |
| `VaultActivity.kt`, `VaultUnlockActivity.kt` | The vault screen and the unlock prompt |
| `Backup.kt` | Backup and restore, with passwords locked by a passphrase |
| `SettingsActivity.kt` | The app: setup, AI settings, keyboard settings, passwords and emails |
| `KeySounds.kt`, `KeyStylePreviewView.kt`, `ThemePalette.kt` | Sounds, key style previews, colours |
| `Prefs.kt` | Settings and stats |

| Folder | What is in it |
|---|---|
| `app/src/main/assets/` | Word lists, next-word pairs, Bangla spellings |
| `tools/` | Scripts that build the word data (see `DATA-SOURCES.md`) |
| `docs/` | README images and the demo video |

## Building from source

Requirements: Android Studio (or the Android SDK command-line tools) and JDK 17.

```bash
git clone https://github.com/Ridzzz0Alam/quicktype.git
cd quicktype
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

To rebuild the word data, download the sources listed in
[`tools/DATA-SOURCES.md`](tools/DATA-SOURCES.md) into one folder, then run:

```bash
python3 tools/build_dictionary.py           # English word list (SCOWL)
python3 tools/build_wordlists.py DATA_DIR   # word scores, next words, Banglish
python3 tools/build_bangla.py DATA_DIR      # phonetic Bangla spellings and Bangla next words
```

## Word data and credits

- English words from [SCOWL](http://wordlist.aspell.net/) (Copyright 2000-2018 Kevin Atkinson and
  others), under its permissive licence; the notice is in `app/src/main/assets/SCOWL-LICENSE.txt`.
- Word frequencies from [FrequencyWords](https://github.com/hermitdave/FrequencyWords) by Hermit Dave
  (CC BY-SA 4.0).
- English next-word pairs from [Tatoeba](https://tatoeba.org/) sentences (CC BY 2.0 FR).
- Banglish and Bangla data from the [Dakshina dataset](https://github.com/google-research-datasets/dakshina)
  by Google Research (CC BY-SA 4.0).
- The derived word files in `app/src/main/assets/` are shared under CC BY-SA 4.0. Details are in
  [`tools/DATA-SOURCES.md`](tools/DATA-SOURCES.md).
- Key sounds and icons are original: the sounds are synthesised in code and the icons are drawn as
  vectors for this app.

## Limitations and roadmap

- The APK is debug-signed and not on the Play Store.
- API keys live on the phone; there is no server in between.
- GPT, OpenRouter and OpenCode are supported but less tested than Ollama, Anthropic and Gemini.
- Ideas being considered: swipe (glide) typing, Bangla digits (০১২৩), a cursor trackpad, emoji and sticker search in Banglish, and a floating keyboard.

## Author

Made by **[Ridzzz0Alam](https://github.com/Ridzzz0Alam)**.
