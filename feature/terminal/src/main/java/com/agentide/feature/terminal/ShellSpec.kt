package com.agentide.feature.terminal

/**
 * Which shell a terminal session should fork (moved from the
 * deleted `:terminal:pty` module in v0.23.8 — the shape is
 * unchanged, only the package moved).
 */
data class ShellSpec(
    /** Absolute path of the program to exec (argv[0]). */
    val shell: String,
    /** Arguments after argv[0]. */
    val args: List<String> = emptyList(),
    /** Working directory; the fork fails if it cannot chdir there. */
    val workingDirectory: String,
    /** Environment as KEY=VALUE entries (TERM is added if missing). */
    val environment: List<String> = emptyList(),
    /** Human-readable label shown in the UI, e.g. "Ubuntu 24.04 (proot)". */
    val label: String,
)
