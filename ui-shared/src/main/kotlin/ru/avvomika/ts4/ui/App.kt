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
import kotlinx.coroutines.delay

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
    }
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
