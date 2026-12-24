# QuickType progress

Last updated: 2026-12-24. **v1.3 released** (GitHub release `v1.3`, APK attached): Proofread, number holds, Undo
delete, starter words, iPhone-style symbol pages, faster backspace, Fix typos first. The OnePlus has v1.3; the S23 has
the same features in a build still numbered 1.2.

**v1.2 released** (GitHub release `v1.2`, APK attached): wide space bar, `.` and `,`
on the 123 page, only the globe under the keys, Password vault card in the app, and the review fixes below.

**Review fixes in v1.2**
- Tested on the OnePlus 7: vault chip in username / phone boxes, hold emoji for the vault, `@` `/` `.` beside
  space in email and web address boxes, 123 page row 3 aligned, login offer after a fast Enter and Strong
  password, sound back about 0.8 s after Stop then Cancel, German ß (strasse, gross; Masse and dass kept),
  typos next to ü ö ä ñ, AI test result under its row, new Passwords & emails sheet.
- **Not tested yet:** the vault's delete question when the app is left (needs a saved login and fingerprint),
  the passphrase show/hide eye (only shown when the vault has logins), clearing an old backup message,
  a long AI test error, and the login offer in Chrome.

## What the keyboard does now

**Top of the keyboard**
- Row 1: ✨ Ask (type a request to the AI; long-press opens settings), the AI buttons, the mic.
- Row 2: word suggestions and next-word guesses, plus short status messages that clear by
  themselves. Empty while an AI review card is open, so a tap can't change the text under it.
- An empty text box shows three words to start with: the ones the owner starts with most (from the second
  use, real words only, kept on the phone, cleared by "Forget all"), filled up with common ones. Same
  setting as next-word suggestions.
- Holding backspace deletes 20 letters one by one, then whole words (`HoldToDelete.kt`, also in the emoji panel).
  "Undo delete" shows for 6 seconds after whole words were deleted.
- Proofread (2026-12-24, `Proofread.kt`): the AI returns the corrected text, the phone compares it word by word
  and shows each fix in the strip (tap one, or Fix all). Typing closes the list. Tested in the try box only.
- Backspace after an autocorrect no longer saves the typo at once: only when the word is finished as typed.
- Touches at the screen edges can arrive late (Back swipe), so holds count from the touch's own time.
- Undo shows only right after an AI insert. Smart paste offers text copied in the last
  2 minutes (never text that looks like a password or key).

**Typing**
- Letters page: no comma or period, a wide space bar. They are on the 123 page
  (hold `.` for more marks; in Bangla mode it is `।`). Double-tap space also types ". ".
- Symbols follow the iPhone (2026-12-24, after v1.2): a 123 page and a second #+= page with `_`, `=`, brackets,
  `\`, `|`, `~`, `<`, `>`, `^`. Holding `-` also gives `_`, holding `$` gives `৳`. All keys checked on the OnePlus.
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

**Saved emails and password vault** (`Vault.kt`, `VaultActivity.kt`, `VaultUnlockActivity.kt`)
- Email fields (by type, or a hint/label with "email"): the strip shows saved emails (tap fills, replacing
  a typed start), "+ Save email" (saves what is in the box) and "Passwords". Username / phone boxes show "Passwords" too; holding the emoji key opens the vault in any box. Managed in the app: home screen -> Password vault card.
- Vault: entries in one AES-GCM file in noBackupFilesDir; the Keystore key needs a fingerprint / screen
  lock unlock (valid 5 min; not invalidated by new fingerprints; removing the screen lock destroys it).
  The keyboard keeps the list 2 min; opening the vault always asks for fingerprint / PIN (no shortcut
  from an earlier or phone unlock), and Lock clears it. "Passwords" in email fields, or "Fill from vault" in password
  fields, opens the list over the keys (unlock screen first if locked). VaultActivity (FLAG_SECURE,
  closes when left) adds, edits, deletes and generates passwords. Not backed up yet (Drive backup next).
- Auto-save: email / username / password boxes are read on a background thread after each change
  (onUpdateSelection; newest read only), and on the main thread only after a tap (Enter, a filled login,
  Strong password). On leaving, the last reading counts only if the cursor hasn't moved since it
  (otherwise it may be half-typed and is dropped). Browsers restart one view for every box on a page, so a
  restart counts as leaving the box (only a password box restarting keeps its "from the vault" note). Leaving an email box saves a new email ("Saved ... to your emails"
  note in the next box). Leaving a password box (not filled from the vault, not QuickType itself, app not
  on the Never list) makes a "Save login for <App> (user)?" card in the strip for 5 min; the username is the
  last email/username box in the same app. Vault keeps HMAC tags (second Keystore key, no auth) so the
  keyboard knows, while locked, if the login is saved (no card), saved with another password ("Update")
  or new, and which apps have logins ("Fill <App> login" chip; that app's logins sort first).
  Password boxes also get "Strong password". Settings switches: "Save new emails by themselves",
  "Offer to save passwords" (turning it on clears the Never list). Web pages show the browser's name
  (e.g. Chrome) because a keyboard isn't told the site.

**Backup** (`Backup.kt`, Keyboard Settings -> Backup)
- One zip via ACTION_CREATE_DOCUMENT (the user picks Google Drive there; no Google sign-in, no OAuth):
  quicktype-backup.json (emails, shortcuts, learned words, vault) + stickers/. The vault part is
  PBKDF2-SHA256 (210k) + AES-GCM with a passphrase (8+ chars, typed twice); backing up passwords needs a
  vault unlock first. Restore (ACTION_OPEN_DOCUMENT) merges: stickers by file name, emails, shortcuts by
  key, words; then asks the passphrase, unlocks the vault and merges logins. API keys and clipboard
  history are never included. Tested on the OnePlus to Downloads (17 MB, 200 stickers) and restored
  (nothing doubled); the passwords part and a restore on a second phone are untested. Automatic Drive
  sync (OAuth + drive.appdata) only if the user asks later.

**Number pad** (`buildNumpad` in `QuickTypeKeyboardService.kt`)
- Big phone-style grid (1-9, 0, - , . delete, enter). Opens by itself in number, phone and date
  fields; hold `123` to open it anywhere, `ABC` goes back. Hold - for + * / # ( ) =, hold . for : % $ ৳ @.

**German and Spanish** (2026-12-21, `KeyboardLanguage` in Prefs.kt, `WordEngine(context, "de")`)
- Turned on in Keyboard Settings -> Languages; the globe then goes English -> Bangla -> German ->
  Spanish (only the ones that are on) and remembers the last one. German is QWERTZ with ü ö ä keys
  (hold s for ß); Spanish has ñ (hold a vowel for á é í ó ú; hold . for ¿ ¡). The space bar shows
  Deutsch / Español.
- Each has its own word list (about 49,000 words from FrequencyWords, next words and capitals from
  Tatoeba; `tools/build_european.py`). Autocorrect adds missing accents ("fur" -> "für",
  "manana" -> "mañana") and German noun capitals ("haus" -> "Haus").

**Phonetic Bangla** (`BanglaPhonetic.kt`, offline)
- Tap the globe under the keys to switch English <-> Bangla (remembered; the globe turns orange;
  setting: Keyboard Settings -> Languages; `KeyboardLanguage` in Prefs.kt lists the languages). The space bar no longer swipes; hold
  space a moment, then slide, to move the cursor. The bar under the keys has
  the globe (tap: Bangla, hold: pick a Translate language) on the left, and a hide-keyboard
  arrow (bottom right), both 44 x 36dp with 24dp icons since 2026-12-24. The space bar says বাংলা and the period key (123 page) types । (hold it for . ? ! ৳).
- Type Banglish on the normal keys; the word shows in Bangla script while typing (underlined
  composing text) and goes in at space or punctuation. Strip: as typed (English) | best | another.
- Spellings come from `assets/bn_translit.txt` (Dakshina: what people really typed for each
  word, plus hand-written chat words); spelling rules cover anything else. Capitals pick letters:
  T ট, D ড, N ণ, R ড়, Sh ষ, O ো, I ী, U ূ. A spelling picked from the strip comes first next time.
- Bangla next-word guesses from `assets/next_bn.txt` (Bengali Wikipedia word pairs).
- Works in every text field except passwords, email and web addresses, including apps that ask
  for no suggestions.
- My dictionary (settings): view, add, edit or remove single words, with Undo.
  "Forget all" asks first.
- Words you keep after a correction, or type 5 times, are learned and never corrected.

**AI** (`AiClient.kt`, your own API key, stored on the phone)
- Toolbar: Polish, Formal, Friendly, Shorter, Fix typos, Undo, Reply, Translate, plus custom buttons.
- Every toolbar button has an emoji; Tone check sits right after Reply. Hold Ask for
  settings (no Settings item in the AI bar and no gear under the keys).
- Providers: Ollama Cloud (default), Anthropic, Gemini, GPT, OpenRouter, OpenCode.
- Replies stream into the review panel as they arrive.
- Translate can use its own provider, model and key.
- Reply writes in the language of your draft (never translates it) and only answers a message
  copied in the last 15 minutes. Translate lists Bangla first, then Hungarian.
- Reply ideas: a fresh copied message shows an "Ideas" chip in the suggestion
  row; tapping it asks the AI for 3 short replies, shown as chips (scroll sideways). Tapping
  one puts it in at the cursor (Undo removes it). Only runs on tap.
- Tone check card has a Soften button (in place of Insert) that rewrites the
  text softer, for review as usual.
- AI settings -> "Bangla in AI answers": Match my text (default) / বাংলা /
  Banglish. Added to every prompt (rewrites, Reply, ideas, prompt bar, tone check); Banglish
  also makes Translate to Bangla answer in English letters.
- Voice translate (`LiveTranslate.kt`): speak, tap the orb, and the recording is translated.
  Gemini, GPT and OpenRouter get the audio directly; other providers use the phone's speech
  recognition first. Pick the language before, during or after; 🔊 reads the result aloud.
  (This replaced the real-time Gemini Live version.)
- Voice typing with an animated listening orb (`VoiceOrbView.kt`).
- No beep when the mic opens or closes (2026-12-21): Android's speech service beeps and has no
  switch, so `muteVoiceBeep` mutes the media and system streams for a moment around start and
  stop (not media while music plays). A light pulse (`voicePulse`) marks mic open / closed and
  follows the Haptic feedback switch. Checked by the owner on the OnePlus.

**App settings screen** (`SettingsActivity.kt`)
- Setup steps (enable, switch, microphone), a try-it box, theme (System / Light / Dark).
- The line under the QuickType title shows your settings: "provider · model", or
  "persona · provider" when a persona is set. It changes when you change them.
- AI Settings sheet (redesigned 2026-12-21): Provider, Model, API key and Test connection, then
  Translate, Writing style and Behavior. Everything saves at once; there is no Save button.
- Password vault card (2026-12-23): a sheet with the vault, "Offer to save passwords", saved emails
  and "Auto-save emails" (moved out of Keyboard Settings).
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
8b. Both phones have v1.2 (2026-12-23). On the S23 it is installed but not opened or tried yet. Still to
    try there: typing, reply ideas in real chat apps, and the vault / backup flows with the owner's fingerprint.
8d. Delete the test clip "Are you free for dinner tonight" from QuickType's clipboard history on the OnePlus.
9. Stickers sometimes say "cannot share" in WhatsApp and Instagram, then work again later.
   Probably not the files (159 of the OnePlus's 200 meet WhatsApp's sticker rules). Guesses: the
   OnePlus freezes the keyboard while the app reads the sticker, or the read permission is taken
   back too early. Logging added: `adb logcat -s QTSticker` right after a failure
   shows the send, the app's accepted types and every read of the sticker. 41 files do break
   WhatsApp's rules (10 still ones over 100 KB, 8 not 512x512); fix idea: re-encode still ones
   to 512x512 WebP under 100 KB, send animated rule-breakers as a normal image.
9b. (2026-12-21) Vault, saved emails and backup: everything that doesn't need the owner's fingerprint
    is tested on the OnePlus (Chrome test page, backup/restore to Downloads, fake-zip refusal, 123
    hold drift). Still to try by the owner: save / fill / edit / delete a login with the fingerprint,
    a backup with passwords to Google Drive, and restoring it (passphrase) on the S23. Rotating the
    screen mid-backup is untested. Close the "QuickType test" tabs left in Chrome on the OnePlus.
9c. German and Spanish are built (layouts, word lists, globe cycles through the languages that
    are on). Tested in the try box on the OnePlus ("ich fur das haus" -> "Ich für das Haus",
    "manana tambien" -> "Mañana también", English still fine). German and Spanish are switched on
    there. The S23 has them too, switched off; not yet tried there or in chat apps.
9e. Voice beep: confirmed gone on the OnePlus only; check it on the S23. Muting the system stream
    may also silence the ringtone for a second or so when dictation starts or stops.
9f. AI Settings redesign: checked on the OnePlus (model lists, Test connection, closing while
    loading). Not tried: changing the provider or key during a test, and the sheet on the S23.
9d. Automatic Google Drive sync (OAuth + drive.appdata) only if manual Back up turns out to be a hassle.
10. Phonetic Bangla: tested in the try box on the OnePlus (typing, ।, backspace,
    suggestions, next words, switching back). Not yet tried in chat apps or on the S23.
11. 2026-12-23 layout: checked in the try box on the OnePlus. Not tried: holding `.` on the 123 page,
    `।` in Bangla mode, opening the vault from the new card (fingerprint). README screenshots
    were all retaken on 2026-12-24, and the demo video and GIF were recorded
    again the same day.

## Feature ideas (2026-12-18; 9-11 done in v1.0)

Recommended first: 8 and 3 (quick, daily use); 1 is the big project.

**Typing**
1. Swipe (glide) typing, using the English and Banglish word lists.
2. Bangla digits (০১২৩) in Bangla mode, with a setting for ১২৩ or 123.
3. Hold a top-row letter for its number (1-0), small hint in the key corner. BUILT (2026-12-24): number first
   in English and Bangla, accents first in German and Spanish; off while the number row is on.
4. Swipe left from backspace to delete whole words, with a short Undo.
5. Cursor/selection trackpad: hold space; Shift + slide selects.

**Bangla**
6. Spelling help card for T ট, Sh ষ, R ড়, ^ ঁ ...
7. Search emoji and stickers in Banglish ("hashi", "valobasa").
8. Convert typed or selected Banglish into Bangla script with one tap (offline, BanglaPhonetic).

**AI**
9. Reply ideas in the suggestion row for a freshly copied message (2-3 short taps). BUILT (v1.0), tested in the try box.
10. Tone check on demand ("sounds harsh", make it softer). BUILT (v1.0, Soften button), tested in the try box.
11. A setting so AI rewrites come back in Bangla script or Banglish to match the user. BUILT (v1.0), tested in the try box.

**Comfort**
12. Floating keyboard (detach and drag), handy on the S23.
13. Own background image or key colours for themes.
14. Incognito button: no learning and no clipboard history for a while.
15. Typing stats: words per minute, words this week, corrections made.

**Stickers**
16. Sticker search by the user's own tags.
17. Make a sticker from a photo (crop to 512x512 WebP WhatsApp accepts), and auto-fix stickers
    that break WhatsApp's size rules (ties in with item 9 above).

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
python3 tools/build_bangla.py DATA_DIR     # phonetic Bangla spellings and Bangla next words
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
