package ru.avvomika.ts4.desktop

import java.awt.Component
import java.awt.Container
import java.io.File
import java.util.concurrent.TimeUnit
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import javax.swing.JToggleButton
import javax.swing.JToolBar
import javax.swing.UIManager
import javax.swing.filechooser.FileNameExtensionFilter
import javax.swing.filechooser.FileSystemView

/**
 * Open/save dialogs for Windows built on the Swing file chooser in the Windows look.
 *
 * The standard Windows dialog (java.awt.FileDialog) shows a fixed list of places on the left, taken from Windows itself:
 * Home, Desktop, Libraries, This PC, Network. This dialog has the same list, changed for this app only: Network is
 * removed and Downloads is added right after Home. Nothing in Windows settings is touched.
 */
object WindowsFileChooser {
    private val fsv: FileSystemView by lazy { FileSystemView.getFileSystemView() }
    private val NETWORK_NAMES = setOf("сеть", "network")

    /** Must run before the first Swing dialog: the Windows look and the Russian labels Java does not ship. */
    fun install() {
        runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
        russianLabels.forEach { (k, v) -> UIManager.put(k, v) }
    }

    fun open(parent: Component?, startDir: File?, extensions: List<String>, filterName: String, multiple: Boolean): List<File> {
        val c = JFileChooser(startDir).also(::adjustPlaces)
        c.dialogTitle = if (multiple) "Выберите файлы" else "Выберите файл"
        c.isMultiSelectionEnabled = multiple
        if (extensions.isNotEmpty()) {
            val f = FileNameExtensionFilter("$filterName (${extensions.joinToString(", ") { "*.$it" }})", *extensions.toTypedArray())
            c.addChoosableFileFilter(f); c.fileFilter = f
        }
        if (c.showOpenDialog(parent) != JFileChooser.APPROVE_OPTION) return emptyList()
        return (if (multiple) c.selectedFiles.toList() else listOfNotNull(c.selectedFile)).filter { it.isFile }
    }

    fun save(parent: Component?, startDir: File?, suggestedName: String): File? {
        val c = object : JFileChooser(startDir) {
            override fun approveSelection() {
                // the Windows dialog asks before replacing a file; the Swing one does not, so ask here
                if (selectedFile.exists() && JOptionPane.showConfirmDialog(this, "Файл «${selectedFile.name}» уже существует.\nЗаменить его?",
                        "Подтверждение", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) return
                super.approveSelection()
            }
        }
        adjustPlaces(c)
        c.dialogTitle = "Сохранить"
        c.selectedFile = File(startDir ?: c.currentDirectory, suggestedName)
        if (c.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) return null
        return c.selectedFile
    }

    /**
     * Changes the places list on the left of [c]: removes Network, adds Downloads after the first place (Home).
     * Java builds that list from Windows' settings and offers no way to change it, so the finished panel is edited.
     * If the panel is not found (another look, a future Java), the dialog simply stays as Windows has it.
     */
    private fun adjustPlaces(c: JFileChooser) = runCatching {
        val bar = findPlacesBar(c) ?: return@runCatching
        val comps = bar.components.toMutableList()
        val buttons = comps.filterIsInstance<JToggleButton>()
        val first = buttons.firstOrNull() ?: return@runCatching
        // Network: the only place without a folder on disk; Windows names it "Сеть" / "Network"
        buttons.firstOrNull { it.text.trim().lowercase() in NETWORK_NAMES }?.let { net ->
            val i = comps.indexOf(net)
            comps.removeAt(i)
            if (i > 0 && comps[i - 1] !is JToggleButton) comps.removeAt(i - 1) // spacer before it
        }
        val dl = downloads()
        if (dl != null && buttons.none { it.text.equals(fsv.getSystemDisplayName(dl), ignoreCase = true) }) {
            val name = fsv.getSystemDisplayName(dl).ifBlank { "Загрузки" }
            val b = JToggleButton(name, fsv.getSystemIcon(dl, 32, 32) ?: fsv.getSystemIcon(dl))
            // look exactly like the places Java made
            b.putClientProperty("XPStyle.subAppName", first.getClientProperty("XPStyle.subAppName"))
            b.isContentAreaFilled = first.isContentAreaFilled; b.foreground = first.foreground
            b.margin = first.margin; b.isFocusPainted = false; b.iconTextGap = first.iconTextGap
            b.horizontalTextPosition = first.horizontalTextPosition; b.verticalTextPosition = first.verticalTextPosition
            b.alignmentX = first.alignmentX; b.preferredSize = first.preferredSize; b.maximumSize = first.maximumSize
            b.toolTipText = name
            b.addActionListener { c.currentDirectory = dl }
            val sync = { b.isSelected = c.currentDirectory?.let { sameDir(it, dl) } == true }
            c.addPropertyChangeListener(JFileChooser.DIRECTORY_CHANGED_PROPERTY) { sync() }
            sync()
            val at = comps.indexOf(first) + 1
            val spacer = comps.getOrNull(at)?.takeIf { it !is JToggleButton }
            if (spacer != null) { comps.add(at + 1, b); comps.add(at + 2, javax.swing.Box.createRigidArea(spacer.preferredSize)) }
            else comps.add(at, b)
        }
        bar.removeAll(); comps.forEach { bar.add(it) }
        bar.revalidate(); bar.repaint()
    }

    private fun sameDir(a: File, b: File) = a.absolutePath.trimEnd('\\', '/').equals(b.absolutePath.trimEnd('\\', '/'), ignoreCase = true)

    private fun findPlacesBar(root: Container): JToolBar? {
        for (ch in root.components) {
            if (ch is JToolBar && ch.javaClass.simpleName == "WindowsPlacesBar") return ch
            if (ch is Container) findPlacesBar(ch)?.let { return it }
        }
        return null
    }

    /** The Downloads folder as Windows sees it (its localized name and icon), or null if there is none. */
    private fun downloads(): File? {
        val dir = downloadsPath()?.takeIf { it.isDirectory } ?: return null
        val parent = dir.parentFile ?: return dir
        // listing the parent through the Windows shell gives the shell's own object for the folder
        return runCatching { fsv.getFiles(parent, false).firstOrNull { sameDir(it, dir) } }.getOrNull() ?: dir
    }

    /** Where Downloads really is: users can move it, and Windows records the place under the folder's id. */
    private fun downloadsPath(): File? {
        val fromRegistry = runCatching {
            val p = ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\Shell Folders",
                "/v", "{374DE290-123F-4565-9164-39C4925E467B}").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor(5, TimeUnit.SECONDS)
            Regex("REG_\\w+\\s+(.+)").find(out)?.groupValues?.get(1)?.trim()?.let(::File)
        }.getOrNull()
        return fromRegistry ?: File(System.getProperty("user.home"), "Downloads")
    }

    /** Java has no Russian translation of its file dialog. */
    private val russianLabels = mapOf(
        "FileChooser.openButtonText" to "Открыть", "FileChooser.openButtonToolTipText" to "Открыть выбранный файл",
        "FileChooser.saveButtonText" to "Сохранить", "FileChooser.saveButtonToolTipText" to "Сохранить файл",
        "FileChooser.cancelButtonText" to "Отмена", "FileChooser.cancelButtonToolTipText" to "Закрыть окно",
        "FileChooser.directoryOpenButtonText" to "Открыть", "FileChooser.directoryOpenButtonToolTipText" to "Открыть папку",
        "FileChooser.openDialogTitleText" to "Открыть", "FileChooser.saveDialogTitleText" to "Сохранить",
        "FileChooser.lookInLabelText" to "Папка:", "FileChooser.saveInLabelText" to "Папка:",
        "FileChooser.fileNameLabelText" to "Имя файла:", "FileChooser.folderNameLabelText" to "Имя папки:",
        "FileChooser.filesOfTypeLabelText" to "Тип файлов:", "FileChooser.acceptAllFileFilterText" to "Все файлы",
        "FileChooser.upFolderToolTipText" to "На уровень вверх", "FileChooser.upFolderAccessibleName" to "Вверх",
        "FileChooser.homeFolderToolTipText" to "Рабочий стол", "FileChooser.homeFolderAccessibleName" to "Рабочий стол",
        "FileChooser.newFolderToolTipText" to "Создать папку", "FileChooser.newFolderAccessibleName" to "Создать папку",
        "FileChooser.newFolderActionLabelText" to "Создать папку", "FileChooser.newFolderErrorText" to "Не удалось создать папку",
        "FileChooser.newFolderName" to "Новая папка", "FileChooser.newFolderNextName" to "Новая папка ({0})",
        "FileChooser.listViewButtonToolTipText" to "Список", "FileChooser.listViewButtonAccessibleName" to "Список",
        "FileChooser.detailsViewButtonToolTipText" to "Таблица", "FileChooser.detailsViewButtonAccessibleName" to "Таблица",
        "FileChooser.viewMenuButtonToolTipText" to "Вид", "FileChooser.viewMenuButtonAccessibleName" to "Вид",
        "FileChooser.viewMenuLabelText" to "Вид", "FileChooser.refreshActionLabelText" to "Обновить",
        "FileChooser.listViewActionLabelText" to "Список", "FileChooser.detailsViewActionLabelText" to "Таблица",
        "FileChooser.fileNameHeaderText" to "Имя", "FileChooser.fileSizeHeaderText" to "Размер",
        "FileChooser.fileTypeHeaderText" to "Тип", "FileChooser.fileDateHeaderText" to "Изменён",
        "FileChooser.fileAttrHeaderText" to "Атрибуты",
        "FileChooser.fileSizeKiloBytes" to "{0} КБ", "FileChooser.fileSizeMegaBytes" to "{0} МБ", "FileChooser.fileSizeGigaBytes" to "{0} ГБ",
        "OptionPane.yesButtonText" to "Да", "OptionPane.noButtonText" to "Нет", "OptionPane.cancelButtonText" to "Отмена", "OptionPane.okButtonText" to "ОК",
    )
}
