package ru.avvomika.ts4.desktop

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.avvomika.ts4.core.dbpf.DbpfPackage
import ru.avvomika.ts4.core.io.ByteArraySource
import ru.avvomika.ts4.core.report.PdfCanvas
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.stbl.StringTable
import ru.avvomika.ts4.ui.*
import ru.avvomika.ts4.core.appupdate.AppRelease
import ru.avvomika.ts4.core.appupdate.AppUpdates
import ru.avvomika.ts4.core.appupdate.ReleaseAsset
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/** Platform stub: "picked" files come from a queue, "saved" files are kept in memory. */
class FakePlatform(override val dataDir: File) : Platform {
    override val isAndroid = false
    val picks = ArrayDeque<List<File>>()
    val saved = LinkedHashMap<String, ByteArray>()
    override suspend fun pickFiles(kind: FileKind, multiple: Boolean): List<PickedFile> =
        (picks.removeFirstOrNull() ?: emptyList()).map { f -> object : PickedFile { override val name = f.name; override val size = f.length(); override fun open(): InputStream = f.inputStream() } }
    override suspend fun saveFile(suggestedName: String, mime: String, write: (OutputStream) -> Unit): String? {
        val b = ByteArrayOutputStream(); write(b); saved[suggestedName] = b.toByteArray(); return suggestedName
    }
    private val mem = HashMap<String, String>()
    override val secrets = object : SecretStore { override fun get(key: String) = mem[key]; override fun put(key: String, value: String) { mem[key] = value }; override fun remove(key: String) { mem.remove(key) } }
    override fun newPdfCanvas(): PdfCanvas = PdfBoxCanvas()
    @Composable override fun VerticalScrollbar(state: LazyListState, modifier: Modifier) {}
    // a high version so a real release on GitHub is never offered during tests
    override val appVersion = "999.0.0"
    var installed: File? = null
    override fun updateAsset(assets: List<ReleaseAsset>) = assets.firstOrNull { it.name.endsWith(".exe") }
    override suspend fun installUpdate(file: File): String? { installed = file; return null }
    override fun openUrl(url: String) {}
}

@OptIn(ExperimentalTestApi::class)
class UiSmokeTest {
    private val testdata = File(System.getProperty("testdata.dir"))
    private val shots = File(System.getProperty("shots.dir")).apply { mkdirs() }

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        // dialogs are separate roots: draw every layer over the main window
        val layers = onAllNodes(isRoot()).fetchSemanticsNodes().indices.map { onAllNodes(isRoot())[it].captureToImage().toAwtImage() }
        val out = java.awt.image.BufferedImage(layers[0].width, layers[0].height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        layers.forEachIndexed { i, img ->
            if (i > 0) { g.color = java.awt.Color(0, 0, 0, 80); g.fillRect(0, 0, out.width, out.height) }
            g.drawImage(img, 0, 0, null)
        }
        g.dispose()
        ImageIO.write(out, "png", File(shots, "$name.png"))
    }

    private fun ComposeUiTest.click(text: String) { onAllNodesWithText(text, useUnmergedTree = true).onFirst().performClick(); waitForIdle() }

    private fun ComposeUiTest.waitText(text: String, timeout: Long = 20_000) =
        waitUntil(timeoutMillis = timeout) { onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun fullFlowLandscape() = runDesktopComposeUiTest(1340, 800) {
        val dir = Files.createTempDirectory("avvui").toFile()
        val platform = FakePlatform(dir)
        lateinit var app: AppState
        setContent {
            val scope = rememberCoroutineScope()
            app = remember { AppState(platform, scope) }
            AvvomikaApp(app)
        }
        waitText("Новый перевод")
        shot("01_library_empty")

        // create a project from a generated test mod (5101 strings in 4 tables, with an existing partial RU table)
        platform.picks += listOf(File(testdata, "generated/BigTestMod_v1.package"))
        click("Новый перевод")
        waitText("Экспорт")
        val s = app.session!!
        assertEquals(5101, s.project.entries.size)
        shot("02_editor_landscape")

        // filter untranslated, type a translation with a variable and approve it
        s.filter = RowFilter.UNTRANSLATED
        waitForIdle()
        val first = s.visible().first()
        waitForIdle()
        // rows are numbered in project order; a double click opens the string in its own window
        onNodeWithTag("row_${first.id}").assert(hasText(s.number(first.id).toString(), substring = false))
        onNodeWithTag("row_${first.id}").performMouseInput { doubleClick() }
        waitText("Строка № ${s.number(first.id)}")
        val typed = ru.avvomika.ts4.core.model.TextUtil.stblToEditor("Перевод строки ${first.keyHex} " + ru.avvomika.ts4.core.validate.Tokens.scan(first.source).joinToString(" ") { it.text })
        onNodeWithTag("translationField").performTextReplacement(typed)
        waitForIdle()
        assertEquals("nothing is written before the window is confirmed", "", s.entry(first.id)!!.translation)
        shot("03_editing")
        click("Подтвердить (Ctrl+Enter)")
        waitForIdle()
        assertEquals(ru.avvomika.ts4.core.model.EntryStatus.APPROVED, s.entry(first.id)!!.status)
        // the window moved on to the next string; «Отмена» closes it and leaves that string untouched
        val second = s.entry(s.currentId!!)!!
        assertTrue(second.id != first.id)
        onNodeWithTag("translationField").performTextReplacement("не сохранять")
        click("Отмена")
        waitForIdle()
        assertEquals("", second.translation)
        assertTrue(onAllNodesWithTag("translationField").fetchSemanticsNodes().isEmpty())
        assertTrue(app.tm.exactMatches(first.source, 0x12).isNotEmpty())

        // the test mod ships a partial RU table where 89 strings have an extra {0.SimFirstName}: the validator must flag them
        val imported = ru.avvomika.ts4.core.validate.ProjectValidator.blocking(s.report)
        assertEquals(89, imported.size)
        s.clear(imported)
        waitUntil(timeoutMillis = 5000) { s.report.entriesWithErrors == 0 }

        // a broken variable must be reported and block the package export
        val withVar = s.project.entries.first { it.id != first.id && it.source.contains("{0.SimFirstName}") }
        s.setTranslation(withVar.id, "Без переменной")
        waitUntil(timeoutMillis = 5000) { s.report.entriesWithErrors > 0 }
        click("Экспорт")
        waitText("Финальный экспорт заблокирован")
        shot("04_export_blocked")
        click("Закрыть")
        val fixed = "Привет: " + ru.avvomika.ts4.core.validate.Tokens.scan(withVar.source).joinToString(" ") { it.text }
        s.setTranslation(withVar.id, fixed)
        waitUntil(timeoutMillis = 5000) { s.report.entriesWithErrors == 0 }

        // export a standalone package and read it back
        click("Экспорт")
        waitText("Отдельный .package")
        shot("05_export_dialog")
        click("Экспортировать")
        waitUntil(timeoutMillis = 20_000) { platform.saved.keys.any { it.endsWith(".package") } }
        val (name, bytes) = platform.saved.entries.first { it.key.endsWith(".package") }
        assertTrue(name, name.startsWith("!BigTestMod_v1_Avvomika_RU"))
        val pkg = DbpfPackage.open(ByteArraySource(bytes))
        val tables = pkg.stblEntries()
        assertTrue(tables.all { Languages.codeOf(it.key.instance) == 0x12 })
        val all = tables.flatMap { StringTable.decode(pkg.readContent(it)).entries }
        assertEquals(fixed, all.first { it.key == withVar.key }.value)
        assertEquals(ru.avvomika.ts4.core.model.TextUtil.editorToStbl(typed), all.first { it.key == first.key }.value)
        waitText("Контрольное чтение")
        shot("06_export_done")
        click("Закрыть")

        // PDF report with Cyrillic text (PDFBox + embedded DejaVu font), read back with PDFBox text extraction
        val canvas = platform.newPdfCanvas()
        ru.avvomika.ts4.core.report.PdfReport.render(canvas, s.project, ru.avvomika.ts4.core.report.ReportScope.PROBLEMS)
        val pdf = canvas.finish()
        File(shots, "../sample_report.pdf").writeBytes(pdf)
        org.apache.pdfbox.Loader.loadPDF(pdf).use { d ->
            val text = org.apache.pdfbox.text.PDFTextStripper().getText(d)
            assertTrue(text, text.contains("BigTestMod_v1") && text.contains("Привет"))
        }
        // API keys are stored encrypted and never in settings.json
        val store = FileSecretStore(File(dir, "s.bin"), File(dir, ".k"))
        store.put("ai.test", "sk-test-123"); assertEquals("sk-test-123", FileSecretStore(File(dir, "s.bin"), File(dir, ".k")).get("ai.test"))
        assertTrue(!String(File(dir, "s.bin").readBytes(), Charsets.ISO_8859_1).contains("sk-test"))

        // dictionaries and settings screens render
        app.screen = Screen.DICTIONARIES; waitText("Память переводов"); shot("07_dictionaries")
        app.screen = Screen.SETTINGS; waitText("ИИ и машинный перевод"); shot("08_settings")
        app.screen = Screen.EDITOR
        app.closeProject()
        waitText("BigTestMod_v1")
        shot("09_library")
        app.shutdown()
    }

    @Test
    fun selfUpdateDownloadsVerifiesAndInstalls() = runDesktopComposeUiTest(1100, 760) {
        val dir = Files.createTempDirectory("avvui").toFile()
        val platform = FakePlatform(dir)
        val payload = ByteArray(700_000) { (it * 31).toByte() }
        val sums = java.security.MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) } + "  AVVOMIKA-Setup-9.9.9.exe\n"
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        fun serve(path: String, body: ByteArray) = server.createContext(path) { ex -> ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
        serve("/setup.exe", payload); serve("/bad.exe", payload.copyOf().also { it[5] = 0 }); serve("/sums", sums.toByteArray())
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            fun release(exe: String) = AppRelease("v9.9.9", body = "• Автообновление\n• Исправления", pageUrl = "$base/page", assets = listOf(
                ReleaseAsset("AVVOMIKA-Setup-9.9.9.exe", payload.size.toLong(), "$base/$exe"), ReleaseAsset(AppUpdates.SUMS_FILE, sums.length.toLong(), "$base/sums")))
            lateinit var app: AppState
            setContent {
                val scope = rememberCoroutineScope()
                app = remember { AppState(platform, scope) }
                AvvomikaApp(app)
            }
            // a corrupted download must be rejected and never handed to the installer
            runOnIdle { app.updateOffer = release("bad.exe") }
            waitText("Доступна новая версия 9.9.9")
            click("Обновить сейчас")
            waitText("Контрольная сумма не совпала")
            assertNull(platform.installed)

            runOnIdle { app.updateOffer = release("setup.exe") }
            waitText("Что нового")
            shot("11-update-dialog")
            click("Обновить сейчас")
            waitUntil(timeoutMillis = 20_000) { platform.installed != null }
            assertArrayEquals(payload, platform.installed!!.readBytes())
            assertEquals("AVVOMIKA-Setup-9.9.9.exe", platform.installed!!.name)
            waitUntil(timeoutMillis = 5_000) { app.updateOffer == null }

            // "skip this version" is remembered
            runOnIdle { app.updateOffer = release("setup.exe") }
            waitText("Пропустить версию"); click("Пропустить версию")
            assertEquals("9.9.9", app.settings.skippedUpdate)

            runOnIdle { app.screen = Screen.SETTINGS }
            waitText("Проверять обновления автоматически")
        } finally { server.stop(0) }
    }

    @Test
    fun headerTooltipsAndFeedback() = runDesktopComposeUiTest(1340, 800) {
        val dir = Files.createTempDirectory("avvui").toFile()
        val platform = FakePlatform(dir)
        lateinit var app: AppState
        setContent {
            val scope = rememberCoroutineScope()
            app = remember { AppState(platform, scope) }
            AvvomikaApp(app)
        }
        waitText(APP_NAME)
        // a hint appears when the pointer rests on an icon-only button
        onNodeWithContentDescription("Импорт архива проектов").performMouseInput { moveTo(center) }
        waitText("Импорт архива проектов (.avvproj)", 5_000)
        shot("12_header_tooltip")
        onNodeWithContentDescription("Импорт архива проектов").performMouseInput { moveTo(Offset(-400f, 300f)) }

        // "Проблемы и идеи": add a problem and an idea, mark one solved; the list is kept on disk
        click("Проблемы и идеи")
        waitText("Записывайте сюда")
        onAllNodes(hasSetTextAction()).onLast().performTextInput("При экспорте долго нет прогресса")
        click("Добавить")
        click("Идея")
        onAllNodes(hasSetTextAction()).onLast().performTextInput("Горячая клавиша для перехода к следующей ошибке")
        click("Добавить")
        waitText("Горячая клавиша")
        assertEquals(2, app.feedback.size)
        assertEquals(listOf(FeedbackKind.PROBLEM, FeedbackKind.IDEA), app.feedback.map { it.kind })
        assertEquals("Список проектов", app.feedback[0].where)
        shot("13_feedback")
        runOnIdle { app.updateFeedback(app.feedback[0].copy(done = true)) }
        waitUntil(timeoutMillis = 5_000) { File(dir, "feedback.json").let { it.isFile && it.readText().contains("\"done\":true") } }
        val text = feedbackAsText(app.feedback, platform.appVersion)
        assertTrue(text.contains("Проблемы:") && text.contains("[решено] При экспорте") && text.contains("Идеи:"))
        click("Закрыть")
        app.shutdown()
    }

    @Test
    fun ownFilePicker() = runDesktopComposeUiTest(1340, 800) {
        val dir = Files.createTempDirectory("avvui").toFile()
        val mods = File(dir, "Mods").apply { mkdirs() }
        File(mods, "Saves").mkdirs()
        File(mods, "BetterBuildBuy.package").writeBytes(ByteArray(2048))
        File(mods, "UI_Cheats.package").writeBytes(ByteArray(4096))
        File(mods, "readme.txt").writeText("не мод")
        val picker = FilePicker().apply { lastDir = mods }
        lateinit var app: AppState
        lateinit var scope: kotlinx.coroutines.CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            app = remember { AppState(FakePlatform(dir), scope) }
            AvvomikaApp(app)
            AvvomikaTheme(dark = false, scale = 1f) { picker.Render() }
        }
        waitText(APP_NAME)

        // open: only mods and folders are listed under the filter; several files can be ticked
        val opened = scope.async { picker.open(listOf("package"), "Моды", multiple = true) }
        waitText("BetterBuildBuy.package")
        assertTrue(onAllNodesWithText("readme.txt", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        waitText("Загрузки"); waitText("Saves")
        click("BetterBuildBuy.package")
        shot("14_file_picker")
        click("Открыть")
        waitUntil(timeoutMillis = 5_000) { opened.isCompleted }
        assertEquals(listOf("BetterBuildBuy.package"), runBlocking { opened.await() }.map { it.name })

        // save: the suggested name is filled in, the file goes to the folder that is open
        val saved = scope.async { picker.save("Translation.package") }
        waitText("Сохранить как")
        shot("15_file_picker_save")
        click("Сохранить")
        waitUntil(timeoutMillis = 5_000) { saved.isCompleted }
        assertEquals(File(mods, "Translation.package"), runBlocking { saved.await() })
        app.shutdown()
    }

    @Test
    fun portraitTabletLayout() = runDesktopComposeUiTest(800, 1280) {
        val dir = Files.createTempDirectory("avvui").toFile()
        val platform = FakePlatform(dir)
        lateinit var app: AppState
        setContent {
            val scope = rememberCoroutineScope()
            app = remember { AppState(platform, scope).also { it.updateSettings { s -> s.copy(theme = ThemeMode.DARK) } } }
            AvvomikaApp(app)
        }
        waitText("Новый перевод")
        platform.picks += listOf(File(testdata, "generated/BigTestMod_v1.package"))
        click("Новый перевод")
        waitText("Экспорт")
        shot("10_editor_portrait_dark")
        // on a tablet a double tap opens the string window; in portrait it is one column
        val id = app.session!!.visible().first().id
        onNodeWithTag("row_$id").performTouchInput { doubleClick() }
        waitText("Строка № 1")
        shot("16_edit_window_portrait")
        click("Отмена")
        app.shutdown()
    }
}
