package ru.avvomika.ts4.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.avvomika.ts4.core.model.PackageExporter
import ru.avvomika.ts4.core.model.ProjectSummary
import java.text.SimpleDateFormat
import java.util.Date

private enum class LibSort(val title: String) { DATE("По дате"), NAME("По названию"), PROGRESS("По готовности"), STATUS("По статусу") }
private enum class LibView(val title: String) { ACTIVE("Активные"), FAVORITES("Избранное"), ARCHIVE("Архив") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(app: AppState) {
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(LibSort.DATE) }
    var view by remember { mutableStateOf(LibView.ACTIVE) }
    var folder by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<ProjectSummary?>(null) }
    var deleting by remember { mutableStateOf<ProjectSummary?>(null) }
    var selectMode by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    var showCompare by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val folders = app.library.map { it.folder }.filter { it.isNotBlank() }.distinct().sorted()
    val list = app.library.filter { s ->
        when (view) { LibView.ACTIVE -> !s.archived; LibView.FAVORITES -> s.favorite && !s.archived; LibView.ARCHIVE -> s.archived } &&
            (folder == null || s.folder == folder) &&
            (query.isBlank() || s.name.contains(query, true) || s.author.contains(query, true))
    }.let { l -> when (sort) {
        LibSort.DATE -> l.sortedByDescending { it.updatedAt }
        LibSort.NAME -> l.sortedBy { it.name.lowercase() }
        LibSort.PROGRESS -> l.sortedByDescending { it.stats.percent }
        LibSort.STATUS -> l.sortedBy { it.status.ordinal }
    } }

    Scaffold(
        topBar = {
            // buttons at the left edge, the app name at the right edge
            TopAppBar(
                title = {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TipIconButton("Словари и память переводов", onClick = { app.screen = Screen.DICTIONARIES }) { Icon(Icons.Outlined.MenuBook, "Словари и память переводов") }
                        TipIconButton("Сравнить версии мода", onClick = { showCompare = true }) { Icon(Icons.Outlined.CompareArrows, "Сравнить версии мода") }
                        TipIconButton("Импорт архива проектов (.avvproj)", onClick = { scope.launch {
                            val f = app.platform.pickFiles(FileKind.ARCHIVE, false).firstOrNull() ?: return@launch
                            app.work("Импорт архива…", { f.open().use { app.store.importArchive(it) { l -> app.importTm(l) } } }) { r -> app.toast("Импортировано проектов: ${r.projects}, записей памяти: ${r.tmEntries}"); app.refreshLibrary() }
                        } }) { Icon(Icons.Outlined.Unarchive, "Импорт архива проектов") }
                        TipIconButton("Настройки", onClick = { app.screen = Screen.SETTINGS }) { Icon(Icons.Outlined.Settings, "Настройки") }
                        Spacer(Modifier.width(8.dp))
                        FeedbackButton(app, withText = true)
                        Spacer(Modifier.weight(1f).widthIn(min = 16.dp))
                        AppLogo(app.platform.appIcon, 36.dp); Spacer(Modifier.width(10.dp))
                        Text(APP_NAME, Modifier.padding(end = 12.dp), maxLines = 1)
                    }
                },
            )
        },
        floatingActionButton = {
            Tip("Выбрать один или несколько модов (.package, .zip) и начать перевод") {
                ExtendedFloatingActionButton(onClick = { scope.launch {
                    val files = app.platform.pickFiles(FileKind.MODS, true)
                    app.createProject(files)
                } }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Новый перевод") })
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.weight(1f), placeholder = { Text("Поиск по названию или автору") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
                Dropdown("", LibSort.values().toList(), sort, { it.title }, { sort = it })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                for (v in LibView.values()) FilterChip(view == v, { view = v }, { Text(v.title) })
                if (folders.isNotEmpty()) Dropdown("Папка", listOf<String?>(null) + folders, folder, { it ?: "все" }, { folder = it })
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { selectMode = !selectMode; selected.clear() }) { Text(if (selectMode) "Отмена выбора" else "Выбрать несколько") }
                if (selectMode && selected.size >= 1) {
                    Button(onClick = { scope.launch { mergeExport(app, selected.toList()) } }) { Text("Объединённый .package (${selected.size})") }
                    OutlinedButton(onClick = { scope.launch {
                        app.platform.saveFile("Avvomika_projects.avvproj", "application/zip") { out -> app.store.exportArchive(out, selected.toList(), includeOriginals = true, includeTm = true) }?.let { app.toast("Архив сохранён: $it") }
                    } }) { Text("Архив для переноса") }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (list.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        AppLogo(app.platform.appIcon, 112.dp)
                        Spacer(Modifier.height(16.dp))
                        Text(if (app.library.isEmpty()) "Нажмите «Новый перевод» и выберите .package или .zip мода" else "Ничего не найдено", style = MaterialTheme.typography.titleMedium)
                    }
                }
            } else LazyVerticalGrid(GridCells.Adaptive(330.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 96.dp)) {
                items(list, key = { it.id }) { s ->
                    ProjectCard(s, selectMode, s.id in selected,
                        onOpen = { if (selectMode) { if (s.id in selected) selected.remove(s.id) else selected.add(s.id) } else app.openProject(s.id) },
                        onFavorite = { app.saveProjectMeta(s.id) { it.favorite = !it.favorite } },
                        onArchive = { app.saveProjectMeta(s.id) { it.archived = !it.archived } },
                        onEdit = { editing = s }, onDelete = { deleting = s })
                }
            }
        }
    }
    editing?.let { s -> ProjectInfoDialog(s, folders, { editing = null }) { name, author, ver, fld -> app.saveProjectMeta(s.id) { it.name = name; it.author = author; it.modVersion = ver; it.folder = fld }; editing = null } }
    deleting?.let { s ->
        AlertDialog({ deleting = null }, confirmButton = { TextButton({ app.deleteProject(s.id); deleting = null }) { Text("Удалить") } }, dismissButton = { TextButton({ deleting = null }) { Text("Отмена") } },
            title = { Text("Удалить проект «${s.name}»?") }, text = { Text("Будут удалены перевод проекта, его резервные копии и сохранённые копии оригиналов. Файлы мода на диске не затрагиваются. Память переводов сохранится.") })
    }
    if (showCompare) CompareVersionsDialog(app) { showCompare = false }
}

private suspend fun mergeExport(app: AppState, ids: List<String>) {
    val projects = ids.map { app.store.load(it) }
    val blocked = projects.filter { ru.avvomika.ts4.core.validate.ProjectValidator.run(it).errors > 0 }
    if (blocked.isNotEmpty()) { app.toast("Есть критические ошибки в: ${blocked.joinToString { it.name }}. Исправьте их перед экспортом.", true); return }
    val name = "!Merged_Avvomika_${ru.avvomika.ts4.core.stbl.Languages.byCode(projects.first().targetLanguage)?.iso?.uppercase() ?: "RU"}.package"
    var res: ru.avvomika.ts4.core.model.ExportResult? = null
    val loc = app.platform.saveFile(name, "application/octet-stream") { out -> res = PackageExporter.writeMerged(projects, out) } ?: return
    val r = res!!
    app.toast("Сохранено: $loc — таблиц ${r.tables}, строк ${r.strings}" + if (r.verification.isEmpty()) ". Проверка пройдена." else ". ПРОВЕРКА: ${r.verification.joinToString()}", r.verification.isNotEmpty())
    r.conflicts.take(3).forEach { app.toast(it.message) }
}

@Composable
private fun ProjectCard(s: ProjectSummary, selectMode: Boolean, isSelected: Boolean, onOpen: () -> Unit, onFavorite: () -> Unit, onArchive: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    ElevatedCard(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectMode) Checkbox(isSelected, { onOpen() })
                Column(Modifier.weight(1f)) {
                    Text(s.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val meta = listOfNotNull(s.author.ifBlank { null }, s.modVersion.ifBlank { null }?.let { "v$it" }).joinToString(" · ")
                    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TipIconButton(if (s.favorite) "Убрать из избранного" else "Добавить в избранное", onClick = onFavorite) { Icon(if (s.favorite) Icons.Filled.Star else Icons.Outlined.StarBorder, "Избранное", tint = if (s.favorite) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant) }
                Box {
                    TipIconButton("Действия с проектом", onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Действия с проектом") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Свойства") }, { menu = false; onEdit() }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                        DropdownMenuItem({ Text(if (s.archived) "Вернуть из архива" else "В архив") }, { menu = false; onArchive() }, leadingIcon = { Icon(Icons.Outlined.Archive, null) })
                        DropdownMenuItem({ Text("Удалить") }, { menu = false; onDelete() }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(progress = { s.stats.percent / 100f }, Modifier.fillMaxWidth().height(6.dp))
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${s.stats.percent}%", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("${s.stats.translated} из ${s.stats.strings} строк", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.weight(1f))
                Pill(projectStatusTitle(s.status), projectStatusColor(s.status))
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Файлов: ${s.stats.files}", style = MaterialTheme.typography.bodySmall)
                Text("Проверено: ${s.stats.approved}", style = MaterialTheme.typography.bodySmall)
                if (s.stats.errors > 0) Text("Ошибок: ${s.stats.errors}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.weight(1f))
                Text(SimpleDateFormat("dd.MM.yyyy HH:mm").format(Date(s.updatedAt)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun ProjectInfoDialog(s: ProjectSummary, folders: List<String>, onDismiss: () -> Unit, onSave: (String, String, String, String) -> Unit) {
    var name by remember { mutableStateOf(s.name) }
    var author by remember { mutableStateOf(s.author) }
    var ver by remember { mutableStateOf(s.modVersion) }
    var folder by remember { mutableStateOf(s.folder) }
    AlertDialog(onDismiss, confirmButton = { Button({ onSave(name.trim().ifEmpty { s.name }, author.trim(), ver.trim(), folder.trim()) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onDismiss) { Text("Отмена") } }, title = { Text("Свойства проекта") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Название мода") }, singleLine = true)
            OutlinedTextField(author, { author = it }, label = { Text("Автор мода") }, singleLine = true)
            OutlinedTextField(ver, { ver = it }, label = { Text("Версия мода") }, singleLine = true)
            OutlinedTextField(folder, { folder = it }, label = { Text("Папка (группа проектов)") }, singleLine = true, supportingText = { if (folders.isNotEmpty()) Text("Есть: " + folders.joinToString()) })
        } })
}
