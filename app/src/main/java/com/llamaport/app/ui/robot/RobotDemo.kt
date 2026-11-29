package com.llamaport.app.ui.robot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.llamaport.app.ui.components.ObsidianButton
import com.llamaport.app.ui.components.ObsidianChip
import com.llamaport.app.ui.motion.Reveal

/**
 * Debug screen for all [RobotState]s and [RobotEvent] pools: live robots with
 * their multi-variant ambient/active cycles plus buttons that trigger each
 * discrete event pool. Hidden entry (long-press the robot).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RobotDemoDialog(onDismiss: () -> Unit) {
    var loadingProgress by remember { mutableFloatStateOf(0.35f) }
    var pulse by remember { mutableFloatStateOf(0.6f) }
    val demoBus = remember { RobotEventBus() }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
        ) {
            Column(
                Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "AsciiRobot",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(16.dp))

                val states = RobotState.entries.toList()
                states.chunked(2).forEachIndexed { rowIndex, pair ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        pair.forEachIndexed { colIndex, robotState ->
                            Reveal(index = rowIndex * 2 + colIndex) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    AsciiRobot(
                                        state = robotState,
                                        size = 88.dp,
                                        progress = loadingProgress,
                                        pulse = pulse,
                                        lively = true,
                                        event = demoBus.latest,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = robotState.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    "События (несколько вариантов на каждое):",
                    style = MaterialTheme.typography.labelMedium,
                )
                Spacer(Modifier.height(6.dp))
                val eventLabels = listOf(
                    RobotEvent.MessageSent to "Отправка",
                    RobotEvent.GenerationCompleted to "Дописал",
                    RobotEvent.GenerationStopped to "Стоп",
                    RobotEvent.ErrorOccurred to "Ошибка",
                    RobotEvent.ModelLoaded to "Пробуждение",
                    RobotEvent.UserTyping to "Печатает",
                    RobotEvent.ScrollFinished to "Скролл",
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    eventLabels.forEach { (ev, label) ->
                        ObsidianChip(
                            text = label,
                            onClick = { demoBus.emit(ev) },
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "Loading progress: ${loadingProgress.roundPercent()}",
                    style = MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = loadingProgress,
                    onValueChange = { loadingProgress = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Pulse: ${pulse.roundPercent()}",
                    style = MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = pulse,
                    onValueChange = { pulse = it },
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(12.dp))
                ObsidianButton(
                    text = "Закрыть",
                    onClick = onDismiss,
                )
            }
        }
    }
}

private fun Float.roundPercent(): Int = (this * 100).toInt()
