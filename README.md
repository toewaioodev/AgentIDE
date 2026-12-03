# AgentIDE

> A local-first AI coding IDE for Android — a real code editor, a real Linux terminal, and a local AI agent, on your phone. No remote development server required.

[![License: GPL v3](https://img.shields.io/badge/License-GPL%20v3-blue.svg)](LICENSE)
[![Platform: Android](https://img.shields.io/badge/Platform-Android-3DDC84.svg)](https://developer.android.com)
[![Min SDK: 26](https://img.shields.io/badge/Min%20SDK-26-3DDC84.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF.svg)](https://kotlinlang.org)
[![Version: 0.25.2](https://img.shields.io/badge/Version-0.25.2-informational.svg)](docs/CHANGELOG.md)

Write, edit, run and manage software projects directly on an Android
device: a professional code editor, an interactive Linux terminal, a
local Linux runtime, the OpenCode AI agent, Git, and LSP support — all
on-device, all offline-capable once installed.

Project page: <https://toewaioodev.github.io/AgentIDE/>

## Features

### Editor

- **SoraX code editor** with TextMate syntax highlighting for 21
  built-in languages (Kotlin, Java, Python, TS/TSX, JS/JSX, PHP, C,
  C++, HTML, CSS, SCSS, Less, JSON, XML, Markdown, TOML, INI,
  Properties, Go, Rust, Shell).
- **Installable languages (v0.24.0)** — opening a file whose language
  has no built-in grammar shows an Install banner; tapping Install
  downloads the TextMate grammar from the VS Code repository and
  highlighting applies without reopening the file. Available: Lua,
  Perl, PowerShell, Ruby, SQL, Groovy, Clojure, CoffeeScript, Pug, R,
  Makefile, Dockerfile, Zig. YAML is not available — the official
  grammar only includes other files and never highlights.
- **Markdown preview (v0.25.0)** — an Edit / Preview toggle for `.md`
  files. Preview renders natively with Markwon (tables and
  strikethrough included); there is no WebView anywhere in the app.
  The mode is remembered per file; Save still saves the underlying
  text while previewing.
- **LSP integration** — diagnostics (squiggles), autocompletion,
  hover and rename, backed by AgentIDE's own LSP client over the
  local runtime. See [Language servers](#language-servers) below.
- Save is save-all; Save / Undo / Redo enable only when the action
  is possible, and closing a dirty tab asks first (Save / Don't save
  / Cancel). Find & replace, per-language formatting, editor zoom,
  horizontal scroll, VS Code-style workspace with coloured file
  icons, file import from device storage, and live tree updates
  (edits made in the terminal or by the agent appear without
  reopening anything).

### Language servers

Diagnostics, completion, hover and rename for the languages below.
Servers install automatically the first time a file of their language
is opened; **Settings → Language Servers** lists all 9 servers with
their installed status and install method.

| Server | Languages | Install |
|---|---|---|
| pyright | Python | Auto |
| typescript-language-server (typescript@6) | TypeScript / JavaScript | Auto |
| vscode-json | JSON | Auto |
| vscode-html | HTML | Auto |
| vscode-css | CSS | Auto |
| intelephense | PHP | Auto |
| rust-analyzer | Rust | Auto (official aarch64 binary, ~15 MB) |
| gopls | Go | Manual (`go install`) |
| eclipse-jdtls | Java | Manual download |

There is currently no Kotlin language server.

### Terminal

- A **real PTY terminal** (`/bin/bash -l`) running inside the local
  Linux runtime — not a simulated shell.
- Multiple sessions, a sessions drawer, a key bar (Ctrl, arrows,
  Tab, …), paste support with a dangerous-paste confirmation, and
  session recovery across restarts.

### Local Linux runtime

- Ubuntu or Alpine rootfs installed on-device via **proot**
  (no root required), with a first-run setup wizard, per-step install
  timing and resume from the completed stage.
- The runtime download is cached on-device (~30 MB rootfs), so a
  reinstall never re-downloads it.
- Git, Python, Node.js and PHP are available in the runtime;
  additional packages can be installed manually later.

### OpenCode AI agent

- **OpenCode v2.4.2** runs locally inside the runtime and is driven
  from the terminal (`opencode` CLI, installed manually with curl —
  ~123 MB download, ~257 MB installed).
- The agent edits real project files; changes show up live in the
  editor and the file tree.
- OpenCode needs an AI provider API key (Anthropic/OpenAI) to answer
  — the server and sessions work without one, but prompts do not.

### Git

- Status, stage, commit, branch, log, diff, pull and push — backed
  by the runtime's git CLI, with per-file change badges in the file
  tree.
- **Settings → GitHub** holds a username and a Personal Access Token
  (stored in the Android Keystore, never in plain settings or logs),
  used for push. GitHub has rejected login passwords for git push
  since 2021, so the field is a token, not a password. First-time
  git use also auto-sets the global `user.name` / `user.email`
  from the same section — only where they are currently empty.

### Lifecycle & safety

- Foreground-service lifecycle with session recovery and OpenCode
  supervision, so the terminal and the agent survive the app going
  to the background.
- Audit logging of sensitive actions, dangerous-paste confirmation,
  and secret redaction in logs. API keys and the GitHub token live
  in the Android Keystore (EncryptedSharedPreferences), never in the
  database or logs.

## Status

**v0.25.2** — in active development, tested on a physical device
(REDMI Note 15 Pro, Android 16, ARM64).

- All 14 phases of the implementation plan are implemented:
  editor, workspace, runtime installer, terminal, OpenCode
  integration, Git, LSP, lifecycle and security.
- 335 unit tests, 0 failures; `lint` clean; debug APK ~26 MB, builds
  and installs over the previous build.
- Current limitations, stated plainly: debug builds only (a signed
  release needs a release keystore); OpenCode needs a provider API
  key; no Kotlin language server; ARM64 devices only.

See [`docs/CHANGELOG.md`](docs/CHANGELOG.md) for the per-version
history and [`docs/IMPLEMENTATION_PLAN.md`](docs/IMPLEMENTATION_PLAN.md)
for the 14-phase plan.

## Requirements

| | |
|---|---|
| Device | ARM64 Android phone or tablet |
| Android | 8.0+ (minSdk 26); developed and tested on Android 16 |
| Storage | ~30 MB for the runtime rootfs, ~123 MB download / ~257 MB installed for OpenCode |
| Network | Only for the one-time runtime and OpenCode downloads |

## Build from source

Prerequisites: **JDK 17**, Android SDK (platform 36, build-tools
36.0.0), **NDK 28.2.13676358**, **CMake 3.22.1**, **Gradle 9.6.0**.
Set `ANDROID_HOME` to your SDK location.

```bash
git clone https://github.com/toewaioodev/AgentIDE.git
cd AgentIDE
./gradlew assembleDebug   # APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew test lint        # unit tests + lint
```

Install the APK on your ARM64 device, open the app, and follow the
first-run wizard: it downloads and installs the Linux runtime
(Ubuntu or Alpine, your choice), then you can create a project.
OpenCode is installed manually from the terminal with curl — see
[`docs/OPENCODE_INTEGRATION.md`](docs/OPENCODE_INTEGRATION.md).

> The SoraX editor engine is vendored under `soraX/` and built from
> source as an included Gradle build. Its `oniguruma-native`
> submodule is already populated in this tree — a plain clone of the
> upstream SoraX repository would leave it empty.

## Usage

The end-to-end workflow the project is built around:

1. Launch → initialise the runtime (first run only).
2. Create or open a project from the Workspace page.
3. Open a file — edit it in the SoraX editor, with LSP diagnostics
   and completion where a language server exists.
4. Run it in the terminal; use the key bar for control keys.
5. Ask OpenCode (in the terminal) to modify files; watch the editor
   and the file tree update live, review the diff, run tests.
6. Commit through Git.

## Architecture

```
Android UI (Jetpack Compose + Material 3)
  |-- Editor (SoraX + TextMate, AgentIDE LSP bridge)
  |     -- :feature:editor, :editor:bridge, :editor:lsp
  |-- Terminal (real PTY)
  |     -- :feature:terminal
  |-- Workspace / filesystem
  |     -- :feature:workspace, :core:filesystem
  |-- OpenCode agent (HTTP + SSE)
  |     -- :feature:agents, :agent:opencode
  |-- Git (runtime git CLI)
  |     -- :feature:git
  |-- LSP client
  |     -- :editor:lsp
  |-- Runtime (proot Ubuntu/Alpine)
  |     -- :runtime:manager
  |-- Shared
        -- :core:common, :core:database, :core:security
```

Full architecture: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).
Key facts: OpenCode runs locally inside proot Ubuntu (its glibc
binary cannot run directly on Android bionic) —
[`docs/RUNTIME.md`](docs/RUNTIME.md) and
[`docs/OPENCODE_INTEGRATION.md`](docs/OPENCODE_INTEGRATION.md).

## Tech stack

| Layer | Choice |
|---|---|
| Language / UI | Kotlin 2.4.21, Jetpack Compose (BOM 2025.10.01), Material 3 |
| Build | AGP 9.5.0, Gradle 9.6.0, JDK 17, KSP 2.3.14 |
| DI / storage | Hilt 2.60.1, Room 3.0.3, DataStore 1.3.0 |
| Editor | SoraX 0.24.7 (vendored, LGPL-2.1) + TextMate grammars |
| Terminal | Termux TerminalView (Apache-2.0) over proot |
| Runtime | proot (`pr` fork) + Ubuntu/Alpine rootfs |
| AI agent | OpenCode v2.4.2 (local, manual install) |
| Targets | compileSdk/targetSdk 36, minSdk 26, arm64-v8a |

## Documentation

| Doc | Contents |
|---|---|
| `docs/ARCHITECTURE.md` | Module map, data flow, phase checklist |
| `docs/IMPLEMENTATION_PLAN.md` | Phases 1–14, acceptance criteria |
| `docs/TECHNICAL_DECISIONS.md` | Decisions + plainly stated risks |
| `docs/RUNTIME.md` | proot runtime, install procedure |
| `docs/OPENCODE_INTEGRATION.md` | OpenCode v2.4.2 HTTP/SSE API surface |
| `docs/SORAX-MIGRATION-DESIGN.md` | Why SoraX replaced the native editor |
| `docs/LSP-COMPLETION-DESIGN.md` | LSP completion design |
| `docs/SECURITY.md` | Boundaries, secrets, filesystem, permissions |
| `docs/TESTING.md` | Unit / integration / security / device suites |
| `docs/BUILD.md` | Toolchain and build steps |
| `docs/CHANGELOG.md` | Per-version changes and verification log |

## Contributing

Issues and pull requests are welcome. Before submitting, run the
full gate and make sure it is green:

```bash
./gradlew test lint assembleDebug
```

Please keep the honest-status convention: a green build is not a
claim that something works on a device — device behaviour is proven
only on hardware, and the CHANGELOG records what was actually
verified.

## License

AgentIDE is licensed under the **GNU General Public License v3.0** —
see [`LICENSE`](LICENSE). (Per-file license headers are not yet
added; the LICENSE file and this statement govern.)

Why v3, not v2: since v0.23.8 the terminal uses Termux's
`terminal-view` and `terminal-emulator` libraries, which are
Apache-2.0 — Apache-2.0 code is not compatible with GPLv2-only, so
the combined work distributes under GPL-3.0. The Termux libraries
keep their Apache-2.0 license and copyright notices.

The SoraX editor engine vendored under `soraX/` is licensed under
the **GNU Lesser General Public License v2.1** — see
[`soraX/LICENSE`](soraX/LICENSE).

OpenCode and the Linux rootfs images are downloaded at install time
from upstream and keep their own licenses; they are not redistributed
in this repository or in the APK.

## Acknowledgements

- [Rosemoe's sora-editor](https://github.com/Rosemoe/sora-editor) and
  [RohitKushvaha01's soraX](https://github.com/RohitKushvaha01/soraX)
  — the editor engine.
- [OpenCode](https://opencode.ai) — the local AI agent.
- The proot and Termux projects — the on-device Linux runtime.
