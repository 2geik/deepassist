# deepAssist

deepAssist is an experimental Android voice assistant I developed for people who are blind or have low vision. Its voice first design aims to make everyday phone tasks possible with less screen navigation. It listens to a request, transcribes it, uses an AI model to decide which available actions to take, and speaks the result.

**Türkçe özet:** deepAssist, görme engelli kullanıcıların telefonu daha az ekrana bağımlı kullanabilmesi için geliştirdiğim deneysel bir Android sesli asistanıdır. Türkçe konuşmaları anlayıp arama, mesaj, cihaz denetimi ve web araştırması gibi işleri sesli etkileşimle yürütür.

## What it does

- Speech is recognized and spoken on the phone, without a network or a bill: [TinyASR](https://github.com/dkaraush/tinyasr)'s Turkish model listens (`tools/tinyasr`), [EMA Lightning](https://github.com/canberk7/ema-lightning) speaks (`tools/ema`). What is said never leaves the phone; only the resulting text goes to the language model. Android's own speech recognizer and voice are the fallbacks; once a session falls back it stays there, so voices don't alternate. A soft sound repeats from the end of the request until the answer is spoken.
- Tool based actions for calls, SMS, contacts, WhatsApp, notifications, media, YouTube, timers, device controls, location, weather, exchange rates, and web search.
- **Camera ("gözüm ol"):** describes what is in front of the user, reads labels, bills and medicine boxes, counts Turkish lira. When reading a page it first guides the hand ("biraz sola çevir") with on-device text detection.
- **Screen reading:** "ekranda ne yazıyor" reads the app on screen.
- **Phone control (`use_phone`):** for anything the dedicated tools can't do, an agent reads the screen through the accessibility service and taps, types and scrolls step by step. It asks for a spoken yes before sending a message or paying, never touches passwords, security or accessibility settings, and remembers the way a task was done as a reusable recipe.
- Local conversation history, saved memories, and notification/message history.
- Optional Tavily search fallback. Web search also tries Exa and DuckDuckGo without a personal API key.

## Agent capabilities

The assistant can carry out a request in several steps instead of matching one phrase to one fixed command. It selects from the tools available on the phone, uses a tool's result to decide the next step, and then gives a spoken answer. For example, it can look up a contact before placing a call, search the web and read a relevant page before answering, or check device context before changing a setting.

It can ask a spoken follow up when a request is ambiguous, request confirmation before calls or messages, and continue a conversation after completing an action. Saved memories and conversation history can provide context for later requests. Actions remain limited by Android permissions, installed apps, available services, and the tools implemented in this repository.

This is a prototype. Some actions depend on installed apps, Android version, granted permissions, and third party services. Review the permissions and source before installing it on a personal phone.

## Build and run

You need Android Studio with Android SDK 36 and JDK 17. The Gradle wrapper is included; the app supports Android 8.0 (API 26) and newer.

1. Clone the repository and open its root folder in Android Studio.
2. The speech models are in Git LFS: run `git lfs pull` if the files in `app/src/main/assets` are tiny. The Android SDK path belongs in `local.properties` or your usual Android environment configuration.
3. Sync Gradle, select the `app` configuration, and run it on a device. From a terminal, `./gradlew assembleDebug` builds the APK.
4. Grant only the permissions needed for the features you plan to use. The app's **Ayarlar** screen links to Android's permission and default assistant settings.
5. Open **Ayarlar > Yapay zekâ > Ana model**, pick a provider, paste your API key and press **Dene ve kaydet**.

### Choosing the language model

One API key runs the whole app; speech needs none. The settings offer OpenRouter, Google Gemini, OpenAI, Anthropic, Meta, DeepSeek, and any other service with an OpenAI compatible `https` address. The model must be able to call tools, and to see images for the camera and for screens without readable text. **Dene ve kaydet** checks both with a real request before saving, because not every model qualifies: several newer OpenAI models take tools only through the Responses API, which this app does not use (`gpt-6-luna` works through chat completions with reasoning off).

The app was developed and tested with Meta's `muse-ember-1.1`, also available on OpenRouter, and with DeepSeek. Other providers' request formats follow their documentation.

A second model can be set up as a backup, from any provider or as another model of the same one. It steps in when the main model fails, is silent for too long or runs out of credit. Without a backup nothing is ever sent to a second service.

For development, a debug build can take keys from `.env` instead (copy `.env.example`): `META_API_KEY`, `DEEPSEEK_API_KEY` as its fallback, and the optional `TAVILY_API_KEY`. A key entered in the app takes precedence. Release builds never contain keys from `.env`.

### A light build for your own phone

`./gradlew assemblePersonal` makes an APK as small and light as the release that still has your `.env` keys and the adb test hooks, signed with your debug key so that it installs over a debug build. Do not share it. Its log is read with `adb shell am broadcast -p com.deepassist -a com.deepassist.DUMP_DIAG` and `adb logcat -d -s Diag`, as `run-as` needs a debug build. Release and personal builds run through R8: what is reached only by name needs a rule in `app/proguard-rules.pro`.

The app is for 64-bit phones only (`arm64-v8a`). Both speech models are loaded when a session starts and given back two minutes after the last one.

## How it is organized

| Location | Purpose |
| --- | --- |
| `app/src/main/kotlin/com/deepassist/service/` | Foreground assistant, triggers, accessibility, and notification services |
| `app/src/main/kotlin/com/deepassist/llm/` | Language model providers, prompts, and tool call parsing |
| `app/src/main/kotlin/com/deepassist/speech/` | Speech recognition and speech output |
| `app/src/main/kotlin/com/deepassist/tools/` | Device and web actions available to the assistant |
| `app/src/main/kotlin/com/deepassist/data/` | Local history, memory, and app preferences |
| `app/src/main/AndroidManifest.xml` | Android components and requested permissions |
| `app/build.gradle.kts` | Android build; `.env` to `BuildConfig` for debug builds |

## Keys, endpoints, and data

`.env` and `local.properties` are ignored by Git. A key entered in the settings is stored on the phone, encrypted with the Android Keystore where the device supports it, and is sent only to the provider you chose. Use a revocable key with a spending limit. **Do not share debug or personal APKs:** they embed the values from your `.env`, and anyone with the APK can extract them.

API endpoint URLs in the source identify public services; the URLs themselves are not credentials. Do not put tokens in URLs, source files, screenshots, issue reports, or logs. If a key was committed previously, deleting it in a later commit does not remove it from Git history: revoke it first.

The app sends voice/text and relevant tool requests to the selected external providers. Camera photos and screenshots exist only in memory for the single request that sends them to the chosen language model provider; they are never written to storage or logs, and the last photo is kept in memory for at most two minutes for follow-up questions. Chat history, saved memories, and captured notifications/messages are stored in app private files on the phone; they are not encrypted by this project. Android backup is disabled. Granting notification, contacts, SMS, location, and accessibility access exposes sensitive device data to the app and potentially to a tool request. See the manifest and individual tool implementations for exact behavior.

## Contributing

Open an issue with reproduction steps and Android version, or send a focused pull request. Before submitting, run `./gradlew assembleDebug testDebugUnitTest`, check `git status`, and confirm that no `.env`, `local.properties`, APK, or personal data is staged. Unit tests cover the agent's safety rules, camera framing cues, shortcut recipes and tool definitions.

Debug builds accept adb test hooks (DUMP-protected, so only adb can send them):

```bash
adb shell am broadcast -p com.deepassist -a com.deepassist.DEBUG_PROMPT --es text "'saat kaç'"
adb shell am broadcast -p com.deepassist -a com.deepassist.DUMP_SCREEN
adb shell am broadcast -p com.deepassist -a com.deepassist.DEBUG_STT --es mode android
adb shell am broadcast -p com.deepassist -a com.deepassist.DEBUG_TTS --es mode android
adb shell am broadcast -p com.deepassist -a com.deepassist.DEBUG_HEAR --es files soru.wav --el delay 500
```

`DEBUG_STT` / `DEBUG_TTS` with `mode android` use Android's recognizer / voice (the fallbacks) until the app restarts; `mode auto` goes back to TinyASR / EMA. `DEBUG_HEAR` plays recordings from the app's `files/hear/` to the recognizer instead of the microphone, one per listen (`--ez mix true` adds them to the microphone, to talk over the assistant's real voice).

`adb exec-out run-as com.deepassist cat files/diag.log` shows the on-device event log (triggers, service starts, crashes; no content).
