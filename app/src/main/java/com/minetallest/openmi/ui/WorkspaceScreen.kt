package com.minetallest.openmi.ui

import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.data.SavedProject
import java.io.File
import java.util.Locale

private enum class FileFilter(val label: String) {
    ALL("All"),
    FOLDERS("Folders"),
    CODE("Code"),
    OTHER("Other"),
}

private enum class FileSort(val label: String) {
    NAME("Name"),
    RECENT("Recent"),
    SIZE("Largest"),
}

private data class Breadcrumb(val label: String, val dir: File)

private val CODE_EXTS = setOf(
    "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "rs", "go", "c", "cpp", "h", "hpp",
    "html", "css", "scss", "sql", "dart", "swift", "rb", "php",
)
private val SHELL_EXTS = setOf("sh", "bash", "zsh", "fish")
private val CONFIG_EXTS = setOf("json", "xml", "yml", "yaml", "toml", "gradle", "properties", "env", "ini", "cfg")
private val DOC_EXTS = setOf("md", "txt", "log", "csv", "rst")
private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "svg", "bmp")
private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi")
private val AUDIO_EXTS = setOf("mp3", "wav", "ogg", "m4a", "flac", "aac")
private val ARCHIVE_EXTS = setOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "apk", "jar")

private val ALL_CODE_FILTER_EXTS = CODE_EXTS + SHELL_EXTS + CONFIG_EXTS + setOf("md")

@Composable
fun WorkspaceScreen(
    vm: MainViewModel,
    android: AndroidBridge,
    bottomPadding: Dp,
) {
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    val s by vm.settings.collectAsState()

    val projectsDir = vm.paths.projectsDir
    val homeDir = vm.paths.homeDir

    var currentDir by remember { mutableStateOf(vm.activeWorkspaceDir()) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var searchExpanded by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(FileFilter.ALL) }
    var sortBy by remember { mutableStateOf(FileSort.NAME) }
    var showHidden by remember { mutableStateOf(false) }

    var showCreateSheet by remember { mutableStateOf(false) }
    var showNewProjectSheet by remember { mutableStateOf(false) }
    var showFolderOptionsSheet by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var actionTarget by remember { mutableStateOf<File?>(null) }
    var projectActionTarget by remember { mutableStateOf<SavedProject?>(null) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var deleteTarget by remember { mutableStateOf<File?>(null) }
    var editingFile by remember { mutableStateOf<File?>(null) }

    // Keep currentDir valid if deleted externally
    LaunchedEffect(refreshTick, vm.workspaceRefreshTick) {
        if (!currentDir.exists() || !currentDir.isDirectory) {
            projectsDir.mkdirs()
            currentDir = projectsDir
        }
    }

    val activeDir = remember(s.activeWorkspacePath) { vm.activeWorkspaceDir() }
    val currentCanon = remember(currentDir) { canonicalOrAbs(currentDir) }
    val activeCanon = remember(activeDir) { canonicalOrAbs(activeDir) }
    val projectsCanon = remember(projectsDir) { canonicalOrAbs(projectsDir) }
    val homeCanon = remember(homeDir) { canonicalOrAbs(homeDir) }

    val matchedProject = remember(currentCanon, s.savedProjects) {
        s.savedProjects
            .filter { currentCanon == it.path || currentCanon.startsWith("${it.path}/") }
            .maxByOrNull { it.path.length }
    }

    val isCurrentActive = currentCanon == activeCanon
    val isInsideProjects = currentCanon == projectsCanon || currentCanon.startsWith("$projectsCanon/")
    val isExternalStorage = !currentCanon.startsWith(homeCanon) && currentCanon != homeCanon
    val needsStoragePermission = remember(isExternalStorage, refreshTick, vm.workspaceRefreshTick) {
        isExternalStorage && !android.hasStorageAccess()
    }

    val navRootCanon = when {
        matchedProject != null -> matchedProject.path
        isInsideProjects -> projectsCanon
        currentCanon == homeCanon || currentCanon.startsWith("$homeCanon/") -> homeCanon
        else -> activeCanon
    }
    val canGoUp = currentCanon != navRootCanon && currentDir.parentFile != null

    // Hardware/gesture Back goes up one folder before leaving the Files tab
    BackHandler(enabled = canGoUp || searchExpanded) {
        if (searchExpanded) {
            searchQuery = ""
            searchExpanded = false
        } else if (canGoUp) {
            vm.haptic(H.LIGHT)
            currentDir = currentDir.parentFile!!
        }
    }

    val breadcrumbs = remember(currentDir, matchedProject, projectsCanon, homeCanon) {
        buildBreadcrumbs(currentDir, matchedProject, projectsDir, homeDir, projectsCanon, homeCanon)
    }

    val rawEntries = remember(currentDir, refreshTick, vm.workspaceRefreshTick, showHidden) {
        if (!isExternalStorage) currentDir.mkdirs()
        currentDir.listFiles().orEmpty()
            .filter { showHidden || !it.name.startsWith(".") }
    }

    val folderCount = remember(rawEntries) { rawEntries.count { it.isDirectory } }
    val fileCount = remember(rawEntries) { rawEntries.size - folderCount }

    val entries = remember(rawEntries, searchQuery, filter, sortBy) {
        val q = searchQuery.trim().lowercase()
        val filtered = rawEntries.filter { f ->
            val matchesQ = q.isEmpty() || f.name.lowercase().contains(q)
            val matchesFilter = when (filter) {
                FileFilter.ALL -> true
                FileFilter.FOLDERS -> f.isDirectory
                FileFilter.CODE -> !f.isDirectory && f.extension.lowercase() in ALL_CODE_FILTER_EXTS
                FileFilter.OTHER -> !f.isDirectory && f.extension.lowercase() !in ALL_CODE_FILTER_EXTS
            }
            matchesQ && matchesFilter
        }
        val comparator = when (sortBy) {
            FileSort.NAME -> compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })
            FileSort.RECENT -> compareBy<File>({ !it.isDirectory }, { -it.lastModified() }, { it.name.lowercase() })
            FileSort.SIZE -> compareBy<File>({ !it.isDirectory }, { if (it.isDirectory) 0L else -it.length() }, { it.name.lowercase() })
        }
        filtered.sortedWith(comparator)
    }

    val friendlyTitle = remember(currentCanon, matchedProject, projectsCanon, homeCanon, currentDir) {
        when {
            matchedProject != null && currentCanon == matchedProject.path -> matchedProject.name
            currentCanon == projectsCanon -> "Projects"
            currentCanon == homeCanon -> "Home"
            else -> currentDir.name.ifBlank { "Files" }
        }
    }

    val countSummary = remember(folderCount, fileCount, currentDir, homeDir) {
        val counts = when {
            folderCount == 0 && fileCount == 0 -> "Empty folder"
            folderCount > 0 && fileCount > 0 -> "$folderCount ${if (folderCount == 1) "folder" else "folders"} · $fileCount ${if (fileCount == 1) "file" else "files"}"
            folderCount > 0 -> "$folderCount ${if (folderCount == 1) "folder" else "folders"}"
            else -> "$fileCount ${if (fileCount == 1) "file" else "files"}"
        }
        val loc = friendlyLocationLabel(currentDir, homeDir)
        "$counts · $loc"
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // 1. Clean Top Header
        Row(
            Modifier
                .fillMaxWidth()
                .readableWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (canGoUp) {
                FilledTonalIconButton(
                    onClick = {
                        vm.haptic(H.LIGHT)
                        currentDir = currentDir.parentFile!!
                    },
                    shapes = IconButtonDefaults.shapes(),
                ) {
                    Icon(Sym.ArrowBack, "Go up")
                }
            } else {
                Box(
                    Modifier
                        .size(44.dp)
                        .background(cs.primaryContainer, MaterialShapes.Cookie9Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isExternalStorage) Sym.Smartphone else Sym.FolderFilled,
                        null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Column(Modifier.weight(1f)) {
                Text(
                    friendlyTitle,
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    countSummary,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            IconButton(
                onClick = {
                    vm.haptic(H.LIGHT)
                    if (searchExpanded) {
                        searchQuery = ""
                        searchExpanded = false
                    } else {
                        searchExpanded = true
                    }
                },
            ) {
                Icon(if (searchExpanded) Sym.Close else Sym.Search, if (searchExpanded) "Close search" else "Search")
            }

            FilledTonalIconButton(
                onClick = { vm.haptic(H.SELECTION); showCreateSheet = true },
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(Sym.Add, "Create or import")
            }

            IconButton(
                onClick = { vm.haptic(H.LIGHT); showFolderOptionsSheet = true },
            ) {
                Icon(Sym.MoreVert, "Folder options")
            }
        }

        // 2. Projects Quick-Switch Bar (+ New Project always 1 tap away)
        Row(
            Modifier
                .fillMaxWidth()
                .readableWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = { vm.haptic(H.SELECTION); showNewProjectSheet = true },
                shape = Pill,
                color = cs.primary,
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Sym.Add, null, Modifier.size(16.dp), tint = cs.onPrimary)
                    Text(
                        "New Project",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onPrimary,
                    )
                }
            }

            s.savedProjects.forEach { proj ->
                val isSelected = activeCanon == proj.path
                val isPhoneFolder = !proj.path.startsWith(homeCanon)
                Surface(
                    shape = Pill,
                    color = if (isSelected) cs.primaryContainer else cs.surfaceContainerHigh,
                    border = if (isSelected) BorderStroke(1.5.dp, cs.primary) else null,
                    modifier = Modifier.springClick(
                        shape = Pill,
                        onLongClick = { projectActionTarget = proj },
                        onClick = {
                            val dir = File(proj.path)
                            vm.setWorkspaceDir(dir)
                            currentDir = dir
                            refreshTick++
                        },
                    ),
                ) {
                    Row(
                        Modifier.padding(
                            start = if (isSelected) 8.dp else 12.dp,
                            end = 12.dp,
                            top = 7.dp,
                            bottom = 7.dp,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (isSelected) {
                            Box(
                                Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(cs.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Sym.Check,
                                    contentDescription = "Selected",
                                    modifier = Modifier.size(12.dp),
                                    tint = cs.onPrimary,
                                )
                            }
                        } else {
                            Icon(
                                if (isPhoneFolder) Sym.Smartphone else Sym.Folder,
                                null,
                                Modifier.size(15.dp),
                                tint = cs.onSurfaceVariant,
                            )
                        }
                        Text(
                            proj.name,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = if (isSelected) cs.onPrimaryContainer else cs.onSurface,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (s.savedProjects.none { it.path == projectsCanon }) {
                val isAppProjectsActive = activeCanon == projectsCanon
                Surface(
                    onClick = {
                        vm.haptic(H.SELECTION)
                        vm.setWorkspaceDir(projectsDir)
                        currentDir = projectsDir
                        refreshTick++
                    },
                    shape = Pill,
                    color = if (isAppProjectsActive) cs.primaryContainer else cs.surfaceContainerHigh,
                    border = if (isAppProjectsActive) BorderStroke(1.5.dp, cs.primary) else null,
                ) {
                    Row(
                        Modifier.padding(
                            start = if (isAppProjectsActive) 8.dp else 12.dp,
                            end = 12.dp,
                            top = 7.dp,
                            bottom = 7.dp,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (isAppProjectsActive) {
                            Box(
                                Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(cs.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Sym.Check,
                                    contentDescription = "Selected",
                                    modifier = Modifier.size(12.dp),
                                    tint = cs.onPrimary,
                                )
                            }
                        } else {
                            Icon(
                                Sym.Folder,
                                null,
                                Modifier.size(15.dp),
                                tint = cs.onSurfaceVariant,
                            )
                        }
                        Text(
                            "App Projects",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isAppProjectsActive) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = if (isAppProjectsActive) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // 3. Tappable Breadcrumb Bar (only shown when inside subfolders or multi-level path)
        if (breadcrumbs.size > 1) {
            val crumbScroll = rememberScrollState()
            LaunchedEffect(breadcrumbs) {
                crumbScroll.animateScrollTo(crumbScroll.maxValue)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .readableWidth()
                    .horizontalScroll(crumbScroll)
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                breadcrumbs.forEachIndexed { idx, crumb ->
                    val isLast = idx == breadcrumbs.lastIndex
                    Surface(
                        onClick = {
                            if (!isLast) {
                                vm.haptic(H.SELECTION)
                                currentDir = crumb.dir
                            }
                        },
                        shape = Pill,
                        color = if (isLast) cs.secondaryContainer else Color.Transparent,
                    ) {
                        Text(
                            crumb.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isLast) cs.onSecondaryContainer else cs.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                    if (!isLast) {
                        Icon(
                            Sym.ChevronRight,
                            null,
                            Modifier.size(16.dp),
                            tint = cs.onSurfaceVariant.copy(alpha = 0.55f),
                        )
                    }
                }
            }
        }

        // 4. Storage Permission Banner (shown only if browsing phone storage without All Files access)
        if (needsStoragePermission) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cs.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .readableWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Sym.Warning, null, Modifier.size(20.dp), tint = cs.onErrorContainer)
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Storage access needed",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.onErrorContainer,
                        )
                        Text(
                            "Allow Openmi to read and edit files in this phone folder.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                        )
                    }
                    Button(
                        onClick = { vm.haptic(H.SELECTION); android.requestStorageAccess() },
                        colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text("Allow", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // 5. Clear Active Project Context Bar
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = if (isCurrentActive) cs.primaryContainer.copy(alpha = 0.72f) else cs.surfaceContainerHigh,
            border = if (isCurrentActive) BorderStroke(1.5.dp, cs.primary.copy(alpha = 0.65f)) else null,
            modifier = Modifier
                .fillMaxWidth()
                .readableWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(if (isCurrentActive) cs.primary else cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isCurrentActive) Sym.Check else Sym.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = if (isCurrentActive) cs.onPrimary else cs.primary,
                    )
                }
                if (isCurrentActive) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Selected: $friendlyTitle",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = cs.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Active project for Chat & Shell",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onPrimaryContainer.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        onClick = {
                            vm.haptic(H.SELECTION)
                            vm.currentTab = MainTab.CHAT
                        },
                        shape = Pill,
                        color = cs.primary,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Sym.AutoAwesome, null, Modifier.size(14.dp), tint = cs.onPrimary)
                            Text("Chat", style = MaterialTheme.typography.labelSmall, color = cs.onPrimary)
                        }
                    }
                    Surface(
                        onClick = {
                            vm.haptic(H.SELECTION)
                            vm.terminalService.value?.createSession(cwd = currentDir.absolutePath)
                            vm.currentTab = MainTab.TERMINAL
                        },
                        shape = Pill,
                        color = cs.surfaceContainerHighest,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Sym.Terminal, null, Modifier.size(14.dp), tint = cs.onSurface)
                            Text("Shell", style = MaterialTheme.typography.labelSmall, color = cs.onSurface)
                        }
                    }
                } else {
                    val activeProj = s.savedProjects.firstOrNull { it.path == activeCanon }
                    val activeLabel = activeProj?.name ?: if (activeCanon == projectsCanon) "App Projects" else activeDir.name
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .springClick(RoundedCornerShape(10.dp)) {
                                currentDir = activeDir
                            }
                            .padding(vertical = 2.dp),
                    ) {
                        Text(
                            "Selected: $activeLabel",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Tap to jump back · or switch to this folder",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        onClick = {
                            vm.haptic(H.SUCCESS)
                            vm.setWorkspaceDir(currentDir)
                        },
                        shape = Pill,
                        color = cs.primary,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Sym.Check, null, Modifier.size(14.dp), tint = cs.onPrimary)
                            Text(
                                "Select Here",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = cs.onPrimary,
                            )
                        }
                    }
                }
            }
        }

        // 6. Expandable Search Bar
        AnimatedVisibility(
            visible = searchExpanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search in $friendlyTitle…") },
                leadingIcon = { Icon(Sym.Search, null, Modifier.size(20.dp)) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Sym.Close, "Clear", Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                shape = Pill,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = cs.surfaceContainerHigh,
                    unfocusedContainerColor = cs.surfaceContainerHigh,
                    focusedBorderColor = cs.primary,
                    unfocusedBorderColor = cs.surfaceContainerHigh,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .readableWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
            )
        }

        // 7. Compact Filter Row
        if (rawEntries.isNotEmpty() || filter != FileFilter.ALL) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .readableWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FileFilter.entries.forEach { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = { vm.haptic(H.SELECTION); filter = f },
                        label = { Text(f.label) },
                        shape = Pill,
                    )
                }
                if (sortBy != FileSort.NAME) {
                    AssistChip(
                        onClick = { vm.haptic(H.LIGHT); showFolderOptionsSheet = true },
                        leadingIcon = { Icon(Sym.Sort, null, Modifier.size(16.dp)) },
                        label = { Text(sortBy.label) },
                        shape = Pill,
                    )
                }
            }
        }

        // 8. File & Folder List (or Empty State)
        if (entries.isEmpty()) {
            val isFilteredEmpty = searchQuery.isNotBlank() || filter != FileFilter.ALL
            EmptyState(
                icon = if (isFilteredEmpty) Sym.Search else Sym.FolderOpen,
                title = if (isFilteredEmpty) "No matching files" else "This folder is empty",
                body = if (isFilteredEmpty) {
                    "Try clearing your search or switching the filter back to All."
                } else {
                    "Create a new project in any folder on your phone, add a file here, or ask Openmi in Chat to build something."
                },
                modifier = Modifier.weight(1f),
                action = {
                    if (isFilteredEmpty) {
                        FilledTonalButton(
                            onClick = {
                                vm.haptic(H.SELECTION)
                                searchQuery = ""
                                filter = FileFilter.ALL
                            },
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text("Show All Files")
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { vm.haptic(H.SELECTION); showNewProjectSheet = true },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Icon(Sym.Add, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("New Project")
                            }
                            FilledTonalButton(
                                onClick = { vm.haptic(H.SELECTION); showNewFileDialog = true },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Icon(Sym.EditNote, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("New File")
                            }
                        }
                    }
                },
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().readableWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = bottomPadding + 24.dp),
            ) {
                itemsIndexed(entries, key = { _, f -> f.absolutePath }) { idx, file ->
                    val isFolderActive = file.isDirectory && canonicalOrAbs(file) == activeCanon
                    val (icon, tintColor) = fileVisuals(file, cs)
                    val subtitle = remember(file, refreshTick, vm.workspaceRefreshTick, showHidden) {
                        val relTime = formatRelativeTime(file.lastModified())
                        if (file.isDirectory) {
                            val count = file.listFiles().orEmpty().count { showHidden || !it.name.startsWith(".") }
                            val countText = when (count) {
                                0 -> "Empty"
                                1 -> "1 item"
                                else -> "$count items"
                            }
                            if (relTime.isNotEmpty()) "$countText · $relTime" else countText
                        } else {
                            val sizeText = formatFileSize(file.length())
                            if (relTime.isNotEmpty()) "$sizeText · $relTime" else sizeText
                        }
                    }

                    GroupItem(
                        i = idx,
                        n = entries.size,
                        selected = isFolderActive,
                        modifier = Modifier.reveal(idx),
                        onClick = {
                            if (file.isDirectory) {
                                currentDir = file
                            } else if (file.length() < 512 * 1024) {
                                editingFile = file
                            } else {
                                vm.showToast("File too large to edit (${formatFileSize(file.length())})")
                            }
                        },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val (bg, fg) = tonal(tintColor)
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .background(
                                        bg,
                                        if (file.isDirectory) MaterialShapes.Cookie6Sided.toShape() else RoundedCornerShape(12.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(icon, null, Modifier.size(20.dp), tint = fg)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        file.name,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (isFolderActive) {
                                        Surface(shape = Pill, color = cs.primary) {
                                            Row(
                                                Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Icon(
                                                    Sym.Check,
                                                    contentDescription = "Selected",
                                                    modifier = Modifier.size(12.dp),
                                                    tint = cs.onPrimary,
                                                )
                                                Text(
                                                    "Selected",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                    color = cs.onPrimary,
                                                )
                                            }
                                        }
                                    }
                                }
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { vm.haptic(H.LIGHT); actionTarget = file },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(Sym.MoreVert, "More actions", tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Bottom Sheets & Dialogs ---

    if (showNewProjectSheet) {
        NewProjectSheet(
            vm = vm,
            android = android,
            projectsDir = projectsDir,
            homeDir = homeDir,
            onCreated = { dir ->
                currentDir = dir
                refreshTick++
            },
            onDismiss = { showNewProjectSheet = false },
        )
    }

    if (showCreateSheet) {
        OpenmiSheet(onDismiss = { showCreateSheet = false }) {
            val close = LocalSheetClose.current
            SheetTitle("Create or Import", Sym.Add, "Start a project or add to $friendlyTitle")
            Spacer(Modifier.height(10.dp))
            SettingRow(
                i = 0, n = 4,
                icon = Sym.Smartphone, iconColor = cs.primary,
                title = "New Project",
                subtitle = "Choose a folder on your phone for this project",
                onClick = { close(); showNewProjectSheet = true },
            )
            SettingRow(
                i = 1, n = 4,
                icon = Sym.FolderFilled, iconColor = cs.secondary,
                title = "New Folder",
                subtitle = "Create a subfolder inside $friendlyTitle",
                onClick = { close(); showNewFolderDialog = true },
            )
            SettingRow(
                i = 2, n = 4,
                icon = Sym.EditNote, iconColor = cs.tertiary,
                title = "New File",
                subtitle = "Create an empty text or code file here",
                onClick = { close(); showNewFileDialog = true },
            )
            SettingRow(
                i = 3, n = 4,
                icon = Sym.FileUpload, iconColor = cs.secondary,
                title = "Import from Phone",
                subtitle = "Copy files from Android storage here",
                onClick = { close(); android.pickFilesToImport(currentDir) },
            )
        }
    }

    projectActionTarget?.let { proj ->
        OpenmiSheet(onDismiss = { projectActionTarget = null }) {
            val close = LocalSheetClose.current
            SheetTitle(proj.name, Sym.Smartphone, friendlyPathDisplay(File(proj.path), homeDir))
            Spacer(Modifier.height(10.dp))
            SettingRow(
                i = 0, n = 4,
                icon = Sym.AutoAwesome, iconColor = cs.primary,
                title = "Open in Chat",
                onClick = {
                    close()
                    val dir = File(proj.path)
                    vm.setWorkspaceDir(dir)
                    currentDir = dir
                    vm.currentTab = MainTab.CHAT
                },
            )
            SettingRow(
                i = 1, n = 4,
                icon = Sym.Terminal, iconColor = cs.secondary,
                title = "Open in Terminal",
                onClick = {
                    close()
                    vm.terminalService.value?.createSession(cwd = proj.path)
                    vm.currentTab = MainTab.TERMINAL
                },
            )
            SettingRow(
                i = 2, n = 4,
                icon = Sym.ContentCopy, iconColor = cs.tertiary,
                title = "Copy Folder Path",
                onClick = {
                    close()
                    clipboard.setText(AnnotatedString(proj.path))
                    vm.showToast("Path copied")
                },
            )
            SettingRow(
                i = 3, n = 4,
                icon = Sym.DeleteOutline, iconColor = cs.error,
                title = "Remove from Project List",
                subtitle = "Keeps your files safe on your phone",
                onClick = {
                    close()
                    vm.removeSavedProject(proj.id)
                },
            )
        }
    }

    if (showFolderOptionsSheet) {
        OpenmiSheet(onDismiss = { showFolderOptionsSheet = false }) {
            val close = LocalSheetClose.current
            SheetTitle("Folder Options", Sym.Folder, friendlyPathDisplay(currentDir, homeDir))
            Spacer(Modifier.height(10.dp))

            Text(
                "Sort by",
                style = MaterialTheme.typography.labelLarge,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FileSort.entries.forEach { option ->
                    Choice(on = sortBy == option, label = option.label) {
                        sortBy = option
                    }
                }
            }

            val totalRows = 6
            SettingRow(
                i = 0, n = totalRows,
                icon = if (showHidden) Sym.Visibility else Sym.VisibilityOff,
                iconColor = cs.secondary,
                title = "Show Hidden Files",
                subtitle = "Display dotfiles like .git and .env",
                onClick = { showHidden = !showHidden },
                trailing = {
                    PixelSwitch(checked = showHidden, onCheckedChange = { showHidden = it })
                },
            )
            SettingRow(
                i = 1, n = totalRows,
                icon = Sym.Terminal, iconColor = cs.primary,
                title = "Open in Terminal",
                subtitle = "Start a shell session in $friendlyTitle",
                onClick = {
                    close()
                    vm.terminalService.value?.createSession(cwd = currentDir.absolutePath)
                    vm.currentTab = MainTab.TERMINAL
                },
            )
            SettingRow(
                i = 2, n = totalRows,
                icon = Sym.Backup, iconColor = cs.tertiary,
                title = "Backup as ZIP",
                subtitle = "Export $friendlyTitle to Android storage",
                onClick = { close(); android.pickZipToExport(currentDir) },
            )
            SettingRow(
                i = 3, n = totalRows,
                icon = Sym.Restore, iconColor = cs.tertiary,
                title = "Restore from ZIP",
                subtitle = "Unzip a backup into $friendlyTitle",
                onClick = { close(); android.pickZipToRestore(currentDir) },
            )
            SettingRow(
                i = 4, n = totalRows,
                icon = if (isInsideProjects) Sym.Home else Sym.Folder,
                iconColor = cs.secondary,
                title = if (isInsideProjects) "Go to Home (~)" else "Go to App Projects",
                subtitle = if (isInsideProjects) "Browse Linux home directory" else "Jump to internal projects folder",
                onClick = {
                    close()
                    currentDir = if (isInsideProjects) homeDir else projectsDir
                },
            )
            SettingRow(
                i = 5, n = totalRows,
                icon = Sym.Refresh, iconColor = cs.primary,
                title = "Refresh",
                subtitle = "Reload files from disk",
                onClick = { close(); refreshTick++ },
            )
        }
    }

    actionTarget?.let { target ->
        OpenmiSheet(onDismiss = { actionTarget = null }) {
            val close = LocalSheetClose.current
            val isDir = target.isDirectory
            SheetTitle(
                title = target.name,
                icon = if (isDir) Sym.FolderFilled else fileVisuals(target, cs).first,
                subtitle = if (isDir) "Folder" else formatFileSize(target.length()),
            )
            Spacer(Modifier.height(10.dp))

            if (isDir) {
                val n = 6
                SettingRow(
                    i = 0, n = n,
                    icon = Sym.AutoAwesome, iconColor = cs.primary,
                    title = "Use as Active Project",
                    subtitle = "Set for Chat & Terminal and open Chat",
                    onClick = {
                        close()
                        vm.setWorkspaceDir(target)
                        vm.currentTab = MainTab.CHAT
                    },
                )
                SettingRow(
                    i = 1, n = n,
                    icon = Sym.Terminal, iconColor = cs.secondary,
                    title = "Open in Terminal",
                    subtitle = "Launch shell in ${target.name}",
                    onClick = {
                        close()
                        vm.terminalService.value?.createSession(cwd = target.absolutePath)
                        vm.currentTab = MainTab.TERMINAL
                    },
                )
                SettingRow(
                    i = 2, n = n,
                    icon = Sym.Edit, iconColor = cs.tertiary,
                    title = "Rename",
                    onClick = { close(); renameTarget = target },
                )
                SettingRow(
                    i = 3, n = n,
                    icon = Sym.Backup, iconColor = cs.secondary,
                    title = "Export as ZIP",
                    onClick = { close(); android.pickZipToExport(target) },
                )
                SettingRow(
                    i = 4, n = n,
                    icon = Sym.ContentCopy, iconColor = cs.primary,
                    title = "Copy Path",
                    onClick = {
                        close()
                        clipboard.setText(AnnotatedString(target.absolutePath))
                        vm.showToast("Path copied")
                    },
                )
                SettingRow(
                    i = 5, n = n,
                    icon = Sym.DeleteOutline, iconColor = cs.error,
                    title = "Delete Folder",
                    onClick = { close(); deleteTarget = target },
                )
            } else {
                val n = 5
                SettingRow(
                    i = 0, n = n,
                    icon = Sym.EditNote, iconColor = cs.primary,
                    title = "Edit File",
                    onClick = {
                        close()
                        if (target.length() < 512 * 1024) {
                            editingFile = target
                        } else {
                            vm.showToast("File too large to edit (${formatFileSize(target.length())})")
                        }
                    },
                )
                SettingRow(
                    i = 1, n = n,
                    icon = Sym.Edit, iconColor = cs.tertiary,
                    title = "Rename",
                    onClick = { close(); renameTarget = target },
                )
                SettingRow(
                    i = 2, n = n,
                    icon = Sym.Share, iconColor = cs.secondary,
                    title = "Share",
                    onClick = { close(); android.shareFile(target) },
                )
                SettingRow(
                    i = 3, n = n,
                    icon = Sym.ContentCopy, iconColor = cs.primary,
                    title = "Copy Path",
                    onClick = {
                        close()
                        clipboard.setText(AnnotatedString(target.absolutePath))
                        vm.showToast("Path copied")
                    },
                )
                SettingRow(
                    i = 4, n = n,
                    icon = Sym.DeleteOutline, iconColor = cs.error,
                    title = "Delete File",
                    onClick = { close(); deleteTarget = target },
                )
            }
        }
    }

    if (showNewFolderDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            icon = {
                MorphBlob(listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Sunny), 0, 56.dp, cs.primaryContainer) {
                    Icon(Sym.FolderFilled, null, Modifier.size(26.dp), tint = cs.onPrimaryContainer)
                }
            },
            title = { Text("New Folder", style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("Folder name") },
                    placeholder = { Text("components") },
                    singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val dir = resolveSafeWorkspaceChild(currentDir, folderName)
                        if (dir == null) {
                            vm.showToast("Invalid folder name")
                        } else if (dir.exists()) {
                            vm.showToast("${dir.name} already exists")
                        } else if (dir.mkdirs()) {
                            vm.haptic(H.SUCCESS)
                            currentDir = dir
                            refreshTick++
                            showNewFolderDialog = false
                        } else {
                            vm.showToast("Could not create folder ${dir.name}")
                        }
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showNewFileDialog) {
        var fileName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFileDialog = false },
            icon = {
                MorphBlob(listOf(MaterialShapes.Cookie6Sided, MaterialShapes.Clover4Leaf), 0, 56.dp, cs.tertiaryContainer) {
                    Icon(Sym.EditNote, null, Modifier.size(26.dp), tint = cs.onTertiaryContainer)
                }
            },
            title = { Text("New File", style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("File name") },
                    placeholder = { Text("notes.md") },
                    singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val newFile = resolveSafeWorkspaceChild(currentDir, fileName)
                        if (newFile == null) {
                            vm.showToast("Invalid file name")
                        } else if (newFile.exists()) {
                            vm.showToast("${newFile.name} already exists")
                        } else {
                            val created = runCatching { newFile.createNewFile() }.getOrDefault(false)
                            if (created) {
                                vm.haptic(H.SUCCESS)
                                refreshTick++
                                editingFile = newFile
                                showNewFileDialog = false
                            } else {
                                vm.showToast("Could not create ${newFile.name}")
                            }
                        }
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFileDialog = false }) { Text("Cancel") }
            },
        )
    }

    renameTarget?.let { target ->
        var newName by remember(target) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename ${if (target.isDirectory) "Folder" else "File"}", style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New name") },
                    singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val parent = target.parentFile
                        val dest = if (parent != null) resolveSafeWorkspaceChild(parent, newName) else null
                        if (dest == null) {
                            vm.showToast("Invalid name")
                        } else if (dest.name == target.name) {
                            renameTarget = null
                        } else if (dest.exists()) {
                            vm.showToast("${dest.name} already exists")
                        } else {
                            val wasActive = canonicalOrAbs(target) == activeCanon
                            if (target.renameTo(dest)) {
                                if (dest.isDirectory) {
                                    vm.renameSavedProjectPath(target, dest)
                                    if (wasActive) vm.setWorkspaceDir(dest)
                                }
                                vm.haptic(H.SUCCESS)
                                vm.showToast("Renamed to ${dest.name}")
                                refreshTick++
                                renameTarget = null
                            } else {
                                vm.showToast("Could not rename ${target.name}")
                            }
                        }
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            icon = { Icon(Sym.Warning, null, tint = cs.error, modifier = Modifier.size(28.dp)) },
            title = { Text("Delete ${if (target.isDirectory) "Folder" else "File"}?", style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                Text(
                    if (target.isDirectory) {
                        "\"${target.name}\" and all files inside it will be permanently deleted."
                    } else {
                        "\"${target.name}\" will be permanently deleted."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val wasActive = canonicalOrAbs(target) == activeCanon || activeCanon.startsWith("${canonicalOrAbs(target)}/")
                        val deleted = if (target.isDirectory) target.deleteRecursively() else target.delete()
                        if (deleted) {
                            vm.haptic(H.WARNING)
                            if (target.isDirectory) vm.removeSavedProjectByPath(target)
                            if (wasActive) vm.setWorkspaceDir(projectsDir)
                            if (editingFile?.absolutePath == target.absolutePath) editingFile = null
                            vm.showToast("Deleted ${target.name}")
                            refreshTick++
                        } else {
                            vm.showToast("Could not delete ${target.name}")
                        }
                        deleteTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
                    shapes = ButtonDefaults.shapes(),
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }

    editingFile?.let { file ->
        FileEditorSheet(
            file = file,
            onShare = { android.shareFile(file) },
            onSaved = {
                vm.haptic(H.SUCCESS)
                vm.showToast("Saved ${file.name}")
                refreshTick++
            },
            onRequestDelete = {
                deleteTarget = file
            },
            onDismiss = { editingFile = null },
        )
    }
}

@Composable
private fun NewProjectSheet(
    vm: MainViewModel,
    android: AndroidBridge,
    projectsDir: File,
    homeDir: File,
    onCreated: (File) -> Unit,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val close = LocalSheetClose.current

    var selectedDir by remember { mutableStateOf<File?>(null) }
    var projectName by remember { mutableStateOf("") }
    var createSubfolder by remember { mutableStateOf(false) }

    val homeCanon = remember(homeDir) { canonicalOrAbs(homeDir) }
    val selectedIsExternal = selectedDir != null && !canonicalOrAbs(selectedDir!!).startsWith(homeCanon)
    val needsStorage = selectedIsExternal && !android.hasStorageAccess()

    SheetTitle(
        title = "New Project",
        icon = Sym.Smartphone,
        subtitle = "Choose which folder on your phone this project belongs to",
    )
    Spacer(Modifier.height(14.dp))

    // Step 1: Choose phone folder
    Text(
        "1. Project folder",
        style = MaterialTheme.typography.labelLarge,
        color = cs.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 6.dp),
    )

    Surface(
        onClick = {
            vm.haptic(H.SELECTION)
            android.pickDirectory { dir ->
                if (dir != null) {
                    selectedDir = dir
                    if (projectName.isBlank()) {
                        projectName = dir.name.ifBlank { "My Project" }
                    }
                    // Default to using the picked folder directly unless it's the phone root
                    val extRoot = runCatching { Environment.getExternalStorageDirectory().canonicalPath }.getOrNull()
                    createSubfolder = extRoot != null && canonicalOrAbs(dir) == extRoot
                }
            }
        },
        shape = RoundedCornerShape(20.dp),
        color = if (selectedDir != null) cs.primaryContainer.copy(alpha = 0.55f) else cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TonalIcon(
                icon = if (selectedDir != null) Sym.FolderFilled else Sym.FolderOpen,
                c = cs.primary,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    if (selectedDir != null) selectedDir!!.name.ifBlank { "Phone Storage" } else "Choose Folder on Phone",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (selectedDir != null) {
                        friendlyPathDisplay(selectedDir!!, homeDir)
                    } else {
                        "Tap to pick any directory on your device"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant)
        }
    }

    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        TextButton(
            onClick = {
                vm.haptic(H.LIGHT)
                selectedDir = projectsDir
                createSubfolder = true
            },
        ) {
            Icon(Sym.Folder, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Or use App Storage")
        }
    }

    if (needsStorage) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = cs.errorContainer,
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Sym.Warning, null, Modifier.size(18.dp), tint = cs.onErrorContainer)
                Text(
                    "Allow storage access so Openmi can read & write in this phone folder.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { android.requestStorageAccess() }) {
                    Text("Allow", color = cs.error, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    // Step 2: Project Name
    Text(
        "2. Project name",
        style = MaterialTheme.typography.labelLarge,
        color = cs.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
    )

    OutlinedTextField(
        value = projectName,
        onValueChange = { projectName = it },
        placeholder = { Text("my-app") },
        singleLine = true,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    )

    if (selectedDir != null) {
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Create new subfolder inside", style = MaterialTheme.typography.bodyMedium)
                val cleanSub = projectName.trim().replace("/", "_").ifBlank { "new-project" }
                Text(
                    if (createSubfolder) "Will create: ${selectedDir!!.name}/$cleanSub" else "Use selected folder directly",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PixelSwitch(checked = createSubfolder, onCheckedChange = { createSubfolder = it })
        }
    }

    Spacer(Modifier.height(16.dp))

    CtaButton(
        text = "Create Project",
        icon = Sym.Check,
        enabled = selectedDir != null,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            val base = selectedDir ?: return@CtaButton
            val cleanName = projectName.trim().ifBlank { base.name.ifBlank { "Project" } }
            val safeFolder = cleanName.replace(Regex("[/\\\\:*?\"<>|]"), "_")
            val targetDir = if (createSubfolder) File(base, safeFolder) else base
            vm.haptic(H.SUCCESS)
            vm.createProject(cleanName, targetDir)
            onCreated(targetDir)
            close()
        },
    )
}

@Composable
private fun FileEditorSheet(
    file: File,
    onShare: () -> Unit,
    onSaved: () -> Unit,
    onRequestDelete: () -> Unit,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val close = LocalSheetClose.current
    var initialText by remember(file) { mutableStateOf(runCatching { file.readText() }.getOrDefault("")) }
    var text by remember(file) { mutableStateOf(initialText) }
    var saveError by remember(file) { mutableStateOf<String?>(null) }
    val hasChanges = text != initialText
    val subtitle = if (hasChanges) "${formatFileSize(file.length())} · Unsaved changes" else formatFileSize(file.length())

    SheetTitle(file.name, Sym.EditNote, subtitle)
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            if (saveError != null) saveError = null
        },
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        minLines = 10,
        maxLines = 22,
        isError = saveError != null,
        supportingText = saveError?.let { err ->
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        err,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    ErrorReportAction(err, "workspace save")
                }
            }
        },
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(14.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = { onRequestDelete() },
            shapes = ButtonDefaults.shapesFor(56.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.height(56.dp),
        ) {
            Icon(Sym.DeleteOutline, "Delete", Modifier.size(18.dp))
        }
        FilledTonalButton(
            onClick = onShare,
            shapes = ButtonDefaults.shapesFor(56.dp),
            modifier = Modifier.height(56.dp),
        ) {
            Icon(Sym.Share, "Share", Modifier.size(18.dp))
        }
        CtaButton(
            text = if (hasChanges) "Save Changes" else "Save File",
            icon = Sym.Save,
            modifier = Modifier.weight(1f),
            onClick = {
                runCatching { file.writeText(text) }
                    .onSuccess {
                        initialText = text
                        saveError = null
                        onSaved()
                        close()
                    }
                    .onFailure { err ->
                        saveError = "Failed to save: ${err.message ?: "Write error"}"
                    }
            },
        )
    }
}

internal fun resolveSafeWorkspaceChild(parentDir: File, rawName: String): File? {
    val clean = rawName.trim()
    if (clean.isEmpty() || clean == "." || clean == "..") return null
    if (clean.contains('/') || clean.contains('\\') || clean.contains('\u0000')) return null
    val parentCanon = runCatching { parentDir.canonicalFile }.getOrNull() ?: return null
    val child = File(parentCanon, clean)
    val childCanon = runCatching { child.canonicalFile }.getOrNull() ?: return null
    if (childCanon.parentFile != parentCanon) return null
    return childCanon
}

private fun canonicalOrAbs(file: File): String =
    runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

@Suppress("DEPRECATION")
private fun friendlyLocationLabel(dir: File, homeDir: File): String {
    val canon = canonicalOrAbs(dir)
    val homeCanon = canonicalOrAbs(homeDir)
    val extCanon = runCatching { Environment.getExternalStorageDirectory().canonicalPath }.getOrNull()
    return when {
        canon == homeCanon || canon.startsWith("$homeCanon/") -> "App Storage"
        extCanon != null && (canon == extCanon || canon.startsWith("$extCanon/")) -> "Phone Storage"
        canon.startsWith("/storage/") -> "SD Card"
        else -> "Device"
    }
}

@Suppress("DEPRECATION")
private fun friendlyPathDisplay(dir: File, homeDir: File): String {
    val canon = canonicalOrAbs(dir)
    val homeCanon = canonicalOrAbs(homeDir)
    val extCanon = runCatching { Environment.getExternalStorageDirectory().canonicalPath }.getOrNull()
    return when {
        extCanon != null && canon == extCanon -> "Phone Storage"
        extCanon != null && canon.startsWith("$extCanon/") -> "Phone / ${canon.removePrefix("$extCanon/").replace("/", " / ")}"
        canon == homeCanon -> "App Storage"
        canon.startsWith("$homeCanon/") -> "App / ${canon.removePrefix("$homeCanon/").replace("/", " / ")}"
        else -> canon
    }
}

private fun buildBreadcrumbs(
    currentDir: File,
    matchedProject: SavedProject?,
    projectsDir: File,
    homeDir: File,
    projectsCanon: String,
    homeCanon: String,
): List<Breadcrumb> {
    val currentCanon = canonicalOrAbs(currentDir)
    val (rootDir, rootCanon, rootLabel) = when {
        matchedProject != null ->
            Triple(File(matchedProject.path), matchedProject.path, matchedProject.name)
        currentCanon == projectsCanon || currentCanon.startsWith("$projectsCanon/") ->
            Triple(projectsDir, projectsCanon, "Projects")
        currentCanon == homeCanon || currentCanon.startsWith("$homeCanon/") ->
            Triple(homeDir, homeCanon, "Home")
        else ->
            Triple(currentDir, currentCanon, currentDir.name.ifBlank { "Files" })
    }

    val crumbs = mutableListOf(Breadcrumb(rootLabel, rootDir))
    if (currentCanon != rootCanon && currentCanon.startsWith("$rootCanon/")) {
        val rel = currentCanon.removePrefix("$rootCanon/")
        var acc = rootDir
        rel.split("/").filter { it.isNotBlank() }.forEach { segment ->
            acc = File(acc, segment)
            crumbs.add(Breadcrumb(segment, acc))
        }
    }
    return crumbs
}

private fun fileVisuals(file: File, cs: ColorScheme): Pair<ImageVector, Color> {
    if (file.isDirectory) return Sym.FolderFilled to cs.primary
    val ext = file.extension.lowercase()
    return when {
        ext in CODE_EXTS -> Sym.Code to cs.tertiary
        ext in SHELL_EXTS -> Sym.Terminal to cs.secondary
        ext in CONFIG_EXTS -> Sym.DataObject to cs.secondary
        ext in DOC_EXTS -> Sym.Description to cs.primary
        ext in IMAGE_EXTS -> Sym.Image to cs.tertiary
        ext in VIDEO_EXTS -> Sym.Movie to cs.tertiary
        ext in AUDIO_EXTS -> Sym.MusicNote to cs.tertiary
        ext in ARCHIVE_EXTS -> Sym.Inventory2 to cs.secondary
        else -> Sym.Description to cs.outline
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.1f GB", mb / 1024.0)
}

private fun formatRelativeTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val diffMs = (System.currentTimeMillis() - epochMs).coerceAtLeast(0L)
    val mins = diffMs / 60_000L
    val hours = mins / 60L
    val days = hours / 24L
    return when {
        mins < 1 -> "Just now"
        mins < 60 -> "${mins}m ago"
        hours < 24 -> "${hours}h ago"
        days == 1L -> "Yesterday"
        days < 30 -> "${days}d ago"
        else -> "${days / 30}mo ago"
    }
}
