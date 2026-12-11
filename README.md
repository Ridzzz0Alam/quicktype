# QuickType - AI rewrite keyboard for Android (starter)

A personal Android keyboard with an AI toolbar on top:
**✨ Polish · Formal · Friendly · Shorter · Fix typos · ↶ Undo**, plus a mic key for voice typing.

It rewrites the **selected text**, or the **whole text field** if nothing is selected, in any app.

## Build and install from Debian

1. Install Android Studio (https://developer.android.com/studio, the Linux .tar.gz), unpack it and run `bin/studio.sh`.
2. **File → Open** → pick this `QuickType` folder. Let it sync; it downloads Gradle, the Android SDK and plugins.
   If it offers to upgrade the Android Gradle Plugin, accepting is fine.
3. On your phone: **Settings → About phone → tap "Build number" 7 times** → then **Developer options → USB debugging: on**.
4. Plug in the phone, press **▶ Run** in Android Studio.

Command-line alternative (after Android Studio has installed the SDK once):
```bash
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

## Set up on the phone

Open the **QuickType** app and follow the steps on screen:
1. Enable the keyboard (Android will show a warning that keyboards can see what you type - that's normal).
2. Switch to it.
3. Pick a provider: **Ollama Cloud** (default; key from https://ollama.com/settings/keys, tap **Models** to choose an
   open-source model) or **Anthropic** (key from https://console.anthropic.com). Optionally describe yourself
   (e.g. "junior developer writing to clients") so rewrites match your style. Tap **Save AI Settings**.
4. Optional: allow the microphone for voice typing.
5. Try it in the test box.

## Where things are

| File | What it does |
|---|---|
| `.../ThemePalette.kt` | **All colours** (light + dark palettes) and key/button drawables. |
| `.../QuickTypeKeyboardService.kt` | The keyboard: keys, toolbar, AI review panel, rewrite + undo, voice |
| `.../KeyTouchLayout.kt` | Touch handling for the keys (nearest-key, multi-touch, rolling) - keeps fast typing reliable |
| `.../KeySounds.kt` | Key sounds (Classic, iPhone, Soft, Mechanical, Clicky, Razer), synthesised in code |
| `.../VoiceOrbView.kt` | The voice-input animation |
| `.../AiClient.kt` | AI calls (Ollama Cloud / Anthropic) and the rewrite styles (`RewriteStyle`) - add your own buttons here |
| `.../SettingsActivity.kt` | The app's home/setup screen and Keyboard Settings sheet |
| `.../Prefs.kt` | Saved settings (provider, API keys, model, "about you", sounds, theme, stats) |
| `.../WordEngine.kt` | Offline autocorrect and word suggestions |
| `app/src/main/assets/dict_en.txt` | English word list for autocorrect (rebuild with `tools/build_dictionary.py`) |

## Notes

- **Privacy:** text is only sent to the AI when you tap a toolbar button. AI buttons are disabled in password fields.
- **API key on the phone** is fine for a personal, unpublished app. If you ever share it, move the API call to your own small server.
- **Cost:** each tap is one API call to your chosen provider.
- **Autocorrect and suggestions** run fully on the phone; typed words are never sent anywhere. Both can be
  turned off in Keyboard Settings, and they stay off in password, email and web-address fields.

## Credits

- The English word list is built from [SCOWL](http://wordlist.aspell.net/) (Copyright 2000-2018 Kevin
  Atkinson and others), used under its permissive license; the full notice is in
  `app/src/main/assets/SCOWL-LICENSE.txt`.
