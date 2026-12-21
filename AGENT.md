# Instructions for AI agents working on QuickType

These rules apply to every AI coding agent (Claude, Copilot, Cursor, Codex, Gemini, etc.).

## Authorship: Ridzzz0Alam is the only author

The repository owner, **Ridzzz0Alam**, is the sole author of this project. No AI agent may appear as an author,
co-author or contributor anywhere, including GitHub's **Contributors** list and **contributions** graph.

When you commit, push or open a pull request:

- **Commit only as the owner.** Use the git identity already configured on the machine (`user.name` /
  `user.email`). Never change git config, and never pass `--author`, set `GIT_AUTHOR_*` / `GIT_COMMITTER_*`,
  or commit under a bot or agent identity.
- **No AI attribution, anywhere.** Commit messages, PR titles and descriptions, tags, release notes, code
  comments and files must not contain:
  - `Co-Authored-By:` trailers naming an AI or bot (for example `Co-Authored-By: Claude <noreply@anthropic.com>`)
  - "Generated with ..." / "Created by <AI tool>" lines or links
  - emoji signatures or any other tool attribution
- **Don't use bot accounts.** Never push, comment or open PRs through a GitHub App or bot account that would show
  up as a contributor.
- **Check before every push.** The commands below must print nothing. If either prints anything, fix the commits
  before pushing.

  ```bash
  git log --format='%an <%ae>%n%cn <%ce>' | sort -u | grep -viE 'Ridzzz0Alam|ridwan0gts@gmail\.com'
  git log --format='%B' | grep -iE 'co-authored-by|generated with|claude|copilot|anthropic|openai'
  ```

  (The second check can also match a commit that legitimately talks about the Anthropic provider. Read each match
  before rewording anything.)

- Only commit or push when the owner asks you to.

## Project overview

QuickType is a personal Android keyboard (an IME) written in Kotlin with no third-party libraries. It has an AI
toolbar (Polish, Formal, Friendly, Shorter, Fix typos, Undo) and voice typing. Rewrites go to **Ollama Cloud**
(the default) or **Anthropic**, using the user's own API key, which is stored on the phone.

| Path (`app/src/main/java/com/example/quicktype/`) | Purpose |
|---|---|
| `QuickTypeKeyboardService.kt` | The keyboard: keys, toolbar, AI review panel, rewrite and undo, voice |
| `KeyTouchLayout.kt` | Key touch handling: nearest key, multi-touch, rolling taps. Fast typing depends on it. |
| `KeySounds.kt` | Key sounds, synthesised in code into WAV files and played with SoundPool |
| `VoiceOrbView.kt` | The voice-listening animation |
| `AiClient.kt` | Ollama and Anthropic HTTP calls, plus the `RewriteStyle` list |
| `SettingsActivity.kt` | The app's home and setup screen, and the Keyboard Settings sheet |
| `ThemePalette.kt` | Light and dark palettes, and drawables |
| `Prefs.kt` | SharedPreferences settings and stats |
| `WordEngine.kt` | Offline autocorrect, word suggestions and next-word guesses: English with Banglish, plus German and Spanish (`assets/dict_*.txt`, `next_*.txt`, built by `tools/build_dictionary.py`, `tools/build_wordlists.py` and `tools/build_european.py`; sources in `tools/DATA-SOURCES.md`) |
| `BanglaPhonetic.kt` | Phonetic Bangla: Banglish typed on the QWERTY keys becomes Bangla script (`assets/bn_translit.txt`, `next_bn.txt`, built by `tools/build_bangla.py`), plus spelling rules for other words |

## Build and test

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- The package / applicationId is `com.example.quicktype`.
- When testing on a real phone with adb, first confirm the app or keyboard is actually on screen
  (`dumpsys window | grep mCurrentFocus`, `dumpsys input_method | grep mInputShown`) before sending
  `input tap` / `swipe`. Otherwise the taps land on whatever else is open.
- Never commit API keys, `local.properties` or build output.
- `Design/` holds third-party reference screenshots. It is git-ignored and must not be committed.

## Code conventions

- Only the Android SDK, no new dependencies, unless the owner agrees.
- Key handling runs on the UI thread on every keystroke. Keep it fast: no blocking IPC, disk or network there.
- Don't use another company's assets (sounds, images, fonts). Synthesise or draw originals.
