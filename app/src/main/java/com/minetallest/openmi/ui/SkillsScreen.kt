package com.minetallest.openmi.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.data.DiscoveredProjectSkill
import com.minetallest.openmi.data.SavedSkill
import com.minetallest.openmi.data.SkillParseResult
import com.minetallest.openmi.data.SkillParser
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkillsScreen(
    skills: List<SavedSkill>,
    discoveredProjectSkills: List<DiscoveredProjectSkill>,
    onBack: () -> Unit,
    onToggleEnabled: (id: String, enabled: Boolean) -> Unit,
    onSaveSkill: (SavedSkill) -> Unit,
    onDeleteSkill: (id: String) -> Unit,
    onFetchFromHttps: suspend (String) -> Result<SavedSkill>,
    onImportDiscovered: (List<DiscoveredProjectSkill>) -> Unit,
    onRefreshProjectSkills: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAddDialog by remember { mutableStateOf(false) }
    var editingSkill by remember { mutableStateOf<SavedSkill?>(null) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: error("Could not read selected file")
            val fallback = uri.lastPathSegment?.substringAfterLast('/')?.removeSuffix(".md")?.removeSuffix(".MD")
            when (val parsed = SkillParser.parseMarkdown(raw, fallbackName = fallback, requireExplicitDescription = true)) {
                is SkillParseResult.Invalid -> feedbackMessage = parsed.message
                is SkillParseResult.Valid -> {
                    onSaveSkill(
                        SavedSkill(
                            name = parsed.name,
                            description = parsed.description,
                            body = parsed.body,
                            allowedTools = parsed.allowedTools,
                            enabled = true,
                            origin = "file",
                            sourceLabel = uri.lastPathSegment ?: "local file",
                        ),
                    )
                    feedbackMessage = "Added skill /${parsed.name} from file."
                }
            }
        }.onFailure { err ->
            feedbackMessage = err.message ?: "Failed to read file"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Skills") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Text("←", style = MaterialTheme.typography.titleLarge)
                    }
                },
                actions = {
                    TextButton(onClick = onRefreshProjectSkills) { Text("Scan") }
                    Button(
                        onClick = { showAddDialog = true },
                        modifier = Modifier.padding(end = 8.dp),
                    ) { Text("Add") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!feedbackMessage.isNullOrBlank()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = feedbackMessage.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { feedbackMessage = null }) { Text("Dismiss") }
                        }
                    }
                }
            }

            // Visible one-tap Project Skills import card (never imports silently)
            val unimported = discoveredProjectSkills.filterNot { it.alreadyImported }
            if (discoveredProjectSkills.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "Project Skills Found (${discoveredProjectSkills.size})",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "From .openmi/skills, .claude/skills, and .claude/commands",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (unimported.isNotEmpty()) {
                                    FilledTonalButton(
                                        onClick = {
                                            onImportDiscovered(unimported)
                                            feedbackMessage = "Imported ${unimported.size} project skill(s)."
                                        },
                                    ) { Text("Import All (${unimported.size})") }
                                }
                            }
                            discoveredProjectSkills.forEach { item ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "/${item.name}  [${item.origin}]",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                        Text(
                                            item.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (item.alreadyImported) {
                                        Text(
                                            "Imported",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    } else {
                                        TextButton(
                                            onClick = {
                                                onImportDiscovered(listOf(item))
                                                feedbackMessage = "Imported /${item.name}."
                                            },
                                        ) { Text("Import") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (skills.isEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "No saved skills yet",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "Add a skill from a local .md file, an HTTPS link, or pasted Markdown. Enabled skills appear immediately when you type / in chat.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(onClick = { showAddDialog = true }) { Text("Add Your First Skill") }
                        }
                    }
                }
            } else {
                items(skills, key = { it.id }) { skill ->
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "/${skill.name}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        skill.origin + if (skill.sourceLabel.isNotBlank()) " · ${skill.sourceLabel}" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Switch(
                                    checked = skill.enabled,
                                    onCheckedChange = { onToggleEnabled(skill.id, it) },
                                )
                            }
                            Text(
                                skill.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { editingSkill = skill }) { Text("Edit") }
                                TextButton(onClick = { onDeleteSkill(skill.id) }) {
                                    Text("Delete", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddSkillDialog(
            onDismiss = { showAddDialog = false },
            onPickFile = {
                showAddDialog = false
                filePicker.launch(arrayOf("text/markdown", "text/plain", "*/*"))
            },
            onInstallHttps = { url ->
                scope.launch {
                    val res = onFetchFromHttps(url)
                    res.onSuccess { saved ->
                        onSaveSkill(saved)
                        feedbackMessage = "Installed /${saved.name} from HTTPS."
                        showAddDialog = false
                    }.onFailure { err ->
                        feedbackMessage = err.message ?: "HTTPS install failed"
                    }
                }
            },
            onSavePasted = { raw ->
                when (val parsed = SkillParser.parseMarkdown(raw, requireExplicitDescription = true)) {
                    is SkillParseResult.Invalid -> feedbackMessage = parsed.message
                    is SkillParseResult.Valid -> {
                        onSaveSkill(
                            SavedSkill(
                                name = parsed.name,
                                description = parsed.description,
                                body = parsed.body,
                                allowedTools = parsed.allowedTools,
                                enabled = true,
                                origin = "pasted",
                            ),
                        )
                        feedbackMessage = "Saved skill /${parsed.name}."
                        showAddDialog = false
                    }
                }
            },
        )
    }

    editingSkill?.let { skill ->
        EditSkillDialog(
            skill = skill,
            onDismiss = { editingSkill = null },
            onSave = { updated ->
                onSaveSkill(updated)
                editingSkill = null
                feedbackMessage = "Updated /${updated.name}."
            },
        )
    }
}

@Composable
private fun AddSkillDialog(
    onDismiss: () -> Unit,
    onPickFile: () -> Unit,
    onInstallHttps: (String) -> Unit,
    onSavePasted: (String) -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    var url by remember { mutableStateOf("") }
    var pasted by remember {
        mutableStateOf(
            "---\nname: review\ndescription: Review recent changes for bugs\n---\nInspect the diff and report correctness or security issues.\n",
        )
    }
    var localError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Skill") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Paste") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("HTTPS") })
                    Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("File") })
                }
                when (tab) {
                    0 -> {
                        OutlinedTextField(
                            value = pasted,
                            onValueChange = { pasted = it; localError = null },
                            label = { Text("Skill Markdown (with frontmatter)") },
                            minLines = 6,
                            maxLines = 12,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    1 -> {
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it; localError = null },
                            label = { Text("HTTPS link to .md skill") },
                            placeholder = { Text("https://example.com/skills/review.md") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    2 -> {
                        Text(
                            "Pick a local .md skill file from your device storage. Nothing is executed during install.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = onPickFile, modifier = Modifier.fillMaxWidth()) {
                            Text("Choose .md File")
                        }
                    }
                }
                if (!localError.isNullOrBlank()) {
                    Text(
                        localError.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            if (tab == 0) {
                Button(onClick = { onSavePasted(pasted) }) { Text("Save") }
            } else if (tab == 1) {
                Button(
                    onClick = {
                        val err = SkillParser.validateHttpsUrl(url)
                        if (err != null) localError = err else onInstallHttps(url)
                    },
                ) { Text("Download & Save") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun EditSkillDialog(
    skill: SavedSkill,
    onDismiss: () -> Unit,
    onSave: (SavedSkill) -> Unit,
) {
    var name by remember { mutableStateOf(skill.name) }
    var description by remember { mutableStateOf(skill.description) }
    var body by remember { mutableStateOf(skill.body) }
    var err by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit /${skill.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.lowercase(); err = null },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it; err = null },
                    label = { Text("Description") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it; err = null },
                    label = { Text("Instructions") },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!err.isNullOrBlank()) {
                    Text(err.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanName = name.trim().removePrefix("/")
                    if (!SkillParser.isValidSkillName(cleanName)) {
                        err = "Invalid name"
                    } else if (description.isBlank()) {
                        err = "Description is required"
                    } else if (body.isBlank()) {
                        err = "Instructions cannot be empty"
                    } else {
                        onSave(skill.copy(name = cleanName, description = description.trim(), body = body.trim()))
                    }
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
