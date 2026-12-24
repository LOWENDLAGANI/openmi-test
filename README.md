# Openmi Android

> **Openmi — Making for everyone**

**Openmi — your AI coding agent, on your phone.**

Openmi Android gives Android developers and students a native Kotlin AI coding agent with an on-device native Termux Linux shell. Clone repositories, run `git`, `python`, `node`, and tests, and ship fixes right from your phone — using your own API keys (BYOK) or **2M free starter tokens (no card required)**.

> **Open Source Notice:** The client apps (`Openmi-Android`, `Openmi-Desktop`, `Openmi-cli`) are open source under the **MIT License**. The hosted Openmi Cloud backend is not open source.

---

## Download & Install

- **Latest APK:** [openmi-android.apk](https://github.com/LOWENDLAGANI/Openmi-Android/releases/latest/download/openmi-android.apk)
- **Checksums:** [SHA256SUMS.txt](https://github.com/LOWENDLAGANI/Openmi-Android/releases/latest/download/SHA256SUMS.txt)
- **All Releases:** [GitHub Releases](https://github.com/LOWENDLAGANI/Openmi-Android/releases)
- **Try in Browser (No Signup):** [openmi.space/try](https://www.openmi.space/try)

### Installing the APK (Unknown Sources)
1. Download `openmi-android.apk` above.
2. Open the downloaded file from your browser or Files app.
3. If Android prompts you, tap **Settings** → enable **Allow from this source** → go back.
4. Tap **Install**, open Openmi, and download the native Termux Linux bootstrap when setting up the terminal.

---

## What You Can Do in 5 Minutes

1. **Pick a model** — start with 2M free starter tokens or plug in your own OpenAI, Anthropic, Gemini, Groq, OpenRouter, or DeepSeek API key.
2. **Open or clone a repo** — run `git clone` in the built-in Linux terminal.
3. **Ask Openmi to inspect or fix code** — review clean diffs on your phone screen, run tests, and commit.

---

## The Openmi Ecosystem

| Surface | Repository / Link | License | Description |
|---|---|---|---|
| **Android App** *(this repo)* | [`LOWENDLAGANI/Openmi-Android`](https://github.com/LOWENDLAGANI/Openmi-Android) | MIT | Native Kotlin Android coding agent with embedded Linux shell. |
| **Desktop App (Windows)** | [`LOWENDLAGANI/Openmi-Desktop`](https://github.com/LOWENDLAGANI/Openmi-Desktop) | MIT | Native Tauri v2 coding studio for Windows 10/11. |
| **Terminal CLI / TUI** | [`LOWENDLAGANI/Openmi-cli`](https://github.com/LOWENDLAGANI/Openmi-cli) | MIT | Fast Rust (`ratatui`) TUI & headless CI agent. |
| **Web Sandbox & Docs** | [openmi.space/try](https://www.openmi.space/try) & [openmi.space/docs](https://www.openmi.space/docs) | GPL-3.0 | Zero-signup GitHub Repo Chat, downloads, changelog, and status. |

---

## Feedback & Support

Have a bug report or feature idea? Email **support@openmi.space** or open a [GitHub Issue](https://github.com/LOWENDLAGANI/Openmi-Android/issues).

## Building from Source

```bash
./gradlew :app:assembleDebug
```

Requires JDK 21 and Android SDK 37 / NDK 28.2. See [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) for the full CI build and signing setup.

## License

MIT — see [LICENSE](LICENSE).