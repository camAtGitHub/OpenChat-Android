# OpenChat Voice for Android

OpenChat Voice is a native Android port of the attached Python terminal chat. It supports typed and spoken turns in the same conversation and sends transcription, chat and speech requests through OpenRouter. It uses Android's microphone and audio APIs and has no Python runtime or desktop dependencies.

## First run

1. Open the signed APK on an Android 8.0 or later phone and follow the installation prompts.
2. Open **Settings**, paste your [OpenRouter API key](https://openrouter.ai/settings/keys), then tap **Save settings**. **Save and preview** saves the settings and reads a short sample with your chosen speech model.
3. Tap **Record**, speak, then tap **Send audio**. The transcript appears as your message and goes to the chat model. Allow microphone access when Android prompts.
4. Use **Hands-free** to let a pause end your turn. It listens again once playback finishes. Tap **End hands-free** to stop. The default thinking pause is 1.3 seconds.

You can type into the same chat. **Replay reply** regenerates speech for the latest complete reply using the current settings, so it sends another OpenRouter request. **New chat** clears the conversation on this device. The app stops recording when it leaves the foreground.

## Recording and display

These controls apply across all presets. Tap **Save settings** to apply changes.

- **Recording limit** defaults to one minute for both modes. Choose 30 seconds, 1, 2, 5 or 10 minutes, or **Custom** for 1–900 seconds. The ring shows how much time remains. At the limit, the app sends the audio automatically. Hands-free starts the ring when it detects speech and keeps a short lead-in. Your transcription provider may limit long uploads.
- **Hands-free** shows a local microphone test when the meter is visible and microphone permission is granted. Tap **Test mic** to grant permission or resume a stopped test. Watch the dot while quiet, then speak normally. Move the sensitivity slider until the white line sits above room noise and below your speaking level. Moving right makes quieter speech easier to detect. The centre uses the original adaptive activation threshold. The test does not store or upload audio.
- **Thinking pause** sets how long to wait after speech before sending. Adjust in whole seconds from 1 to 30. Reset restores 1.3 seconds. Existing saved pauses carry over.
- **Listening timeout** stops hands-free without sending if no speech begins within 12 seconds by default. Choose a preset or enter 1–600 seconds.
- **Text size** adjusts app text from 80% to 150% in 10% steps. At 100% it follows Android’s text size. System menus and dialogs retain their own sizing.

## Encrypted backup

Open **Settings → Encrypted backup → Export backup**. Enter and confirm a unique password of at least 12 characters, then choose a location in Android’s file picker. Keep the password somewhere safe. The app cannot recover it.

The `.openchat` file includes the settings and API key currently shown, all ten named or empty slots, saved chat history, model context, continuity capsules and the unsent draft. Export includes edits on screen without saving them locally. The app retains up to 100 visible messages. Temporary recordings and playback files are excluded.

To move between devices or between OpenChat Preview and Voice, select **Import backup**, choose the file, enter the password and check the slot and message counts. **Replace and restore** replaces all settings, the API key, all slots, conversation and draft. Empty slots in the backup clear corresponding slots. Export your current data first if you want to keep it. The restored draft returns to the message field without sending.

The app encrypts the file locally before opening the save picker. Version 1 uses AES-256-GCM with a fresh 12-byte nonce, a 16-byte tag and an authenticated header. PBKDF2-HMAC-SHA256 derives the key from the password with 600,000 iterations and a fresh 16-byte salt. The backup password is never saved. On restore the app encrypts the API key with the destination Android Keystore. Backup payloads are limited to 8 MiB. The selected storage provider receives the encrypted file.

## Conversation summary

Open **Settings → Conversation summary** to change automatic compaction. The default threshold is 25 messages. The app checks before each reply and compacts when the existing history sent to the model exceeds that threshold. Your messages and assistant replies each count once.

- **Summarisation prompt** accepts custom instructions. Leave it blank to use the built-in prompt, which preserves relevant facts, decisions, names, preferences and unresolved questions.
- **Recent messages to keep** defaults to 10. The app sends these messages verbatim after the summary. You can set this to any number from 0 to the threshold.
- **Summarise older messages automatically** controls future compaction. The selected chat model generates the summary. If a summary request fails, the app uses the existing context for that turn.

A small **Summary** divider marks the first turn using each new capsule. Tap it to read or collapse the full text. Dividers are stored with the visible history and do not count as messages or trigger speech playback.

## Presets

In **Settings → Presets**, tap **Save to slot**, choose one of the ten slots and give it a name. The preset captures your prompts, models, routes, voice, speech options, compaction and temperature. Older slots cannot override your current microphone settings. Saving to an occupied slot lets you change its name and replace its settings.

Tap **Load slot** and select a named preset to apply it immediately and return to the current chat. All presets share the app-wide OpenRouter key. To change it, edit the key in Settings and tap **Save settings**. The app encrypts the key with Android Keystore.

Under **Chat → Temperature**, **Model default** leaves temperature out of the request. Tap either adjustment button to start at 1.0, then adjust by 0.1 between 0.0 and 2.0. **Reset** restores the model default. A selected value applies to chat and summary requests.

## Models and voices

| Stage | Default | What you can change |
| --- | --- | --- |
| Chat | `mistralai/mistral-large-2512` | Model ID, optional provider route, system prompt |
| Transcription | `openai/whisper-large-v3-turbo` | Model ID and optional two-letter language code |
| Speech | `google/gemini-3.8-flash-lite-tts` | Model ID, optional provider route, voice, delivery instructions and format |

Tap **Browse** to search OpenRouter's current models for each stage, or enter a model ID directly. Under Speech, **Browse speech routes, voices and formats** shows the choices advertised for that model. Leave a route blank to let OpenRouter choose. Transcription supports model selection. OpenRouter's transcription endpoint does not apply per-request route pinning. [Transcription routing](https://openrouter.ai/blog/tutorials/transcription-on-openrouter/)

The Gemini default uses the **Kore** voice and streams mono 16-bit little-endian PCM at 24 kHz. For another model, use a format it advertises. MP3 and WAV play after each speech segment downloads. PCM plays as bytes arrive and needs the model's sample rate. Delivery instructions only work on endpoints that support them. Clear the field if your selected endpoint rejects it. [OpenRouter speech API](https://openrouter.ai/docs/api/api-reference/tts/create-speech)

## How this port works

- `MicCapture` uses Android `AudioRecord`. It hands a WAV recording to the transcription adapter. Hands-free uses signal level and a configurable silence timer to end a turn. Recording and playback alternate.
- `Router` calls OpenRouter's separate transcription, chat-completion and speech endpoints. Each stage receives its own model and parameters. `Config` holds the selected options and `SettingsScreen` loads the catalogs.
- `Conversation` shares context across typed and spoken turns and applies the selected compaction settings. The latest 100 visible messages are saved in app-private storage.
- `SpeechChunks` breaks the streamed reply at sentence or paragraph boundaries once a chunk is long enough. It gives ellipses a shorter pause in speech. `SpeechQueue` fetches the current segment and up to one ahead. `SpeechOutput` plays them in order, streaming PCM through `AudioTrack` and playing MP3/WAV through `MediaPlayer`.

Microphone recordings are held in memory and uploaded to OpenRouter when you send a turn. Chat text and speech synthesis text also go to OpenRouter. MP3/WAV playback uses temporary files in the app's cache.

## Build and check

On Linux or macOS, install a JDK with `javac`, `zip`, Android SDK Platform 35 and Build Tools 35.0.1. Set `ANDROID_HOME` to your SDK root.

```sh
sdkmanager 'platforms;android-35' 'build-tools;35.0.1'
./build.sh
adb install -r build/OpenChat-Voice.apk
```

Run `./build.sh --preview` to produce `build/OpenChat-Preview.apk`. Its separate package lets you try it alongside the original app without touching existing data. Preview has its own chat, settings and API key.

The build script signs with a locally generated key. Keep that key for updates you build yourself. If Android reports a signing mismatch with an earlier APK, copy any messages you need before uninstalling it. The signing key for the separately distributed APK is excluded from this source archive. To use your own key, set `OPENCHAT_KEYSTORE`, `OPENCHAT_KEY_ALIAS` and `OPENCHAT_KEYSTORE_PASSWORD`.

The JVM smoke test uses a local HTTP fixture and covers the WAV header, all three OpenRouter request and response contracts, speech chunking, error handling, temperature, voice detection, recording buffers, summary dividers and preset migration. It needs an [org.json JAR](https://repo.maven.apache.org/maven2/org/json/json/) and a JDK.

```sh
JSON_JAR=/path/to/json.jar ./tests/run.sh
```
