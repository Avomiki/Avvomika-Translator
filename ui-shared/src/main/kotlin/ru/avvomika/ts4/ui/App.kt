package ru.avvomika.ts4.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.delay
import ru.avvomika.ts4.core.appupdate.AppRelease

/** Root composable shared by the Windows and Android apps. */
@Composable
fun AvvomikaApp(app: AppState) {
    val dark = when (app.settings.theme) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
    AvvomikaTheme(dark, app.settings.uiScale) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                val s = app.session
                when (app.screen) {
                    Screen.LIBRARY -> LibraryScreen(app)
                    Screen.EDITOR -> if (s != null) EditorScreen(app, s) else LibraryScreen(app)
                    Screen.DICTIONARIES -> DictionariesScreen(app)
                    Screen.SETTINGS -> SettingsScreen(app)
                }
                app.busy?.let { label ->
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
                        Card { Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(); Spacer(Modifier.width(16.dp)); Text(label) } }
                    }
                }
                Toasts(app, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).navigationBarsPadding())
            }
        }
        var crashNote by remember { mutableStateOf(app.crashRecovered) }
        if (crashNote) AlertDialog({ crashNote = false }, title = { Text("Приложение было закрыто некорректно") },
            text = { Text("Все проекты сохраняются автоматически каждые несколько секунд, поэтому работа должна быть на месте. Если чего-то не хватает — откройте проект → меню → «Резервные копии проекта».") },
            confirmButton = { TextButton({ crashNote = false }) { Text("Понятно") } })
        app.updateOffer?.let { UpdateDialog(app, it) }
        if (app.showFeedback) FeedbackDialog(app) { app.showFeedback = false }
        // last, so a file picker opened from any dialog shows above it
        app.platform.Overlay()
    }
}

@Composable
private fun UpdateDialog(app: AppState, r: AppRelease) {
    val downloading = app.updateProgress != null
    val canInstall = app.platform.updateAsset(r.assets) != null
    AlertDialog(onDismissRequest = { if (!downloading) app.updateOffer = null },
        title = { Text("Доступна новая версия ${r.version}") },
        text = {
            Column(Modifier.widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Сейчас установлена ${app.platform.appVersion}.", style = MaterialTheme.typography.bodyMedium)
                val notes = r.body?.trim().orEmpty()
                if (notes.isNotEmpty()) {
                    Text("Что нового", style = MaterialTheme.typography.titleSmall)
                    Box(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) { Text(notes.replace("\r", ""), style = MaterialTheme.typography.bodySmall) }
                }
                if (downloading) {
                    val p = app.updateProgress ?: -1f
                    if (p < 0f) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ p }, Modifier.fillMaxWidth())
                    Text(if (p < 0f) "Загрузка…" else "Загрузка… ${(p * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                } else Text(
                    when {
                        !canInstall -> "Откроется страница загрузки в браузере."
                        app.platform.isAndroid -> "Файл скачается и откроется установщик Android. Если система спросит — разрешите установку из AVVOMIKA. Все проекты сохраняются перед установкой."
                        else -> "Программа сохранит все проекты, закроется, обновится и запустится снова (около минуты)."
                    }, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (downloading) TextButton({ app.cancelUpdate() }) { Text("Отменить загрузку") }
            else Button({ app.installUpdate(r) }) { Text(if (canInstall) "Обновить сейчас" else "Открыть страницу") }
        },
        dismissButton = {
            if (!downloading) Row {
                TextButton({ app.skipUpdate(r) }) { Text("Пропустить версию") }
                TextButton({ app.updateOffer = null }) { Text("Позже") }
            }
        })
}

@Composable
private fun Toasts(app: AppState, modifier: Modifier) {
    val t = app.toasts.firstOrNull()
    LaunchedEffect(t?.id) { if (t != null) { delay(if (t.isError || t.text.length > 80) 7000 else 3500); app.toasts.remove(t) } }
    if (t != null) Surface(modifier.widthIn(max = 720.dp).padding(horizontal = 16.dp), shape = MaterialTheme.shapes.medium, tonalElevation = 6.dp, shadowElevation = 6.dp,
        color = if (t.isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.inverseSurface) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(t.text, Modifier.weight(1f, false), color = if (t.isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.inverseOnSurface)
            TextButton({ app.toasts.remove(t) }) { Text("OK") }
        }
    }
}
