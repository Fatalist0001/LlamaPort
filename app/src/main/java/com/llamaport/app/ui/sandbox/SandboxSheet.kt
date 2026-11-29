package com.llamaport.app.ui.sandbox

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.llamaport.app.FileSandbox
import com.llamaport.app.PythonOutcome
import com.llamaport.app.SandboxEntry
import com.llamaport.app.SandboxSummary
import com.llamaport.app.UiState
import com.llamaport.app.formatSize
import com.llamaport.app.ui.AppIcons
import com.llamaport.app.ui.chat.decodeSampledBitmap
import com.llamaport.app.ui.components.Eyebrow
import com.llamaport.app.ui.components.Hairline
import com.llamaport.app.ui.components.ObsidianButton
import com.llamaport.app.ui.components.ObsidianButtonStyle
import com.llamaport.app.ui.components.ObsidianChip
import com.llamaport.app.ui.components.ObsidianDialogButton
import com.llamaport.app.ui.components.ObsidianIconButton
import com.llamaport.app.ui.components.ObsidianProgressLine
import com.llamaport.app.ui.components.ObsidianSwitch
import com.llamaport.app.ui.components.StateDot
import com.llamaport.app.ui.motion.disclosureEnter
import com.llamaport.app.ui.motion.disclosureExit
import com.llamaport.app.ui.motion.pressable
import com.llamaport.app.ui.theme.EyebrowStyle
import com.llamaport.app.ui.theme.MonoBody
import com.llamaport.app.ui.theme.MonoNumeric
import com.llamaport.app.ui.theme.MonoSmall
import com.llamaport.app.ui.theme.ObsidianTheme
import com.llamaport.app.ui.theme.PanelShape
import com.llamaport.app.ui.theme.PillShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed class SandboxDestination {
    data class Browser(val dirRel: String = ".") : SandboxDestination()
    data class Editor(val fileRel: String, val autoRun: Boolean = false) : SandboxDestination()
    data class Repl(val dirRel: String = ".") : SandboxDestination()
}

private const val MAX_EDIT_BYTES = 256 * 1024L

@Composable
internal fun SandboxSheet(
    state: UiState,
    sandbox: FileSandbox,
    initialPath: String? = null,
    onToggleTools: (Boolean) -> Unit,
    onRefreshSummary: () -> Unit,
    onRunPython: suspend (code: String, fileRel: String) -> PythonOutcome,
    onStopPython: () -> Unit,
    onRequestImport: (targetDirRel: String) -> Unit,
    onRequestExport: (fileRel: String, suggestedName: String) -> Unit,
) {
    var localTick by remember { mutableIntStateOf(0) }
    val initialDest = remember(initialPath, sandbox.root.absolutePath) {
        if (initialPath.isNullOrBlank() || initialPath == ".") {
            SandboxDestination.Browser(".")
        } else {
            val resolved = runCatching { sandbox.resolve(initialPath, allowRoot = true) }.getOrNull()
            when {
                resolved == null || !resolved.exists() -> SandboxDestination.Browser(".")
                resolved.isDirectory -> SandboxDestination.Browser(sandbox.relative(resolved))
                else -> SandboxDestination.Editor(sandbox.relative(resolved), autoRun = false)
            }
        }
    }
    var destination by remember(initialDest) { mutableStateOf(initialDest) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.92f)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 18.dp),
    ) {
        when (val dest = destination) {
            is SandboxDestination.Browser -> SandboxBrowserView(
                state = state,
                sandbox = sandbox,
                dirRel = dest.dirRel,
                refreshKey = state.sandboxSummary.revision + localTick,
                onToggleTools = onToggleTools,
                onNavigateDir = { nextDir -> destination = SandboxDestination.Browser(nextDir) },
                onOpenFile = { fileRel, autoRun ->
                    destination = SandboxDestination.Editor(fileRel, autoRun)
                },
                onOpenRepl = { destination = SandboxDestination.Repl(dest.dirRel) },
                onRequestImport = { onRequestImport(dest.dirRel) },
                onRequestExport = onRequestExport,
                onMutated = {
                    localTick++
                    onRefreshSummary()
                },
            )

            is SandboxDestination.Editor -> SandboxEditorView(
                sandbox = sandbox,
                fileRel = dest.fileRel,
                autoRun = dest.autoRun,
                onBack = {
                    val parent = File(dest.fileRel).parent?.replace('\\', '/').orEmpty().ifBlank { "." }
                    destination = SandboxDestination.Browser(parent)
                },
                onSaved = {
                    localTick++
                    onRefreshSummary()
                },
                onExport = {
                    onRequestExport(dest.fileRel, File(dest.fileRel).name)
                },
                onRunPython = onRunPython,
                onStopPython = onStopPython,
            )

            is SandboxDestination.Repl -> SandboxReplView(
                sandbox = sandbox,
                dirRel = dest.dirRel,
                onBack = { destination = SandboxDestination.Browser(dest.dirRel) },
                onRunPython = onRunPython,
                onStopPython = onStopPython,
                onOpenSavedFile = { fileRel ->
                    localTick++
                    onRefreshSummary()
                    destination = SandboxDestination.Editor(fileRel, autoRun = false)
                },
            )
        }
    }
}

// ------------------------------------------------------------------- browser

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SandboxBrowserView(
    state: UiState,
    sandbox: FileSandbox,
    dirRel: String,
    refreshKey: Int,
    onToggleTools: (Boolean) -> Unit,
    onNavigateDir: (String) -> Unit,
    onOpenFile: (fileRel: String, autoRun: Boolean) -> Unit,
    onOpenRepl: () -> Unit,
    onRequestImport: () -> Unit,
    onRequestExport: (fileRel: String, suggestedName: String) -> Unit,
    onMutated: () -> Unit,
) {
    val palette = ObsidianTheme.palette
    val scope = rememberCoroutineScope()

    val entries by produceState(
        initialValue = emptyList<SandboxEntry>(),
        sandbox.root.absolutePath,
        dirRel,
        refreshKey,
    ) {
        value = withContext(Dispatchers.IO) {
            runCatching { sandbox.listEntries(dirRel) }.getOrDefault(emptyList())
        }
    }

    var showCreateFile by remember { mutableStateOf(false) }
    var showCreateFolder by remember { mutableStateOf(false) }
    var renamingEntry by remember { mutableStateOf<SandboxEntry?>(null) }
    var deletingEntry by remember { mutableStateOf<SandboxEntry?>(null) }
    var errorNotice by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Песочница чата",
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${state.activeSessionTitle} · ${formatSandboxCount(state.sandboxSummary)} · Python 3.12",
                    style = MonoSmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        // Quick toggle for agent tools so the user immediately sees whether the model has access.
        Row(
            Modifier
                .fillMaxWidth()
                .clip(PanelShape)
                .background(palette.card)
                .border(1.dp, palette.hairline, PanelShape)
                .toggleable(
                    value = state.settings.toolsEnabled,
                    role = Role.Switch,
                    onValueChange = onToggleTools,
                )
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StateDot(
                color = if (state.settings.toolsEnabled) palette.success else palette.textMuted,
                size = 6.dp,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (state.settings.toolsEnabled) {
                        "Доступ агента к песочнице включён"
                    } else {
                        "Инструменты агента выключены"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.textPrimary,
                )
            }
            Spacer(Modifier.width(8.dp))
            ObsidianSwitch(
                checked = state.settings.toolsEnabled,
                onCheckedChange = onToggleTools,
            )
        }

        Spacer(Modifier.height(12.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SandboxActionChip(
                label = "+ Файл",
                accent = true,
                onClick = { showCreateFile = true },
            )
            SandboxActionChip(
                label = "+ Папка",
                onClick = { showCreateFolder = true },
            )
            SandboxActionChip(
                label = "Импорт с телефона",
                onClick = onRequestImport,
            )
            SandboxActionChip(
                label = ">_ Python консоль",
                accent = true,
                onClick = onOpenRepl,
            )
        }

        errorNotice?.let { msg ->
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(palette.error.copy(alpha = 0.10f))
                    .border(1.dp, palette.error.copy(alpha = 0.32f), MaterialTheme.shapes.small)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.error,
                    modifier = Modifier.weight(1f),
                )
                ObsidianIconButton(
                    icon = Icons.Filled.Close,
                    contentDescription = "Закрыть",
                    onClick = { errorNotice = null },
                    container = palette.nested,
                    borderColor = palette.hairline,
                    size = 36.dp,
                    iconSize = 16.dp,
                    shape = CircleShape,
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        SandboxBreadcrumbs(
            dirRel = dirRel,
            onNavigate = onNavigateDir,
        )
        Spacer(Modifier.height(8.dp))
        Hairline()
        Spacer(Modifier.height(10.dp))

        if (entries.isEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(PanelShape)
                    .background(palette.card)
                    .border(1.dp, palette.hairline, PanelShape)
                    .padding(horizontal = 18.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = AppIcons.Sandbox,
                    contentDescription = null,
                    tint = palette.silverDim,
                    modifier = Modifier.size(30.dp),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (dirRel == "." || dirRel.isBlank()) {
                        "Песочница этого чата пока пуста"
                    } else {
                        "Папка пуста"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SandboxActionChip(
                        label = "Создать main.py",
                        accent = true,
                        onClick = {
                            scope.launch {
                                val rel = if (dirRel == "." || dirRel.isBlank()) {
                                    "main.py"
                                } else {
                                    "$dirRel/main.py"
                                }
                                val created = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val f = sandbox.resolveForWrite(rel)
                                        if (!f.exists()) {
                                            f.writeText(
                                                "import sys\nimport math\n\n" +
                                                    "print(f\"Python {sys.version.split()[0]}\")\n" +
                                                    "print(\"2^32 =\", 2 ** 32)\n",
                                                Charsets.UTF_8,
                                            )
                                        }
                                        sandbox.relative(f)
                                    }.getOrNull()
                                }
                                if (created != null) {
                                    onMutated()
                                    onOpenFile(created, false)
                                }
                            }
                        },
                    )
                    SandboxActionChip(
                        label = "Открыть консоль Python",
                        onClick = onOpenRepl,
                    )
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                for (entry in entries) {
                    SandboxEntryRow(
                        entry = entry,
                        onClick = {
                            if (entry.isDirectory) {
                                onNavigateDir(entry.relativePath)
                            } else {
                                onOpenFile(entry.relativePath, false)
                            }
                        },
                        onRun = if (!entry.isDirectory && entry.name.endsWith(".py", ignoreCase = true)) {
                            { onOpenFile(entry.relativePath, true) }
                        } else {
                            null
                        },
                        onRename = { renamingEntry = entry },
                        onExport = if (!entry.isDirectory) {
                            { onRequestExport(entry.relativePath, entry.name) }
                        } else {
                            null
                        },
                        onDelete = { deletingEntry = entry },
                    )
                }
            }
        }
    }

    if (showCreateFile) {
        CreateSandboxItemDialog(
            title = "Новый файл",
            label = "Имя файла (например script.py или data.json)",
            initial = "script.py",
            suggestions = listOf("main.py", "notes.md", "data.json", "query.sql"),
            onDismiss = { showCreateFile = false },
            onConfirm = { rawName ->
                showCreateFile = false
                scope.launch {
                    val rel = joinRel(dirRel, rawName)
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val file = sandbox.resolveForWrite(rel)
                            if (!file.exists()) {
                                file.writeText("", Charsets.UTF_8)
                            }
                            sandbox.relative(file)
                        }
                    }
                    res.onSuccess { createdRel ->
                        onMutated()
                        onOpenFile(createdRel, false)
                    }.onFailure {
                        errorNotice = it.message ?: "Не удалось создать файл"
                    }
                }
            },
        )
    }

    if (showCreateFolder) {
        CreateSandboxItemDialog(
            title = "Новая папка",
            label = "Имя папки",
            initial = "src",
            suggestions = listOf("src", "data", "output"),
            onDismiss = { showCreateFolder = false },
            onConfirm = { rawName ->
                showCreateFolder = false
                scope.launch {
                    val rel = joinRel(dirRel, rawName)
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val folder = sandbox.resolve(rel, allowRoot = false)
                            folder.mkdirs()
                            val canonical = folder.canonicalFile
                            require(
                                canonical.path.startsWith(sandbox.rootCanonical.path + File.separator),
                            ) { "Путь вне песочницы" }
                        }
                    }
                    res.onSuccess {
                        onMutated()
                    }.onFailure {
                        errorNotice = it.message ?: "Не удалось создать папку"
                    }
                }
            },
        )
    }

    renamingEntry?.let { target ->
        CreateSandboxItemDialog(
            title = "Переименовать / переместить",
            label = "Новый путь в песочнице",
            initial = target.relativePath,
            suggestions = emptyList(),
            onDismiss = { renamingEntry = null },
            onConfirm = { newRel ->
                renamingEntry = null
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val src = sandbox.resolve(target.relativePath, allowRoot = false)
                            var dst = sandbox.resolve(newRel, allowRoot = false)
                            dst.parentFile?.mkdirs()
                            dst = sandbox.resolve(newRel, allowRoot = false)
                            require(src.canonicalPath != dst.canonicalPath) { "Путь не изменился" }
                            val ok = src.renameTo(dst) ||
                                (src.copyRecursively(dst, overwrite = true) && src.deleteRecursively())
                            require(ok) { "Не удалось переименовать" }
                        }
                    }
                    res.onSuccess { onMutated() }
                        .onFailure { errorNotice = it.message ?: "Ошибка переименования" }
                }
            },
        )
    }

    deletingEntry?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingEntry = null },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = palette.card,
            title = {
                Text(
                    if (target.isDirectory) "Удалить папку?" else "Удалить файл?",
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Text(
                    text = if (target.isDirectory) {
                        "Папка «${target.relativePath}» и всё её содержимое будут удалены из песочницы чата."
                    } else {
                        "Файл «${target.relativePath}» будет удалён из песочницы чата."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                ObsidianDialogButton(
                    text = "Удалить",
                    onClick = {
                        val toDelete = target
                        deletingEntry = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    sandbox.resolve(toDelete.relativePath, allowRoot = false)
                                        .deleteRecursively()
                                }
                            }
                            onMutated()
                        }
                    },
                    destructive = true,
                )
            },
            dismissButton = {
                ObsidianDialogButton(
                    text = "Отмена",
                    onClick = { deletingEntry = null },
                )
            },
        )
    }
}

@Composable
private fun SandboxBreadcrumbs(
    dirRel: String,
    onNavigate: (String) -> Unit,
) {
    val palette = ObsidianTheme.palette
    val segments = remember(dirRel) {
        if (dirRel.isBlank() || dirRel == ".") {
            emptyList()
        } else {
            dirRel.split('/').filter { it.isNotBlank() && it != "." }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = 34.dp)
                .clip(PillShape)
                .background(if (segments.isEmpty()) palette.nested else palette.card)
                .border(1.dp, palette.hairline, PillShape)
                .pressable(hapticsEnabled = false, onClick = { onNavigate(".") })
                .padding(horizontal = 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "sandbox",
                style = MonoSmall,
                color = if (segments.isEmpty()) palette.silver else palette.textSecondary,
                fontWeight = if (segments.isEmpty()) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        var acc = ""
        for ((index, seg) in segments.withIndex()) {
            acc = if (acc.isEmpty()) seg else "$acc/$seg"
            val targetPath = acc
            val isLast = index == segments.lastIndex
            Text(
                text = " / ",
                style = MonoSmall,
                color = palette.textMuted,
            )
            Box(
                modifier = Modifier
                    .heightIn(min = 34.dp)
                    .clip(PillShape)
                    .background(if (isLast) palette.nested else palette.card)
                    .border(1.dp, palette.hairline, PillShape)
                    .pressable(hapticsEnabled = false, onClick = { onNavigate(targetPath) })
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = seg,
                    style = MonoSmall,
                    color = if (isLast) palette.silver else palette.textSecondary,
                    fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun SandboxEntryRow(
    entry: SandboxEntry,
    onClick: () -> Unit,
    onRun: (() -> Unit)?,
    onRename: () -> Unit,
    onExport: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val palette = ObsidianTheme.palette
    val isPy = !entry.isDirectory && entry.name.endsWith(".py", ignoreCase = true)
    val isCode = !entry.isDirectory && (
        isPy ||
            entry.name.endsWith(".json", ignoreCase = true) ||
            entry.name.endsWith(".sql", ignoreCase = true) ||
            entry.name.endsWith(".csv", ignoreCase = true) ||
            entry.name.endsWith(".html", ignoreCase = true) ||
            entry.name.endsWith(".xml", ignoreCase = true) ||
            entry.name.endsWith(".sh", ignoreCase = true)
        )
    val isImage = !entry.isDirectory && isImageFileName(entry.name)
    val icon = when {
        entry.isDirectory -> AppIcons.Folder
        isCode -> AppIcons.Code
        isImage -> AppIcons.Image
        else -> AppIcons.Document
    }

    val cardShape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(palette.card)
            .border(
                width = 1.dp,
                color = if (isPy) palette.silver.copy(alpha = 0.28f) else palette.hairline,
                shape = cardShape,
            )
            .pressable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(palette.nested)
                    .border(1.dp, palette.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (entry.isDirectory || isPy) palette.silver else palette.textSecondary,
                    modifier = Modifier.size(19.dp),
                )
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (entry.isDirectory) "${entry.name}/" else entry.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val stamp = remember(entry.updatedAt) {
                    if (entry.updatedAt > 0L) {
                        SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(entry.updatedAt))
                    } else {
                        ""
                    }
                }
                val meta = if (entry.isDirectory) {
                    "папка · ${entry.childCount} элем." + if (stamp.isNotEmpty()) " · $stamp" else ""
                } else {
                    formatSandboxBytes(entry.sizeBytes) + if (stamp.isNotEmpty()) " · $stamp" else ""
                }
                Text(
                    text = meta,
                    style = MonoSmall,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onRun != null) {
                Spacer(Modifier.width(8.dp))
                ObsidianIconButton(
                    icon = AppIcons.Play,
                    contentDescription = "Запустить Python",
                    onClick = onRun,
                    container = palette.silver.copy(alpha = 0.14f),
                    borderColor = palette.silver.copy(alpha = 0.42f),
                    tint = palette.silver,
                    size = 42.dp,
                    iconSize = 18.dp,
                    shape = CircleShape,
                    pressEffect = false,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onExport != null) {
                ObsidianIconButton(
                    icon = AppIcons.ArrowDown,
                    contentDescription = "Экспортировать на телефон",
                    onClick = onExport,
                    container = palette.nested,
                    borderColor = palette.hairline,
                    tint = palette.textSecondary,
                    size = 40.dp,
                    iconSize = 18.dp,
                    shape = CircleShape,
                    pressEffect = false,
                )
            }
            ObsidianIconButton(
                icon = Icons.Outlined.Create,
                contentDescription = "Переименовать",
                onClick = onRename,
                container = palette.nested,
                borderColor = palette.hairline,
                tint = palette.textSecondary,
                size = 40.dp,
                iconSize = 18.dp,
                shape = CircleShape,
                pressEffect = false,
            )
            ObsidianIconButton(
                icon = Icons.Outlined.Delete,
                contentDescription = "Удалить",
                onClick = onDelete,
                container = palette.nested,
                borderColor = palette.hairline,
                tint = palette.textMuted,
                size = 40.dp,
                iconSize = 18.dp,
                shape = CircleShape,
                pressEffect = false,
            )
        }
    }
}

// --------------------------------------------------------- editor & runner

@Composable
private fun SandboxEditorView(
    sandbox: FileSandbox,
    fileRel: String,
    autoRun: Boolean,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    onExport: () -> Unit,
    onRunPython: suspend (code: String, fileRel: String) -> PythonOutcome,
    onStopPython: () -> Unit,
) {
    val palette = ObsidianTheme.palette
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var loading by remember(fileRel) { mutableStateOf(true) }
    var isTextFile by remember(fileRel) { mutableStateOf(true) }
    var fileSize by remember(fileRel) { mutableStateOf(0L) }
    var savedText by remember(fileRel) { mutableStateOf("") }
    var draftText by remember(fileRel) { mutableStateOf("") }
    var wrapLines by remember { mutableStateOf(true) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    var runningPython by remember { mutableStateOf(false) }
    var lastOutcome by remember { mutableStateOf<PythonOutcome?>(null) }
    var showConsole by remember { mutableStateOf(false) }

    val isPythonFile = fileRel.endsWith(".py", ignoreCase = true)
    val isSqliteFile = fileRel.endsWith(".db", ignoreCase = true) ||
        fileRel.endsWith(".sqlite", ignoreCase = true) ||
        fileRel.endsWith(".sqlite3", ignoreCase = true)
    val isImageFile = isImageFileName(fileRel)
    val dirty = isTextFile && draftText != savedText

    suspend fun saveNow(): Boolean {
        if (!isTextFile) return true
        return withContext(Dispatchers.IO) {
            runCatching {
                val target = sandbox.resolveForWrite(fileRel)
                val bytes = draftText.toByteArray(Charsets.UTF_8)
                require(bytes.size <= MAX_EDIT_BYTES) { "Размер превышает 256 КБ" }
                target.writeBytes(bytes)
                fileSize = bytes.size.toLong()
                true
            }.onFailure {
                statusBanner = it.message ?: "Ошибка сохранения"
            }.getOrDefault(false)
        }.also { ok ->
            if (ok) {
                savedText = draftText
                statusBanner = "Сохранено (${formatSandboxBytes(fileSize)})"
                onSaved()
            }
        }
    }

    suspend fun executePythonFile() {
        if (runningPython) return
        if (dirty && !saveNow()) return
        runningPython = true
        showConsole = true
        val res = onRunPython("", fileRel)
        lastOutcome = res
        runningPython = false
        onSaved()
    }

    LaunchedEffect(fileRel, sandbox.root.absolutePath) {
        loading = true
        withContext(Dispatchers.IO) {
            val file = runCatching { sandbox.resolve(fileRel) }.getOrNull()
            if (file == null || !file.exists() || !file.isFile) {
                isTextFile = true
                fileSize = 0L
                savedText = ""
                draftText = ""
            } else {
                fileSize = file.length()
                val textOk = !isImageFile && fileSize <= MAX_EDIT_BYTES && FileSandbox.isLikelyText(file)
                isTextFile = textOk
                if (textOk) {
                    val content = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
                    savedText = content
                    draftText = content
                }
            }
        }
        loading = false
        if (autoRun && isPythonFile) {
            executePythonFile()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 18.dp),
    ) {
        // Editor Header
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SandboxActionChip(
                label = "← Файлы",
                onClick = onBack,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = fileRel,
                        style = MonoBody,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (dirty) {
                        Spacer(Modifier.width(6.dp))
                        StateDot(color = palette.warning, size = 6.dp)
                    }
                }
                Text(
                    text = buildString {
                        append(formatSandboxBytes(fileSize))
                        if (isTextFile) {
                            val lines = if (draftText.isEmpty()) 1 else draftText.count { it == '\n' } + 1
                            append(" · ").append(lines).append(" стр.")
                        }
                        if (dirty) append(" · не сохранено")
                    },
                    style = MonoSmall,
                    color = palette.textMuted,
                )
            }
            if (isPythonFile) {
                Spacer(Modifier.width(6.dp))
                SandboxActionChip(
                    label = if (runningPython) "■ Стоп" else "▶ Запустить",
                    accent = true,
                    onClick = {
                        if (runningPython) {
                            onStopPython()
                        } else {
                            scope.launch { executePythonFile() }
                        }
                    },
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isTextFile) {
                SandboxActionChip(
                    label = if (dirty) "Сохранить *" else "Сохранено",
                    accent = dirty,
                    onClick = { scope.launch { saveNow() } },
                )
                SandboxActionChip(
                    label = if (wrapLines) "Перенос: Вкл" else "Перенос: Выкл",
                    onClick = { wrapLines = !wrapLines },
                )
                SandboxActionChip(
                    label = "Копировать",
                    onClick = {
                        clipboard.setText(AnnotatedString(draftText))
                        statusBanner = "Скопировано в буфер"
                    },
                )
            }
            SandboxActionChip(
                label = "Экспорт",
                onClick = onExport,
            )
        }

        statusBanner?.let { banner ->
            Spacer(Modifier.height(6.dp))
            Text(
                text = banner,
                style = MonoSmall,
                color = palette.silver,
            )
        }

        Spacer(Modifier.height(10.dp))

        // Main editor or binary preview area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(PanelShape)
                .background(palette.codeBackground)
                .border(1.dp, palette.codeBorder, PanelShape),
        ) {
            when {
                loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Загрузка файла…", style = MonoSmall, color = palette.textMuted)
                    }
                }
                isImageFile -> {
                    val bitmap by produceState<ImageBitmap?>(initialValue = null, fileRel) {
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                val f = sandbox.resolve(fileRel)
                                decodeSampledBitmap(f.absolutePath)
                            }.getOrNull()
                        }
                    }
                    Box(
                        Modifier.fillMaxSize().padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val bmp = bitmap
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = fileRel,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit,
                            )
                        } else {
                            Text(
                                "Не удалось декодировать изображение ($fileRel)",
                                style = MonoSmall,
                                color = palette.textMuted,
                            )
                        }
                    }
                }
                !isTextFile -> {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = AppIcons.Document,
                            contentDescription = null,
                            tint = palette.silverDim,
                            modifier = Modifier.size(32.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Бинарный или крупный файл (${formatSandboxBytes(fileSize)})",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.textPrimary,
                        )
                        if (isSqliteFile) {
                            Spacer(Modifier.height(14.dp))
                            SandboxActionChip(
                                label = "▶ Показать таблицы SQLite (Python)",
                                accent = true,
                                onClick = {
                                    scope.launch {
                                        runningPython = true
                                        showConsole = true
                                        val py = """
                                            import sqlite3
                                            conn = sqlite3.connect(${org.json.JSONObject.quote(fileRel)})
                                            cur = conn.cursor()
                                            tables = cur.execute("SELECT name, sql FROM sqlite_master WHERE type='table'").fetchall()
                                            print(f"Таблиц в базе: {len(tables)}")
                                            for name, sql in tables:
                                                cnt = cur.execute(f'SELECT COUNT(*) FROM "{name}"').fetchone()[0]
                                                print(f"\n--- {name} ({cnt} записей) ---")
                                                print(sql)
                                            conn.close()
                                        """.trimIndent()
                                        lastOutcome = onRunPython(py, "")
                                        runningPython = false
                                    }
                                },
                            )
                        }
                    }
                }
                else -> {
                    val vScroll = rememberScrollState()
                    val hScroll = rememberScrollState()
                    val lineCount = remember(draftText) {
                        (draftText.count { it == '\n' } + 1).coerceAtLeast(1)
                    }
                    val gutterText = remember(lineCount) {
                        (1..lineCount).joinToString("\n")
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(vScroll)
                            .padding(vertical = 12.dp),
                    ) {
                        // Line-number gutter
                        Text(
                            text = gutterText,
                            style = MonoBody.copy(
                                color = palette.textMuted.copy(alpha = 0.65f),
                                lineHeight = 20.sp,
                            ),
                            modifier = Modifier
                                .padding(start = 10.dp, end = 10.dp),
                        )
                        Box(
                            Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(palette.hairline),
                        )
                        val editorModifier = if (wrapLines) {
                            Modifier
                                .weight(1f)
                                .padding(horizontal = 12.dp)
                        } else {
                            Modifier
                                .weight(1f)
                                .horizontalScroll(hScroll)
                                .padding(horizontal = 12.dp)
                        }
                        BasicTextField(
                            value = draftText,
                            onValueChange = { draftText = it },
                            textStyle = MonoBody.copy(
                                color = palette.codeText,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 20.sp,
                            ),
                            cursorBrush = SolidColor(palette.silver),
                            modifier = editorModifier.fillMaxWidth(),
                            decorationBox = { innerTextField ->
                                Box(Modifier.fillMaxWidth()) {
                                    if (draftText.isEmpty()) {
                                        Text(
                                            text = if (isPythonFile) {
                                                "# Введите код на Python 3.12…"
                                            } else {
                                                "Пустой файл — введите текст…"
                                            },
                                            style = MonoBody.copy(
                                                color = palette.textMuted,
                                                lineHeight = 20.sp,
                                            ),
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                        )
                    }
                }
            }
        }

        // Python execution output console panel
        AnimatedVisibility(
            visible = showConsole || runningPython || lastOutcome != null,
            enter = disclosureEnter(),
            exit = disclosureExit(),
        ) {
            PythonOutputPanel(
                running = runningPython,
                outcome = lastOutcome,
                onCopy = {
                    lastOutcome?.output?.let { clipboard.setText(AnnotatedString(it)) }
                },
                onClose = {
                    showConsole = false
                    lastOutcome = null
                },
            )
        }
    }
}

@Composable
private fun PythonOutputPanel(
    running: Boolean,
    outcome: PythonOutcome?,
    onCopy: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = ObsidianTheme.palette
    Column(
        modifier = Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .clip(PanelShape)
            .background(palette.card)
            .border(
                1.dp,
                when {
                    running -> palette.silver.copy(alpha = 0.4f)
                    outcome?.ok == false -> palette.error.copy(alpha = 0.45f)
                    else -> palette.hairline
                },
                PanelShape,
            )
            .padding(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StateDot(
                color = when {
                    running -> palette.silver
                    outcome?.ok == true -> palette.success
                    else -> palette.error
                },
                size = 6.dp,
                pulse = running,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = when {
                    running -> "ВЫПОЛНЯЕТСЯ PYTHON 3.12…"
                    outcome?.ok == true -> "ВЫВОД PYTHON · ${outcome.durationMs} МС"
                    else -> "ОШИБКА PYTHON · ${outcome?.durationMs ?: 0} МС"
                },
                style = EyebrowStyle,
                color = when {
                    running -> palette.silver
                    outcome?.ok == true -> palette.textSecondary
                    else -> palette.error
                },
                modifier = Modifier.weight(1f),
            )
            if (!running && outcome != null && outcome.output.isNotEmpty()) {
                SandboxActionChip(
                    label = "Копировать",
                    onClick = onCopy,
                )
                Spacer(Modifier.width(6.dp))
            }
            ObsidianIconButton(
                icon = Icons.Filled.Close,
                contentDescription = "Скрыть консоль",
                onClick = onClose,
                container = palette.nested,
                borderColor = palette.hairline,
                size = 36.dp,
                iconSize = 16.dp,
                shape = CircleShape,
            )
        }
        if (running) {
            Spacer(Modifier.height(8.dp))
            ObsidianProgressLine(
                progress = null,
                modifier = Modifier.fillMaxWidth().height(2.dp),
                trackColor = palette.elevated,
                accent = palette.silver,
            )
        } else if (outcome != null) {
            Spacer(Modifier.height(8.dp))
            val outScroll = rememberScrollState()
            SelectionContainer {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp, max = 180.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(palette.codeBackground)
                        .border(1.dp, palette.codeBorder, MaterialTheme.shapes.small)
                        .verticalScroll(outScroll)
                        .padding(10.dp),
                ) {
                    Text(
                        text = outcome.output.ifBlank { "(нет вывода)" },
                        style = MonoSmall.copy(
                            color = if (outcome.ok) palette.codeText else palette.error,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 17.sp,
                        ),
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------ Python REPL view

private data class ReplEntry(
    val code: String,
    val outcome: PythonOutcome,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SandboxReplView(
    sandbox: FileSandbox,
    dirRel: String,
    onBack: () -> Unit,
    onRunPython: suspend (code: String, fileRel: String) -> PythonOutcome,
    onStopPython: () -> Unit,
    onOpenSavedFile: (String) -> Unit,
) {
    val palette = ObsidianTheme.palette
    val scope = rememberCoroutineScope()
    var codeInput by remember {
        mutableStateOf("import os, sys\nprint('Python', sys.version.split()[0])\nsorted(os.listdir('.'))")
    }
    var running by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(listOf<ReplEntry>()) }
    var showSaveDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SandboxActionChip(
                label = "← К файлам",
                onClick = onBack,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Консоль Python 3.12",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                )
            }
            if (codeInput.isNotBlank()) {
                SandboxActionChip(
                    label = "В файл .py",
                    onClick = { showSaveDialog = true },
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SandboxActionChip(
                label = "Файлы песочницы",
                onClick = {
                    codeInput = "import os\nfor root, dirs, files in os.walk('.'):\n    print(root, dirs, files)"
                },
            )
            SandboxActionChip(
                label = "SQLite демо",
                onClick = {
                    codeInput = "import sqlite3\nconn = sqlite3.connect('app.db')\n" +
                        "conn.execute('CREATE TABLE IF NOT EXISTS items(id INTEGER PRIMARY KEY, name TEXT)')\n" +
                        "conn.execute('INSERT INTO items(name) VALUES (?)', ('test',))\n" +
                        "conn.commit()\nprint(conn.execute('SELECT * FROM items').fetchall())\nconn.close()"
                },
            )
            SandboxActionChip(
                label = "Математика / Статистика",
                onClick = {
                    codeInput = "import math, statistics\ndata = [2, 4, 4, 4, 5, 5, 7, 9]\n" +
                        "print('mean =', statistics.mean(data), 'stdev =', statistics.pstdev(data))"
                },
            )
        }

        Spacer(Modifier.height(10.dp))
        // Code input box
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 110.dp, max = 180.dp)
                .clip(PanelShape)
                .background(palette.codeBackground)
                .border(1.dp, palette.codeBorder, PanelShape)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            BasicTextField(
                value = codeInput,
                onValueChange = { codeInput = it },
                textStyle = MonoBody.copy(
                    color = palette.codeText,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 19.sp,
                ),
                cursorBrush = SolidColor(palette.silver),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth()) {
                        if (codeInput.isEmpty()) {
                            Text(
                                "Введите код или выражение Python 3.12…",
                                style = MonoBody.copy(color = palette.textMuted),
                            )
                        }
                        inner()
                    }
                },
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ObsidianButton(
                text = if (running) "Остановить" else "▶ Выполнить в песочнице",
                onClick = {
                    if (running) {
                        onStopPython()
                    } else if (codeInput.isNotBlank()) {
                        val snippet = codeInput
                        scope.launch {
                            running = true
                            val res = onRunPython(snippet, "")
                            history = listOf(ReplEntry(snippet, res)) + history
                            running = false
                        }
                    }
                },
                style = ObsidianButtonStyle.Primary,
                modifier = Modifier.weight(1f),
            )
            if (history.isNotEmpty()) {
                SandboxActionChip(
                    label = "Очистить лог",
                    onClick = { history = emptyList() },
                )
            }
        }

        if (running) {
            Spacer(Modifier.height(8.dp))
            ObsidianProgressLine(
                progress = null,
                modifier = Modifier.fillMaxWidth().height(2.dp),
                trackColor = palette.elevated,
                accent = palette.silver,
            )
        }

        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (item in history) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(palette.card)
                        .border(
                            1.dp,
                            if (item.outcome.ok) palette.hairline else palette.error.copy(alpha = 0.4f),
                            MaterialTheme.shapes.small,
                        )
                        .padding(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StateDot(
                            color = if (item.outcome.ok) palette.success else palette.error,
                            size = 5.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (item.outcome.ok) {
                                "OK · ${item.outcome.durationMs} мс"
                            } else {
                                "ОШИБКА · ${item.outcome.durationMs} мс"
                            },
                            style = MonoSmall,
                            color = if (item.outcome.ok) palette.textMuted else palette.error,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = ">>> " + item.code.lines().joinToString("\n... "),
                        style = MonoSmall.copy(color = palette.textSecondary),
                    )
                    Spacer(Modifier.height(6.dp))
                    SelectionContainer {
                        Text(
                            text = item.outcome.output.ifBlank { "(нет вывода)" },
                            style = MonoSmall.copy(
                                color = if (item.outcome.ok) palette.codeText else palette.error,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        CreateSandboxItemDialog(
            title = "Сохранить код в файл",
            label = "Имя .py файла",
            initial = "script.py",
            suggestions = listOf("script.py", "main.py", "analysis.py"),
            onDismiss = { showSaveDialog = false },
            onConfirm = { name ->
                showSaveDialog = false
                scope.launch {
                    val rel = joinRel(dirRel, if (name.endsWith(".py")) name else "$name.py")
                    val savedRel = withContext(Dispatchers.IO) {
                        runCatching {
                            val f = sandbox.resolveForWrite(rel)
                            f.writeText(codeInput, Charsets.UTF_8)
                            sandbox.relative(f)
                        }.getOrNull()
                    }
                    if (savedRel != null) {
                        onOpenSavedFile(savedRel)
                    }
                }
            },
        )
    }
}

// ------------------------------------------------------------------- helpers

@Composable
private fun SandboxActionChip(
    label: String,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = ObsidianTheme.palette
    Row(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(PillShape)
            .background(if (accent) palette.silver.copy(alpha = 0.14f) else palette.card)
            .border(
                1.dp,
                if (accent) palette.silver.copy(alpha = 0.45f) else palette.hairlineStrong,
                PillShape,
            )
            .pressable(hapticsEnabled = false, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (accent) palette.silver else palette.textPrimary,
            fontWeight = if (accent) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateSandboxItemDialog(
    title: String,
    label: String,
    initial: String,
    suggestions: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val palette = ObsidianTheme.palette
    var text by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = palette.card,
        title = {
            Text(title, style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text(label) },
                    shape = MaterialTheme.shapes.small,
                )
                if (suggestions.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (s in suggestions) {
                            ObsidianChip(
                                text = s,
                                selected = text == s,
                                onClick = { text = s },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            ObsidianDialogButton(
                text = "Готово",
                onClick = { onConfirm(text.trim()) },
                enabled = text.isNotBlank(),
                accent = true,
            )
        },
        dismissButton = {
            ObsidianDialogButton(
                text = "Отмена",
                onClick = onDismiss,
            )
        },
    )
}

private fun joinRel(dirRel: String, name: String): String {
    val cleanName = name.trim().removePrefix("/")
    return if (dirRel.isBlank() || dirRel == ".") {
        cleanName
    } else {
        "${dirRel.trimEnd('/')}/$cleanName"
    }
}

internal fun formatSandboxCount(summary: SandboxSummary): String {
    if (summary.fileCount <= 0) return "песочница пуста"
    val count = summary.fileCount
    val word = when {
        count % 100 in 11..14 -> "файлов"
        count % 10 == 1 -> "файл"
        count % 10 in 2..4 -> "файла"
        else -> "файлов"
    }
    return "$count $word · ${formatSandboxBytes(summary.totalBytes)}"
}

internal fun formatSandboxBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes Б"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.ROOT, "%.1f КБ", kb)
    val mb = kb / 1024.0
    return String.format(Locale.ROOT, "%.2f МБ", mb)
}

private fun isImageFileName(name: String): Boolean {
    val lower = name.lowercase(Locale.ROOT)
    return lower.endsWith(".png") ||
        lower.endsWith(".jpg") ||
        lower.endsWith(".jpeg") ||
        lower.endsWith(".webp") ||
        lower.endsWith(".bmp") ||
        lower.endsWith(".gif")
}
