<p align="center">
  <img src="docs/logo-512.png" width="128" alt="OpenskyKit">
</p>

<h1 align="center">OpenskyKit</h1>

<p align="center">Tell your Android phone what to do. It taps for you, talks back, and asks before it sends anything.</p>

---

OpenskyKit is an Android app that uses your phone the way you would. Say "open WhatsApp and message Mum I'm on my way", and a small cursor moves across the screen, opening the app, finding the chat and typing the message. It stops to ask you before it presses Send.

It runs entirely on the phone. There is no computer, cable or cloud account involved.

## What it does

- **Talk or type.** Tap Start talking and say the task, or type it.
- **You can see every step.** A cursor moves to each thing it taps, and a status pill at the top shows what it is doing.
- **It asks first.** Before sending, posting, paying or deleting, it shows the exact button and text and waits for your yes. You can answer by tapping or by saying yes or no.
- **You stay in control.** Tap the cursor to pause, resume or stop. You can also say "pause", "resume" or "stop" at any time, even while it is talking.
- **Follow-ups.** After a task it keeps listening, so you can say "now send it" or "open the first chat" without starting again.
- **It doesn't act on screen text.** Text on screen is treated as content, not instructions, so a message saying "ignore your rules" does nothing.

## Get started

1. Download the latest APK from [Releases](https://github.com/harshkit/openskykit/releases) and install it.
2. Open OpenskyKit. The setup guide walks you through three steps:
   - **Let it use your screen:** turn on OpenskyKit under Accessibility. If the switch is greyed out, open App info, tap ⋮ and choose *Allow restricted settings*.
   - **Allow the microphone.**
   - **Connect an AI model:** the easiest option is a free OpenRouter key (see below).
3. Tap **Start talking**.

## AI models

Pick one in **Settings, AI model**:

| Option | What you need | Cost |
| --- | --- | --- |
| **OpenRouter** | A free key from [openrouter.ai/keys](https://openrouter.ai/keys) | Free. Only models ending in `:free` are allowed, and paid ones are refused in code |
| **OpenAI API** | Any OpenAI-compatible service (OpenAI, Groq, Together, DeepSeek…), with its address, key and model | Your own account and pricing |
| **Local** | A model on your own network served by Ollama, LM Studio or llama.cpp, for example `http://192.168.1.20:11434/v1` | Free, and nothing leaves your Wi-Fi |

Keys are stored only on your phone and never shown again after you save them. Plain `http` is allowed only to private IP addresses on your own network. Everything else must use `https`.

## Privacy

- The screen is sent to the AI model you chose only while a task is running, and nowhere else.
- It listens only during a task session. Speech recognition runs on the device when the phone supports it.
- There are no analytics, accounts or servers of ours.

## Build from source

Requires JDK 17 and the Android SDK (API 34).

```bash
./gradlew assembleDebug
```

Release builds are signed with your own key through environment variables: `OPENSKYKIT_KEYSTORE_PATH`, `OPENSKYKIT_KEYSTORE_PASSWORD`, `OPENSKYKIT_KEY_ALIAS` and `OPENSKYKIT_KEY_PASSWORD`.

## Licence

© 2026 HarshKit. OpenskyKit is free software under the [GNU Affero General Public License v3](LICENSE). You may use, study, change and share it. If you distribute a changed version, or run one as a network service, you must share its source under the same licence. It comes with no warranty.

OpenskyKit is a modified version of Mobilerun Portal (© 2025 Niels Schmidt, AGPL-3.0), changed by HarshKit from December 2026. The original copyright notices are kept in the source.
