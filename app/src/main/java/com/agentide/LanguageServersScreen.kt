package com.agentide

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Language Servers page (v0.25.0, Ko): every registered server,
 * the languages it serves, how it installs, and whether its
 * binary is installed. Read-only — install happens by opening a
 * file in that language (auto-install) or by the manual steps in
 * the note.
 */
@Composable
fun LanguageServersScreen(
    onBack: () -> Unit,
    viewModel: LanguageServersViewModel = hiltViewModel(),
) {
    val statuses by viewModel.statuses.collectAsStateWithLifecycle()
    val allUnknown = statuses.isNotEmpty() &&
        statuses.all { it.status == ServerInstallStatus.UNKNOWN }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text("Language Servers", style = MaterialTheme.typography.headlineMedium)
        }
        Text(
            "Auto-install servers download on first open of a file in that language. " +
                "Manual ones need the steps in their note.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (allUnknown) {
            Text(
                "Could not check — is the Linux runtime installed?",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(onClick = { viewModel.refresh() }) { Text("Retry") }
        }
        statuses.forEach { item ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            item.definition.name,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            when (item.status) {
                                ServerInstallStatus.CHECKING -> "Checking…"
                                ServerInstallStatus.INSTALLED -> "Installed"
                                ServerInstallStatus.NOT_INSTALLED -> "Not installed"
                                ServerInstallStatus.UNKNOWN -> "Unknown"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = when (item.status) {
                                ServerInstallStatus.INSTALLED -> MaterialTheme.colorScheme.primary
                                ServerInstallStatus.UNKNOWN -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Text(
                        item.definition.languageIds.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        if (item.definition.installCommand != null) "Auto-install" else "Manual install",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        item.definition.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
