package ru.avvomika.ts4.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import ru.avvomika.ts4.core.model.EntryStatus
import ru.avvomika.ts4.core.model.ProjectStatus
import ru.avvomika.ts4.core.validate.TokenKind
import ru.avvomika.ts4.core.validate.Tokens

/** Highlights game tokens. [stbl] text uses literal \n; it is shown as ↵ + line break. */
fun highlight(stbl: String, ex: ExtraColors, query: String = "", queryBg: Color = Color.Unspecified): AnnotatedString = buildAnnotatedString {
    var last = 0
    val tokens = Tokens.scan(stbl)
    fun plain(s: String) {
        if (query.isBlank()) { append(s); return }
        var i = 0
        while (true) {
            val j = s.indexOf(query, i, ignoreCase = true)
            if (j < 0) { append(s.substring(i)); break }
            append(s.substring(i, j))
            withStyle(SpanStyle(background = queryBg)) { append(s.substring(j, j + query.length)) }
            i = j + query.length
        }
    }
    for (t in tokens) {
        plain(stbl.substring(last, t.start))
        when (t.kind) {
            TokenKind.LINEBREAK -> withStyle(SpanStyle(color = ex.tokenBreak)) { append("↵\n") }
            TokenKind.VARIABLE -> withStyle(SpanStyle(color = ex.tokenVar, fontWeight = FontWeight.SemiBold)) { append(t.text) }
            TokenKind.GENDER -> withStyle(SpanStyle(color = ex.tokenGender, fontWeight = FontWeight.SemiBold)) { append(t.text) }
            TokenKind.TAG -> withStyle(SpanStyle(color = ex.tokenTag)) { append(t.text) }
        }
        last = t.end
    }
    plain(stbl.substring(last))
}

/** Same colouring for the editable field (editor text has real line breaks, so no length change). */
class TokenVisualTransformation(private val ex: ExtraColors) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        val out = buildAnnotatedString {
            append(s)
            for (t in Tokens.scan(s)) {
                val style = when (t.kind) {
                    TokenKind.VARIABLE -> SpanStyle(color = ex.tokenVar, fontWeight = FontWeight.SemiBold)
                    TokenKind.GENDER -> SpanStyle(color = ex.tokenGender, fontWeight = FontWeight.SemiBold)
                    TokenKind.TAG -> SpanStyle(color = ex.tokenTag)
                    TokenKind.LINEBREAK -> SpanStyle(color = ex.tokenBreak)
                }
                addStyle(style, t.start, t.end)
            }
        }
        return TransformedText(out, OffsetMapping.Identity)
    }
}

fun statusTitle(s: EntryStatus) = ru.avvomika.ts4.core.report.statusTitle(s)

@Composable
fun statusColor(s: EntryStatus): Color {
    val ex = LocalExtra.current
    return when (s) {
        EntryStatus.UNTRANSLATED -> ex.statusNew
        EntryStatus.TRANSLATED -> ex.statusTranslated
        EntryStatus.REVIEW -> ex.statusReview
        EntryStatus.APPROVED -> ex.statusApproved
    }
}

fun projectStatusTitle(s: ProjectStatus) = when (s) {
    ProjectStatus.NEW -> "Новый"
    ProjectStatus.IN_PROGRESS -> "В процессе"
    ProjectStatus.NEEDS_REVIEW -> "Требует проверки"
    ProjectStatus.READY -> "Готов"
    ProjectStatus.NEEDS_UPDATE -> "Требует обновления"
}

@Composable
fun projectStatusColor(s: ProjectStatus): Color = when (s) {
    ProjectStatus.NEW -> MaterialTheme.colorScheme.tertiary
    ProjectStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary
    ProjectStatus.NEEDS_REVIEW -> MaterialTheme.colorScheme.secondary
    ProjectStatus.READY -> LocalExtra.current.statusApproved
    ProjectStatus.NEEDS_UPDATE -> LocalExtra.current.warning
}

@Composable
fun Pill(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.background(color.copy(alpha = 0.16f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 3.dp)) {
        Text(text, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = modifier.padding(top = 12.dp, bottom = 6.dp))

@Composable
fun LabeledSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit, hint: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

@Composable
fun <T> Dropdown(label: String, items: List<T>, selected: T, title: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
            Text(if (label.isEmpty()) title(selected) else "$label: ${title(selected)}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(androidx.compose.material.icons.Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) {
            for (i in items) DropdownMenuItem(text = { Text(title(i)) }, onClick = { open = false; onSelect(i) },
                leadingIcon = if (i == selected) { { Icon(androidx.compose.material.icons.Icons.Default.Check, null) } } else null)
        }
    }
}


/** The app icon picture from the platform; without one, a simple drawn logo (emerald tile, lilac bubble, "A → Я"). */
@Composable
fun AppLogo(icon: androidx.compose.ui.graphics.ImageBitmap?, size: androidx.compose.ui.unit.Dp) {
    if (icon != null) { androidx.compose.foundation.Image(icon, null, Modifier.size(size)); return }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            drawRoundRect(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Emerald.Emerald500, Emerald.Emerald900)), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.22f))
            drawRoundRect(Emerald.Lilac300, topLeft = androidx.compose.ui.geometry.Offset(w * 0.42f, w * 0.40f), size = androidx.compose.ui.geometry.Size(w * 0.44f, w * 0.36f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.08f))
            val path = androidx.compose.ui.graphics.Path().apply { moveTo(w * 0.70f, w * 0.75f); lineTo(w * 0.80f, w * 0.88f); lineTo(w * 0.80f, w * 0.75f); close() }
            drawPath(path, Emerald.Lilac300)
        }
        val d = androidx.compose.ui.platform.LocalDensity.current
        val fs = with(d) { (size * 0.30f).toSp() }
        Text("A", color = androidx.compose.ui.graphics.Color.White, fontSize = fs, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopStart).padding(start = size * 0.16f, top = size * 0.08f))
        Text("Я", color = Emerald.Emerald900, fontSize = fs, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopStart).padding(start = size * 0.53f, top = size * 0.37f))
    }
}
