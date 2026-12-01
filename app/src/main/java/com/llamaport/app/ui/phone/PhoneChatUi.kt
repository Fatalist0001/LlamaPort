@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.llamaport.app.ui.phone

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.llamaport.app.R
import com.llamaport.app.UiState
import com.llamaport.app.cloud.CloudProvider
import com.llamaport.app.cloud.CloudWire
import com.llamaport.app.phone.PhoneCoordinator
import com.llamaport.app.phone.PhonePhase
import com.llamaport.app.phone.PhoneState
import com.llamaport.app.phone.PhoneTrust
import com.llamaport.app.phone.phoneBinding
import com.llamaport.app.phone.phoneEndpoint
import com.llamaport.app.ui.components.Eyebrow
import com.llamaport.app.ui.components.Hairline
import com.llamaport.app.ui.components.ObsidianButton
import com.llamaport.app.ui.components.ObsidianButtonStyle
import com.llamaport.app.ui.glass.LiquidBottomSheet
import com.llamaport.app.ui.glass.LiquidCustomDialog
import com.llamaport.app.ui.theme.MonoBody
import com.llamaport.app.ui.theme.MonoSmall
import com.llamaport.app.ui.theme.ObsidianTheme
import com.llamaport.app.ui.theme.PillShape

private const val TASK_LIMIT = 6000
private const val QUESTION_LIMIT = 4000

internal fun UiState.phoneProvider(): CloudProvider? {
    val ref = activeCloud ?: return null
    return providers.firstOrNull { it.id == ref.providerId && ref.modelId in it.models }
}

/** Identity of one *opening* of the sheet, never a saved capability. Do not log provider credentials. */
internal class PhoneStartRequest private constructor(
    private val sessionId: String,
    private val provider: CloudProvider,
    val modelId: String,
    val initialTask: String,
    val continuesHistory: Boolean,
) {
    val providerName = provider.name
    val endpoint = phoneEndpoint(provider.baseUrl)?.let(CloudWire::chatEndpoint)
    private val verified = provider.canSeeScreen(modelId)
    val offersImages = Build.VERSION.SDK_INT >= 30 && verified

    fun matches(current: UiState): Boolean {
        val now = current.phoneProvider() ?: return false
        return current.sessionsLoaded && current.activeSessionId == sessionId && current.activeCloud?.modelId == modelId &&
            now.id == provider.id && now.name == providerName && now.baseUrl == provider.baseUrl &&
            now.apiKey == provider.apiKey && now.canSeeScreen(modelId) == verified
    }

    companion object {
        fun open(current: UiState): PhoneStartRequest? {
            val ref = current.activeCloud ?: return null
            val provider = current.phoneProvider() ?: return null
            val chat = current.sessions.firstOrNull { it.id == current.activeSessionId } ?: return null
            if (!current.sessionsLoaded || current.generating || current.loadingModel) return null
            return PhoneStartRequest(chat.id, provider, ref.modelId, current.input,
                chat.isPhone && chat.phoneBinding == phoneBinding(provider, ref.modelId))
        }
    }
}

/** Normal input stays normal. The second mode always starts with a consent sheet, not a send. */
@Composable
internal fun PhoneIdleBar(
    phoneChat: Boolean,
    cloud: Boolean,
    enabled: Boolean,
    onStart: () -> Unit,
    onNewChat: () -> Unit,
    onChooseModel: () -> Unit,
) {
    if (!cloud && !phoneChat) return
    val p = ObsidianTheme.palette
    Column(Modifier.fillMaxWidth().background(p.surface).padding(horizontal = 12.dp, vertical = 4.dp)) {
        if (phoneChat) {
            Text(
                if (cloud) "История агента телефона" else "История агента · только просмотр. Для новой задачи выберите облачную модель.",
                style = MaterialTheme.typography.bodySmall, color = p.textSecondary,
                modifier = Modifier.padding(start = 4.dp, top = 3.dp, bottom = 3.dp),
            )
        }
        FlowRow(modifier = if (phoneChat) Modifier else Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (phoneChat) {
                PhoneAction("Новый обычный чат", onNewChat, enabled = enabled)
                if (cloud) PhoneAction("Новая задача", onStart, enabled = enabled, accent = true)
                else PhoneAction("Выбрать облако", onChooseModel, enabled = enabled)
            } else {
                PhoneAction("Обычный чат", {}, selected = true)
                PhoneAction("Агент телефона", onStart, enabled = enabled, selected = false)
            }
        }
    }
}

@Composable
internal fun PhoneStartSheet(
    request: PhoneStartRequest?,
    ui: UiState,
    phoneState: State<PhoneState>,
    onDismiss: () -> Unit,
    onStart: (PhoneStartRequest, String, PhoneTrust, Boolean) -> Unit,
) {
    LiquidBottomSheet(visible = request != null, onDismissRequest = onDismiss) {
        if (request != null) key(request) {
            // This also keeps the TextField's internal editable state out of the Activity bundle.
            CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                val phone = phoneState.value
                val matches = request.matches(ui) && !phone.active
                var revoked by remember { mutableStateOf(false) }
                LaunchedEffect(matches) { if (!matches) revoked = true }
                if (!matches || revoked) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Согласие недействительно", style = MaterialTheme.typography.titleLarge)
                        Note("Чат или параметры облачной модели изменились. Закройте эту форму и проверьте получателя заново.")
                        ObsidianButton("Закрыть", onDismiss)
                    }
                } else {
                    ConsentForm(request, phone.connected, ui.pendingAttachments.isNotEmpty(), ui.generating || ui.loadingModel,
                        onDismiss = onDismiss, onStart = { task, trust, images -> onStart(request, task, trust, images) })
                }
            }
        }
    }
}

@Composable
private fun ConsentForm(
    request: PhoneStartRequest,
    connected: Boolean,
    hasAttachments: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onStart: (String, PhoneTrust, Boolean) -> Unit,
) {
    var task by remember { mutableStateOf(request.initialTask) }
    var trust by remember { mutableStateOf(PhoneTrust.READ_ONLY) }
    var images by remember { mutableStateOf(false) }
    // Consent survives a brief service blink: the Start button is already gated on `problem`,
    // and re-ticking the box on every reconnect would look like the app lost the user's choice.
    var consent by remember(task, trust, images) { mutableStateOf(false) }
    // A dangerous level is never one tap away: it needs its own acknowledgement, which is dropped
    // again the moment the user switches the level back.
    var autonomousAck by remember(trust) { mutableStateOf(false) }
    var settingsError by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val p = ObsidianTheme.palette
    val service = stringResource(R.string.phone_accessibility_label)
    val problem = when {
        request.endpoint == null -> "Безопасный HTTPS-адрес недоступен. Исправьте адрес в настройках провайдера."
        hasAttachments -> "Уберите вложения из обычного чата: агент работает без вложений."
        busy -> "Дождитесь окончания загрузки или ответа модели."
        !connected -> "Для запуска вручную включите службу в настройках Android."
        task.isBlank() -> "Опишите задачу для агента."
        task.length > TASK_LIMIT -> "Сократите задачу до $TASK_LIMIT символов."
        else -> null
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Eyebrow("Разрешение на одну задачу")
        Text("Агент телефона", style = MaterialTheme.typography.headlineSmall, color = p.textPrimary)
        OutlinedTextField(task, { if (task != it) { consent = false; task = it } }, modifier = Modifier.fillMaxWidth(), maxLines = 4,
            label = { Text("Что сделать на телефоне?") }, isError = task.length > TASK_LIMIT,
            shape = MaterialTheme.shapes.small)
        Text("Кому будут переданы данные", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.fillMaxWidth().background(p.card, MaterialTheme.shapes.medium)
            .border(1.dp, p.hairline, MaterialTheme.shapes.medium).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            RecipientLine("Провайдер", request.providerName)
            RecipientLine("HTTPS-адрес запроса", request.endpoint ?: "Недоступен")
            RecipientLine("Модель", request.modelId)
        }
        Note("Провайдер получит вашу задачу и видимый текст из других приложений, в том числе открытых уведомлений. На экране могут оказаться личные сообщения, имена и другие данные. Это облачная обработка, а не локальный GGUF.")
        Note(if (request.continuesHistory)
            "Задача продолжит этот чат. Этому же провайдеру и модели будут переданы до восьми последних реплик пользователя и агента. Для задачи без истории откройте новый обычный чат."
        else "Будет создан отдельный чат агента. История текущего чата и его вложения не отправляются.")
        Hairline()
        Text("Доступ к телефону", style = MaterialTheme.typography.titleMedium)
        Note(if (connected) "Служба «$service» подключена. Отключить её можно в специальных возможностях Android."
            else "В разделе «Специальные возможности» Android сами включите службу «$service» и вернитесь сюда. Включение службы не запускает задачу.")
        ObsidianButton("Открыть спецвозможности Android", {
            consent = false
            settingsError = false
            try {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                settingsError = true
            } catch (_: SecurityException) {
                settingsError = true
            }
        }, style = ObsidianButtonStyle.Secondary)
        if (settingsError) Note("Не удалось открыть настройки. Откройте «Специальные возможности» вручную.", error = true)
        Text("Права агента на эту задачу", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.selectableGroup()) {
            TrustChoice("Чтение и навигация", "Открывать приложения, читать экран и прокручивать. Без ввода и изменения данных.",
                trust == PhoneTrust.READ_ONLY) { consent = false; trust = PhoneTrust.READ_ONLY }
            TrustChoice("Полный ввод", "В том числе нажатия и ввод текста. Перед необратимым действием проверьте точное приложение, цель, получателя и содержимое. Разрешение даётся отдельно на один шаг.",
                trust == PhoneTrust.FULL_INPUT) { consent = false; trust = PhoneTrust.FULL_INPUT }
            TrustChoice("Автономный режим — опасно", "Агент действует сам, без подтверждений: отправляет сообщения от вашего имени, удаляет данные, меняет настройки, может оформить покупку или позвонить. Уровень чтения при этом не ограничивает.",
                trust == PhoneTrust.AUTONOMOUS) { consent = false; trust = PhoneTrust.AUTONOMOUS }
        }
        if (trust == PhoneTrust.AUTONOMOUS) {
            Note("Оставьте телефон под наблюдением: остановить агента можно только кнопкой «Стоп» рядом с роботом.", error = true)
            CheckLine("Понимаю риск и разрешаю агенту действовать без подтверждений.", autonomousAck) { autonomousAck = it }
        }
        Hairline()
        if (request.offersImages) {
            CheckLine("Разрешить снимки экрана для этой задачи", images) { consent = false; images = it }
            Note(if (Build.VERSION.SDK_INT in 30..33)
                "На Android 11–13 снимок может охватить весь экран. Перед отправкой каждого кадра вы увидите его и сможете разрешить или отклонить передачу."
            else "Агент сможет отправлять снимки содержимого активного окна этой модели, когда текста экрана недостаточно.")
        } else {
            Note(if (Build.VERSION.SDK_INT < 30) "Снимки отключены: нужен Android 11 или новее. Доступен текст экрана."
                else "Снимки отключены: приём изображений не подтверждён для этой модели. Доступен текст экрана.")
        }
        Hairline()
        val allowed = consent && problem == null && (trust != PhoneTrust.AUTONOMOUS || autonomousAck)
        CheckLine("Разрешаю передавать указанные данные этому провайдеру с выбранными правами только для этой задачи.", consent,
            enabled = problem == null) { consent = it }
        if (problem != null) Note(problem, error = true)
        ObsidianButton("Начать задачу", {
            if (allowed) {
                consent = false
                onStart(task, trust, images && request.offersImages)
            }
        }, enabled = allowed)
        ObsidianButton("Отмена", onDismiss, style = ObsidianButtonStyle.Ghost)
    }
}

@Composable
private fun RecipientLine(label: String, value: String) {
    Eyebrow(label, tick = false)
    // Do not let an endpoint or model name hide the trailing destination with bidi controls.
    val visible = remember(value) { buildString {
        value.forEach { c ->
            if (c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt() || c == '\u2028' || c == '\u2029')
                append("\\u" + c.code.toString(16).padStart(4, '0')) else append(c)
        }
    } }
    Text(visible, style = MonoBody, color = ObsidianTheme.palette.textPrimary)
}

@Composable
private fun TrustChoice(label: String, detail: String, selected: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
        .selectable(selected, role = Role.RadioButton, onClick = onSelect).padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        RadioButton(selected, onClick = null)
        Column {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Note(detail)
        }
    }
}

@Composable
private fun CheckLine(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
        .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
        .heightIn(min = 48.dp).padding(6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = if (enabled) ObsidianTheme.palette.textPrimary else ObsidianTheme.palette.textSecondary)
    }
}

@Composable
internal fun PhoneRunHeader(modelLabel: String?) {
    val p = ObsidianTheme.palette
    Column(Modifier.fillMaxWidth().background(p.surface).windowInsetsPadding(WindowInsets.statusBars)
        .padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Eyebrow("Агент телефона · активная задача")
        Text(modelLabel?.ifBlank { null } ?: "Облачная модель", style = MaterialTheme.typography.titleMedium,
            color = p.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun PhoneRunDock(coordinator: PhoneCoordinator, phoneState: State<PhoneState>, chatId: String?) {
    val phone = phoneState.value
    if (!phone.active) return
    val run = phone.runId
    val owner = phone.sessionId
    val inChat = owner != null && owner == chatId
    // Check the coordinator synchronously, not the last Compose frame. The overlay can also act.
    fun current() = coordinator.state.value.takeIf { run != null && it.runId == run && it.sessionId == owner && it.active }
    val stop = { if (current() != null) coordinator.stop() }
    var asking by remember(run, chatId) { mutableStateOf(false) }
    val prompt = phone.confirmation
    val nonce = phone.approvalId
    val pending = inChat && phone.phase == PhonePhase.CONFIRMING && !prompt.isNullOrBlank() && nonce > 0
    var reviewing by remember(run, nonce, prompt) { mutableStateOf(false) }
    var consumed by remember(run, nonce) { mutableStateOf(false) }
    fun matchingApproval(): Boolean {
        val now = current() ?: return false
        return pending && !consumed && now.phase == PhonePhase.CONFIRMING && now.approvalId == nonce && now.confirmation == prompt
    }
    fun decide(allow: Boolean) {
        if (!matchingApproval() || (allow && !reviewing)) return
        consumed = true
        reviewing = false
        coordinator.decide(nonce, allow)
    }
    LaunchedEffect(phone.phase, phone.busyQuestion) { if (phone.phase != PhonePhase.PAUSED || phone.busyQuestion) asking = false }
    Column(Modifier.fillMaxWidth().background(ObsidianTheme.palette.surface).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val phase = when (phone.phase) {
            PhonePhase.CONFIRMING -> "Подтверждение шага"
            PhonePhase.PAUSED -> if (phone.busyQuestion) "На паузе · ответ на вопрос" else "На паузе"
            else -> "Задача выполняется"
        }
        Eyebrow(if (phone.trust == PhoneTrust.AUTONOMOUS) "$phase · автономно" else phase,
            color = if (phone.trust == PhoneTrust.AUTONOMOUS) ObsidianTheme.palette.error else ObsidianTheme.palette.textMuted)
        if (phone.trust == PhoneTrust.AUTONOMOUS) {
            Text("БЕЗ ПОДТВЕРЖДЕНИЙ · отправка, удаление и покупки выполняются сразу",
                style = MonoSmall, color = ObsidianTheme.palette.error)
        }
        Text(if (inChat) phone.bubble else "Открывается чат задачи…", style = MaterialTheme.typography.bodySmall,
            color = ObsidianTheme.palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PhoneAction("Стоп", stop, destructive = true)
            if (inChat) {
                PhoneAction("Задать вопрос", {
                    val now = current()
                    if (now != null && !now.busyQuestion) {
                        coordinator.pause() // Pauses on opening, not after typing. Closing never resumes.
                        if (current()?.phase == PhonePhase.PAUSED) asking = true
                    }
                }, enabled = !phone.busyQuestion)
                if (phone.phase == PhonePhase.PAUSED) PhoneAction("Продолжить", {
                    val now = current()
                    if (now?.phase == PhonePhase.PAUSED && !now.busyQuestion) coordinator.resume()
                }, enabled = !phone.busyQuestion, accent = true)
                if (pending) {
                    PhoneAction("Проверить действие", { if (matchingApproval()) reviewing = true }, enabled = !consumed, accent = true)
                    PhoneAction("Отклонить", { decide(false) }, enabled = !consumed)
                }
            }
        }
    }
    if (asking && inChat && phone.phase == PhonePhase.PAUSED && !phone.busyQuestion) {
        LiquidCustomDialog(onDismissRequest = { asking = false }) {
            CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                var question by remember(run) { mutableStateOf("") }
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Eyebrow("Задача на паузе")
                    Text("Вопрос агенту", style = MaterialTheme.typography.titleLarge)
                    Note("Агент ответит по уже известным данным, без новых чтений и действий. Для продолжения задачи нажмите «Продолжить» отдельно.")
                    OutlinedTextField(question, { question = it }, modifier = Modifier.fillMaxWidth(), maxLines = 3,
                        label = { Text("Ваш вопрос") }, isError = question.length > QUESTION_LIMIT, shape = MaterialTheme.shapes.small)
                    if (question.length > QUESTION_LIMIT) Note("Сократите вопрос до $QUESTION_LIMIT символов.", error = true)
                    ObsidianButton("Спросить", {
                        val now = current()
                        if (asking && now?.phase == PhonePhase.PAUSED && !now.busyQuestion && question.isNotBlank() && question.length <= QUESTION_LIMIT) {
                            asking = false
                            coordinator.ask(question)
                        }
                    }, enabled = question.isNotBlank() && question.length <= QUESTION_LIMIT)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PhoneAction("Закрыть", { asking = false })
                        PhoneAction("Стоп", stop, destructive = true)
                    }
                }
            }
        }
    }
    if (reviewing && pending && !consumed && prompt != null) {
        LiquidCustomDialog(onDismissRequest = { reviewing = false }) {
            key(run, nonce) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Eyebrow("Разрешение на один шаг")
                    Text("Выполнить действие?", style = MaterialTheme.typography.titleLarge)
                    // Nothing elided or parsed as Markdown; the approval buttons follow the entire prompt.
                    Text(prompt, style = MonoBody)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PhoneAction("Отклонить", { decide(false) })
                        PhoneAction("Разрешить один раз", { decide(true) }, accent = true)
                        PhoneAction("Стоп", stop, destructive = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String, error: Boolean = false) {
    val p = ObsidianTheme.palette
    Text(text, style = MaterialTheme.typography.bodySmall, color = if (error) p.error else p.textSecondary)
}

/** Intrinsically sized, wrapping, static controls: no moving approval buttons under a finger. */
@Composable
private fun PhoneAction(
    text: String, onClick: () -> Unit, enabled: Boolean = true, accent: Boolean = false,
    destructive: Boolean = false, selected: Boolean? = null,
) {
    val p = ObsidianTheme.palette
    val color = when { !enabled -> p.textMuted; destructive -> p.error; else -> p.textPrimary }
    val rim = when { destructive -> p.error; accent || selected == true -> p.silver; else -> p.hairlineStrong }
    val click = if (selected != null) Modifier.selectable(selected, enabled, role = Role.Tab, onClick = onClick)
        else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    Row(Modifier.heightIn(min = 48.dp).clip(PillShape).then(click).padding(vertical = 4.dp)
        .background(if (destructive) p.error.copy(alpha = 0.12f) else p.nested, PillShape)
        .border(1.dp, rim.copy(alpha = if (enabled) 0.58f else 0.28f), PillShape).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
    }
}
