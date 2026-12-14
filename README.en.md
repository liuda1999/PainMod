<div align="center">

<img src="docs/media/logo.png?v=2" alt="PainMod" width="96" />

# PainMod

**The AI assistant that lives in your phone: say one sentence, and it gets the job done in the background.**

It operates apps, answers and places calls, browses the web, runs code, and reads and writes your phone's data — all on a hidden background screen, while you keep using your phone as usual.

<a href="#-getting-started"><img src="https://img.shields.io/badge/Getting%20started-↓-2ea043?style=for-the-badge" alt="Getting started" /></a>
<a href="#-building-from-source"><img src="https://img.shields.io/badge/Build%20it%20yourself-Android%2010+-555?style=for-the-badge&logo=android&logoColor=white" alt="Build" /></a>
<a href="https://github.com/wangzan101/Mika"><img src="https://img.shields.io/badge/Upstream-wangzan101%2FMika-0969da?style=for-the-badge" alt="Upstream" /></a>

<sub>Free & open source · No server · No root · Apache-2.0</sub>

[简体中文](README.md) · English

</div>

---

> [!NOTE]
> Licensed under the [Apache License 2.0](LICENSE); heavily customized and hardened on top of the upstream project (echo-proof wake chain, device checkup, proactive task-completion feedback, home dashboard — see [Key changes](#key-changes-in-this-fork)). Feature demos and localized introductions live in the [upstream repo](https://github.com/wangzan101/Mika).

## ✨ What it can do

| Capability | Description |
|---|---|
| 🎙️ **Hands-free wake word** | Say the wake word (default 「爱丽丝」, customizable) and just talk: thinking, spoken replies, and barge-in interruption all work hands-free; echo guards stop the agent from hearing its own voice |
| 📱 **Say it, it's dispatched** | "Compare these three bubble-tea shops in a table" — it opens the right apps on a background screen, finishes the job, and reports back by voice; on a locked phone it guides you to unlock or parks the task until you say "continue" |
| 📞 **AI calls** | Answers incoming calls and places calls on your behalf (standard pipeline or realtime voice), then hands you a summary and to-dos |
| 🌐 **Built-in browser** | Desktop-grade, stays signed in — research, compare prices, download and upload |
| 🧮 **Per-chat sandbox** | A Linux environment on the phone: Python / Node / shell on demand |
| 🗂️ **Phone data** | App usage, notification lists, SMS codes, calendar, contacts — delete/send actions always ask first |
| ⏰ **Scheduled tasks** | "Every morning at 8, check these three group chats" — runs on time and reports back proactively |
| 🎨 **Images & videos** | Posters, illustrations, short clips (with your own keys: OpenAI / Gemini / Volcengine Ark) |
| 🧩 **Mini apps** | "Build me a water tracker" — small tools created in chat, each with its own screen and data |
| 🩺 **Device checkup** | First launch surveys the phone and generates a device manual, so the agent knows this hardware from day one |
| 🗣️ **13 UI languages** | English, Simplified/Traditional Chinese, Japanese, Korean, Spanish, Portuguese, Russian, Turkish, Vietnamese, Indonesian, Arabic, Persian |

Privacy principle: **no official server**. Chats and task data stay on the phone; model calls go directly to the provider you configure.

## 📖 Getting started

### 0. What you need

- An **Android 10+** phone (Xiaomi / Redmi MIUI / HyperOS devices are field-tested; other brands should work)
- An LLM API key: [DeepSeek](https://platform.deepseek.com/) recommended; any OpenAI-compatible endpoint works
- A SIM card if you want the AI-call features

### 1. Install

**Option A · build from source** (recommended; this repo ships no prebuilt APK outside Releases):

```bash
# Requirements: JDK 17 + Android SDK (API 35)
git clone https://github.com/liuda1999/PainMod.git
cd PainMod
./gradlew :app:assembleDebug        # Windows: gradlew.bat :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

**Option B · grab a release**: download the APK from [Releases](https://github.com/liuda1999/PainMod/releases), or use the [upstream releases](https://github.com/wangzan101/Mika/releases/latest) (close to this fork, minus the fork-specific fixes).

### 2. First launch

1. **Welcome** → tap "Start"
2. **Configure a model** → paste your API key (e.g. DeepSeek), tap "Test", save
3. **Phone-access grants** → enable accessibility (app operation), floating window (chat overlay), notification access (message lists), microphone (wake word); on Xiaomi set them to "Always allow"
4. **Device checkup**: the home screen shows "checkup in progress", then "checkup complete" — the agent now knows this device

### 3. Start talking

- Say the wake word **「爱丽丝」** (default; change it in Settings) → the overlay lights up → just talk
- Replies are spoken sentence by sentence; you can **interrupt mid-reply**, or say the wake word again for a hard barge-in
- Say "**退下**" / "**没事了**" ("stand down" / "we're done") to end the session; say "**继续**" ("continue") to resume a parked task
- Offline wake needs a voice pack: **Settings › Models › Voice input**; system recognition works without it, but on-device recognition is far better hands-free

### 4. Example prompts

```
"Compare bubble-tea shops nearby and make a price table"
"Summarize what this group chat talked about today"
"Check in to these three apps every morning at 8"
"Call the repairman and ask when he can come tomorrow"
"Where did my money go last month? Draw a chart"
"What was the verification code that just arrived?"
```

### 5. Troubleshooting

| Symptom | Fix |
|---|---|
| Wake word not recognized | ① Microphone permission must be "Always allow" (MIUI resets it on app updates); ② download the wake voice pack under Settings › Models › Voice input; ③ check the notification says "listening" rather than "waiting for model" |
| The agent hears its own voice / answers itself | This fork ships a three-layer echo guard; if it still happens, file an issue with logcat filtered by tag WakeConv or WakeEval |
| Task dispatched while the phone is locked | It guides you to unlock or parks the task; after unlocking, say "continue" |
| Speech cuts off mid-reply | Another app (or a call) took the audio focus; playback resumes when it is released |

## Key changes in this fork

Compared with upstream `wangzan101/Mika` (up to the latest commit):

- **Three-layer echo guard for the wake chain**: tiered post-speech silence windows, spoken-text sliding-window filtering, short-echo containment checks, back-channel residue filtering, and wake-word echo verification during speech — no more "the agent recognizes its own TTS as user input", no repeat-answer loops, no speech cut off by its own wake word
- **Talk over replies**: parallel listening during thinking/speech on on-device recognition, so words said right after a reply are never lost
- **Four-level task-completion feedback**: in-chat speech → proactive spoken report with listening → WeChat channel notification → persisted and announced at the next session opening
- **Device checkup**: first-launch survey generating a device manual the agent carries in its context; home-screen checkup banner
- **Home dashboard**: device, performance, today's usage, pending and scheduled tasks on one screen with a deep-space glass-panel look and particle motion
- **Engineering**: wake-word/persona auto-alignment, hot engine-slot rebuild, build caching and parallelism, 13-locale copy-consistency tests, and more

## 🛠️ Building from source

```bash
# Requirements: JDK 17, Android SDK (API 35), 8GB+ RAM
./gradlew :app:assembleDebug          # Debug APK
./gradlew :app:testDebugUnitTest      # Unit tests (4600+ cases)
```

- Layout: `app/` (Android UI & device capabilities) + `core/` (pure-Kotlin domain layer) + `companions/`, `plugins/`
- More developer docs in [`docs/dev`](docs/dev) and the upstream repo

## 📄 License & acknowledgements

- This project is licensed under the **[Apache License 2.0](LICENSE)**
- Upstream project [wangzan101/Mika (PainMod)](https://github.com/wangzan101/Mika) — every core capability here comes from it; full credit to the original author
- Modifications and additions © 2026 liuda1999, see [NOTICE](NOTICE)
