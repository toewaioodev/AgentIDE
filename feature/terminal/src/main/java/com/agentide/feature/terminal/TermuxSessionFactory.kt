package com.agentide.feature.terminal

import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient

/**
 * Creates Termux sessions from a [ShellSpec] (v0.23.8).
 *
 * The proot argv comes from [ShellSpecResolver] verbatim — the
 * shell is the proot binary, the rest its args, the cwd the
 * guest rootfs dir, the env the proot environment. AgentIDE
 * keeps its own `pr`-fork proot (proven on Ko's Android 16
 * phone); Xed's proot and sandbox.sh are NOT adopted.
 *
 * The actual fork happens lazily: the constructor only stores
 * the argv — the process is spawned when the TerminalView
 * first sizes the session (`updateSize` → `initializeEmulator`).
 */
object TermuxSessionFactory {
    /** Transcript scrollback rows. */
    const val TRANSCRIPT_ROWS = 2000

    fun create(spec: ShellSpec, client: TerminalSessionClient): TerminalSession =
        TerminalSession(
            spec.shell,
            spec.workingDirectory,
            spec.args.toTypedArray(),
            spec.environment.toTypedArray(),
            TRANSCRIPT_ROWS,
            client,
        )
}
