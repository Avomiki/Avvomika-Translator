package ru.avvomika.ts4.ui

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The name shown in the window title, the header and "About". Not final yet: change it here only. */
const val APP_NAME = "Translator TS4 Avvomika"

/** Shows [text] in a small hint when the pointer rests on [content] (on a tablet: on a long press). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tip(text: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(text) } },
        state = rememberTooltipState(),
        content = content,
    )
}

/** An icon-only button with a hover hint; [tip] is also read out by screen readers through the icon's description. */
@Composable
fun TipIconButton(tip: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    Tip(tip) { IconButton(onClick = onClick, modifier = modifier, enabled = enabled, content = content) }
}
