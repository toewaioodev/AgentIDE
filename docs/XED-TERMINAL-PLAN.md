# Xed-Editor terminal — research + integration plan (2026-12-02)

Ko (2026-12-02): the AgentIDE terminal is not satisfactory — use
Xed-Editor's terminal. Researched, NOT yet built.

## What Xed's terminal is

Xed-Editor (GPL-3.0, github.com/RohitKushvaha01/Xed-Editor,
v3.4.4) has no own terminal engine. It is **Termux's
`terminal-view` + `terminal-emulator` libraries** (JitPack
artifacts from termux-app v0.118.3), plus Xed's own thin glue
(`MkSession.kt`, `TerminalScreen.kt`, `TerminalBackEnd.kt`,
`SessionService.kt`, `VirtualKeysView`, `sandbox.sh`).

- `com.termux.terminal.TerminalSession(shellPath, cwd, args, env,
  transcriptRows, client)` — real forkpty via JNI (`termux.c`).
- `com.termux.view.TerminalView` — plain Android View:
  `attachSession()`, `setTextSize(px)`, real
  `onCreateInputConnection` (no hidden text field — this is the
  mechanism that fixes the "keyboard slow" complaint), built-in
  pinch zoom (`ScaleGestureDetector` → `TerminalViewClient.onScale`),
  automatic resize (`onSizeChanged` → `updateSize()`), built-in
  long-press selection/copy/paste.
- Xed's glue: env incl. proot vars, `TerminalSession("/system/bin/sh",
  …, ["-c", sandboxScript], env, …)` where `sandbox.sh` execs
  proot; `TerminalBackEnd` clamps zoom to 11–45 px, shows the
  keyboard on single tap, reads Ctrl/Alt/Shift/Fn from the
  virtual-keys view, `shouldEnforceCharBasedInput() = true`.

## Integration plan for AgentIDE

1. Add `maven("https://jitpack.io")` to `settings.gradle.kts`;
   add `com.github.termux.termux-app:terminal-view:v0.118.3` and
   `:terminal-emulator:v0.118.3` to `feature/terminal`.
   Fallback if JitPack fails: vendor Xed's `terminal-view/` +
   `terminal-emulator/` source dirs as modules (Apache-2.0;
   needs ndkBuild for `termux.c`, Java 21).
2. Delete `terminal/pty/` entirely (PtyNative, PtySession,
   TerminalSessionManager, `pty.cpp`, `libagentide_pty.so`) —
   `TerminalView` only accepts a Termux `TerminalSession`.
3. New session factory in `feature/terminal/` (AgentIDE's
   `MkSession`): reuse `ShellSpecResolver`'s proot argv almost
   verbatim — `TerminalSession(prootBinary, rootfsDir,
   restOfArgv, prootEnv, scrollback, client)`. Keep AgentIDE's
   own `pr`-fork proot (proven on Ko's Android 16 phone); do NOT
   adopt Xed's proot or `sandbox.sh`.
4. Replace the view layer: delete `TerminalCanvas.kt`,
   `TerminalEmulator.kt`, `AgentTerminalSession.kt`; host
   `TerminalView` via `AndroidView` in `TerminalPanel.kt` /
   `TerminalContent.kt`, with a new AgentIDE
   `TerminalViewClient`/`TerminalSessionClient` (onScale →
   `setTextSize` clamped from settings; onSingleTapUp → show
   keyboard; Ctrl/Alt/Shift/Fn from `TerminalKeyBar` state).
5. Adapt the tab layer: `PanelTerminalSessions` /
   `TabTerminalSessions` hold `TerminalSession` instead of
   `AgentTerminalSession`; ViewModels keep font-size and
   paste-gate state but call `session.write(...)` /
   `terminalView.setTextSize(px)`; `TerminalKeyBar` writes escape
   sequences via `session.write(...)`.
6. Dangerous-paste gate moves to
   `onPasteTextFromClipboard` (intercept before
   `emulator.paste(...)`). Typed input arrives codepoint by
   codepoint through the real `InputConnection`, so the
   VM-level typed-chunk gate no longer applies.
7. Keep: `RuntimePaths`/`RuntimeManager`, settings (font size
   sp → px), `/work` binding, audit logging (re-wire to session
   events). Optional: Xed-style foreground `SessionService`
   (AgentIDE keeps sessions in `@Singleton` holders; keep that
   first).
8. Tests: delete `TerminalEmulatorTest`, rework
   `TerminalViewModelTest` / `PanelTerminalViewModelTest`.

## Risks / blockers — need Ko's OK

- **Licence:** Termux libs are Apache-2.0 — compatible with
  GPLv3, NOT with GPLv2-only. AgentIDE is GPL-2.0-or-later
  (Ko's choice), so the shipped app's effective licence
  becomes **GPL-3.0**. Copying Xed's own glue (GPL-3.0) has
  the same effect. Attribution: keep the Apache-2.0 notice;
  GPL source availability is already satisfied (GitHub).
- **minSdk 24 → 26 is mandatory** (the v0.118.3 libs declare
  minSdk 26). No impact on Ko's phone (Android 16); drops
  Android 7.0/7.1.
- Java 21 bytecode in the AARs — AGP 9.5.0 handles it, verify
  at build time (Xed uses Java 21; AgentIDE uses JDK 17).
- JitPack reliability — pin v0.118.3.
- ABI/size — the AAR ships 4 ABIs; AgentIDE is arm64-only,
  use `abiFilters` or accept the size.
- Keyboard/`imePadding` interaction in the panel overlay needs
  **device verification** — Termux's real `InputConnection`
  is the proven mechanism, but Ko's phone is the proof.
- Selection/copy/paste becomes Termux's built-in (long-press
  handles + menu); AgentIDE's custom selection code disappears.
- No LSP/editor impact — terminal-only.

## Links

- Xed repo: https://github.com/RohitKushvaha01/Xed-Editor
- Termux licence: https://github.com/termux/termux-app/blob/master/LICENSE.md
  (GPLv3-only repo; terminal-view/terminal-emulator Apache 2.0)
- JitPack: https://jitpack.io/#termux/termux-app
