package ru.avvomika.ts4.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date

@Serializable enum class FeedbackKind(val title: String, val plural: String) { PROBLEM("Проблема", "Проблемы"), IDEA("Идея", "Идеи") }

/** One note about the app: something that does not work or is inconvenient, or something to add. Kept on this device only. */
@Serializable
data class FeedbackNote(
    val id: String,
    val kind: FeedbackKind,
    val text: String,
    val createdAt: Long,
    /** Where the note was written: screen and open project, filled in automatically. */
    val where: String = "",
    val done: Boolean = false,
)

private fun dateOf(t: Long) = SimpleDateFormat("dd.MM.yyyy HH:mm").format(Date(t))

/** The whole list as plain text, ready to paste into a message or save to a file. */
fun feedbackAsText(notes: List<FeedbackNote>, appVersion: String): String = buildString {
    appendLine("$APP_NAME $appVersion — проблемы и идеи (${dateOf(System.currentTimeMillis())})")
    for (k in FeedbackKind.values()) {
        val l = notes.filter { it.kind == k }
        if (l.isEmpty()) continue
        appendLine(); appendLine("${k.plural}:")
        l.forEachIndexed { i, n ->
            append("${i + 1}. "); if (n.done) append("[решено] ")
            appendLine(n.text.trim().replace("\n", "\n   "))
            appendLine("   ${dateOf(n.createdAt)}" + if (n.where.isNotBlank()) " · ${n.where}" else "")
        }
    }
}

/** Header button that opens "Проблемы и идеи"; the badge shows how many open notes there are. */
@Composable
fun FeedbackButton(app: AppState, withText: Boolean) {
    val open = app.feedback.count { !it.done }
    val tip = "Проблемы и идеи: записать, что не нравится, работает не так или чего не хватает"
    if (withText) {
        Tip(tip) {
            OutlinedButton(onClick = { app.showFeedback = true }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                Icon(Icons.Outlined.Lightbulb, null); Spacer(Modifier.width(6.dp))
                Text(if (open > 0) "Проблемы и идеи · $open" else "Проблемы и идеи")
            }
        }
    } else {
        TipIconButton(tip, onClick = { app.showFeedback = true }) {
            BadgedBox(badge = { if (open > 0) Badge { Text("$open") } }) { Icon(Icons.Outlined.Lightbulb, "Проблемы и идеи") }
        }
    }
}

@Composable
fun FeedbackDialog(app: AppState, onDismiss: () -> Unit) {
    var kind by remember { mutableStateOf(FeedbackKind.PROBLEM) }
    var text by remember { mutableStateOf("") }
    var show by remember { mutableStateOf<FeedbackKind?>(null) }
    var showDone by remember { mutableStateOf(true) }
    var deleting by remember { mutableStateOf<FeedbackNote?>(null) }
    @Suppress("DEPRECATION") val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val list = app.feedback.filter { (show == null || it.kind == show) && (showDone || !it.done) }.sortedWith(compareBy<FeedbackNote> { it.done }.thenByDescending { it.createdAt })

    BigDialog("Проблемы и идеи", onDismiss, actions = {
        Tip("Скопировать весь список текстом, чтобы вставить в сообщение") {
            TextButton({ clip.setText(AnnotatedString(feedbackAsText(app.feedback, app.platform.appVersion))); app.toast("Список скопирован") }, enabled = app.feedback.isNotEmpty()) {
                Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("Скопировать всё")
            }
        }
        Tip("Сохранить весь список в текстовый файл") {
            TextButton({ scope.launch {
                val txt = feedbackAsText(app.feedback, app.platform.appVersion)
                runCatching { app.platform.saveFile("Проблемы и идеи.txt", "text/plain") { it.write(txt.toByteArray(Charsets.UTF_8)) } }
                    .onSuccess { p -> if (p != null) app.toast("Сохранено: $p") }
                    .onFailure { app.toast("Не удалось сохранить: ${it.message}", true) }
            } }, enabled = app.feedback.isNotEmpty()) { Icon(Icons.Outlined.SaveAlt, null); Spacer(Modifier.width(6.dp)); Text("Сохранить в файл") }
        }
        Button(onDismiss) { Text("Закрыть") }
    }) {
        Text("Записывайте сюда всё, что не нравится, работает не так, или что стоит добавить и расширить. Записи хранятся только на этом устройстве.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Tip("Что-то работает не так, неудобно или не нравится") { FilterChip(kind == FeedbackKind.PROBLEM, { kind = FeedbackKind.PROBLEM }, { Text("Проблема") }, leadingIcon = { Icon(Icons.Outlined.BugReport, null) }) }
            Tip("Чего не хватает: новая возможность или расширение старой") { FilterChip(kind == FeedbackKind.IDEA, { kind = FeedbackKind.IDEA }, { Text("Идея") }, leadingIcon = { Icon(Icons.Outlined.Lightbulb, null) }) }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(text, { text = it }, Modifier.weight(1f).heightIn(min = 96.dp),
                placeholder = { Text(if (kind == FeedbackKind.PROBLEM) "Что случилось и что вы ожидали? Например: при экспорте пропадает…" else "Что добавить или изменить? Например: хочу видеть…") },
                maxLines = 8)
            Tip("Добавить запись в список") {
                Button({ app.addFeedback(kind, text); text = "" }, enabled = text.isNotBlank()) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("Добавить") }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(show == null, { show = null }, { Text("Все · ${app.feedback.size}") })
            for (k in FeedbackKind.values()) FilterChip(show == k, { show = k }, { Text("${k.plural} · ${app.feedback.count { it.kind == k }}") })
            Spacer(Modifier.weight(1f))
            Tip("Показывать записи, отмеченные как решённые") {
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(showDone, { showDone = it }); Text("Решённые") }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (list.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(if (app.feedback.isEmpty()) "Пока пусто. Первая запись появится здесь." else "Нет записей по этому фильтру.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { n ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
                        Icon(if (n.kind == FeedbackKind.PROBLEM) Icons.Outlined.BugReport else Icons.Outlined.Lightbulb, n.kind.title,
                            Modifier.padding(top = 2.dp), tint = if (n.kind == FeedbackKind.PROBLEM) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(n.text, style = MaterialTheme.typography.bodyMedium, textDecoration = if (n.done) TextDecoration.LineThrough else null,
                                color = if (n.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                            Text(dateOf(n.createdAt) + if (n.where.isNotBlank()) " · ${n.where}" else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Tip(if (n.done) "Вернуть в нерешённые" else "Отметить как решённое") { Checkbox(n.done, { app.updateFeedback(n.copy(done = it)) }) }
                        TipIconButton("Удалить запись", onClick = { deleting = n }) { Icon(Icons.Outlined.Delete, "Удалить запись") }
                    }
                }
            }
        }
    }
    deleting?.let { n ->
        AlertDialog({ deleting = null }, title = { Text("Удалить запись?") }, text = { Text(n.text, maxLines = 4) },
            confirmButton = { TextButton({ app.removeFeedback(n); deleting = null }) { Text("Удалить") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Отмена") } })
    }
}
