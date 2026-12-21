# OpenChat Voice for Android

OpenChat Voice is a native Android port of the attached Python terminal chat. It supports typed and spoken turns in the same conversation and sends transcription, chat and speech requests through OpenRouter. It uses Android's microphone and audio APIs and has no Python runtime or desktop dependencies.

## First run

1. Open the signed APK on an Android 8.0 or later phone and follow the installation prompts.
2. Open **Settings**, paste your [OpenRouter API key](https://openrouter.ai/settings/keys), then tap **Save settings**. **Save and preview** saves the settings and reads a short sample with your chosen speech model.
3. Tap **Record**, speak, then tap **Send audio**. The transcript appears as your message and goes to the chat model. Allow microphone access when Android prompts.
4. Use **Hands-free** to let a pause end your turn. It listens again once playback finishes. Tap **End hands-free** to stop. The default wait is 1,300 ms. Adjust it under **Hands-free** in Settings if pauses between phrases get cut off.

You can type into the same chat. **Replay reply** regenerates speech for the latest complete reply using the current settings, so it sends another OpenRouter request. **New chat** clears the conversation on this device. The app stops recording when it leaves the foreground and stops listening after about 12 seconds without speech. A recording is limited to 60 seconds.

## Conversation summary

Open **Settings → Conversation summary** to change automatic compaction. The default threshold is 25 messages. The app checks before each reply and compacts when the existing history sent to the model exceeds that threshold. Your messages and assistant replies each count once.

- **Summarisation prompt** accepts custom instructions. Leave it blank to use the built-in prompt, which preserves relevant facts, decisions, names, preferences and unresolved questions.
- **Recent messages to keep** defaults to 10. The app sends these messages verbatim after the summary. You can set this to any number from 0 to the threshold.
- **Summarise older messages automatically** controls future compaction. The selected chat model generates the summary. If a summary request fails, the app uses the existing context for that turn.

## Presets

In **Settings → Presets**, tap **Save to slot**, choose one of the ten slots and give it a name. The preset captures your prompts, models, routes, voice, speech options, compaction and hands-free settings. Saving to an occupied slot lets you change its name and replace its settings.

Tap **Load slot** and select a named preset to apply it immediately and return to the current chat. All presets share the app-wide OpenRouter key. To change it, edit the key in Settings and tap **Save settings**. The app encrypts the key with Android Keystore.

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

The build script signs with a locally generated key. Keep that key for updates you build yourself. If Android reports a signing mismatch with an earlier APK, copy any messages you need before uninstalling it. The signing key for the separately distributed APK is excluded from this source archive. To use your own key, set `OPENCHAT_KEYSTORE`, `OPENCHAT_KEY_ALIAS` and `OPENCHAT_KEYSTORE_PASSWORD`.

The JVM smoke test uses a local HTTP fixture and covers the WAV header, all three OpenRouter request and response contracts, speech chunking, error handling, configurable compaction and preset serialisation. It needs an [org.json JAR](https://repo.maven.apache.org/maven2/org/json/json/) and a JDK.

```sh
JSON_JAR=/path/to/json.jar ./tests/run.sh
```
