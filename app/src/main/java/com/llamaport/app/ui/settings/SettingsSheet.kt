package com.llamaport.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.llamaport.app.Settings
import com.llamaport.app.cloud.CloudCompat
import com.llamaport.app.UiState
import com.llamaport.app.formatRam
import com.llamaport.app.formatSize
import com.llamaport.app.ui.AppIcons
import com.llamaport.app.ui.components.Eyebrow
import com.llamaport.app.ui.components.Hairline
import com.llamaport.app.ui.components.ObsidianButton
import com.llamaport.app.ui.components.ObsidianButtonStyle
import com.llamaport.app.ui.components.ObsidianChip
import com.llamaport.app.ui.components.ObsidianSlider
import com.llamaport.app.ui.components.ObsidianSwitch
import com.llamaport.app.ui.components.ObsidianTag
import com.llamaport.app.ui.components.StateDot
import com.llamaport.app.ui.glass.GlassLightMode
import com.llamaport.app.ui.glass.GlassPreset
import com.llamaport.app.ui.glass.GlassSettings
import com.llamaport.app.ui.glass.RimMode
import com.llamaport.app.ui.glass.LiquidBackdropHost
import com.llamaport.app.ui.glass.LocalGlassSettings
import com.llamaport.app.ui.glass.liquidGlass
import com.llamaport.app.ui.glass.rememberLiquidPressState
import com.llamaport.app.ui.models.CloudCompatControls
import com.llamaport.app.ui.motion.LocalReducedMotion
import com.llamaport.app.ui.motion.MotionTokens
import com.llamaport.app.ui.motion.Reveal
import com.llamaport.app.ui.motion.disclosureEnter
import com.llamaport.app.ui.motion.disclosureExit
import com.llamaport.app.ui.motion.pressable
import com.llamaport.app.ui.theme.EyebrowStyle
import com.llamaport.app.ui.theme.MonoBody
import com.llamaport.app.ui.theme.MonoNumeric
import com.llamaport.app.ui.theme.MonoSmall
import com.llamaport.app.ui.theme.ObsidianTheme
import com.llamaport.app.ui.theme.PanelShape
import com.llamaport.app.ui.theme.PillShape
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

private const val MB = 1024L * 1024L

/** Upper bound of the context slider; the model metadata is only a recommendation. */
private const val CONTEXT_LIMIT = 262144

/** Quantization presets for temperature / top-p / top-k. */
private data class TemperaturePreset(
    val label: String,
    val temperature: Float,
    val topP: Float,
    val topK: Int,
)

private val TEMPERATURE_PRESETS = listOf(
    TemperaturePreset("Точно", 0.2f, 0.9f, 20),
    TemperaturePreset("Баланс", 0.7f, 0.95f, 40),
    TemperaturePreset("Творчески", 1.0f, 0.98f, 80),
)

private val CONTEXT_STEP = 64

private val BATCH_VALUES = listOf(64, 128, 256, 512, 1024, 2048)
private val UBATCH_VALUES = listOf(32, 64, 128, 256, 512)
private val THINKING_VALUES = listOf(0, 512, 1024, 2048, 4096, 8192)

private val FLASH_ATTN_LABELS = listOf("Авто", "Вкл", "Выкл")

private data class ToolOption(
    val name: String,
    val label: String,
    val description: String,
)

private val TOOL_OPTIONS = listOf(
    ToolOption("run_python", "run_python", "Python 3.12 и файлы песочницы"),
    ToolOption("list_dir", "list_dir", "Список файлов и папок"),
    ToolOption("read_file", "read_file", "Чтение файла"),
    ToolOption("write_file", "write_file", "Создание и запись файла"),
    ToolOption("edit_file", "edit_file", "Замена текста в файле"),
    ToolOption("search_files", "search_files", "Поиск по файлам"),
    ToolOption("delete_file", "delete_file", "Удаление файлов и папок"),
    ToolOption("move_file", "move_file", "Перемещение и переименование"),
    ToolOption("get_time", "get_time", "Текущие дата и время"),
    ToolOption("http_get", "http_get", "HTTP(S) GET-запрос"),
)

/** Model-loading settings. Changes take effect only on the next load/reload. */
@Composable
internal fun SettingsSheet(
    state: UiState,
    onUpdate: ((Settings) -> Settings) -> Unit,
    onReload: () -> Unit,
    onUpdateGlass: ((GlassSettings) -> GlassSettings) -> Unit = {},
) {
    val palette = ObsidianTheme.palette
    val settings = state.settings
    var memoryExpanded by rememberSaveable { mutableStateOf(true) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var glassExpanded by rememberSaveable { mutableStateOf(false) }

    SettingsPage {
        Reveal(index = 0) {
            SettingsPageHeader(title = "Настройки модели")
        }

        if (state.activeCloud != null) {
            Spacer(Modifier.height(12.dp))
            Reveal(index = 1) {
                Notice(
                    text = "Сейчас активна облачная модель — эти настройки только для локальных.",
                    color = palette.textSecondary,
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        Reveal(index = 1) {
            SettingsSection(
                index = "01",
                title = "Память и скорость",
                expanded = memoryExpanded,
                onToggle = { memoryExpanded = !memoryExpanded },
            ) {
                val kvBytes = kvEstimateBytes(state, settings.contextSize)
                val kvText = when {
                    kvBytes != null -> formatSize(kvBytes)
                    state.modelLoaded -> "≈ ${formatSize(fallbackKvBytes(state, settings.contextSize))}"
                    else -> "после загрузки модели"
                }
                val capText = if (state.modelLoaded && state.modelCap > 0) {
                    "модель: ${state.modelCap}"
                } else {
                    "макс. $CONTEXT_LIMIT"
                }
                ContextSlider(
                    contextSize = settings.contextSize,
                    description = "$capText · KV-кэш $kvText",
                    onValueChange = { value -> onUpdate { it.copy(contextSize = value) } },
                )
                val exceedsModel = state.modelLoaded && state.modelCap > 0 &&
                    settings.contextSize > state.modelCap
                if (exceedsModel || settings.contextSize > 8192) {
                    Spacer(Modifier.height(6.dp))
                    Notice(
                        text = if (exceedsModel) {
                            "Контекст больше заявленного моделью (${state.modelCap}): качество " +
                                "может снизиться, а KV-кэш может не поместиться в RAM."
                        } else {
                            "Большой контекст увеличивает KV-кэш. Если модель не поместится " +
                                "в RAM, она может быть выгружена системой."
                        },
                        color = palette.error,
                    )
                }
                val needMb = memoryNeedMb(state, settings.contextSize)
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Eyebrow(text = "оценка памяти", color = palette.textMuted, tick = false)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        if (needMb > 0) {
                            "~${formatRam(needMb)} · свободно ${formatRam(state.memAvailableMb)}"
                        } else {
                            "появится после выбора модели"
                        },
                        style = MonoSmall,
                        color = if (needMb > 0 && needMb > state.memAvailableMb) {
                            palette.error
                        } else {
                            palette.textSecondary
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(16.dp))
                SettingsSlider(
                    label = "Потоки генерации",
                    value = settings.threads.toFloat(),
                    range = 1f..8f,
                    steps = 6,
                    display = { it.roundToInt().toString() },
                    parse = { text -> text.toIntOrNull()?.coerceIn(1, 8)?.toFloat() },
                    onValueChange = { value ->
                        onUpdate { it.copy(threads = value.roundToInt().coerceIn(1, 8)) }
                    },
                )
                SettingsSlider(
                    label = "Потоки промпта",
                    value = settings.threadsBatch.toFloat(),
                    range = 1f..8f,
                    steps = 6,
                    display = { it.roundToInt().toString() },
                    parse = { text -> text.toIntOrNull()?.coerceIn(1, 8)?.toFloat() },
                    onValueChange = { value ->
                        onUpdate { it.copy(threadsBatch = value.roundToInt().coerceIn(1, 8)) }
                    },
                )
                SettingsSlider(
                    label = "Пакет промпта",
                    value = nearestIndex(BATCH_VALUES, settings.nBatch).toFloat(),
                    range = 0f..BATCH_VALUES.lastIndex.toFloat(),
                    steps = (BATCH_VALUES.size - 2).coerceAtLeast(0),
                    display = { index ->
                        "${BATCH_VALUES[index.roundToInt().coerceIn(0, BATCH_VALUES.lastIndex)]}"
                    },
                    parse = { text ->
                        text.toIntOrNull()
                            ?.let { nearestIndex(BATCH_VALUES, it) }
                            ?.toFloat()
                    },
                    onValueChange = { index ->
                        val value = BATCH_VALUES[index.roundToInt().coerceIn(0, BATCH_VALUES.lastIndex)]
                        onUpdate { it.copy(nBatch = value) }
                    },
                )
                SettingsSlider(
                    label = "Микробатч",
                    value = nearestIndex(UBATCH_VALUES, settings.nUbatch).toFloat(),
                    range = 0f..UBATCH_VALUES.lastIndex.toFloat(),
                    steps = (UBATCH_VALUES.size - 2).coerceAtLeast(0),
                    display = { index ->
                        "${UBATCH_VALUES[index.roundToInt().coerceIn(0, UBATCH_VALUES.lastIndex)]}"
                    },
                    parse = { text ->
                        text.toIntOrNull()
                            ?.let { nearestIndex(UBATCH_VALUES, it) }
                            ?.toFloat()
                    },
                    onValueChange = { index ->
                        val value = UBATCH_VALUES[index.roundToInt().coerceIn(0, UBATCH_VALUES.lastIndex)]
                        onUpdate { it.copy(nUbatch = minOf(value, it.nBatch)) }
                    },
                )

                Spacer(Modifier.height(14.dp))
                Text(
                    "Flash Attention",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(8.dp))
                FlashAttentionControl(
                    value = settings.flashAttn,
                    onChange = { index -> onUpdate { it.copy(flashAttn = index) } },
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Reveal(index = 2) {
            SettingsSection(
                index = "02",
                title = "Продвинутое",
                expanded = advancedExpanded,
                onToggle = { advancedExpanded = !advancedExpanded },
            ) {
                SwitchRow(
                    label = "mmap модели",
                    description = "Не копирует веса целиком в RAM",
                    checked = settings.useMmap,
                    onChange = { checked -> onUpdate { it.copy(useMmap = checked) } },
                )
                SwitchRow(
                    label = "KV-кэш q8_0",
                    description = "Сжимает кэш контекста вдвое (нужен Flash Attention)",
                    checked = settings.kvType == 1,
                    onChange = { checked -> onUpdate { it.copy(kvType = if (checked) 1 else 0) } },
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Reveal(index = 3) {
            GlassClaritySection(
                index = "03",
                expanded = glassExpanded,
                onToggle = { glassExpanded = !glassExpanded },
                onUpdateGlass = onUpdateGlass,
            )
        }

        // Keep the reload action reachable even when both sections are folded.
        Spacer(Modifier.height(16.dp))
        Reveal(index = 4) {
            Column {
                ObsidianButton(
                    text = "Перезагрузить модель",
                    onClick = onReload,
                    style = ObsidianButtonStyle.Secondary,
                    enabled = state.modelLoaded && state.activeCloud == null &&
                        !state.generating && !state.loadingModel,
                )

                Spacer(Modifier.height(16.dp))
                Hairline()
                Spacer(Modifier.height(10.dp))
                Eyebrow(text = "бэкенд", color = palette.textMuted, tick = false)
                Spacer(Modifier.height(3.dp))
                Text(
                    state.backendInfo.ifBlank { "llama.cpp" },
                    style = MonoSmall,
                    color = palette.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Settings captured by the next send request, without reloading the model.
 * An in-flight answer and its tool rounds continue using their original snapshot.
 */
@Composable
internal fun GenerationSettingsSheet(
    state: UiState,
    onUpdate: ((Settings) -> Settings) -> Unit,
    onUpdateCloudCompat: ((CloudCompat) -> CloudCompat) -> Unit,
    onProbeCloud: () -> Unit,
    onUpdateGlass: ((GlassSettings) -> GlassSettings) -> Unit = {},
) {
    val palette = ObsidianTheme.palette
    val settings = state.settings
    var behaviorExpanded by rememberSaveable { mutableStateOf(true) }
    var detailsExpanded by rememberSaveable { mutableStateOf(false) }
    var toolsExpanded by rememberSaveable { mutableStateOf(false) }
    var compatExpanded by rememberSaveable { mutableStateOf(true) }
    var glassExpanded by rememberSaveable { mutableStateOf(true) }
    val activeProvider = state.activeCloud?.let { ref ->
        state.providers.firstOrNull { it.id == ref.providerId }
    }
    val cloudCompat = activeProvider?.compat

    SettingsPage {
        Reveal(index = 0) {
            Column {
                SettingsPageHeader(title = "Параметры генерации")
                if (state.generating) {
                    Spacer(Modifier.height(8.dp))
                    Notice(
                        text = "Текущий ответ продолжается с прежними настройками.",
                        color = palette.textSecondary,
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Reveal(index = 1) {
            SettingsSection(
                index = "01",
                title = "Поведение",
                expanded = behaviorExpanded,
                onToggle = { behaviorExpanded = !behaviorExpanded },
            ) {
                PromptEditor(
                    value = settings.systemPrompt,
                    onValueChange = { value -> onUpdate { it.copy(systemPrompt = value) } },
                )

                Spacer(Modifier.height(16.dp))
                Text(
                    "Температура",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(9.dp))
                TemperaturePresets(
                    settings = settings,
                    onPreset = { preset ->
                        onUpdate {
                            it.copy(
                                temperature = preset.temperature,
                                topP = preset.topP,
                                topK = preset.topK,
                            )
                        }
                    },
                    onCustom = { detailsExpanded = true },
                )

                Spacer(Modifier.height(12.dp))
                Hairline()
                DetailsToggle(
                    expanded = detailsExpanded,
                    onToggle = { detailsExpanded = !detailsExpanded },
                )
                AnimatedVisibility(
                    visible = detailsExpanded,
                    enter = disclosureEnter(),
                    exit = disclosureExit(),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SettingsSlider(
                            label = "Температура",
                            value = settings.temperature,
                            range = 0f..1.5f,
                            display = { formatFloat(it, 2) },
                            parse = { text -> text.toFloatOrNull()?.coerceIn(0f, 1.5f) },
                            decimal = true,
                            onValueChange = { value ->
                                onUpdate { it.copy(temperature = roundTo(value, 100)) }
                            },
                        )
                        SettingsSlider(
                            label = "Top-P",
                            value = settings.topP,
                            range = 0.05f..1f,
                            display = { formatFloat(it, 2) },
                            parse = { text -> text.toFloatOrNull()?.coerceIn(0.05f, 1f) },
                            decimal = true,
                            onValueChange = { value ->
                                onUpdate { it.copy(topP = roundTo(value, 100)) }
                            },
                        )
                        SettingsSlider(
                            label = "Top-K",
                            description = if (cloudCompat?.topK == false) {
                                "Этот API не принимает top_k — параметр не отправляется."
                            } else {
                                null
                            },
                            enabled = cloudCompat?.topK ?: true,
                            value = settings.topK.toFloat(),
                            range = 1f..128f,
                            display = { it.roundToInt().toString() },
                            parse = { text ->
                                text.toIntOrNull()?.coerceIn(1, 128)?.toFloat()
                            },
                            onValueChange = { value ->
                                onUpdate { it.copy(topK = value.roundToInt().coerceIn(1, 128)) }
                            },
                        )
                        SettingsSlider(
                            label = "Максимум новых токенов",
                            value = settings.maxTokens.toFloat(),
                            range = 64f..2048f,
                            display = { it.roundToInt().toString() },
                            parse = { text ->
                                text.toIntOrNull()?.coerceIn(64, 2048)?.toFloat()
                            },
                            onValueChange = { value ->
                                onUpdate { it.copy(maxTokens = snapTo(value, 64)) }
                            },
                            onExactCommit = { value ->
                                onUpdate {
                                    it.copy(maxTokens = value.roundToInt().coerceIn(64, 2048))
                                }
                            },
                        )
                        SettingsSlider(
                            label = "Бюджет размышлений",
                            description = "Добавляется к максимуму новых токенов; 0 — выключен.",
                            value = THINKING_VALUES.indexOf(settings.thinkingBudget)
                                .coerceAtLeast(0)
                                .toFloat(),
                            range = 0f..THINKING_VALUES.lastIndex.toFloat(),
                            steps = (THINKING_VALUES.size - 2).coerceAtLeast(0),
                            display = { index ->
                                val value = THINKING_VALUES[
                                    index.roundToInt().coerceIn(0, THINKING_VALUES.lastIndex)
                                ]
                                if (value == 0) "выкл" else value.toString()
                            },
                            parse = { text ->
                                val value = text.toIntOrNull()
                                when {
                                    value == null -> null
                                    value <= 0 -> 0f
                                    else -> THINKING_VALUES.indexOfFirst { it >= value }
                                        .coerceAtLeast(0)
                                        .toFloat()
                                }
                            },
                            onValueChange = { index ->
                                val value = THINKING_VALUES[
                                    index.roundToInt().coerceIn(0, THINKING_VALUES.lastIndex)
                                ]
                                onUpdate { it.copy(thinkingBudget = value) }
                            },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Reveal(index = 2) {
            SettingsSection(
                index = "02",
                title = "Инструменты",
                expanded = toolsExpanded,
                onToggle = { toolsExpanded = !toolsExpanded },
            ) {
                SwitchRow(
                    label = "Разрешить инструменты",
                    description = "Песочница чата и Python 3.12",
                    checked = settings.toolsEnabled,
                    onChange = { checked -> onUpdate { it.copy(toolsEnabled = checked) } },
                )
                AnimatedVisibility(
                    visible = settings.toolsEnabled,
                    enter = disclosureEnter(),
                    exit = disclosureExit(),
                ) {
                    Column {
                        Spacer(Modifier.height(4.dp))
                        for ((index, option) in TOOL_OPTIONS.withIndex()) {
                            Reveal(index = index) {
                                ToolRow(
                                    option = option,
                                    checked = option.name in settings.enabledTools,
                                    onCheckedChange = { checked ->
                                        onUpdate { current ->
                                            current.copy(
                                                enabledTools = if (checked) {
                                                    current.enabledTools + option.name
                                                } else {
                                                    current.enabledTools - option.name
                                                },
                                                httpToolEnabled = if (option.name == "http_get") {
                                                    checked
                                                } else {
                                                    current.httpToolEnabled
                                                },
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (activeProvider != null && cloudCompat != null) {
            Spacer(Modifier.height(12.dp))
            Reveal(index = 3) {
                SettingsSection(
                    index = "03",
                    title = "Совместимость API",
                    subtitle = activeProvider.name + " · " + (state.activeCloud?.modelId ?: ""),
                    expanded = compatExpanded,
                    onToggle = { compatExpanded = !compatExpanded },
                ) {
                    CloudCompatControls(
                        compat = cloudCompat,
                        probing = state.cloudEditor.probing,
                        probe = state.cloudEditor.probe,
                        onUpdate = onUpdateCloudCompat,
                        onProbe = onProbeCloud,
                    )
                }
            }
        }

        val glassIndex = if (activeProvider != null && cloudCompat != null) "04" else "03"
        Spacer(Modifier.height(12.dp))
        Reveal(index = 4) {
            GlassClaritySection(
                index = glassIndex,
                expanded = glassExpanded,
                onToggle = { glassExpanded = !glassExpanded },
                onUpdateGlass = onUpdateGlass,
            )
        }
    }
}

@Composable
private fun SettingsPage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp),
        content = content,
    )
}

@Composable
private fun SettingsPageHeader(
    title: String,
    description: String? = null,
) {
    val palette = ObsidianTheme.palette
    Column {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            color = palette.textPrimary,
        )
        if (!description.isNullOrBlank()) {
            Spacer(Modifier.height(5.dp))
            Text(
                description,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
        }
    }
}

@Composable
private fun SettingsSection(
    index: String,
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = ObsidianTheme.palette
    val reduced = LocalReducedMotion.current
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduced) {
            snap()
        } else {
            tween(MotionTokens.Durations.SHORT, easing = MotionTokens.Easing.Standard)
        },
        label = "sectionChevron",
    )

    Column(
        Modifier
            .fillMaxWidth()
            .clip(PanelShape)
            .background(palette.card)
            .border(1.dp, palette.hairline, PanelShape),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .pressable(onClick = onToggle)
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(palette.nested)
                    .border(1.dp, palette.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(index, style = MonoSmall, color = palette.silverDim)
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                    )
                    if (!badge.isNullOrBlank()) {
                        ObsidianTag(text = badge, color = palette.silver)
                    }
                }
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(palette.nested)
                    .border(1.dp, palette.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AppIcons.Chevron,
                    contentDescription = if (expanded) "Свернуть" else "Открыть",
                    tint = if (expanded) palette.silver else palette.textSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = chevron },
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = disclosureEnter(),
            exit = disclosureExit(),
        ) {
            Column {
                Hairline()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 15.dp, end = 15.dp, top = 15.dp, bottom = 16.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun PromptEditor(
    value: String,
    onValueChange: (String) -> Unit,
) {
    val palette = ObsidianTheme.palette
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val border by animateColorAsState(
        targetValue = if (focused) palette.silver.copy(alpha = 0.48f) else palette.hairline,
        animationSpec = if (reduced) snap() else tween(MotionTokens.Durations.MICRO),
        label = "promptBorder",
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(palette.surface)
            .border(1.dp, border, MaterialTheme.shapes.medium),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 13.dp, end = 13.dp, top = 11.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Eyebrow(text = "системный промпт", color = palette.textMuted, tick = false)
            Spacer(Modifier.weight(1f))
            Text(
                "${value.length} симв.",
                style = MonoSmall,
                color = palette.textMuted,
            )
        }
        Hairline()
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = MaterialTheme.typography.bodySmall.copy(color = palette.textPrimary),
            minLines = 3,
            maxLines = 6,
            cursorBrush = SolidColor(palette.silver),
            interactionSource = interaction,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 13.dp, vertical = 11.dp),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(
                            "Опишите роль и стиль модели…",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textMuted,
                        )
                    }
                    inner()
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemperaturePresets(
    settings: Settings,
    onPreset: (TemperaturePreset) -> Unit,
    onCustom: () -> Unit,
) {
    val selected = TEMPERATURE_PRESETS.firstOrNull { preset ->
        abs(settings.temperature - preset.temperature) < 0.005f &&
            abs(settings.topP - preset.topP) < 0.005f &&
            settings.topK == preset.topK
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (preset in TEMPERATURE_PRESETS) {
            ObsidianChip(
                text = preset.label,
                selected = preset == selected,
                onClick = { onPreset(preset) },
            )
        }
        ObsidianChip(
            text = "Свой",
            selected = selected == null,
            onClick = onCustom,
        )
    }
}

@Composable
private fun DetailsToggle(
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val palette = ObsidianTheme.palette
    val reduced = LocalReducedMotion.current
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduced) {
            snap()
        } else {
            tween(MotionTokens.Durations.MICRO, easing = MotionTokens.Easing.Standard)
        },
        label = "detailsChevron",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 4.dp)
            .heightIn(min = 44.dp)
            .clip(PillShape)
            .background(palette.nested)
            .border(1.dp, palette.hairline, PillShape)
            .pressable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (expanded) "Свернуть параметры" else "Точная настройка",
            style = MaterialTheme.typography.labelLarge,
            color = palette.silver,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = AppIcons.Chevron,
            contentDescription = null,
            tint = palette.silver,
            modifier = Modifier
                .size(18.dp)
                .graphicsLayer { rotationZ = chevron },
        )
    }
}

@Composable
private fun FlashAttentionControl(
    value: Int,
    onChange: (Int) -> Unit,
) {
    val palette = ObsidianTheme.palette
    Row(
        Modifier
            .fillMaxWidth()
            .clip(PillShape)
            .background(palette.nested)
            .border(1.dp, palette.hairline, PillShape)
            .padding(3.dp),
    ) {
        FLASH_ATTN_LABELS.forEachIndexed { index, label ->
            val selected = value == index
            val selectedBackground by animateColorAsState(
                targetValue = if (selected) palette.silver else Color.Transparent,
                animationSpec = tween(MotionTokens.Durations.MICRO),
                label = "flashSegmentBackground",
            )
            val content = if (selected) {
                palette.onSilver
            } else {
                palette.textSecondary
            }
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(PillShape)
                    .background(selectedBackground)
                    .pressable(
                        hapticsEnabled = true,
                    ) { onChange(index) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = content,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

/**
 * Slider with a shared exact-number field. The field shows the animated value
 * (unless the user is typing), accepts a precise number, and discrete sliders
 * tick with haptics on each step.
 */
@Composable
private fun SettingsSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: (Float) -> String,
    parse: (String) -> Float?,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    steps: Int = 0,
    decimal: Boolean = false,
    enabled: Boolean = true,
    onExactCommit: ((Float) -> Unit)? = null,
) {
    val palette = ObsidianTheme.palette
    val haptics = LocalHapticFeedback.current
    val clamped = value.coerceIn(range.start, range.endInclusive)
    var lastStep by remember { mutableIntStateOf(stepIndex(clamped, range, steps)) }

    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                if (description != null) {
                    Text(
                        description,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted,
                    )
                }
            }
            ExactNumberField(
                value = clamped,
                display = display,
                parse = parse,
                decimal = decimal,
                enabled = enabled,
                onCommit = onExactCommit ?: onValueChange,
            )
        }
        ObsidianSlider(
            value = clamped,
            enabled = enabled,
            onValueChange = { next ->
                if (steps > 0) {
                    val index = stepIndex(next, range, steps)
                    if (index != lastStep) {
                        lastStep = index
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
                onValueChange(next)
            },
            valueRange = range,
            steps = steps,
        )
    }
}

/**
 * Context slider on a logarithmic scale: 512…262144 fits into one track, while
 * the number field still accepts any exact value the model supports.
 */
@Composable
private fun ContextSlider(
    contextSize: Int,
    description: String,
    onValueChange: (Int) -> Unit,
) {
    val palette = ObsidianTheme.palette
    val minContext = 512
    val maxValue = CONTEXT_LIMIT
    val logSpan = ln(maxValue.toDouble() / minContext)

    fun positionOf(context: Int): Float {
        val clamped = context.coerceIn(minContext, maxValue)
        return (ln(clamped.toDouble() / minContext) / logSpan).toFloat().coerceIn(0f, 1f)
    }

    fun contextAt(position: Float): Int {
        val value = minContext * exp(position.coerceIn(0f, 1f) * logSpan)
        return value.roundToInt().coerceIn(minContext, maxValue)
    }

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Text(
                    "Контекст",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textPrimary,
                )
                Text(
                    description,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ExactNumberField(
                value = positionOf(contextSize),
                display = { position -> contextAt(position).toString() },
                parse = { text -> text.toIntOrNull()?.coerceIn(minContext, maxValue) },
                onCommit = onValueChange,
                decimal = false,
            )
        }
        ObsidianSlider(
            value = positionOf(contextSize),
            onValueChange = { position ->
                onValueChange(snapTo(contextAt(position).toFloat(), CONTEXT_STEP))
            },
            valueRange = 0f..1f,
        )
    }
}

@Composable
private fun <T> ExactNumberField(
    value: Float,
    display: (Float) -> String,
    parse: (String) -> T?,
    onCommit: (T) -> Unit,
    decimal: Boolean,
    enabled: Boolean = true,
) {
    val palette = ObsidianTheme.palette
    val reduced = LocalReducedMotion.current
    val animated by animateFloatAsState(
        targetValue = value,
        animationSpec = if (reduced) {
            snap()
        } else {
            tween(MotionTokens.Durations.SHORT, easing = MotionTokens.Easing.Emphasized)
        },
        label = "exactNumber",
    )
    var focused by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val border by animateColorAsState(
        targetValue = if (focused) palette.silver.copy(alpha = 0.5f) else palette.hairline,
        animationSpec = if (reduced) snap() else tween(MotionTokens.Durations.MICRO),
        label = "exactNumberBorder",
    )

    BasicTextField(
        value = if (focused) draft else display(animated),
        onValueChange = { draft = it },
        enabled = enabled,
        singleLine = true,
        textStyle = MonoNumeric.copy(
            color = if (enabled) palette.silver else palette.textMuted,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
        ),
        cursorBrush = SolidColor(palette.silver),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        modifier = Modifier
            .width(96.dp)
            .onFocusChanged { focusState ->
                if (focusState.isFocused && !focused) {
                    focused = true
                    draft = display(value)
                } else if (!focusState.isFocused && focused) {
                    focused = false
                    parse(draft)?.let(onCommit)
                }
            }
            .clip(MaterialTheme.shapes.extraSmall)
            .background(palette.nested.copy(alpha = 0.72f))
            .border(1.dp, border, MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    )
}

@Composable
private fun SwitchRow(
    label: String,
    description: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val palette = ObsidianTheme.palette
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textPrimary,
            )
            if (!description.isNullOrBlank()) {
                Text(
                    description,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textMuted,
                )
            }
        }
        ObsidianSwitch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onChange,
        )
    }
}

@Composable
private fun ToolRow(
    option: ToolOption,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = ObsidianTheme.palette
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(it)
                },
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val reduced = LocalReducedMotion.current
        val fill by animateColorAsState(
            targetValue = if (checked) palette.silver else Color.Transparent,
            animationSpec = if (reduced) snap() else tween(MotionTokens.Durations.MICRO),
            label = "toolCheckFill",
        )
        Box(
            Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(fill)
                .border(
                    1.dp,
                    if (checked) palette.silver else palette.hairlineStrong,
                    RoundedCornerShape(7.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    imageVector = AppIcons.Check,
                    contentDescription = null,
                    tint = palette.onSilver,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                option.label,
                style = MonoBody.copy(fontSize = 12.sp, color = palette.textPrimary),
            )
            Text(
                option.description,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textMuted,
            )
        }
    }
}

@Composable
private fun Notice(text: String, color: Color) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraSmall)
            .background(color.copy(alpha = 0.08f))
            .border(1.dp, color.copy(alpha = 0.24f), MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        StateDot(color = color, size = 5.dp)
        Spacer(Modifier.width(7.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
    }
}

/**
 * The glass section: a live preview strip, the presets and macro slider, and
 * the full optical set behind the disclosure (tint, blur, lens, rim, light,
 * grain, performance). Everything applies to the running app immediately.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlassClaritySection(
    index: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    onUpdateGlass: ((GlassSettings) -> GlassSettings) -> Unit,
) {
    val palette = ObsidianTheme.palette
    val glass = LocalGlassSettings.current
    var opticsExpanded by rememberSaveable { mutableStateOf(false) }

    SettingsSection(
        index = index,
        title = "Жидкое стекло",
        badge = "ТЕСТ",
        expanded = expanded,
        onToggle = onToggle,
    ) {
        // Live mini-stage with high-contrast stripes + label so refraction and
        // highlight changes are immediately visible right inside the test panel.
        val previewShape = RoundedCornerShape(18.dp)
        val previewPress = rememberLiquidPressState()
        LiquidBackdropHost(
            modifier = Modifier
                .fillMaxWidth()
                .height(86.dp)
                .clip(previewShape)
                .border(1.dp, palette.hairline, previewShape),
            backdrop = {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(86.dp)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    Color(0xFF1D3564),
                                    Color(0xFF3E316D),
                                    Color(0xFF1E5D72),
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.fillMaxWidth().height(86.dp)) {
                        val step = 18.dp.toPx()
                        var x = -size.height
                        while (x < size.width + size.height) {
                            drawLine(
                                color = Color.White.copy(alpha = 0.24f),
                                start = Offset(x, 0f),
                                end = Offset(x + size.height, size.height),
                                strokeWidth = 2.dp.toPx(),
                            )
                            x += step
                        }
                        drawCircle(
                            color = Color(0xFF9BC9AE).copy(alpha = 0.38f),
                            radius = 28.dp.toPx(),
                            center = Offset(size.width * 0.22f, size.height * 0.5f),
                        )
                        drawCircle(
                            color = Color(0xFFD9B77E).copy(alpha = 0.35f),
                            radius = 24.dp.toPx(),
                            center = Offset(size.width * 0.78f, size.height * 0.5f),
                            style = Stroke(width = 4.dp.toPx()),
                        )
                    }
                    Text(
                        "LLAMAPORT · LIQUID GLASS",
                        style = MonoNumeric,
                        color = Color.White.copy(alpha = 0.85f),
                    )
                }
            },
            overlays = {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(86.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .height(48.dp)
                            .liquidGlass(
                                shape = PillShape,
                                pressState = previewPress,
                                fallbackColor = palette.card,
                            )
                            .clip(PillShape)
                            .clickable(onClick = {})
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "Стекло · ${glass.preset.label}",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            },
        )

        Spacer(Modifier.height(12.dp))
        SwitchRow(
            label = "Эффект жидкого стекла",
            checked = glass.enabled,
            onChange = { enabled -> onUpdateGlass { it.copy(enabled = enabled) } },
        )

        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(GlassPreset.Frosted, GlassPreset.Balanced, GlassPreset.Crystal).forEach { preset ->
                ObsidianChip(
                    text = preset.label,
                    selected = glass.preset == preset,
                    enabled = glass.enabled,
                    onClick = {
                        onUpdateGlass { current -> GlassSettings.fromPreset(preset, current) }
                    },
                )
            }
            if (glass.preset == GlassPreset.Custom) {
                ObsidianChip(
                    text = GlassPreset.Custom.label,
                    selected = true,
                    enabled = glass.enabled,
                    onClick = { opticsExpanded = !opticsExpanded },
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        SettingsSlider(
            label = "Чистота стекла",
            value = glass.clarity * 100f,
            range = 0f..100f,
            enabled = glass.enabled,
            display = { "${it.roundToInt()}%" },
            parse = { text -> text.trim().removeSuffix("%").toFloatOrNull()?.coerceIn(0f, 100f) },
            onValueChange = { pct ->
                onUpdateGlass { current -> GlassSettings.withClarity(pct / 100f, current) }
            },
        )

        Spacer(Modifier.height(10.dp))
        Hairline()
        DetailsToggle(
            expanded = opticsExpanded,
            onToggle = { opticsExpanded = !opticsExpanded },
        )
        AnimatedVisibility(
            visible = opticsExpanded,
            enter = disclosureEnter(),
            exit = disclosureExit(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassSubheader("Основное")

                SettingsSlider(
                    label = "Прозрачность",
                    value = (1f - glass.tintAlpha / 0.85f) * 100f,
                    range = 0f..100f,
                    enabled = glass.enabled,
                    display = { "${it.roundToInt()}%" },
                    parse = { text -> text.trim().removeSuffix("%").toFloatOrNull()?.coerceIn(0f, 100f) },
                    onValueChange = { pct ->
                        onUpdateGlass {
                            it.copy(
                                preset = GlassPreset.Custom,
                                tintAlpha = (1f - pct / 100f) * 0.85f,
                            )
                        }
                    },
                )
                SettingsSlider(
                    label = "Размытие",
                    value = glass.blurRadiusDp,
                    range = 0f..24f,
                    enabled = glass.enabled,
                    display = { formatFloat(it, 1) + " dp" },
                    parse = { text -> text.toFloatOrNull()?.coerceIn(0f, 24f) },
                    decimal = true,
                    onValueChange = { value ->
                        onUpdateGlass {
                            it.copy(preset = GlassPreset.Custom, blurRadiusDp = roundTo(value, 10))
                        }
                    },
                )
                SettingsSlider(
                    label = "Толщина стекла",
                    value = glass.thicknessDp,
                    range = 2f..24f,
                    enabled = glass.enabled,
                    display = { "${it.roundToInt()} dp" },
                    parse = { text -> text.toFloatOrNull()?.coerceIn(2f, 24f) },
                    onValueChange = { value ->
                        onUpdateGlass {
                            it.copy(
                                preset = GlassPreset.Custom,
                                thicknessDp = value.roundToInt().toFloat(),
                            )
                        }
                    },
                )

                GlassSubheader("Оптика")

                SettingsSlider(
                    label = "Показатель преломления",
                    value = glass.ior,
                    range = 1f..2f,
                    enabled = glass.enabled,
                    display = { formatFloat(it, 2) },
                    parse = { text -> text.toFloatOrNull()?.coerceIn(1f, 2f) },
                    decimal = true,
                    onValueChange = { value ->
                        onUpdateGlass {
                            it.copy(preset = GlassPreset.Custom, ior = roundTo(value, 100))
                        }
                    },
                )
                SettingsSlider(
                    label = "Сила преломления",
                    value = glass.intensity,
                    range = 0f..1.5f,
                    enabled = glass.enabled,
                    display = { formatFloat(it, 2) },
                    parse = { text -> text.toFloatOrNull()?.coerceIn(0f, 1.5f) },
                    decimal = true,
                    onValueChange = { value ->
                        onUpdateGlass {
                            it.copy(preset = GlassPreset.Custom, intensity = roundTo(value, 100))
                        }
                    },
                )
                SettingsSlider(
                    label = "Насыщенность фона",
                    value = glass.saturation,
                    range = 0.5f..3f,
                    enabled = glass.enabled,
                    display = { formatFloat(it, 2) + "x" },
                    parse = { text -> text.trim().removeSuffix("x").toFloatOrNull()?.coerceIn(0.5f, 3f) },
                    decimal = true,
                    onValueChange = { value ->
                        onUpdateGlass {
                            it.copy(preset = GlassPreset.Custom, saturation = roundTo(value, 100))
                        }
                    },
                )

                GlassSubheader("Кромка и свет")

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RimMode.entries.forEach { mode ->
                        ObsidianChip(
                            text = rimModeLabel(mode),
                            selected = glass.rimMode == mode,
                            enabled = glass.enabled,
                            onClick = { onUpdateGlass { it.copy(rimMode = mode) } },
                        )
                    }
                }
                SettingsSlider(
                    label = "Блик кромки",
                    value = glass.rimStrength * 100f,
                    range = 0f..200f,
                    enabled = glass.enabled,
                    display = { "${it.roundToInt()}%" },
                    parse = { text -> text.trim().removeSuffix("%").toFloatOrNull()?.coerceIn(0f, 200f) },
                    onValueChange = { pct ->
                        onUpdateGlass {
                            it.copy(preset = GlassPreset.Custom, rimStrength = roundTo(pct / 100f, 100))
                        }
                    },
                )
                SwitchRow(
                    label = "Свет от наклона",
                    description = "Датчик гравитации двигает блик по кромке",
                    checked = glass.lightMode == GlassLightMode.Sensor,
                    enabled = glass.enabled,
                    onChange = { checked ->
                        onUpdateGlass {
                            it.copy(lightMode = if (checked) GlassLightMode.Sensor else GlassLightMode.Fixed)
                        }
                    },
                )
                if (glass.lightMode == GlassLightMode.Fixed) {
                    SettingsSlider(
                        label = "Угол света",
                        value = glass.lightAngleDeg,
                        range = -180f..180f,
                        enabled = glass.enabled,
                        display = { "${it.roundToInt()}°" },
                        parse = { text -> text.trim().removeSuffix("°").toFloatOrNull()?.coerceIn(-180f, 180f) },
                        onValueChange = { value ->
                            onUpdateGlass {
                                it.copy(
                                    preset = GlassPreset.Custom,
                                    lightAngleDeg = value.roundToInt().toFloat(),
                                )
                            }
                        },
                    )
                }
                SwitchRow(
                    label = "Интерактивный блик",
                    description = "Отклик стекла при нажатии",
                    checked = glass.interactiveHighlight,
                    enabled = glass.enabled,
                    onChange = { checked ->
                        onUpdateGlass { it.copy(interactiveHighlight = checked) }
                    },
                )
                SettingsSlider(
                    label = "Тень",
                    value = glass.shadowStrength * 100f,
                    range = 0f..100f,
                    enabled = glass.enabled,
                    display = { "${it.roundToInt()}%" },
                    parse = { text -> text.trim().removeSuffix("%").toFloatOrNull()?.coerceIn(0f, 100f) },
                    onValueChange = { pct ->
                        onUpdateGlass {
                            it.copy(preset = GlassPreset.Custom, shadowStrength = roundTo(pct / 100f, 100))
                        }
                    },
                )

                GlassSubheader("Текстура")

                SettingsSlider(
                    label = "Шум",
                    value = glass.noiseAmount * 100f,
                    range = 0f..100f,
                    enabled = glass.enabled,
                    display = { "${it.roundToInt()}%" },
                    parse = { text -> text.trim().removeSuffix("%").toFloatOrNull()?.coerceIn(0f, 100f) },
                    onValueChange = { pct ->
                        onUpdateGlass {
                            it.copy(preset = GlassPreset.Custom, noiseAmount = roundTo(pct / 100f, 100))
                        }
                    },
                )
                SettingsSlider(
                    label = "Масштаб шума",
                    value = glass.noiseScaleDp,
                    range = 0.5f..3f,
                    enabled = glass.enabled,
                    display = { formatFloat(it, 1) + " dp" },
                    parse = { text -> text.toFloatOrNull()?.coerceIn(0.5f, 3f) },
                    decimal = true,
                    onValueChange = { value ->
                        onUpdateGlass {
                            it.copy(preset = GlassPreset.Custom, noiseScaleDp = roundTo(value, 10))
                        }
                    },
                )

                GlassSubheader("Производительность")

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(1, 2, 3).forEach { scale ->
                        ObsidianChip(
                            text = "${scale}x",
                            selected = glass.lensDownsample == scale,
                            enabled = glass.enabled,
                            onClick = { onUpdateGlass { it.copy(lensDownsample = scale) } },
                        )
                    }
                }
                SwitchRow(
                    label = "Размытие всего экрана в диалогах",
                    description = "Выключите, чтобы диалог размывал только свою полосу",
                    checked = glass.fullScreenBlurInDialogs,
                    enabled = glass.enabled,
                    onChange = { checked ->
                        onUpdateGlass { it.copy(fullScreenBlurInDialogs = checked) }
                    },
                )
                ObsidianButton(
                    text = "Сбросить настройки стекла",
                    onClick = { onUpdateGlass { GlassSettings.Default } },
                    style = ObsidianButtonStyle.Ghost,
                )
            }
        }
    }
}

@Composable
private fun GlassSubheader(text: String) {
    val palette = ObsidianTheme.palette
    Column {
        Spacer(Modifier.height(4.dp))
        Text(
            text.uppercase(),
            style = MonoSmall,
            color = palette.textMuted,
        )
        Spacer(Modifier.height(2.dp))
        Hairline()
    }
}

/** Number of steps a continuous value has passed, for step haptics. */
private fun stepIndex(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
): Int {
    if (steps <= 0) return 0
    val span = (range.endInclusive - range.start).takeIf { it > 0f } ?: return 0
    return ((value - range.start) / span * (steps + 1)).roundToInt()
}

/** Nearest slide position for a discrete value list. */
private fun nearestIndex(values: List<Int>, value: Int): Int {
    var best = 0
    var bestDistance = Int.MAX_VALUE
    for ((index, candidate) in values.withIndex()) {
        val distance = abs(candidate - value)
        if (distance < bestDistance) {
            bestDistance = distance
            best = index
        }
    }
    return best
}

private fun formatFloat(value: Float, decimals: Int): String =
    String.format(Locale.ROOT, "%.${decimals}f", value)

private fun roundTo(value: Float, scale: Int): Float = (value * scale).roundToInt() / scale.toFloat()

private fun snapTo(value: Float, step: Int): Int =
    ((value / step).roundToInt() * step).coerceAtLeast(step)

/**
 * KV cache size for the selected context, scaled from the native estimate.
 * Returns null when the model metadata is unavailable.
 */
private fun kvEstimateBytes(state: UiState, contextSize: Int): Long? {
    val estimate = state.estimate ?: return null
    if (estimate.kvBytes <= 0) return null
    val base = if (estimate.estimateCtx > 0) {
        estimate.kvBytes.toDouble() * contextSize / estimate.estimateCtx
    } else {
        estimate.kvBytes.toDouble()
    }
    return base.toLong().coerceAtLeast(0L)
}

/** Rough fallback when the model has no KV metadata: ~¼ of the file per 4K. */
private fun fallbackKvBytes(state: UiState, contextSize: Int): Long {
    val fileBytes = state.models.firstOrNull { it.name == state.modelName }?.length()
        ?: state.estimate?.fileBytes
        ?: 0L
    if (fileBytes <= 0L) return 0L
    return fileBytes / 4 * contextSize / 4096
}

private fun memoryNeedMb(state: UiState, contextSize: Int): Long {
    val estimate = state.estimate ?: return 0L
    val kv = if (estimate.estimateCtx > 0) {
        estimate.kvBytes * contextSize / estimate.estimateCtx
    } else {
        estimate.kvBytes
    }
    return (estimate.fileBytes + kv + state.mmprojBytes) / MB + 300L
}

private fun rimModeLabel(mode: RimMode): String = when (mode) {
    RimMode.Crescents -> "Серпы"
    RimMode.Even -> "Ровная"
    RimMode.Outline -> "Контур"
    RimMode.Off -> "Нет"
}
