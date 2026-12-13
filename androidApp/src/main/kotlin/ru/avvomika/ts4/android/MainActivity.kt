package ru.avvomika.ts4.android

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.withContext
import ru.avvomika.ts4.core.appupdate.ReleaseAsset
import ru.avvomika.ts4.core.report.PdfCanvas
import ru.avvomika.ts4.ui.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps the application state alive for the whole process (survives activity re-creation). */
object AppHolder {
    var app: AppState? = null
    var platform: AndroidPlatform? = null
}

class MainActivity : ComponentActivity() {
    private var pendingOpen: CompletableDeferred<List<Uri>>? = null
    private var pendingCreate: CompletableDeferred<Uri?>? = null

    private val openDocs = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { pendingOpen?.complete(it); pendingOpen = null }
    private val openDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { pendingOpen?.complete(listOfNotNull(it)); pendingOpen = null }
    private val createDoc = registerForActivityResult(CreateDocumentAny()) { pendingCreate?.complete(it); pendingCreate = null }

    suspend fun open(multiple: Boolean): List<Uri> {
        val d = CompletableDeferred<List<Uri>>(); pendingOpen?.complete(emptyList()); pendingOpen = d
        // "*/*": Android does not know .package/.stbl MIME types; filtering by extension happens after picking.
        if (multiple) openDocs.launch(arrayOf("*/*")) else openDoc.launch(arrayOf("*/*"))
        return d.await()
    }

    suspend fun create(name: String, mime: String): Uri? {
        val d = CompletableDeferred<Uri?>(); pendingCreate?.complete(null); pendingCreate = d
        createDoc.launch(name to mime)
        return d.await()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val platform = AppHolder.platform ?: AndroidPlatform(applicationContext).also { AppHolder.platform = it }
        platform.activity = this
        val app = AppHolder.app ?: AppState(platform, MainScope()).also { AppHolder.app = it }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!app.back()) { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })
        setContent { AvvomikaApp(app) }
    }

    override fun onStart() { super.onStart(); AppHolder.app?.resumed() }
    override fun onStop() { AppHolder.app?.flush(); super.onStop() }
    override fun onDestroy() { if (AppHolder.platform?.activity === this) AppHolder.platform?.activity = null; super.onDestroy() }
}

/** ACTION_CREATE_DOCUMENT with a MIME type chosen per call. */
class CreateDocumentAny : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>) = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE).setType(input.second).putExtra(Intent.EXTRA_TITLE, input.first)
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data
}

class AndroidPlatform(private val ctx: Context) : Platform {
    var activity: MainActivity? = null
    override val isAndroid = true
    override val dataDir: File = File(ctx.filesDir, "avvomika").apply { mkdirs() }

    private fun nameOf(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"; var size = -1L
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) { c.getString(0)?.let { name = it }; if (!c.isNull(1)) size = c.getLong(1) }
        }
        return name to size
    }

    override suspend fun pickFiles(kind: FileKind, multiple: Boolean): List<PickedFile> {
        val a = activity ?: return emptyList()
        val uris = a.open(multiple)
        return withContext(Dispatchers.IO) {
            uris.map { uri ->
                val (n, s) = nameOf(uri)
                object : PickedFile {
                    override val name = n
                    override val size = s
                    override fun open(): InputStream = ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Не удалось открыть $n")
                }
            }.filter { f -> kind.extensions.isEmpty() || kind.extensions.any { f.name.lowercase().endsWith(".$it") } || !f.name.contains('.') }
        }.also { if (it.size < uris.size) withContext(Dispatchers.Main) { AppHolder.app?.toast("Пропущены файлы неподходящего типа. Ожидаются: " + kind.extensions.joinToString { e -> ".$e" }) } }
    }

    override suspend fun saveFile(suggestedName: String, mime: String, write: (OutputStream) -> Unit): String? {
        val a = activity ?: return null
        val uri = a.create(suggestedName, mime) ?: return null
        return withContext(Dispatchers.IO) {
            // build in memory-backed temp file first, so a failure does not leave a half-written document
            val tmp = File.createTempFile("export", ".tmp", ctx.cacheDir)
            try {
                tmp.outputStream().buffered().use { write(it) }
                (ctx.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("Нет доступа к выбранному месту")).use { out -> tmp.inputStream().use { it.copyTo(out) } }
            } catch (e: Exception) {
                runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
                throw e
            } finally { tmp.delete() }
            nameOf(uri).first
        }
    }

    override val secrets: SecretStore = KeystoreSecretStore(ctx)
    override fun newPdfCanvas(): PdfCanvas = AndroidPdfCanvas()

    @Composable
    override fun VerticalScrollbar(state: LazyListState, modifier: Modifier) { /* touch scrolling; no scrollbar widget on Android */ }

    @Suppress("DEPRECATION")
    override val appVersion: String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "0.0.0"

    override fun updateAsset(assets: List<ReleaseAsset>): ReleaseAsset? = assets.firstOrNull { it.name.startsWith("AVVOMIKA") && it.name.endsWith(".apk") }

    /**
     * Hands the APK to the system package installer. Android always asks the user to confirm, and installs it over the
     * current version only if it is signed with the same key, so projects and settings are kept.
     */
    override suspend fun installUpdate(file: File): String? = withContext(Dispatchers.Main) {
        val a = activity ?: return@withContext "Откройте приложение и повторите обновление."
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
            runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))) }
            return@withContext "Включите «Разрешить установку из этого источника» для AVVOMIKA, вернитесь и нажмите «Обновить сейчас» ещё раз."
        }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".updates", file)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { a.startActivity(i); null }.getOrElse { "Не удалось открыть установщик: ${it.message}" }
    }

    override fun openUrl(url: String) {
        runCatching { (activity ?: ctx).startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    override val appIcon: androidx.compose.ui.graphics.ImageBitmap? by lazy {
        runCatching { android.graphics.BitmapFactory.decodeResource(ctx.resources, ru.avvomika.ts4.R.drawable.app_logo).asImageBitmap() }.getOrNull()
    }
}

/** API keys encrypted with an AES-256-GCM key that never leaves Android Keystore. */
class KeystoreSecretStore(ctx: Context) : SecretStore {
    private val prefs = ctx.getSharedPreferences("avvomika_secrets", Context.MODE_PRIVATE)
    private val alias = "avvomika_api_keys"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return g.generateKey()
    }
    override fun get(key: String): String? = try {
        prefs.getString(key, null)?.let { v ->
            val b = Base64.decode(v, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
            String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
        }
    } catch (_: Exception) { null }
    override fun put(key: String, value: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        prefs.edit().putString(key, Base64.encodeToString(c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)).apply()
    }
    override fun remove(key: String) { prefs.edit().remove(key).apply() }
}

/** PDF report via android.graphics.pdf (system fonts include Cyrillic). */
class AndroidPdfCanvas : PdfCanvas {
    override val pageWidth = 595f
    override val pageHeight = 842f
    private val doc = PdfDocument()
    private var page: PdfDocument.Page? = null
    private var n = 0
    private val regular = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT }
    private val bold = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val fill = Paint()
    private fun canvas(): android.graphics.Canvas { if (page == null) newPage(); return page!!.canvas }
    override fun newPage() { page?.let { doc.finishPage(it) }; page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, ++n).create()) }
    override fun text(x: Float, y: Float, s: String, size: Float, bold: Boolean, color: Int) {
        val p = if (bold) this.bold else regular
        p.textSize = size; p.color = 0xFF000000.toInt() or color
        canvas().drawText(s, x, y + size * 0.85f, p)
    }
    override fun rect(x: Float, y: Float, w: Float, h: Float, color: Int) { fill.color = 0xFF000000.toInt() or color; canvas().drawRect(x, y, x + w, y + h, fill) }
    override fun measure(s: String, size: Float, bold: Boolean): Float { val p = if (bold) this.bold else regular; p.textSize = size; return p.measureText(s) }
    override fun finish(): ByteArray { if (n == 0) newPage(); page?.let { doc.finishPage(it) }; page = null; val o = ByteArrayOutputStream(); doc.writeTo(o); doc.close(); return o.toByteArray() }
}
