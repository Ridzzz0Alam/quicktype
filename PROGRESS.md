# QuickType progress

Last updated: 2026-12-13. Both phones run the latest `main` (stickers: Most used and
moving stickers in WhatsApp; new app icon; Reply keeps your language; Bangla first in Translate).

## What the keyboard does now

**Top of the keyboard**
- Row 1: ✨ Ask (type a request to the AI; long-press opens settings), the AI buttons, the mic.
- Row 2: word suggestions and next-word guesses, plus short status messages that clear by
  themselves. Empty while an AI review card is open, so a tap can't change the text under it.
- Undo shows only right after an AI insert. Smart paste offers text copied in the last
  2 minutes (never text that looks like a password or key).

**Typing**
- QWERTY keyboard with a number/symbol layer, emoji panel, clipboard history, stickers and GIFs.
- Stickers and GIFs: a "Most used | All" switch at the top; Most used lists what you send most.
  Moving (animated WebP) stickers go to WhatsApp as real animated stickers (image/webp.wasticker).
  The S23 has all 2,437 stickers from the OnePlus's WhatsApp sticker folder; the OnePlus has 200.
- Key letter size setting (80–150%) and a letter pop-up bubble on key press.
- Pressed keys change colour for at least 80 ms, so fast taps are visible.
- Fast typing: nearest-key detection, multi-touch and rolling taps (`KeyTouchLayout.kt`).
  Mid-word, backspace and auto-capitals skip calls to the app, which can be slow, so busy apps don't lag.
- Key sounds are made in code (`KeySounds.kt`), no outside sound files.

**Autocorrect and suggestions** (`WordEngine.kt`, all offline)
- English: SCOWL words ranked by real usage (film subtitles word counts).
- Next-word suggestions after a space ("how" -> to / many / much); tap one to add it.
  Setting: Keyboard Settings -> "Next-word suggestions".
- Banglish (Bangla in English letters): common words like ami, valo, kemon are never changed
  into English. After a Banglish word, Banglish words are suggested and corrected first
  ("kemon" -> acho / achen / aso).
- The word before helps choose a correction.
- Works in every text field except passwords, email and web addresses, including apps that ask
  for no suggestions.
- My dictionary (settings): view, add, edit or remove single words, with Undo.
  "Forget all" asks first.
- Words you keep after a correction, or type 5 times, are learned and never corrected.

**AI** (`AiClient.kt`, your own API key, stored on the phone)
- Toolbar: Polish, Formal, Friendly, Shorter, Fix typos, Undo, Reply, Translate, plus custom buttons.
- Providers: Ollama Cloud (default), Anthropic, Gemini, GPT, OpenRouter, OpenCode.
- Replies stream into the review panel as they arrive.
- Translate can use its own provider, model and key.
- Reply writes in the language of your draft (never translates it) and only answers a message
  copied in the last 15 minutes. Translate lists Bangla first, then Hungarian.
- Voice translate (`LiveTranslate.kt`): speak, tap the orb, and the recording is translated.
  Gemini, GPT and OpenRouter get the audio directly; other providers use the phone's speech
  recognition first. Pick the language before, during or after; 🔊 reads the result aloud.
  (This replaced the real-time Gemini Live version.)
- Voice typing with an animated listening orb (`VoiceOrbView.kt`).

**App settings screen** (`SettingsActivity.kt`)
- Setup steps (enable, switch, microphone), a try-it box, theme (System / Light / Dark).
- The line under the QuickType title shows your settings: "provider · model", or
  "persona · provider" when a persona is set. It changes when you change them.
- Sticker card with a Manage sheet; import images or a whole folder.

## Current setup on the phones

- Main AI: Ollama Cloud, model glm-5.3.
- Translate: Gemini, model gemini-3.5-flash-lite (older Gemini 2.x models are not wanted).

## Still open

1. Voice translate is tested with Gemini on the OnePlus; GPT, OpenRouter and the speech-recognition route are not.
2. Confirm autocorrect in WhatsApp.
3. GPT, OpenRouter and OpenCode are untested (no keys yet).
4. Custom toolbar buttons with the wrapped AI pills are untested.
5. "Save to QuickType" (share an image to import it as a sticker) was never checked on a phone.
6. Haptic feedback is switched off on the OnePlus; turn it back on in Keyboard Settings if wanted.
7. Moving stickers in Instagram, Messenger, Telegram and Snapchat: they don't accept WhatsApp's
   sticker type, so they get a still PNG. Plan: convert animated WebP to animated GIF (own encoder,
   no libraries). First log which types each app accepts (open a chat with the keyboard up).
8. The "Most used" sticker switch builds and is installed but was not looked at on screen yet.

## How to

**Build and install**

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Without adb, copy `app/build/outputs/apk/debug/app-debug.apk` to the phone and open it. It is
signed with this computer's debug key, so it updates the installed app and keeps settings.

**Rebuild the word lists** (only when changing the word data)

```bash
python3 tools/build_dictionary.py          # English words from SCOWL
python3 tools/build_wordlists.py DATA_DIR  # scores, next words, Banglish
```

`tools/DATA-SOURCES.md` lists what goes in `DATA_DIR`, where to download it, and the licences.
Run `build_wordlists.py` on a fresh `dict_en.txt` from `build_dictionary.py`, not on its own output.

**Test on a phone over wireless adb**
- Phone: Developer options -> Wireless debugging. The port changes every time; `adb mdns services`
  shows the current one.
- If the phone can't be reached (no ping), check that no VPN is on and that it's on the same
  Wi-Fi. Samsung phones also drop Wi-Fi when asleep, so keep the screen on. A USB cable or
  installing the APK file always works.
- Before sending taps, check that QuickType is really on screen:
  `adb shell dumpsys window | grep mCurrentFocus` and
  `adb shell dumpsys input_method | grep mInputShown`.
- Test typing in the app's own try box, not in personal chats.
- Field types per app: `adb logcat -s QuickTypeField` (logs the field type, never the text).
- Disconnect when done: `adb disconnect && adb kill-server`.

## Rules

See `AGENT.md`: Ridzzz0Alam is the only author (no AI credit in commits), Android SDK only with no
new libraries, nothing slow on the key-press path, no other companies' sounds or images, and never
commit API keys or `local.properties`.
