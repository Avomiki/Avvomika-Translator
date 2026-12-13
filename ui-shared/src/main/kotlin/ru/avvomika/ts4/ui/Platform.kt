package ru.avvomika.ts4.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import ru.avvomika.ts4.core.appupdate.ReleaseAsset
import ru.avvomika.ts4.core.report.PdfCanvas
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** A file chosen by the user (desktop path or Android content URI). */
interface PickedFile {
    val name: String
    val size: Long
    fun open(): InputStream
}

enum class FileKind(val extensions: List<String>, val mime: String, val filterName: String) {
    MODS(listOf("package", "zip"), "*/*", "Моды"),
    TRANSLATIONS(listOf("package", "xml", "json", "stbl", "binary", "csv", "xlsx", "zip"), "*/*", "Переводы"),
    DICTIONARIES(listOf("dct", "xml", "json", "csv", "xlsx", "package", "zip"), "*/*", "Словари"),
    ARCHIVE(listOf("avvproj", "zip"), "*/*", "Архивы проектов"),
    ANY(emptyList(), "*/*", "Все файлы"),
}

/** Everything that differs between Windows and Android. */
interface Platform {
    val isAndroid: Boolean
    val dataDir: File
    suspend fun pickFiles(kind: FileKind, multiple: Boolean): List<PickedFile>
    /** Asks where to save and writes the file. Returns a human-readable location or null if cancelled. */
    suspend fun saveFile(suggestedName: String, mime: String, write: (OutputStream) -> Unit): String?
    val secrets: SecretStore
    fun newPdfCanvas(): PdfCanvas
    @Composable fun VerticalScrollbar(state: LazyListState, modifier: Modifier)
    fun share(location: String) {}

    /** Version of the running app, e.g. "1.0.1". */
    val appVersion: String
    /** The release file this platform can install itself (Setup .exe / .apk), or null: then the release page is opened instead. */
    fun updateAsset(assets: List<ReleaseAsset>): ReleaseAsset?
    /** Starts installing a downloaded update. Returns null on success, otherwise a message for the user. */
    suspend fun installUpdate(file: File): String?
    fun openUrl(url: String)
    /** The app icon picture shown in the header and on the empty library screen; null = a simple drawn logo. */
    val appIcon: androidx.compose.ui.graphics.ImageBitmap? get() = null
    /** Platform UI drawn over the app inside its theme, e.g. the Windows file picker. */
    @Composable fun Overlay() {}
}

/** API keys storage: Android Keystore on Android, encrypted file on desktop. */
interface SecretStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}
