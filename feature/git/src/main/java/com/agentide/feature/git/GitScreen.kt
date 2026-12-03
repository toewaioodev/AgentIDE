package com.agentide.feature.git

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel

/**
 * Git tab (Phase 10, redesigned v0.23.7, Ko: the old view was too
 * cluttered). One screen, ordered by frequency, no new tabs:
 *
 * - Fixed top bar: branch chip (tap → branch menu) + Pull / Push /
 *   Refresh icons. The `Git — project` headline is gone (the bottom
 *   nav already says Git).
 * - Commit box right under the top bar, always visible: message
 *   field + `Commit (n)` where n is the staged count.
 * - Changes: ONE list — `Staged (n)` then `Unstaged (n)` — with a
 *   stage toggle per row, a plain-word status (Modified / New /
 *   Deleted / Renamed, no porcelain codes) and `+N −M` counts.
 *   Tap a row for its diff (bottom sheet); long-press an unstaged
 *   tracked row to Discard it, with a confirm dialog (the old
 *   per-row button soup is gone, and Discard no longer sits
 *   unguarded next to Stage).
 * - History: collapsed by default, last 10 commits (was 50).
 * - Errors / notices: Snackbar, not page text that pushes the
 *   page down. The tab also refreshes on appear (the old one
 *   loaded once and went stale after terminal/agent edits).
 *
 * Commits happen only from the Commit button with a typed message.
 * Restore discards real worktree changes — the dialog says so.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitScreen(viewModel: GitViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsState()
    var commitMessage by remember { mutableStateOf("") }
    var branchMenuExpanded by remember { mutableStateOf(false) }
    var showNewBranch by remember { mutableStateOf(false) }
    var historyExpanded by remember { mutableStateOf(false) }
    var discardTarget by remember { mutableStateOf<GitFileStatus?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    // Refresh on appear: the old tab loaded once in init and went
    // stale after terminal/agent edits.
    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(state.error) {
        state.error?.let { snackbarHostState.showSnackbar(it); viewModel.clearError() }
    }
    LaunchedEffect(state.notice) {
        state.notice?.let { snackbarHostState.showSnackbar(it); viewModel.clearNotice() }
    }

    // v0.25.2, Ko: no window insets — same double status-bar
    // as Workspace (this screen lives inside the NavHost, which
    // MainActivity's Scaffold already pads below the status bar).
    // The default insets left a blank strip above the top bar.
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            val status = state.status
            if (state.isRepository && status != null) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            FilterChip(
                                selected = false,
                                onClick = { branchMenuExpanded = true },
                                label = {
                                    Text(
                                        (status.branch ?: "(detached)") +
                                            (if (status.ahead > 0) " ↑${status.ahead}" else "") +
                                            (if (status.behind > 0) " ↓${status.behind}" else ""),
                                    )
                                },
                            )
                            DropdownMenu(
                                expanded = branchMenuExpanded,
                                onDismissRequest = { branchMenuExpanded = false },
                            ) {
                                // Local branches only (v1): remote
                                // branches are not check-out-able
                                // as-is, so they stay hidden.
                                state.branches.filter { !it.isRemote }.forEach { branch ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                (if (branch.isCurrent) "✓ " else "") + branch.name,
                                            )
                                        },
                                        onClick = {
                                            branchMenuExpanded = false
                                            if (!branch.isCurrent) viewModel.checkout(branch.name)
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("+ New branch…") },
                                    onClick = {
                                        branchMenuExpanded = false
                                        showNewBranch = true
                                    },
                                )
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        IconButton(onClick = { viewModel.pull() }, enabled = !state.isBusy) {
                            Icon(Icons.Filled.Download, contentDescription = "Pull")
                        }
                        IconButton(onClick = { viewModel.push() }, enabled = !state.isBusy) {
                            Icon(Icons.Filled.Upload, contentDescription = "Push")
                        }
                        IconButton(onClick = { viewModel.refresh() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = commitMessage,
                            onValueChange = { commitMessage = it },
                            label = { Text("Commit message") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                        Button(
                            onClick = {
                                viewModel.commit(commitMessage)
                                commitMessage = ""
                            },
                            enabled = !state.isBusy && commitMessage.isNotBlank() &&
                                status.staged.isNotEmpty(),
                        ) { Text("Commit (${status.staged.size})") }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!state.isRepository) {
                Text(
                    text = "This project is not a git repository yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 12.dp),
                )
                Button(
                    onClick = { viewModel.initRepository() },
                    enabled = !state.isBusy && state.projectName != null,
                ) { Text("Initialise repository") }
            } else {
                val status = state.status
                if (status != null) {
                    val unstaged = status.unstaged + status.untracked
                    if (status.staged.isEmpty() && unstaged.isEmpty()) {
                        Text(
                            text = "✓ Working tree clean",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        if (status.staged.isNotEmpty()) {
                            Text(
                                "Staged (${status.staged.size})",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            status.staged.forEach { file ->
                                ChangeRow(
                                    file = file,
                                    staged = true,
                                    stat = state.numstat.changed[file.path],
                                    onToggle = { viewModel.unstage(file.path) },
                                    onDiff = { viewModel.showDiff(file.path, staged = true) },
                                )
                            }
                        }
                        if (unstaged.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 8.dp),
                            ) {
                                Text(
                                    "Unstaged (${unstaged.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                TextButton(
                                    onClick = { viewModel.stageAll() },
                                    enabled = !state.isBusy,
                                ) { Text("Stage all") }
                            }
                            unstaged.forEach { file ->
                                ChangeRow(
                                    file = file,
                                    staged = false,
                                    stat = state.numstat.changed[file.path],
                                    onToggle = { viewModel.stage(file.path) },
                                    onDiff = { viewModel.showDiff(file.path, staged = false) },
                                    // Discard only for tracked
                                    // unstaged files (as before):
                                    // untracked files have nothing
                                    // to restore.
                                    onDiscard = if (!file.isUntracked) {
                                        { discardTarget = file }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .clickable { historyExpanded = !historyExpanded }
                        .padding(vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = if (historyExpanded) Icons.Filled.KeyboardArrowDown
                        else Icons.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "History (${state.commits.size})",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                if (historyExpanded) {
                    if (state.commits.isEmpty()) {
                        Text("No commits yet.", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        state.commits.forEach { commit ->
                            Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                                Text(
                                    "${commit.shortHash} — ${commit.message}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${commit.author} · ${commit.date}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Diff as a bottom sheet (was inline, shoving the whole page
    // down and losing the scroll position).
    state.selectedDiff?.let { diff ->
        ModalBottomSheet(onDismissRequest = { viewModel.clearDiff() }) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Diff: ${diff.path} (${if (diff.staged) "staged" else "unstaged"})",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = { viewModel.clearDiff() }) {
                        Icon(Icons.Filled.Close, contentDescription = "Close diff")
                    }
                }
                if (diff.text.isBlank()) {
                    Text("(no differences)", style = MaterialTheme.typography.bodySmall)
                } else {
                    DiffViewer(text = diff.text.take(MAX_DIFF_CHARS))
                }
                if (diff.text.length > MAX_DIFF_CHARS) {
                    Text("(diff truncated)", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    // New branch dialog (was a permanent field in the old view).
    if (showNewBranch) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewBranch = false },
            title = { Text("New branch") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Branch name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (name.isNotBlank()) {
                            viewModel.createBranch(name.trim())
                            showNewBranch = false
                        }
                    },
                    enabled = name.isNotBlank(),
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewBranch = false }) { Text("Cancel") }
            },
        )
    }

    // Discard confirm (v0.23.7): the old view had Discard as an
    // unguarded per-row button next to Stage — one mis-tap threw
    // away real work.
    discardTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { discardTarget = null },
            title = { Text("Discard changes?") },
            text = {
                Text(
                    "This throws away the uncommitted changes to ${file.path}. " +
                        "It cannot be undone.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.restore(file.path, staged = false)
                        discardTarget = null
                    },
                ) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { discardTarget = null }) { Text("Cancel") }
            },
        )
    }
}

/**
 * One change row: a stage toggle, a plain-word status, the path,
 * and `+N −M` line counts. Tap shows the diff; long-press (only
 * when [onDiscard] is set) asks to discard the changes.
 */
@Composable
private fun ChangeRow(
    file: GitFileStatus,
    staged: Boolean,
    stat: DiffStat?,
    onToggle: () -> Unit,
    onDiff: () -> Unit,
    onDiscard: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .combinedClickable(onClick = onDiff, onLongClick = onDiscard)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Checkbox(
            checked = staged,
            onCheckedChange = { onToggle() },
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.path + (file.oldPath?.let { " (was $it)" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = statusWord(file, staged),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        stat?.let {
            Text(
                text = "+${it.added} −${it.deleted}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Plain-word status (no porcelain codes). */
private fun statusWord(file: GitFileStatus, staged: Boolean): String = when {
    file.isUntracked -> "New"
    staged -> when (file.staged) {
        'A' -> "Added"
        'D' -> "Deleted"
        'R' -> "Renamed"
        else -> "Modified"
    }
    else -> when (file.unstaged) {
        'D' -> "Deleted"
        else -> "Modified"
    }
}

private const val MAX_DIFF_CHARS = 10_000
