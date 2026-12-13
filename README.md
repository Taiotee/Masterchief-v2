# Spartan OS — Masterchief v2

A personal, Halo-themed AI agent for the OPPO A74 5G (Android 13).
**Cortana** is the mind; **Master Chief** is the operator. Full blueprint: [`docs/SPEC.md`](docs/SPEC.md).

## Install on your phone
1. Open **Releases** on this repo's GitHub page (on your phone's browser).
2. Download the newest `SpartanOS-v0.1.N.apk`.
3. Open it and allow "Install unknown apps" for your browser when asked.
New builds install over the old one — your settings stay.

## Phase 1 — Foundation (this build)
- Futuristic HUD interface: animated boot sequence, hex-grid visor background, glass panels, Cortana hologram, Master Chief motion tracker, battery "shield".
- Chat with Cortana (mind) and Master Chief (operator).
- AI Core: OpenRouter, Google Gemini and Local AI (Ollama / LM Studio over Wi-Fi). Live model lists, search, free-only filter, a model per role (Cortana, Chief, Quick, Backup) with automatic fallback.
- API keys encrypted with the phone's hardware keystore.
- Floating Cortana and Master Chief icons over every app (drag, snap to edge, tap to open).
- Original synthesised sound set (`tools/sfx.py`) and haptics.

## Build
GitHub Actions builds every push to `main` and publishes a release. Locally: `./gradlew assembleRelease`.

## Signing
Builds are signed with the development key in `signing/` unless the repository secrets
`SPARTAN_KEYSTORE_B64`, `SPARTAN_STORE_PASSWORD`, `SPARTAN_KEY_ALIAS`, `SPARTAN_KEY_PASSWORD` are set.
Switch to a private key before the wallet and self-update phases.

Fonts: Orbitron, Rajdhani, Share Tech Mono — SIL Open Font License.
