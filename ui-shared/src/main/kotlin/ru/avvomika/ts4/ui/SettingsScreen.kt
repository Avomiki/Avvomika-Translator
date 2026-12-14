package ru.avvomika.ts4.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import ru.avvomika.ts4.core.ai.AiProfile
import ru.avvomika.ts4.core.ai.AiProvider
import ru.avvomika.ts4.core.ai.AiSettings
import ru.avvomika.ts4.core.stbl.Languages
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: AppState) {
    val st = app.settings
    var editing by remember { mutableStateOf<AiProfile?>(null) }
    Scaffold(topBar = { TopAppBar(title = { Text("Настройки") }, navigationIcon = { TipIconButton("Назад", { app.screen = if (app.session != null) Screen.EDITOR else Screen.LIBRARY }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp).widthIn(max = 900.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Внешний вид")
            Dropdown("Тема", ThemeMode.values().toList(), st.theme, { when (it) { ThemeMode.SYSTEM -> "Как в системе"; ThemeMode.LIGHT -> "Светлая"; ThemeMode.DARK -> "Тёмная" } }, { v -> app.updateSettings { it.copy(theme = v) } })
            Text("Масштаб интерфейса: ${(st.uiScale * 100).toInt()}%")
            Slider(st.uiScale, { v -> app.updateSettings { it.copy(uiScale = (Math.round(v * 20) / 20f)) } }, valueRange = 0.8f..1.5f)
            Text("Размер шрифта в списке строк: ${st.listFontSize}")
            Slider(st.listFontSize.toFloat(), { v -> app.updateSettings { it.copy(listFontSize = v.toInt()) } }, valueRange = 10f..20f, steps = 9)
            Text("Размер шрифта при редактировании строки: ${st.editorFontSize}")
            Slider(st.editorFontSize.toFloat(), { v -> app.updateSettings { it.copy(editorFontSize = v.toInt()) } }, valueRange = 12f..26f, steps = 13)
            LabeledSwitch("Открывать строку в отдельном окне по двойному щелчку (иначе — панель под списком)", st.editInWindow, { v -> app.updateSettings { it.copy(editInWindow = v) } })
            LabeledSwitch("Показывать ключи строк", st.showKeys, { v -> app.updateSettings { it.copy(showKeys = v) } })

            SectionTitle("Перевод")
            Dropdown("Язык оригинала по умолчанию", Languages.all.map { it.code }, st.sourceLanguage, { c -> Languages.byCode(c)?.nameRu ?: "" }, { v -> app.updateSettings { it.copy(sourceLanguage = v) } })
            Dropdown("Язык перевода по умолчанию", Languages.all.map { it.code }, st.targetLanguage, { c -> Languages.byCode(c)?.nameRu ?: "" }, { v -> app.updateSettings { it.copy(targetLanguage = v) } })
            OutlinedTextField(st.fileNameTemplate, { v -> app.updateSettings { it.copy(fileNameTemplate = v) } }, Modifier.fillMaxWidth(), label = { Text("Шаблон имени файла для новых проектов") }, singleLine = true,
                supportingText = { Text("{name}, {lang}, {locale}, {version}. По умолчанию: !{name}_Avvomika_{lang}") })
            LabeledSwitch("Переходить к следующей строке после подтверждения", st.autoAdvance, { v -> app.updateSettings { it.copy(autoAdvance = v) } })
            LabeledSwitch("Заполнять из памяти переводов при открытии мода (100% совпадения)", st.autoFillFromTm, { v -> app.updateSettings { it.copy(autoFillFromTm = v) } })
            Text("Автосохранение через ${st.autosaveSeconds} с после изменения")
            Slider(st.autosaveSeconds.toFloat(), { v -> app.updateSettings { it.copy(autosaveSeconds = v.toInt()) } }, valueRange = 1f..30f)

            SectionTitle("ИИ и машинный перевод")
            Text("Ключи API хранятся в защищённом хранилище устройства (Android Keystore / зашифрованный файл на ПК) и не попадают в проекты, архивы и экспорт.", style = MaterialTheme.typography.bodySmall)
            for (p in st.ai.profiles) OutlinedCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(st.ai.active?.id == p.id, { app.updateSettings { it.copy(ai = it.ai.copy(activeProfileId = p.id)) } })
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleSmall)
                        Text(p.provider.title + (if (p.model.isNotBlank()) " · ${p.model}" else "") + (if (p.provider.needsKey && app.platform.secrets.get("ai.${p.id}").isNullOrBlank()) " · ключ не задан" else ""), style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton({ editing = p }) { Text("Изменить") }
                    TipIconButton("Удалить", { app.platform.secrets.remove("ai.${p.id}"); app.updateSettings { it.copy(ai = it.ai.copy(profiles = it.ai.profiles - p)) } }) { Icon(Icons.Default.Delete, "Удалить") }
                }
            }
            OutlinedButton({ editing = AiProfile(UUID.randomUUID().toString(), "Claude", AiProvider.ANTHROPIC) }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Добавить подключение") }
            OutlinedTextField(if (st.ai.spendLimitUsd == 0.0) "" else st.ai.spendLimitUsd.toString(), { v -> app.updateSettings { it.copy(ai = it.ai.copy(spendLimitUsd = v.replace(',', '.').toDoubleOrNull() ?: 0.0)) } },
                label = { Text("Лимит расходов на одно задание, $ (пусто — без лимита)") }, singleLine = true)
            Text("Потрачено всего (оценка): $" + "%.2f".format(st.ai.spentTotalUsd), style = MaterialTheme.typography.bodySmall)
            Text("Системный промпт", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(st.ai.systemPrompt, { v -> app.updateSettings { it.copy(ai = it.ai.copy(systemPrompt = v)) } }, Modifier.fillMaxWidth(), minLines = 6, maxLines = 16)
            TextButton({ app.updateSettings { it.copy(ai = it.ai.copy(systemPrompt = AiSettings.DEFAULT_SYSTEM_PROMPT)) } }) { Text("Вернуть промпт по умолчанию") }

            SectionTitle("Обновления")
            Text("Установлена версия ${app.platform.appVersion}", style = MaterialTheme.typography.bodyMedium)
            LabeledSwitch("Проверять обновления автоматически", st.autoCheckUpdates, { v -> app.updateSettings { it.copy(autoCheckUpdates = v) } })
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ app.checkForUpdates(manual = true) }, enabled = !app.checkingUpdates && app.updateProgress == null) { Text("Проверить сейчас") }
                Spacer(Modifier.width(12.dp))
                if (app.checkingUpdates) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else app.lastUpdateResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            Text("Новая версия скачивается с GitHub, проверяется по контрольной сумме и устанавливается поверх старой. Проекты, память переводов, словари и ключи при обновлении не затрагиваются.", style = MaterialTheme.typography.bodySmall)

            SectionTitle("Данные")
            Text("Папка данных: ${app.platform.dataDir.absolutePath}", style = MaterialTheme.typography.bodySmall)
            Text("Перенос между ПК и планшетом: в библиотеке выделите проекты → «Архив для переноса» (.avvproj), на другом устройстве — «Импорт архива». Память переводов и словарь переносятся вместе с архивом.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Text("$APP_NAME. Основано на идеях и форматах The Sims 4 Translator (voky1, MIT). Работа с DBPF/STBL проверена на совместимость с Sims 4 Toolkit (MIT).", style = MaterialTheme.typography.bodySmall)
        }
    }
    editing?.let { p -> AiProfileDialog(app, p, { editing = null }) { np, key ->
        if (key != null) { if (key.isBlank()) app.platform.secrets.remove("ai.${np.id}") else app.platform.secrets.put("ai.${np.id}", key.trim()) }
        app.updateSettings { s -> val l = s.ai.profiles; s.copy(ai = s.ai.copy(profiles = if (l.any { it.id == np.id }) l.map { if (it.id == np.id) np else it } else l + np, activeProfileId = if (s.ai.profiles.none { it.id == s.ai.activeProfileId }) np.id else s.ai.activeProfileId)) }
        editing = null
    } }
}

@Composable
private fun AiProfileDialog(app: AppState, initial: AiProfile, onDismiss: () -> Unit, onSave: (AiProfile, String?) -> Unit) {
    var p by remember { mutableStateOf(initial) }
    var key by remember { mutableStateOf<String?>(null) }
    val hasKey = remember { !app.platform.secrets.get("ai.${initial.id}").isNullOrBlank() }
    AlertDialog(onDismiss, title = { Text("Подключение") }, confirmButton = { TextButton({ onSave(p, key) }) { Text("Сохранить") } }, dismissButton = { TextButton(onDismiss) { Text("Отмена") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Dropdown("Сервис", AiProvider.values().toList(), p.provider, { it.title }, { v -> p = p.copy(provider = v, model = v.defaultModel, baseUrl = v.defaultBaseUrl, name = if (p.name == p.provider.title || p.name == "Claude") v.title else p.name) })
                OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text("Название") }, singleLine = true)
                if (p.provider.isLlm) OutlinedTextField(p.model, { p = p.copy(model = it) }, label = { Text("Модель") }, singleLine = true)
                OutlinedTextField(p.baseUrl, { p = p.copy(baseUrl = it) }, label = { Text("Адрес API") }, singleLine = true)
                if (p.provider.needsKey || p.provider == AiProvider.OPENAI_COMPATIBLE) OutlinedTextField(key ?: "", { key = it }, label = { Text(if (hasKey) "Ключ API (сохранён; введите, чтобы заменить)" else "Ключ API") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                if (p.provider == AiProvider.MYMEMORY) OutlinedTextField(p.email, { p = p.copy(email = it) }, label = { Text("E-mail для MyMemory (необязательно)") }, singleLine = true)
                if (p.provider.isLlm) {
                    Text("Цены (USD за 1 млн токенов) — введите по тарифу вашего сервиса; используются только для оценки стоимости.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(p.inputPricePerM.toString(), { v -> p = p.copy(inputPricePerM = v.replace(',', '.').toDoubleOrNull() ?: 0.0) }, Modifier.weight(1f), label = { Text("Вход") }, singleLine = true)
                        OutlinedTextField(p.outputPricePerM.toString(), { v -> p = p.copy(outputPricePerM = v.replace(',', '.').toDoubleOrNull() ?: 0.0) }, Modifier.weight(1f), label = { Text("Выход") }, singleLine = true)
                    }
                    OutlinedTextField(p.batchSize.toString(), { v -> p = p.copy(batchSize = v.toIntOrNull()?.coerceIn(1, 200) ?: p.batchSize) }, label = { Text("Строк в одном запросе") }, singleLine = true)
                }
                if (p.provider == AiProvider.GOOGLE_FREE) Text("Неофициальный бесплатный адрес Google: может перестать работать или ограничить запросы.", style = MaterialTheme.typography.bodySmall, color = LocalExtra.current.warning)
            }
        })
}
