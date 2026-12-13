package ru.avvomika.ts4.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.avvomika.ts4.ui.BigDialog
import ru.avvomika.ts4.ui.Tip
import ru.avvomika.ts4.ui.TipIconButton
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.swing.filechooser.FileSystemView

/**
 * The app's own open/save window, drawn in the app's theme instead of the system dialog.
 * Places on the left: Home, Downloads, Desktop, Libraries, This PC (and the Sims 4 Mods folder when it exists).
 */
class FilePicker {
    enum class Mode { OPEN, SAVE }

    class Request(
        val mode: Mode, val title: String, val extensions: List<String>, val filterName: String,
        val multiple: Boolean, val suggestedName: String, val startDir: File?,
    ) { val result = CompletableDeferred<List<File>>() }

    var request by mutableStateOf<Request?>(null)
        private set
    /** The folder the last file was chosen in; the next window opens there. */
    var lastDir: File? = null

    suspend fun open(extensions: List<String>, filterName: String, multiple: Boolean): List<File> =
        ask(Request(Mode.OPEN, if (multiple) "Выберите файлы" else "Выберите файл", extensions, filterName, multiple, "", lastDir))

    suspend fun save(suggestedName: String): File? =
        ask(Request(Mode.SAVE, "Сохранить как", emptyList(), "", false, suggestedName, lastDir)).firstOrNull()

    private suspend fun ask(r: Request): List<File> {
        request?.result?.complete(emptyList())
        request = r
        try {
            val files = r.result.await()
            files.firstOrNull()?.parentFile?.let { lastDir = it }
            return files
        } finally { if (request === r) request = null }
    }

    @Composable
    fun Render() { request?.let { r -> key(r) { PickerDialog(r) } } }
}

// ---------------------------------------------------------------- places and folders

private val isWindows = System.getProperty("os.name").startsWith("Windows")
private val home = File(System.getProperty("user.home"))

/** Windows' own record of where the user's folders are (they can be moved, e.g. to drive D:). */
private val shellFolders: Map<String, File> by lazy {
    if (!isWindows) return@lazy emptyMap()
    runCatching {
        val p = ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\Shell Folders")
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader(charset("cp866")).readText()
        p.waitFor(5, TimeUnit.SECONDS)
        out.lines().mapNotNull { l -> Regex("^\\s+(.+?)\\s+REG_\\w+\\s+(.+)$").find(l)?.let { it.groupValues[1].trim() to File(it.groupValues[2].trim()) } }.toMap()
    }.getOrDefault(emptyMap())
}

private fun known(key: String, fallback: String) = shellFolders[key]?.takeIf { it.isDirectory } ?: File(home, fallback)

private val downloadsDir get() = known("{374DE290-123F-4565-9164-39C4925E467B}", "Downloads")
private val desktopDir get() = known("Desktop", "Desktop")
private val documentsDir get() = known("Personal", "Documents")

private sealed interface Location {
    data class Dir(val file: File) : Location
    data object Libraries : Location
    data object Computer : Location
}

private class Place(val title: String, val icon: ImageVector, val location: Location)

private fun places(): List<Place> = buildList {
    add(Place("Главная", Icons.Outlined.Home, Location.Dir(home)))
    add(Place("Загрузки", Icons.Outlined.Download, Location.Dir(downloadsDir)))
    add(Place("Рабочий стол", Icons.Outlined.DesktopWindows, Location.Dir(desktopDir)))
    add(Place("Библиотеки", Icons.Outlined.LibraryBooks, Location.Libraries))
    add(Place("Этот компьютер", Icons.Outlined.Computer, Location.Computer))
    val mods = File(documentsDir, "Electronic Arts/The Sims 4/Mods")
    if (mods.isDirectory) add(Place("Моды The Sims 4", Icons.Outlined.Extension, Location.Dir(mods)))
}

private class Item(val name: String, val file: File, val isDir: Boolean, val size: Long, val modified: Long, val icon: ImageVector? = null)

private fun libraries() = listOf(
    Item("Документы", documentsDir, true, 0, 0, Icons.Outlined.Description),
    Item("Изображения", known("My Pictures", "Pictures"), true, 0, 0, Icons.Outlined.Image),
    Item("Музыка", known("My Music", "Music"), true, 0, 0, Icons.Outlined.MusicNote),
    Item("Видео", known("My Video", "Videos"), true, 0, 0, Icons.Outlined.Movie),
).filter { it.file.isDirectory }

private fun drives(): List<Item> = File.listRoots().map { r ->
    val label = if (isWindows) runCatching { FileSystemView.getFileSystemView().getSystemDisplayName(r) }.getOrNull()?.ifBlank { null } else null
    Item(label ?: r.path, r, true, 0, 0, Icons.Outlined.Storage)
}

private fun list(dir: File): List<Item>? = dir.listFiles()?.filter { !it.isHidden && !it.name.startsWith("$") }
    ?.map { Item(it.name, it, it.isDirectory, if (it.isFile) it.length() else 0, it.lastModified()) }

private fun titleOf(l: Location) = when (l) {
    is Location.Dir -> l.file.absolutePath
    Location.Libraries -> "Библиотеки"
    Location.Computer -> "Этот компьютер"
}

private fun parentOf(l: Location): Location? = when (l) {
    is Location.Dir -> l.file.absoluteFile.parentFile?.let { Location.Dir(it) } ?: Location.Computer
    else -> null
}

private fun sizeText(b: Long) = when {
    b < 1024 -> "$b Б"
    b < 1024 * 1024 -> "${(b + 1023) / 1024} КБ"
    b < 1024L * 1024 * 1024 -> String.format("%.1f МБ", b / 1048576.0)
    else -> String.format("%.1f ГБ", b / 1073741824.0)
}
private val dateFmt = SimpleDateFormat("dd.MM.yyyy HH:mm")

private enum class SortBy { NAME, DATE, SIZE }

// ---------------------------------------------------------------- the window

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun FilePicker.PickerDialog(r: FilePicker.Request) {
    val save = r.mode == FilePicker.Mode.SAVE
    val allPlaces = remember { places() }
    var location by remember { mutableStateOf<Location>(r.startDir?.takeIf { it.isDirectory }?.let { Location.Dir(it) } ?: Location.Dir(if (save) documentsDir else downloadsDir)) }
    val history = remember { mutableStateListOf<Location>() }
    var items by remember { mutableStateOf<List<Item>?>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var onlyMatching by remember { mutableStateOf(r.extensions.isNotEmpty()) }
    var sortBy by remember { mutableStateOf(SortBy.NAME) }
    var sortDesc by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<File>() }
    var anchor by remember { mutableStateOf<Int?>(null) }
    var fileName by remember { mutableStateOf(r.suggestedName) }
    var pathText by remember(location) { mutableStateOf(titleOf(location)) }
    var confirmReplace by remember { mutableStateOf<File?>(null) }
    var newFolder by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val mods = LocalWindowInfo.current.keyboardModifiers

    fun go(l: Location, remember: Boolean = true) {
        if (l == location) return
        if (remember) history.add(location)
        location = l; query = ""; selected.clear(); anchor = null; error = null
    }
    fun finish(files: List<File>) = r.result.complete(files)

    LaunchedEffect(location, reload) {
        loading = true
        items = withContext(Dispatchers.IO) {
            when (val l = location) {
                is Location.Dir -> list(l.file)
                Location.Libraries -> libraries()
                Location.Computer -> drives()
            }
        }
        loading = false
    }

    val matches = { it: Item -> it.isDir || !onlyMatching || r.extensions.any { e -> it.name.lowercase().endsWith(".$e") } }
    val shown = (items ?: emptyList()).filter { matches(it) && (query.isBlank() || it.name.contains(query, true)) }.let { l ->
        val cmp = when (sortBy) {
            SortBy.NAME -> compareBy<Item> { it.name.lowercase() }
            SortBy.DATE -> compareBy { it.modified }
            SortBy.SIZE -> compareBy { it.size }
        }
        val dirsFirst = compareBy<Item> { !it.isDir }
        l.sortedWith(dirsFirst.then(if (sortDesc) cmp.reversed() else cmp))
    }
    val dir = (location as? Location.Dir)?.file
    val chosenFiles = selected.filter { it.isFile }

    fun accept() {
        if (save) {
            val name = fileName.trim()
            if (dir == null || name.isEmpty()) return
            if (name.contains('/') || name.contains('\\')) { error = "Имя файла не может содержать / или \\"; return }
            val target = File(dir, name)
            if (target.isDirectory) { go(Location.Dir(target)); return }
            if (target.exists()) confirmReplace = target else finish(listOf(target))
        } else {
            val one = selected.singleOrNull()
            if (one != null && one.isDirectory) { go(Location.Dir(one)); return }
            if (chosenFiles.isNotEmpty()) finish(chosenFiles)
        }
    }
    fun activate(it: Item) {
        if (it.isDir) go(Location.Dir(it.file))
        else if (save) { fileName = it.name; accept() }
        else finish(if (r.multiple && it.file in selected) chosenFiles else listOf(it.file))
    }
    fun click(index: Int, it: Item) {
        if (save && !it.isDir) fileName = it.name
        when {
            r.multiple && mods.isShiftPressed && anchor != null -> {
                val a = anchor!!.coerceIn(shown.indices); val range = if (a <= index) a..index else index..a
                selected.clear(); selected.addAll(range.map { i -> shown[i].file })
            }
            r.multiple && mods.isCtrlPressed -> { if (it.file in selected) selected.remove(it.file) else selected.add(it.file); anchor = index }
            else -> { selected.clear(); selected.add(it.file); anchor = index }
        }
    }

    BigDialog(r.title, { finish(emptyList()) }, actions = {
        if (save) {
            OutlinedTextField(fileName, { fileName = it; error = null }, Modifier.weight(1f).testTag("pickerFileName"), singleLine = true,
                label = { Text("Имя файла") }, isError = error != null, supportingText = error?.let { e -> { Text(e) } })
        } else {
            if (r.extensions.isNotEmpty()) {
                Tip("Показывать только файлы нужного типа или все файлы") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(onlyMatching, { onlyMatching = true }, { Text("${r.filterName} (${r.extensions.joinToString(", ") { "*.$it" }})", maxLines = 1) })
                        Spacer(Modifier.width(6.dp))
                        FilterChip(!onlyMatching, { onlyMatching = false }, { Text("Все файлы") })
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (r.multiple) Text(if (chosenFiles.isEmpty()) "Несколько файлов: Ctrl или Shift + щелчок" else "Выбрано: ${chosenFiles.size}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton({ finish(emptyList()) }) { Text("Отмена") }
        Button(::accept, enabled = if (save) dir != null && fileName.isNotBlank() else chosenFiles.isNotEmpty() || selected.singleOrNull()?.isDirectory == true) {
            Text(if (save) "Сохранить" else "Открыть")
        }
    }) {
        Row(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) false
            else when (e.key) {
                Key.Enter, Key.NumPadEnter -> { accept(); true }
                Key.Backspace -> if (e.isAltPressed || (query.isEmpty() && !save)) { parentOf(location)?.let { go(it) }; true } else false
                else -> false
            }
        }) {
            // places
            Column(Modifier.width(200.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (p in allPlaces) {
                    val on = location == p.location
                    Surface(onClick = { go(p.location) }, shape = MaterialTheme.shapes.large,
                        color = if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                        modifier = Modifier.fillMaxWidth().height(44.dp)) {
                        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(p.icon, null, tint = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Text(p.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
            VerticalDivider(Modifier.padding(horizontal = 12.dp))
            Column(Modifier.weight(1f).fillMaxHeight()) {
                // toolbar: back, up, path, search, new folder
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TipIconButton("Назад", onClick = { history.removeLastOrNull()?.let { go(it, remember = false) } }, enabled = history.isNotEmpty()) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Назад") }
                    TipIconButton("На уровень вверх (Backspace)", onClick = { parentOf(location)?.let { go(it) } }, enabled = parentOf(location) != null) { Icon(Icons.Outlined.ArrowUpward, "Вверх") }
                    OutlinedTextField(pathText, { pathText = it }, Modifier.weight(1f).onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                            val f = File(pathText.trim())
                            if (f.isDirectory) go(Location.Dir(f)) else error = "Папка не найдена: ${pathText.trim()}"
                            true
                        } else false
                    }, singleLine = true, leadingIcon = { Icon(Icons.Outlined.Folder, null) }, textStyle = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(query, { query = it }, Modifier.width(220.dp), singleLine = true, placeholder = { Text("Поиск в папке") },
                        leadingIcon = { Icon(Icons.Outlined.Search, null) }, textStyle = MaterialTheme.typography.bodyMedium)
                    if (save) TipIconButton("Создать папку", onClick = { newFolder = "Новая папка" }, enabled = dir != null) { Icon(Icons.Outlined.CreateNewFolder, "Создать папку") }
                    TipIconButton("Обновить", onClick = { reload++ }) { Icon(Icons.Outlined.Refresh, "Обновить") }
                }
                if (!save && error != null) Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(8.dp))
                // column headers
                Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), shape = MaterialTheme.shapes.small) {
                    Row(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        @Composable fun head(t: String, s: SortBy, m: Modifier) {
                            Row(m.clickable { if (sortBy == s) sortDesc = !sortDesc else { sortBy = s; sortDesc = s != SortBy.NAME } }, verticalAlignment = Alignment.CenterVertically) {
                                Text(t, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (sortBy == s) Icon(if (sortDesc) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (r.multiple) Spacer(Modifier.width(36.dp))
                        Spacer(Modifier.width(32.dp))
                        head("Имя", SortBy.NAME, Modifier.weight(1f))
                        head("Изменён", SortBy.DATE, Modifier.width(150.dp))
                        head("Размер", SortBy.SIZE, Modifier.width(90.dp))
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val listState = rememberLazyListState()
                    LaunchedEffect(location) { listState.scrollToItem(0) }
                    when {
                        loading && items.isNullOrEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                        items == null -> Text("Нет доступа к этой папке.", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        shown.isEmpty() -> Text(
                            when {
                                query.isNotBlank() -> "Ничего не найдено по «$query»."
                                onlyMatching && items!!.any { !it.isDir } -> "Здесь нет файлов нужного типа. Внизу можно выбрать «Все файлы»."
                                else -> "Папка пуста."
                            }, Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> LazyColumn(Modifier.fillMaxSize().testTag("pickerList"), listState) {
                            items(shown.size, key = { shown[it].file.path }) { i ->
                                val it = shown[i]
                                val on = it.file in selected
                                Row(Modifier.fillMaxWidth().height(40.dp)
                                    .background(if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f), MaterialTheme.shapes.small)
                                    .combinedClickable(onClick = { click(i, it) }, onDoubleClick = { activate(it) })
                                    .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (r.multiple) Box(Modifier.width(36.dp)) {
                                        if (!it.isDir) Checkbox(on, { c -> if (c) selected.add(it.file) else selected.remove(it.file); anchor = i }, Modifier.size(20.dp))
                                    }
                                    val ext = it.name.substringAfterLast('.', "").lowercase()
                                    Icon(it.icon ?: when {
                                        it.isDir -> Icons.Outlined.Folder
                                        ext == "package" -> Icons.Outlined.Extension
                                        ext == "zip" || ext == "avvproj" -> Icons.Outlined.FolderZip
                                        else -> Icons.Outlined.InsertDriveFile
                                    }, null, Modifier.size(22.dp), tint = if (it.isDir || matches(it) && r.extensions.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(10.dp))
                                    Text(it.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                    Text(if (it.modified > 0) dateFmt.format(Date(it.modified)) else "", Modifier.width(150.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(if (it.isDir) "" else sizeText(it.size), Modifier.width(90.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmReplace?.let { f ->
        AlertDialog({ confirmReplace = null }, title = { Text("Заменить файл?") },
            text = { Text("Файл «${f.name}» уже есть в этой папке. Заменить его новым?") },
            confirmButton = { TextButton({ confirmReplace = null; finish(listOf(f)) }) { Text("Заменить") } },
            dismissButton = { TextButton({ confirmReplace = null }) { Text("Отмена") } })
    }
    newFolder?.let { name ->
        AlertDialog({ newFolder = null }, title = { Text("Новая папка") },
            text = { OutlinedTextField(name, { newFolder = it }, singleLine = true, label = { Text("Название") }) },
            confirmButton = { TextButton({
                val d = dir ?: return@TextButton
                val f = File(d, name.trim())
                if (name.isNotBlank() && (f.isDirectory || f.mkdirs())) { newFolder = null; go(Location.Dir(f)) } else error = "Не удалось создать папку «${name.trim()}»"
            }) { Text("Создать") } },
            dismissButton = { TextButton({ newFolder = null }) { Text("Отмена") } })
    }
}
