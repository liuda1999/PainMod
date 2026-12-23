<div align="center">

<img src="docs/media/logo.png?v=2" alt="PainMod" width="96" />

# PainMod

**The AI assistant that lives in your phone: say one sentence, and it gets the job done in the background — then turns what worked into a reusable quick index with safety guards.**

It operates apps, answers and places calls, browses the web, runs code, and reads and writes your phone's data — all on a hidden background screen, while you keep using your phone as usual. A daily Main chat ties together all of today's conversations and tasks, while older chats stay readable in read-only mode.

<a href="#-getting-started"><img src="https://img.shields.io/badge/Getting%20started-↓-2ea043?style=for-the-badge" alt="Getting started" /></a>
<a href="#-building-from-source"><img src="https://img.shields.io/badge/Build%20it%20yourself-Android%2010+-555?style=for-the-badge&logo=android&logoColor=white" alt="Build" /></a>
<a href="https://github.com/liuda1999/PainMod/releases"><img src="https://img.shields.io/badge/Releases-Download%20APK-2ea043?style=for-the-badge&logo=github&logoColor=white" alt="Releases" /></a>

<sub>Free & open source · No server · No root · Apache-2.0</sub>

[简体中文](README.md) · English

</div>

---

> [!NOTE]
> Licensed under the [Apache License 2.0](LICENSE). The built-in skills and supported provider lists are below under [Built-in knowledge](#内置知识--built-in-knowledge--providers由-gradlew-updatereadme-生成勿手改); design highlights are in [Highlights](#highlights).

## ✨ What it can do

| Capability | Description |
|---|---|
| 🎙️ **Full hands-free voice pipeline** | Say the wake word (default 「爱丽丝」, customizable; voiceprint wake works once enrolled) and just talk: on-device offline recognition first with system recognizer fallback, barge-in during thinking or playback, and a three-layer echo guard so it never mistakes its own TTS for you. On a locked phone it guides you to unlock or parks the task until you say "continue" |
| 🗂️ **Daily Main chat + sub-chats** | One Main chat is created automatically each day and records all of today's conversations and task list. Tasks run in isolated sub-chats that write back only a one-line status/summary; the Main chat can dispatch and look up its sub-chats, while older chats stay available read-only |
| 📱 **Say it, it's dispatched** | "Compare these three bubble-tea shops in a table" — it opens the right apps on a hidden background screen, finishes the job, and reports back by voice; multi-app tasks advance stage by stage |
| ⚡ **Shortcut navigation · Quick index** | After every stage and at task completion, the system itself turns a successful run into a quick index (no need for the model to volunteer): UI runs store pages and replayable steps; data-API runs store an "enter → locate → execute" dynamic template (e.g. deleting the newest screenshot). Later runs with the same goal get the plan injected deterministically at opening. Targets like "newest screenshot" are re-resolved at runtime instead of pinning an old file id; irreversible steps (delete, pay, uninstall) withhold stored arguments and carry safety guards against wrong-target or wider deletion |
| 🗂️ **Direct phone data** | App usage, notifications, SMS codes, gallery/media files, calendar, contacts — query, edit and delete by voice; irreversible actions follow your approval mode and are auditable, and media deletion is scoped to a single id |
| 📄 **Shared materials & cross-chat memory** | Archive reports and long texts once, search and reuse them across chats; task memories, personal skills and app knowledge are learned at task end and offered to new tasks |
| 📞 **AI calls** | Answers incoming calls and places calls on your behalf (standard pipeline or realtime voice), then hands you a summary and to-dos |
| 🌐 **Built-in browser** | Desktop-grade, stays signed in — research, compare prices, download and upload |
| 🧮 **Per-chat sandbox** | A Linux environment on the phone: Python / Node / shell on demand |
| ⏰ **Scheduled tasks** | "Every morning at 8, check these three group chats" — runs on time and reports back proactively |
| 🎨 **Images & videos** | Posters, illustrations, short clips (with your own keys: OpenAI / Gemini / Volcengine Ark) |
| 🧩 **Mini apps** | "Build me a water tracker" — small tools created in chat, each with its own screen and data |
| 🩺 **Device checkup + home dashboard** | First launch surveys the phone and generates a device manual, so the agent knows this hardware from day one; the home screen shows device, performance, today's usage, pending and scheduled tasks at a glance |
| 🗣️ **13 UI languages** | English, Simplified/Traditional Chinese, Japanese, Korean, Spanish, Portuguese, Russian, Turkish, Vietnamese, Indonesian, Arabic, Persian |

Privacy principle: **no official server**. Chats, tasks and quick indexes stay on the phone; model calls go directly to the provider you configure.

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

**Option B · grab a release**: download the ready-made APK from [Releases](https://github.com/liuda1999/PainMod/releases) and install it directly.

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
"Delete the most recent screenshot in my gallery" (the quick index remembers the path and reuses it safely)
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

## Highlights

- **Quick index (0.08)**: generated automatically at stage and task completion, not left to the model's discretion; matched deterministically at task opening and injected as a replay plan; data-API tasks use a "locate → resolve at runtime → act on one item" template with no pinned media id; irreversible steps (delete, pay, uninstall) withhold arguments, are flagged destructive and carry safety guards so replay never widens the deletion scope
- **Daily Main chat system**: the app opens straight into today's Main chat, which records all conversations and the task index; tasks run in isolated sub-chats that write back a one-line summary. Older chats are read-only so you cannot message into them by mistake; wake-word and voice-call sessions also bind to the daily Main chat
- **Three-layer echo guard for the wake chain**: tiered post-speech silence windows, spoken-text sliding-window filtering, short-echo containment checks, back-channel residue filtering, and wake-word echo verification during speech — no more "the agent recognizes its own TTS as user input", no repeat-answer loops, no speech cut off by its own wake word
- **Barge-in plus full exception handling**: parallel listening during thinking/speech on on-device recognition so words said right after a reply are never lost; explicit exit or fallback paths for silence, recognizer failures, noise, timeouts, lock screen, missing models and restricted microphone
- **Four-level task-completion feedback**: in-chat speech → proactive spoken report with listening → WeChat channel notification → persisted and announced at the next session opening
- **Shared materials and memory learning**: archive/search/reuse reports across chats; extract memories, record skill outcomes and draft app knowledge at task end
- **Device checkup and home dashboard**: first-launch survey generating a device manual the agent carries in its context; a single home screen shows device, performance, today's usage, pending and scheduled tasks
- **Secure by default**: plain-HTTP endpoints on the public internet are blocked at code level (self-hosted LAN/localhost stays allowed), encrypted backup passphrase, irreversible actions governed by approval mode and audit logs, and navigation replay never reuses stored arguments for dangerous steps
- **Engineering**: wake-word/persona auto-alignment, hot engine-slot rebuild, build caching and parallelism, 13-locale copy-consistency tests, and full unit regressions across navigation, fixes, voice and Main-chat sessions

## 🛠️ Building from source

```bash
# Requirements: JDK 17, Android SDK (API 35), 8GB+ RAM
./gradlew :app:assembleDebug          # Debug APK
./gradlew :app:testDebugUnitTest      # Unit tests (4600+ cases)
```

- Layout: `app/` (Android UI & device capabilities) + `core/` (pure-Kotlin domain layer) + `companions/`, `plugins/`
- More developer docs in [`docs/dev`](docs/dev)

## 📄 License

- This project is licensed under the **[Apache License 2.0](LICENSE)**
- © 2026 liuda1999; third-party components and historical attribution are listed in [NOTICE](NOTICE)
