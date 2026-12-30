# PocketSyntax

**An Android IDE that builds real Gradle projects — on your phone, or in the cloud.**

[![GitHub stars](https://img.shields.io/github/stars/hasan-sakib-builds/PocketSyntax?style=social)](https://github.com/hasan-sakib-builds/PocketSyntax)
[![GitHub forks](https://img.shields.io/github/forks/hasan-sakib-builds/PocketSyntax?style=social)](https://github.com/hasan-sakib-builds/PocketSyntax)
[![GitHub issues](https://img.shields.io/github/issues/hasan-sakib-builds/PocketSyntax)](https://github.com/hasan-sakib-builds/PocketSyntax/issues)
[![License](https://img.shields.io/github/license/hasan-sakib-builds/PocketSyntax)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white)](#)
[![Language](https://img.shields.io/badge/language-Java-orange)](#)

---

## 📱 What is PocketSyntax?

PocketSyntax is an Android code editor that lets you **write, compile, and build Android apps directly on your device** — no laptop required.

It runs a real build pipeline (Java compilation → dexing → APK packaging → signing) **locally on your phone**, and when your device can't handle it — or the project needs it — it falls back to **GitHub Actions** to build in the cloud.

> 🎯 **The goal:** turn "I want to build an Android app" into something you can start from the phone in your pocket.

<!-- VERIFY: add a demo GIF here — this is the single most important thing for getting stars -->
<p align="center">
  <img src="docs/demo.gif" alt="PocketSyntax demo" width="600"/>
</p>

---

## ✨ Features

- 📝 **Code editor** — syntax highlighting, tabbed files, and a clean dark theme
- ⚙️ **On-device Gradle build** — compiles Java with ECJ, dexes with R8/D8, packages and signs the APK locally
- ☁️ **GitHub Actions fallback** — pushes to a repo and triggers a cloud build when the device is limited
- 📦 **Toolchain on demand** — the app itself stays small. The Android SDK jar and AndroidX libraries (about 42 MB) are downloaded once, the first time you use an offline build, and then live on the phone. No external SDK setup is required
- 🐛 **In-app crash debugger** — any build failure opens a `DebugActivity` with the full stack trace, so you can actually see what broke
- 🚀 **One-tap install** — installs the built APK straight onto the device
- 🌗 **Two themes** — Dark and White, both with the Sky Blue (`#38BDF8`) brand color. The choice is saved and applies without a restart
- 🎨 **Visual layout designer** — drag-and-drop editor for layout XML in a phone mock-up. Open a layout, tap **Design** (or *Design layout* in the project menu). Every change is written straight back into the code editor
- 🤖 **AI assistant (bring your own key)** — reads, searches and edits project files, asking before each edit. Works with OpenAI-compatible endpoints and Gemini (presets for OpenRouter, Gemini, Groq and DeepSeek)
- 🔁 **Backup AI providers** — when the main provider hits a rate or daily limit, the assistant switches to the next one automatically, and AI settings show how many requests were used today
- 🔎 **Secret check** — before a project is uploaded for a GitHub build, files that look like API keys, tokens or private keys are flagged
- 📚 **Add library** — search Maven Central / Google Maven and add a dependency to `build.gradle` from the project menu
- 🔒 **Offline capable** *(on-device builds)* — after the one-time toolchain download, builds work without an internet connection

---

## 🆚 Why another Android IDE?

There are a few great on-device IDEs out there. Here's where PocketSyntax tries to differ:

| Feature | PocketSyntax | AndroidIDE | CodeAssist |
|---|:---:|:---:|:---:|
| On-device Gradle build | ✅ | ✅ | ✅ |
| GitHub Actions cloud build | ✅ | ❌ | ❌ |
| Toolchain on demand (no SDK install) | ✅ | ❌ | ❌ |
| Java only *(focused scope)* | ✅ | Kotlin + Java | Kotlin + Java |
| One-tap APK install | ✅ | ✅ | ✅ |
| In-app build crash log | ✅ | ⚠️ | ⚠️ |

<!-- VERIFY: double-check this table against the actual features of AndroidIDE / CodeAssist before publishing -->

---

## 📸 Screenshots

<!-- VERIFY: replace these with real screenshots -->

| Editor | Build | Result |
|---|:---:|:---:|
| `docs/screenshot-editor.png` | `docs/screenshot-build.png` | `docs/screenshot-result.png` |

---

## 🛠️ Requirements

### To build PocketSyntax (development)
- **Android Studio** Ladybug or newer
- **JDK 17**
- **Gradle** 8.13
- **Android Gradle Plugin** 8.12.0

### To run PocketSyntax (on-device)
- Android device with the **`arm64-v8a`** ABI
- **Android 8.0 (API 26)+** <!-- VERIFY: confirm minSdk -->
- Recommended: **4 GB+ RAM** for on-device builds

---

## 🚀 Quick Start

### 1. Install the app
<!-- VERIFY: add a release APK link or Play Store / F-Droid link when available -->
Download the latest APK from [Releases](https://github.com/hasan-sakib-builds/PocketSyntax/releases).

### 2. Create or open a project
Tap **New Project** → choose a template → give it a name.

### 3. Write your code
Open the editor, edit your Java files, and hit **Build**.

### 4. Build it
Choose one of two paths:

- **⚡ On-device build** — compiles locally. Best for small Java projects.
- **☁️ GitHub Actions build** — needs a connected GitHub repo. Best for larger projects or when the device struggles.

### 5. Install
Once the build succeeds, tap **Install** to install the APK on your device.

---

## 🔍 How the build pipeline works

**On-device path:** everything above runs locally using the downloaded toolchain.  
**Cloud path:** PocketSyntax pushes your project to GitHub and triggers a workflow that runs the same pipeline on a runner, then downloads the resulting APK.

If any step fails, the app opens **`DebugActivity`** with the full stack trace and build log.

---

## ⚠️ Limitations

Being honest about what doesn't work yet:

- ❌ **Java only** — Kotlin is not supported by the on-device build path
- ❌ **No 32-bit-only devices and no x86_64 emulators** — `libaapt2.so` is built for `arm64-v8a` only
- ❌ **No Compose support** (on-device) <!-- VERIFY: is this true? -->
- ⚠️ **Large projects may be slow** on-device — use the GitHub Actions path for those
- ⚠️ **Gradle plugin versions** are constrained by what's bundled

---

## 🗺️ Roadmap

- [ ] Kotlin support (on-device)
- [ ] Support for 32-bit ABIs (`armeabi-v7a`)
- [ ] Jetpack Compose templates
- [ ] Built-in logcat viewer
- [ ] Git integration (clone, commit, push) from the app
- [ ] Plugin system for build steps

<!-- VERIFY: adjust this list to match what you actually plan to build -->

---

## 🤝 Contributing

Contributions are very welcome — whether it's a bug report, a feature idea, or a PR.

- 🐞 **Found a bug?** [Open an issue](https://github.com/hasan-sakib-builds/PocketSyntax/issues/new)
- 💡 **Have an idea?** Start a [Discussion](https://github.com/hasan-sakib-builds/PocketSyntax/discussions)
- 🔧 **Want to contribute code?** See [CONTRIBUTING.md](CONTRIBUTING.md) *(coming soon)*

Look for issues tagged **`good first issue`** — those are the easiest places to start.

---

## 📄 License

This project is licensed under the **MIT License** — see [LICENSE](LICENSE) for details.

<!-- VERIFY: confirm the license and add the LICENSE file if it's missing -->

---

## 🙏 Credits

Built with help from these excellent open-source projects:

- [Eclipse JDT Compiler (ECJ)](https://github.com/eclipse-jdt/eclipse.jdt.core) — Java compilation
- [R8 / D8](https://r8.googlesource.com/r8) — dexing
- [apksig](https://github.com/google/apksig) — APK signing
- [Android Asset Packaging Tool (aapt2)](https://developer.android.com/tools/aapt2) — resource packaging

---

<p align="center">
  <b>PocketSyntax</b> — because your next app shouldn't have to wait for a laptop.
  <br/>
  <sub>Built by <a href="https://github.com/hasan-sakib-builds">Hasan Sakib</a></sub>
</p>
