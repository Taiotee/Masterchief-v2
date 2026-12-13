# Spartan OS — Masterchief v2 Specification

A personal AI agent for one phone: **OPPO A74 5G** (Snapdragon 480, 6 GB RAM, Android 13 / ColorOS 13; also runs on Android 11–12).
Themed around Halo: **Cortana is the mind** (talks, thinks, remembers, advises). **Master Chief is the operator** (carries out actions on the phone).
Personal, sideloaded APK — not for the Play Store.

---

## 1. Core principles

1. **On-device first, AI last.** Cheap local checks (rules, file fingerprints, pattern matching) filter everything; an AI model is only called when something is worth thinking about.
2. **Three thinking tiers.** Reflex (on-device rules, no AI) → Quick thought (fast/cheap model) → Deep thought (strongest model). Cortana routes each job; the user can override.
3. **Event-driven, not polling.** Wakes on notifications, screen changes, charging, alarms. Heavy jobs run at night while charging.
4. **Native actions first.** Use Android APIs directly inside the app; drive other apps through screen control only when there is no other way.
5. **Observe → act → verify → recover → report** for every action in another app.
6. **One encrypted memory** on the phone; only the minimum context is sent to an AI.
7. **Learns from feedback** — every accept, reject and undo tunes future behaviour.
8. **Built for 6 GB RAM** — one lightweight foreground service, small footprint, ColorOS battery-exemption onboarding.

## 2. Interface & theme

- Halo-style HUD interface (original artwork — no official Halo art, logos, audio or music).
- **Design language — highly developed, futuristic HUD:**
  - Dark "visor" base with layered translucent glass panels, holographic blue (Cortana) and armour green/gold (Master Chief) accents, thin glowing line-work, angular cut-corner frames, subtle scan-lines and grain.
  - Living interface: animated boot sequence, Cortana as a reactive holographic presence (form and glow respond to her voice and state), Master Chief status as a tactical readout (shield bar = battery, motion-tracker radar for alerts, mission objectives panel).
  - Motion everywhere, but purposeful: panels assemble/disassemble, numbers count up, voice waveform rings, parallax with phone tilt, haptic ticks on key actions.
  - Data shown as instruments: radial gauges, sparklines (SOL, spending, battery), timeline of the day, threat indicators from the scam shield.
  - Custom futuristic display typeface + monospaced readouts; dense but readable, large touch targets.
  - Smooth 60 fps on the A74 (GPU shaders kept light; reduced-motion switch for battery saver).
- **Floating icons** for Cortana and Master Chief over every app (draggable; glow states: idle / listening / thinking / acting).
  - Tap Cortana → talk or chat. Tap Master Chief → current missions, give commands.
- Home-screen **HUD widget** (day, battery, missions, alerts, SOL price) and a **Quick Settings tile**.
- Registered as the phone's **default assistant** (long-press home/power summons Cortana with screen context).
- **Share to Cortana** from any app.
- Cortana ↔ Master Chief banter; tasks framed as mission briefings; **medals** for goals hit.

## 3. Voice

- **Wake word** by voice ("Cortana" or custom), on-device, works with the screen off. Persistent "listening" notification (Android requirement); on/off switch and schedule.
- Speech-to-text for commands and dictation.
- Text-to-speech: original Halo-style voices — calm, warm, slightly synthetic female for Cortana; low, measured male for Master Chief — with audio effects (digital shimmer / radio filter). Not a clone of any actor's voice.

## 3a. Sound design

- **Futuristic, original sound set** (synthesised for Spartan OS — no audio taken from Halo games, shows or films).
- Distinct sounds per event so you know what happened without looking:
  - Cortana: wake-word heard (rising shimmer), thinking (soft pulse), speaking start/end, insight/suggestion chime.
  - Master Chief: mission start, step done, mission complete, mission failed / needs you.
  - Alerts: important email, priority message, reminder, alarm (escalating), SOL price alert (up / down variants), scam/threat warning, low battery shield-down.
  - UI: boot sequence, panel open/close, confirm, error, haptic-paired ticks.
- Urgency levels: subtle → standard → critical (critical can break through Do Not Disturb if allowed).
- Options: volume per category, quiet hours, sound packs (e.g. "Cortana", "Tactical", "Minimal"), haptics only.
- Also available as system notification and ringtone sounds for the rest of the phone.

## 4. AI logic & model switching

- Providers: **OpenRouter**, **Google Gemini**, **Local AI**.
  - Local AI on the phone: Gemma 3 1B, Qwen 2.5 1.5B, Gemma 3n E2B (download in-app or pick a model file).
  - Local AI on a computer over Wi-Fi: Ollama / LM Studio (enter address).
- "Get models" fetches the live model list from each provider.
- Choose a model per role/tier: Cortana (thinking), Master Chief (actions), quick tier, backup/fallback. Switch any time.
- **Auto routing:** simple jobs → local/cheap; hard jobs → strongest cloud model.
- **Private mode:** chosen data (finances, private chats, chosen apps' screens) is processed by local AI only.
- **Offline fallback** to local AI ("Running on local systems").
- Live **AI spend tracker** with daily/monthly caps.

## 5. Perception

- **Screen — on demand:** "Cortana, look at this" — explain, translate, summarise, reply, scam-check.
- **Screen — background watching:** Accessibility reads on-screen text continuously (cheap); on-device triggers (scam link, payment, date/time, booking, important message) escalate to a screenshot sent to a vision model; Cortana offers help via her glowing icon.
  - Off-limits app list, interruption level (quiet / balanced / proactive), pause button & schedule, daily AI budget, on-screen indicator, screenshots discarded after use.
- Notifications, SMS, call log, contacts, calendar, email, files & photos, location, app usage, music playing, device status, step counter.
- Camera brain: receipts → expenses, document scanning, "what is this?".

## 6. Memory & learning

- Encrypted on-device memory: people, places, routines, preferences, money, music, habits.
- View / edit / forget; one-tap wipe; encrypted backup.
- Learns importance, junk-file judgement, interruption timing and writing style from feedback.

## 7. Actions (Master Chief)

**Native, inside the app:** files, reminders, alarms & timers (own alarm engine), calendar, contacts, SMS, email (Gmail via app password: read, sort, write, send), brightness, Do Not Disturb, volume, flashlight, notification clearing, music control, WhatsApp replies via notification direct reply.

**Via screen control (last resort):** new WhatsApp messages, bookings, any in-app task, Wi-Fi / Bluetooth / hotspot / mobile data toggles.

- Missions: multi-step goals worked on over time with progress reports.
- Learn by demonstration: record a task once, replay on command.
- Web research reports with sources.
- **Social media posting** (Facebook, Instagram, X, TikTok, WhatsApp Status, LinkedIn) via screen control: AI-drafted posts in the user's style, photo selection by description, scheduled posts, cross-posting, comment summaries and reply drafts. Posting is **Ask first** by default.

### Autonomy levels (per action type)
- **Ask first** (default): sending messages/emails, calls, payments, deleting non-duplicates.
- **Do it and tell me:** reminders, cleanup.
- **Silent:** brightness, clearing notifications.
- Everything recorded in the **Mission Log** with undo where possible.

## 8. Automations

- **Duplicate cleanup — fully autonomous, permanent deletion, no confirmation.**
  - Nightly while charging + when new files arrive.
  - Exact duplicates by content fingerprint (regardless of name); name + content matches.
  - Near-duplicate photos (bursts, resized, re-sent) removed only at high confidence; borderline skipped.
  - Keeps exactly one best copy (original, highest quality, proper folder); the last copy can never be deleted.
  - Protected folders never touched (app data, important documents, user list).
  - Smart junk: old APKs, blank/blurry photos, empty folders, etc.
  - Summary in Mission Log and morning briefing.
- **Morning briefing** — by email and/or voice: weather, calendar, important emails/messages, money, markets & SOL, reminders, cleanup report.
- **Important-email detection** with voice/banner alerts; learns from behaviour.
- **Notification cleanup:** remove spam/repeats, batch noise into digests, let urgent through.
- **Smart reminders & alarms** from messages/emails ("meeting tomorrow at 3"); promise tracker.
- **Adaptive brightness** by time, battery, activity.
- **Routines:** Night / Wake-up / Drive modes, learned from habits.
- Location-based reminders.

## 9. Finance & investing

- Reads bank alert SMS/emails (no bank logins) → categorised spending, subscriptions, budgets, unusual-spend alerts, weekly advice.
- **Investment advice:** market & crypto news watch, portfolio-aware advice, reasoned answers ("should I buy more SOL?"). Informational — not a licensed adviser.
- **Solana:** live price & charts, custom alerts (price thresholds, % moves, volume), news-driven early warnings; other coins/stocks optional.
- **Wallet:**
  - Watch-only mode (track existing address) — default start.
  - Built-in self-custody wallet: keys in the phone's secure hardware; **AI can view and prepare but never sign or send**; every send needs fingerprint on a locked screen screen-control cannot operate; recovery phrase never sent to any AI or shown to the screen watcher; scam/address warnings; daily limits & trusted addresses.

## 10. People & communication

- WhatsApp voice-note transcription & summaries.
- Replies drafted in the user's own style.
- Promise tracker, relationship keeper, birthdays, "who's waiting on me".
- Call assistant: announce caller, auto-text when busy/driving, missed-call follow-ups (no call recording).
- Meeting/lecture/idea recorder with transcript, summary and to-dos.

## 11. Files & photos

- Photo search by description (on-device labelling).
- Ask questions over documents on the phone.

## 12. Security & wellbeing

- Scam shield (texts, links, callers).
- Anti-theft: SIM-change alert, wrong-PIN photo, secret SMS code to locate/ring.
- Privacy vault (fingerprint-locked features), off-limits lists.
- Screen-time coaching, bedtime wind-down, sleep estimate, steps, water/medication reminders.
- Phone health: battery wear, storage, power-draining apps, data use.
- "Rampancy monitor": AI spend, errors and battery health of Spartan OS itself.
- Weekly debrief report.

## 13. Self-update & self-build

- **Self-update:** checks GitHub releases, verifies the app signature, installs at a safe moment, rolls back automatically on failure.
- **Brain updates without reinstall:** model lists, skills, scam patterns, app-control routes.
- **New skills:** composed from existing abilities; approved by the user before running autonomously.
- **Self-build — approve first:** Cortana writes code changes with a coding model → commits to the repo → GitHub Actions builds & tests (auto-fix retries within a limit) → signed build → shows the user the proposed change → installs only after approval → trial period with automatic rollback.
  - **Protected core** cannot be self-modified (CI rejects changes): wallet, signature/rollback logic, permission limits, protected folders, spending caps, build/test pipeline.

## 14. Platform limits (accepted)

- Banking/secure apps block screen control → finance uses alert SMS/emails.
- ColorOS background killing → battery-optimisation exemption onboarding.
- Wake word and background watching cost battery → schedules and switches.
- Cloud AI costs credit; on-phone AI is small and slow.
- Android shows a one-tap install prompt at least for the first self-update.

## 15. Build phases

1. Foundation: app shell, HUD theme, floating icons, Cortana chat, OpenRouter/Gemini/Local model switching, settings, CI build.
2. Voice: wake word, speech in/out, character voices.
3. Phone access: permissions onboarding, notifications, SMS, calendar, contacts, files, foreground service.
4. Memory & learning.
5. Master Chief actions: screen reading/control, verify loop, WhatsApp, email, bookings, missions.
6. Automations: duplicate cleanup, briefing, notification cleanup, brightness, reminders, routines, background screen watching.
7. Finance, investing, Solana tracking & wallet.
8. Extras: people tools, photos/docs, security, wellbeing, widget, default assistant, medals.
9. Self-update, skills, self-build pipeline.
