package ru.avvomika.ts4.desktop

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType0Font
import ru.avvomika.ts4.core.appupdate.ReleaseAsset
import ru.avvomika.ts4.core.report.PdfCanvas
import ru.avvomika.ts4.ui.*
import java.awt.FileDialog
import java.awt.Frame
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.system.exitProcess

class DesktopPlatform(private val frame: () -> Frame?) : Platform {
    override val isAndroid = false
    override val dataDir: File = run {
        val appData = System.getenv("APPDATA")
        val base = if (!appData.isNullOrBlank()) File(appData) else File(System.getProperty("user.home"), ".local/share")
        File(base, "AVVOMIKA").apply { mkdirs() }
    }
    private var lastDir: String? = null
    private val isWindows = System.getProperty("os.name").startsWith("Windows")

    override suspend fun pickFiles(kind: FileKind, multiple: Boolean): List<PickedFile> = withContext(Dispatchers.Main) {
        val files = if (isWindows) {
            // Swing chooser in the Windows look: its places list has Downloads instead of Network (see WindowsFileChooser)
            WindowsFileChooser.open(frame(), lastDir?.let(::File), kind.extensions, kind.filterName, multiple)
        } else {
            val d = FileDialog(frame(), "Выберите файл", FileDialog.LOAD)
            d.isMultipleMode = multiple
            lastDir?.let { d.directory = it }
            if (kind.extensions.isNotEmpty()) d.setFilenameFilter { _, name -> kind.extensions.any { name.lowercase().endsWith(".$it") } }
            d.isVisible = true
            d.files?.toList().orEmpty()
        }
        files.firstOrNull()?.parentFile?.let { lastDir = it.path }
        files.filter { it.isFile }.map { f -> object : PickedFile { override val name = f.name; override val size = f.length(); override fun open(): InputStream = f.inputStream() } }
    }

    override suspend fun saveFile(suggestedName: String, mime: String, write: (OutputStream) -> Unit): String? {
        val target = withContext(Dispatchers.Main) {
            if (isWindows) return@withContext WindowsFileChooser.save(frame(), lastDir?.let(::File), suggestedName)?.also { lastDir = it.parent }
            val d = FileDialog(frame(), "Сохранить", FileDialog.SAVE)
            lastDir?.let { d.directory = it }
            d.file = suggestedName
            d.isVisible = true
            if (d.file == null) null else File(d.directory, d.file).also { lastDir = d.directory }
        } ?: return null
        withContext(Dispatchers.IO) {
            // write to a temporary file first: an interrupted export never leaves a broken file in place of a good one
            val tmp = File(target.parentFile, target.name + ".avvtmp")
            try {
                tmp.outputStream().buffered().use { write(it) }
                if (target.exists() && !target.delete()) throw java.io.IOException("Файл занят другой программой: ${target.name}")
                if (!tmp.renameTo(target)) { tmp.copyTo(target, true); tmp.delete() }
            } finally { tmp.delete() }
        }
        return target.absolutePath
    }

    override val secrets: SecretStore = FileSecretStore(File(dataDir, "secrets.bin"), File(dataDir, ".key"))

    override fun newPdfCanvas(): PdfCanvas = PdfBoxCanvas()

    @Composable
    override fun VerticalScrollbar(state: LazyListState, modifier: Modifier) {
        androidx.compose.foundation.VerticalScrollbar(rememberScrollbarAdapter(state), modifier)
    }

    override fun share(location: String) { runCatching { java.awt.Desktop.getDesktop().open(File(location).parentFile) } }

    override val appVersion: String = javaClass.getResourceAsStream("/avvomika-version.txt")?.use { it.readBytes().toString(Charsets.UTF_8).trim() } ?: "0.0.0"

    /** Folder made by the Setup.exe installer (has Uninstall.exe next to app\avvomika.jar); null for the ZIP version or a dev run. */
    private val installDir: File? = runCatching {
        val jar = File(DesktopPlatform::class.java.protectionDomain.codeSource.location.toURI())
        jar.parentFile?.parentFile?.takeIf { jar.isFile && File(it, "Uninstall.exe").isFile }
    }.getOrNull()

    override fun updateAsset(assets: List<ReleaseAsset>): ReleaseAsset? =
        if (isWindows && installDir != null) assets.firstOrNull { it.name.startsWith("AVVOMIKA-Setup") && it.name.endsWith(".exe") } else null

    override suspend fun installUpdate(file: File): String? {
        // The installer runs silently ("/S"), waits until this process has exited, replaces the program files and starts the new version.
        runCatching { ProcessBuilder(file.absolutePath, "/S").directory(file.parentFile).start() }
            .onFailure { return "Не удалось запустить установщик: ${it.message}. Файл сохранён: ${file.absolutePath}" }
        exitProcess(0)
    }

    override fun openUrl(url: String) { runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) } }

    override val appIcon: androidx.compose.ui.graphics.ImageBitmap? by lazy {
        javaClass.getResourceAsStream("/avvomika.png")?.use { org.jetbrains.skia.Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap() }
    }
}

/**
 * AES-GCM encrypted key/value file. The AES key is stored in a separate file in the user profile
 * (on Windows additionally protected by the profile ACL). Keys never go into project files or archives.
 */
class FileSecretStore(private val file: File, private val keyFile: File) : SecretStore {
    private val key: ByteArray by lazy {
        if (keyFile.exists() && keyFile.length() == 32L) keyFile.readBytes()
        else ByteArray(32).also { SecureRandom().nextBytes(it); keyFile.writeBytes(it); runCatching { keyFile.setReadable(false, false); keyFile.setReadable(true, true) } }
    }
    private fun load(): MutableMap<String, String> = try {
        val b = file.readBytes(); val iv = b.copyOfRange(0, 12)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8).lines().filter { '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }.toMutableMap()
    } catch (_: Exception) { mutableMapOf() }
    private fun save(m: Map<String, String>) {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        ru.avvomika.ts4.core.model.ProjectStore.atomicWrite(file, iv + c.doFinal(m.entries.joinToString("\n") { "${it.key}\t${it.value}" }.toByteArray(Charsets.UTF_8)))
    }
    @Synchronized override fun get(key: String) = load()[key]
    @Synchronized override fun put(key: String, value: String) { val m = load(); m[key] = value.replace("\n", "").replace("\t", ""); save(m) }
    @Synchronized override fun remove(key: String) { val m = load(); if (m.remove(key) != null) save(m) }
}

/** PDF via PDFBox with embedded DejaVu Sans (full Cyrillic). */
class PdfBoxCanvas : PdfCanvas {
    private val doc = PDDocument()
    private val regular = PDType0Font.load(doc, javaClass.getResourceAsStream("/fonts/DejaVuSans.ttf")!!)
    private val bold = PDType0Font.load(doc, javaClass.getResourceAsStream("/fonts/DejaVuSans-Bold.ttf")!!)
    override val pageWidth = PDRectangle.A4.width
    override val pageHeight = PDRectangle.A4.height
    private var cs: PDPageContentStream? = null
    override fun newPage() { cs?.close(); val p = PDPage(PDRectangle.A4); doc.addPage(p); cs = PDPageContentStream(doc, p) }
    private fun page(): PDPageContentStream { if (cs == null) newPage(); return cs!! }
    private fun rgb(c: Int) = floatArrayOf(((c shr 16) and 255) / 255f, ((c shr 8) and 255) / 255f, (c and 255) / 255f)
    private fun clean(s: String, f: PDType0Font) = buildString { for (ch in s) append(if (runCatching { f.encode(ch.toString()) }.isSuccess) ch else '?') }
    override fun text(x: Float, y: Float, s: String, size: Float, bold: Boolean, color: Int) {
        val f = if (bold) this.bold else regular
        val c = page(); val (r, g, b) = rgb(color).let { Triple(it[0], it[1], it[2]) }
        c.beginText(); c.setFont(f, size); c.setNonStrokingColor(r, g, b); c.newLineAtOffset(x, pageHeight - y - size); c.showText(clean(s, f)); c.endText()
    }
    override fun rect(x: Float, y: Float, w: Float, h: Float, color: Int) {
        val c = page(); val v = rgb(color); c.setNonStrokingColor(v[0], v[1], v[2]); c.addRect(x, pageHeight - y - h, w, h); c.fill()
    }
    override fun measure(s: String, size: Float, bold: Boolean): Float { val f = if (bold) this.bold else regular; return f.getStringWidth(clean(s, f)) / 1000f * size }
    override fun finish(): ByteArray { if (doc.numberOfPages == 0) newPage(); cs?.close(); cs = null; val o = ByteArrayOutputStream(); doc.save(o); doc.close(); return o.toByteArray() }
}

fun main(args: Array<String>) {
    if (System.getProperty("os.name").startsWith("Windows")) WindowsFileChooser.install()
    runApp(args)
}

private fun runApp(args: Array<String>) = application {
    var frameRef: Frame? = null
    val platform = remember { DesktopPlatform { frameRef } }
    val icon = remember { platform.appIcon?.let { BitmapPainter(it) } }
    val state = rememberWindowState(size = DpSize(1360.dp, 860.dp), placement = WindowPlacement.Floating)
    val scope = rememberCoroutineScope()
    val app = remember {
        AppState(platform, scope).also { a ->
            // "Open with AVVOMIKA" / drag onto the .exe: files passed on the command line start a new project
            val files = args.map(::File).filter { it.isFile && (it.name.endsWith(".package", true) || it.name.endsWith(".zip", true)) }
            if (files.isNotEmpty()) a.createProject(files.map { f -> object : PickedFile { override val name = f.name; override val size = f.length(); override fun open(): InputStream = f.inputStream() } })
        }
    }
    Window(onCloseRequest = { app.shutdown(); exitApplication() }, state = state, title = APP_NAME, icon = icon) {
        frameRef = window
        AvvomikaApp(app)
    }
}
