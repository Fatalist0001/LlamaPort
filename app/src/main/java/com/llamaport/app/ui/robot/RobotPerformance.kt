package com.llamaport.app.ui.robot

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** The eye language of the pixel robot. */
internal enum class EyeExpression {
    Open,
    Closed,
    Happy,
    Sad,
    Angry,
    Wide,
    Squint,
    WinkLeft,
    WinkRight,
    Cross,
}

/** The mouth language of the pixel robot. */
internal enum class MouthExpression {
    Neutral,
    Smile,
    Frown,
    Open,
    O,
    Smirk,
    Flat,
}

/**
 * Discrete interactive events emitted by the chat UI so the robot reacts to
 * user actions and model transitions with multiple varied animations per event.
 */
enum class RobotEvent {
    /** User just sent a message to the model. */
    MessageSent,

    /** Model finished streaming a reply cleanly. */
    GenerationCompleted,

    /** User pressed Stop to interrupt generation. */
    GenerationStopped,

    /** An error occurred (generation, tool, cloud, memory or service). */
    ErrorOccurred,

    /** Model finished loading into memory and woke up. */
    ModelLoaded,

    /** User is typing in the input field, picked a prompt card or attached a file. */
    UserTyping,

    /** User finished scrolling the message history (or jumped to bottom). */
    ScrollFinished,
}

/**
 * Monotonically numbered event packet: each new [id] triggers one freshly
 * drawn animation variant from the event's shuffled pool.
 */
@Immutable
data class RobotEventPacket(
    val id: Long,
    val event: RobotEvent,
)

/**
 * Stable event channel for robot animations. Passing this reference through
 * parent composables never triggers recomposition when an event is emitted;
 * only the robot leaf that reads [latest] observes the new packet.
 */
@Stable
class RobotEventBus {
    var latest by mutableStateOf<RobotEventPacket?>(null)
        private set

    private var seq = 0L

    fun emit(event: RobotEvent) {
        seq++
        latest = RobotEventPacket(id = seq, event = event)
    }
}

/**
 * One immutable frame of the robot performance. Offsets are expressed in grid
 * cells so drawing is resolution independent.
 */
@Immutable
internal data class RobotPose(
    val eyes: EyeExpression = EyeExpression.Open,
    val pupilX: Float = 0f,
    val pupilY: Float = 0f,
    val mouth: MouthExpression = MouthExpression.Neutral,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val rotation: Float = 0f,
    val scale: Float = 1f,
    val antenna: Float = 0f,
    val glitch: Float = 0f,
    val brightness: Float = 1f,
)

/**
 * Ambient background behaviours while the model is loaded and waiting ([RobotState.Idle]).
 */
internal enum class IdleAction(
    val durationMs: Int,
    val weight: Int,
) {
    Blink(180, 14),
    DoubleBlink(380, 6),
    LookLeft(700, 8),
    LookRight(700, 8),
    LookUp(650, 6),
    LookDown(650, 6),
    LookAround(1100, 5),
    EyeRoll(900, 4),
    Squint(650, 5),
    Happy(700, 6),
    Wink(500, 4),
    Sad(900, 3),
    Angry(650, 2),
    Curious(800, 6),
    Nod(600, 5),
    ShakeHead(700, 3),
    Yawn(950, 3),
    AntennaTwitch(550, 5),
    Glitch(450, 2),
    Sway(1200, 6),
}

/**
 * Ambient background behaviours while no model is loaded ([RobotState.Sleeping]).
 */
internal enum class SleepAction(
    val durationMs: Int,
    val weight: Int,
) {
    DeepSleepBreath(1200, 12),
    BigYawn(1050, 8),
    HeavyLidsPeek(900, 7),
    SleepySigh(1000, 9),
    DreamAntennaTwitch(700, 6),
    DozeTilt(1150, 8),
}

/**
 * Continuous varied gestures while the model is streaming an answer ([RobotState.Generating]).
 * The mouth beats with token pulses while the eyes, head and body cycle through these poses.
 */
internal enum class SpeakingAction(
    val durationMs: Int,
    val weight: Int,
) {
    ExplainNod(680, 10),
    ReadAcrossLine(880, 9),
    AddressLeftRight(960, 8),
    FocusedStream(760, 8),
    EnthusiasticTalk(720, 7),
    ThoughtfulAside(840, 8),
}

/**
 * Varied reasoning poses while processing the prompt, thinking or calling tools ([RobotState.Thinking]).
 */
internal enum class ThinkingAction(
    val durationMs: Int,
    val weight: Int,
) {
    MatrixScan(780, 10),
    DeepPonder(920, 9),
    IdeaSpark(680, 7),
    ComputeSway(860, 8),
    CeilingRecall(820, 8),
}

/**
 * Subtle body/antenna poses while a model is loading ([RobotState.Loading]).
 */
internal enum class LoadingAction(
    val durationMs: Int,
    val weight: Int,
) {
    PowerInhale(920, 10),
    FocusTilt(800, 8),
    SyncPulse(720, 8),
    AnticipateSway(880, 8),
}

/**
 * Varied error animations while in [RobotState.Error].
 */
internal enum class ErrorAction(
    val durationMs: Int,
    val weight: Int,
) {
    CrossEyedShake(700, 10),
    GlitchMeltdown(740, 8),
    DizzyKnockout(900, 8),
    SadSlump(940, 8),
    FrustratedFume(780, 8),
}

/**
 * Discrete event reaction clips: multiple variants per [RobotEvent] so the
 * same trigger never plays a single monotonous animation.
 */
internal enum class EventAction(
    val event: RobotEvent,
    val durationMs: Int,
    val weight: Int,
) {
    // --- MessageSent (4 variants) ---
    SentCatchSignal(RobotEvent.MessageSent, 460, 10),
    SentCopyThatNod(RobotEvent.MessageSent, 480, 10),
    SentBraceForWork(RobotEvent.MessageSent, 520, 8),
    SentAntennaAck(RobotEvent.MessageSent, 460, 8),

    // --- GenerationCompleted (5 variants) ---
    CompleteProudHop(RobotEvent.GenerationCompleted, 580, 10),
    CompleteSatisfiedNod(RobotEvent.GenerationCompleted, 640, 10),
    CompleteFriendlyWink(RobotEvent.GenerationCompleted, 580, 8),
    CompleteReliefPhew(RobotEvent.GenerationCompleted, 780, 8),
    CompleteTaDaSpark(RobotEvent.GenerationCompleted, 680, 8),

    // --- GenerationStopped (4 variants) ---
    StopAbruptBrake(RobotEvent.GenerationStopped, 540, 10),
    StopObedientMute(RobotEvent.GenerationStopped, 520, 9),
    StopQuestionTilt(RobotEvent.GenerationStopped, 660, 9),
    StopCalmReset(RobotEvent.GenerationStopped, 500, 8),

    // --- ErrorOccurred (5 variants) ---
    ErrorCrossShake(RobotEvent.ErrorOccurred, 700, 10),
    ErrorGlitchBurst(RobotEvent.ErrorOccurred, 680, 9),
    ErrorDizzySpin(RobotEvent.ErrorOccurred, 840, 8),
    ErrorSadDrop(RobotEvent.ErrorOccurred, 860, 8),
    ErrorAngryFume(RobotEvent.ErrorOccurred, 740, 8),

    // --- ModelLoaded (4 variants) ---
    WakePowerStretch(RobotEvent.ModelLoaded, 780, 10),
    WakeBootBlink(RobotEvent.ModelLoaded, 640, 9),
    WakeReadyHop(RobotEvent.ModelLoaded, 600, 9),
    WakeSelfCheck(RobotEvent.ModelLoaded, 840, 8),

    // --- UserTyping (4 variants) ---
    TypingPeekDown(RobotEvent.UserTyping, 680, 10),
    TypingTrackLine(RobotEvent.UserTyping, 820, 10),
    TypingEagerListen(RobotEvent.UserTyping, 720, 8),
    TypingInspectCurious(RobotEvent.UserTyping, 740, 8),

    // --- ScrollFinished (4 variants) ---
    ScrollSettleBlink(RobotEvent.ScrollFinished, 460, 10),
    ScrollFastDizzy(RobotEvent.ScrollFinished, 640, 7),
    ScrollFoundNod(RobotEvent.ScrollFinished, 520, 9),
    ScrollShakeReset(RobotEvent.ScrollFinished, 540, 8),
}

/** Reactions invoked by a direct tap on the robot. */
internal enum class TapReaction(
    val durationMs: Int,
    val weight: Int,
) {
    Hop(480, 10),
    Giggle(760, 8),
    Wink(520, 6),
    LookAtTap(720, 12),
    Surprised(600, 6),
    Dizzy(900, 4),
    Annoyed(700, 4),
    Shy(800, 5),
    Laugh(900, 6),
    No(620, 3),
    Yes(620, 6),
    RollEyes(780, 4),
    Glitch(500, 2),
    Sleepy(950, 3),
    Spark(520, 5),
    Tilt(720, 8),
}

/**
 * Catalog, timing and weighted selection for the robot performance. Pure
 * functions live here so the renderer only has to draw a pose.
 */
internal object RobotPerformance {

    const val TICK_MS = 60L

    private const val PI_F = PI.toFloat()
    private const val TWO_PI = (PI * 2.0).toFloat()

    fun ticksFor(milliseconds: Int): Int =
        ceil(milliseconds / TICK_MS.toFloat()).toInt().coerceAtLeast(1)

    fun firstDelayTicks(random: Random): Int = random.nextInt(8, 20)

    fun pauseTicks(random: Random, sleeping: Boolean): Int =
        if (sleeping) random.nextInt(20, 46) else random.nextInt(14, 34)

    fun activeStatePauseTicks(random: Random): Int = random.nextInt(2, 7)

    fun reactionResumeTicks(random: Random): Int = random.nextInt(10, 24)

    fun idleCycle(random: Random): List<IdleAction> =
        weightedShuffle(IdleAction.entries, random) { it.weight }

    fun sleepCycle(random: Random): List<SleepAction> =
        weightedShuffle(SleepAction.entries, random) { it.weight }

    fun speakingCycle(random: Random): List<SpeakingAction> =
        weightedShuffle(SpeakingAction.entries, random) { it.weight }

    fun thinkingCycle(random: Random): List<ThinkingAction> =
        weightedShuffle(ThinkingAction.entries, random) { it.weight }

    fun loadingCycle(random: Random): List<LoadingAction> =
        weightedShuffle(LoadingAction.entries, random) { it.weight }

    fun errorCycle(random: Random): List<ErrorAction> =
        weightedShuffle(ErrorAction.entries, random) { it.weight }

    fun eventCycle(event: RobotEvent, random: Random): List<EventAction> =
        weightedShuffle(EventAction.entries.filter { it.event == event }, random) { it.weight }

    fun reactionCycle(random: Random): List<TapReaction> =
        weightedShuffle(TapReaction.entries, random) { it.weight }

    private fun <T> weightedShuffle(
        source: List<T>,
        random: Random,
        weight: (T) -> Int,
    ): List<T> {
        val remaining = source.toMutableList()
        val result = ArrayList<T>(remaining.size)
        while (remaining.isNotEmpty()) {
            val total = remaining.sumOf { weight(it).coerceAtLeast(1) }
            var roll = random.nextInt(total)
            var chosen = remaining.lastIndex
            for (index in remaining.indices) {
                roll -= weight(remaining[index]).coerceAtLeast(1)
                if (roll < 0) {
                    chosen = index
                    break
                }
            }
            result += remaining.removeAt(chosen)
        }
        return result
    }

    // --------------------------------------------------------- ambient idle

    fun idlePose(action: IdleAction, progress: Float): RobotPose {
        val t = progress.coerceIn(0f, 1f)
        val bell = sin(PI_F * t).toFloat()
        val oscillate = sin(TWO_PI * t).toFloat()
        return when (action) {
            IdleAction.Blink -> RobotPose(
                eyes = if (t in 0.22f..0.72f) EyeExpression.Closed else EyeExpression.Open,
            )

            IdleAction.DoubleBlink -> RobotPose(
                eyes = if (t in 0.12f..0.30f || t in 0.55f..0.73f) {
                    EyeExpression.Closed
                } else {
                    EyeExpression.Open
                },
            )

            IdleAction.LookLeft -> RobotPose(
                pupilX = -0.9f,
                offsetX = -0.5f * bell,
                rotation = -2.2f * bell,
            )

            IdleAction.LookRight -> RobotPose(
                pupilX = 0.9f,
                offsetX = 0.5f * bell,
                rotation = 2.2f * bell,
            )

            IdleAction.LookUp -> RobotPose(
                pupilY = -0.9f,
                offsetY = -0.55f * bell,
                scale = 1f + 0.01f * bell,
            )

            IdleAction.LookDown -> RobotPose(
                pupilY = 0.9f,
                offsetY = 0.55f * bell,
            )

            IdleAction.LookAround -> RobotPose(
                pupilX = when {
                    t < 0.28f -> -1f
                    t < 0.52f -> 0f
                    t < 0.78f -> 1f
                    else -> 0f
                },
                offsetX = 0.25f * oscillate,
                mouth = MouthExpression.Smile,
            )

            IdleAction.EyeRoll -> RobotPose(
                pupilX = cos(TWO_PI * t),
                pupilY = sin(TWO_PI * t),
                mouth = MouthExpression.Flat,
                rotation = 2f * sin(TWO_PI * t).toFloat(),
            )

            IdleAction.Squint -> RobotPose(
                eyes = EyeExpression.Squint,
                mouth = MouthExpression.Flat,
                rotation = -2f * bell,
                offsetY = 0.25f * bell,
            )

            IdleAction.Happy -> RobotPose(
                eyes = EyeExpression.Happy,
                mouth = MouthExpression.Smile,
                offsetY = -1.8f * bell,
                scale = 1f + 0.03f * bell,
                antenna = 0.8f * bell,
            )

            IdleAction.Wink -> RobotPose(
                eyes = if (t in 0.15f..0.80f) EyeExpression.WinkRight else EyeExpression.Open,
                mouth = MouthExpression.Smirk,
                rotation = 2f * bell,
            )

            IdleAction.Sad -> RobotPose(
                eyes = EyeExpression.Sad,
                mouth = MouthExpression.Frown,
                offsetY = 0.7f * bell,
                rotation = -2f * bell,
                brightness = 0.84f,
            )

            IdleAction.Angry -> RobotPose(
                eyes = EyeExpression.Angry,
                mouth = MouthExpression.Frown,
                offsetX = 0.35f * sin(TWO_PI * 2f * t).toFloat(),
                rotation = 1.4f * sin(TWO_PI * 2f * t).toFloat(),
                antenna = 0.35f,
            )

            IdleAction.Curious -> RobotPose(
                pupilX = -0.8f,
                pupilY = -0.8f,
                mouth = MouthExpression.O,
                rotation = 5f * bell,
                offsetX = -0.2f * bell,
                antenna = 1f,
            )

            IdleAction.Nod -> RobotPose(
                eyes = if (t in 0.34f..0.44f || t in 0.74f..0.84f) {
                    EyeExpression.Closed
                } else {
                    EyeExpression.Open
                },
                mouth = MouthExpression.Smile,
                offsetY = 1.1f * sin(TWO_PI * 2f * t).toFloat() * (1f - 0.35f * t),
            )

            IdleAction.ShakeHead -> RobotPose(
                mouth = MouthExpression.Flat,
                rotation = 4.5f * sin(TWO_PI * 2f * t).toFloat() * (1f - 0.2f * t),
                offsetX = 0.45f * sin(TWO_PI * 2f * t).toFloat(),
            )

            IdleAction.Yawn -> RobotPose(
                eyes = if (t in 0.08f..0.86f) EyeExpression.Closed else EyeExpression.Open,
                mouth = MouthExpression.Open,
                scale = 1f + 0.035f * bell,
                offsetY = 0.35f * bell,
                antenna = 0.25f,
                brightness = 0.92f,
            )

            IdleAction.AntennaTwitch -> RobotPose(
                pupilY = -0.8f,
                mouth = MouthExpression.Smile,
                antenna = triangleWave(t * 3f),
            )

            IdleAction.Glitch -> RobotPose(
                eyes = if (t in 0.1f..0.65f) EyeExpression.Wide else EyeExpression.Open,
                mouth = MouthExpression.Flat,
                offsetX = 0.45f * sin(TWO_PI * 4f * t).toFloat() * (1f - t),
                glitch = if (t in 0.1f..0.65f) 1f else 0f,
                brightness = 0.94f,
            )

            IdleAction.Sway -> RobotPose(
                pupilX = 0.25f * oscillate,
                mouth = MouthExpression.Smile,
                offsetX = 1.2f * oscillate,
                rotation = 2f * oscillate,
                antenna = 0.2f,
            )
        }
    }

    // -------------------------------------------------------- ambient sleep

    fun sleepPose(action: SleepAction, progress: Float): RobotPose {
        val t = progress.coerceIn(0f, 1f)
        val bell = sin(PI_F * t).toFloat()
        val oscillate = sin(TWO_PI * t).toFloat()
        return when (action) {
            SleepAction.DeepSleepBreath -> RobotPose(
                eyes = EyeExpression.Closed,
                mouth = MouthExpression.Neutral,
                offsetY = 0.75f * bell,
                scale = 1f + 0.022f * bell,
                brightness = 0.88f + 0.08f * bell,
            )

            SleepAction.BigYawn -> RobotPose(
                eyes = EyeExpression.Closed,
                mouth = if (t in 0.15f..0.82f) MouthExpression.Open else MouthExpression.Neutral,
                scale = 1f + 0.04f * bell,
                offsetY = -0.5f * bell,
                antenna = 0.2f * bell,
                brightness = 0.92f,
            )

            SleepAction.HeavyLidsPeek -> RobotPose(
                eyes = when {
                    t in 0.28f..0.58f -> EyeExpression.Squint
                    else -> EyeExpression.Closed
                },
                pupilY = 0.5f,
                mouth = MouthExpression.Flat,
                offsetY = 0.4f * bell,
                brightness = 0.86f,
            )

            SleepAction.SleepySigh -> RobotPose(
                eyes = EyeExpression.Closed,
                mouth = if (t in 0.2f..0.65f) MouthExpression.O else MouthExpression.Neutral,
                offsetY = if (t < 0.4f) -0.6f * (t / 0.4f) else 0.9f * ((t - 0.4f) / 0.6f) * (1f - t),
                rotation = -1.8f * bell,
                brightness = 0.85f,
            )

            SleepAction.DreamAntennaTwitch -> RobotPose(
                eyes = EyeExpression.Closed,
                mouth = MouthExpression.Smirk,
                offsetX = 0.25f * sin(TWO_PI * 2f * t).toFloat(),
                antenna = triangleWave(t * 3f),
                brightness = 0.90f,
            )

            SleepAction.DozeTilt -> RobotPose(
                eyes = EyeExpression.Closed,
                mouth = MouthExpression.Neutral,
                rotation = 4.2f * bell,
                offsetX = 0.55f * bell,
                offsetY = 0.65f * bell,
                brightness = 0.84f,
            )
        }
    }

    // --------------------------------------------------- active: generating

    fun speakingPose(action: SpeakingAction, progress: Float): RobotPose {
        val t = progress.coerceIn(0f, 1f)
        val bell = sin(PI_F * t).toFloat()
        val oscillate = sin(TWO_PI * t).toFloat()
        return when (action) {
            SpeakingAction.ExplainNod -> RobotPose(
                eyes = if (t in 0.44f..0.56f) EyeExpression.Closed else EyeExpression.Open,
                pupilX = 0.2f * oscillate,
                offsetY = 0.85f * sin(TWO_PI * 2f * t).toFloat(),
                antenna = 0.45f * bell,
            )

            SpeakingAction.ReadAcrossLine -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = -0.9f + 1.8f * ((t * 1.4f).coerceAtMost(1f)),
                pupilY = 0.25f,
                offsetX = (-0.35f + 0.7f * t) * bell,
                antenna = 0.3f,
            )

            SpeakingAction.AddressLeftRight -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = when {
                    t < 0.38f -> -0.8f
                    t < 0.62f -> 0f
                    else -> 0.8f
                },
                rotation = 2.8f * oscillate,
                offsetX = 0.45f * oscillate,
            )

            SpeakingAction.FocusedStream -> RobotPose(
                eyes = if (t in 0.2f..0.8f) EyeExpression.Squint else EyeExpression.Open,
                pupilY = 0.1f,
                scale = 1f + 0.028f * bell,
                offsetY = -0.35f * bell,
                antenna = triangleWave(t * 2f),
            )

            SpeakingAction.EnthusiasticTalk -> RobotPose(
                eyes = EyeExpression.Happy,
                offsetY = -1.2f * abs(sin(TWO_PI * t)).toFloat(),
                scale = 1f + 0.025f * bell,
                antenna = 0.75f * bell,
            )

            SpeakingAction.ThoughtfulAside -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = -0.65f,
                pupilY = -0.55f,
                rotation = -3.2f * bell,
                offsetY = -0.25f * bell,
            )
        }
    }

    // ----------------------------------------------------- active: thinking

    fun thinkingPose(action: ThinkingAction, progress: Float): RobotPose {
        val t = progress.coerceIn(0f, 1f)
        val bell = sin(PI_F * t).toFloat()
        val oscillate = sin(TWO_PI * t).toFloat()
        return when (action) {
            ThinkingAction.MatrixScan -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = when ((t * 4f).toInt()) {
                    0 -> -0.95f
                    1 -> 0.95f
                    2 -> -0.5f
                    else -> 0.7f
                },
                pupilY = if (((t * 4f).toInt()) % 2 == 0) -0.7f else 0.6f,
                antenna = triangleWave(t * 3f),
            )

            ThinkingAction.DeepPonder -> RobotPose(
                eyes = EyeExpression.Squint,
                pupilX = -0.8f,
                pupilY = -0.7f,
                mouth = MouthExpression.Flat,
                rotation = -3.8f * bell,
                offsetX = -0.35f * bell,
                antenna = 0.4f * bell,
            )

            ThinkingAction.IdeaSpark -> RobotPose(
                eyes = if (t in 0.25f..0.78f) EyeExpression.Wide else EyeExpression.Open,
                mouth = if (t in 0.3f..0.75f) MouthExpression.O else MouthExpression.Neutral,
                offsetY = -1.1f * bell,
                scale = 1f + 0.035f * bell,
                antenna = 1f,
            )

            ThinkingAction.ComputeSway -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = 0.85f * oscillate,
                mouth = MouthExpression.Flat,
                rotation = 3.2f * oscillate,
                offsetX = 0.55f * oscillate,
                glitch = if (t in 0.42f..0.56f) 0.7f else 0f,
                antenna = triangleWave(t * 2f),
            )

            ThinkingAction.CeilingRecall -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = 0.2f * oscillate,
                pupilY = -1f,
                mouth = MouthExpression.O,
                offsetY = -0.7f * bell,
                antenna = 0.85f * bell,
            )
        }
    }

    // ------------------------------------------------------ active: loading

    fun loadingPose(action: LoadingAction, progress: Float): RobotPose {
        val t = progress.coerceIn(0f, 1f)
        val bell = sin(PI_F * t).toFloat()
        val oscillate = sin(TWO_PI * t).toFloat()
        return when (action) {
            LoadingAction.PowerInhale -> RobotPose(
                mouth = MouthExpression.O,
                offsetY = -0.9f * bell,
                scale = 1f + 0.035f * bell,
                antenna = 0.85f * bell,
            )

            LoadingAction.FocusTilt -> RobotPose(
                mouth = MouthExpression.Flat,
                rotation = 2.8f * bell,
                offsetX = 0.35f * bell,
                antenna = 0.4f,
            )

            LoadingAction.SyncPulse -> RobotPose(
                mouth = MouthExpression.Neutral,
                scale = 1f + 0.025f * abs(oscillate),
                antenna = triangleWave(t * 3f),
            )

            LoadingAction.AnticipateSway -> RobotPose(
                mouth = MouthExpression.Smile,
                offsetX = 0.6f * oscillate,
                rotation = 1.8f * oscillate,
                antenna = 0.5f * bell,
            )
        }
    }

    // -------------------------------------------------------- active: error

    fun errorPose(action: ErrorAction, progress: Float): RobotPose {
        val t = progress.coerceIn(0f, 1f)
        val bell = sin(PI_F * t).toFloat()
        val oscillate = sin(TWO_PI * 2f * t).toFloat()
        return when (action) {
            ErrorAction.CrossEyedShake -> RobotPose(
                eyes = EyeExpression.Cross,
                mouth = MouthExpression.Frown,
                offsetX = 0.75f * sin(TWO_PI * 3f * t).toFloat() * (1f - 0.5f * t),
                rotation = 3.2f * oscillate * (1f - 0.5f * t),
            )

            ErrorAction.GlitchMeltdown -> RobotPose(
                eyes = if (t in 0.15f..0.75f) EyeExpression.Wide else EyeExpression.Cross,
                mouth = MouthExpression.Flat,
                offsetX = 0.85f * sin(TWO_PI * 4f * t).toFloat() * (1f - t),
                glitch = if (t in 0.1f..0.75f) 1f else 0f,
                brightness = 0.90f,
            )

            ErrorAction.DizzyKnockout -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = cos(TWO_PI * 1.5f * t),
                pupilY = sin(TWO_PI * 1.5f * t),
                mouth = MouthExpression.Open,
                rotation = 5.5f * oscillate * (1f - 0.35f * t),
                brightness = 0.92f,
            )

            ErrorAction.SadSlump -> RobotPose(
                eyes = EyeExpression.Sad,
                mouth = MouthExpression.Frown,
                offsetY = 1.15f * bell,
                rotation = -2.8f * bell,
                scale = 1f - 0.025f * bell,
                brightness = 0.82f,
            )

            ErrorAction.FrustratedFume -> RobotPose(
                eyes = EyeExpression.Angry,
                mouth = MouthExpression.Frown,
                offsetX = 0.45f * sin(TWO_PI * 3f * t).toFloat(),
                offsetY = -0.35f * bell,
                antenna = triangleWave(t * 3f),
            )
        }
    }

    // ------------------------------------------------------ discrete events

    fun eventPose(action: EventAction, progress: Float): RobotPose {
        val t = progress.coerceIn(0f, 1f)
        val bell = sin(PI_F * t).toFloat()
        val oscillate = sin(TWO_PI * t).toFloat()
        return when (action) {
            // --- MessageSent ---
            EventAction.SentCatchSignal -> RobotPose(
                eyes = EyeExpression.Wide,
                pupilY = -0.6f * bell,
                mouth = MouthExpression.O,
                offsetY = -1.4f * bell,
                scale = 1f + 0.04f * bell,
                antenna = 1f,
            )

            EventAction.SentCopyThatNod -> RobotPose(
                eyes = if (t in 0.3f..0.55f) EyeExpression.Closed else EyeExpression.Open,
                mouth = MouthExpression.Smile,
                offsetY = 1.2f * sin(TWO_PI * t).toFloat(),
                antenna = 0.7f * bell,
            )

            EventAction.SentBraceForWork -> RobotPose(
                eyes = EyeExpression.Squint,
                mouth = MouthExpression.Flat,
                offsetY = if (t < 0.45f) 0.9f * (t / 0.45f) else -1.1f * (1f - t),
                scale = 1f + 0.03f * bell,
                antenna = 0.8f,
            )

            EventAction.SentAntennaAck -> RobotPose(
                eyes = EyeExpression.Open,
                pupilY = -0.8f,
                mouth = MouthExpression.Smile,
                antenna = triangleWave(t * 4f),
                rotation = 2.5f * bell,
            )

            // --- GenerationCompleted ---
            EventAction.CompleteProudHop -> RobotPose(
                eyes = EyeExpression.Happy,
                mouth = MouthExpression.Smile,
                offsetY = -2.2f * bell,
                scale = 1f + 0.045f * bell,
                antenna = 0.95f * bell,
            )

            EventAction.CompleteSatisfiedNod -> RobotPose(
                eyes = if (t in 0.25f..0.38f || t in 0.68f..0.80f) {
                    EyeExpression.Closed
                } else {
                    EyeExpression.Happy
                },
                mouth = MouthExpression.Smile,
                offsetY = 1.15f * sin(TWO_PI * 2f * t).toFloat() * (1f - 0.3f * t),
            )

            EventAction.CompleteFriendlyWink -> RobotPose(
                eyes = if (t in 0.15f..0.82f) EyeExpression.WinkRight else EyeExpression.Open,
                mouth = MouthExpression.Smirk,
                rotation = 3.5f * bell,
                offsetY = -0.5f * bell,
                antenna = 0.6f * bell,
            )

            EventAction.CompleteReliefPhew -> RobotPose(
                eyes = if (t < 0.55f) EyeExpression.Closed else EyeExpression.Happy,
                mouth = if (t < 0.45f) MouthExpression.O else MouthExpression.Smile,
                offsetY = if (t < 0.35f) -0.8f * (t / 0.35f) else 0.7f * sin(PI_F * (t - 0.35f) / 0.65f).toFloat(),
                scale = 1f + 0.03f * bell,
            )

            EventAction.CompleteTaDaSpark -> RobotPose(
                eyes = if (t < 0.4f) EyeExpression.Wide else EyeExpression.Happy,
                mouth = MouthExpression.Open,
                rotation = -4f * oscillate * (1f - 0.4f * t),
                offsetY = -1.4f * bell,
                scale = 1f + 0.05f * bell,
                antenna = 1f,
            )

            // --- GenerationStopped ---
            EventAction.StopAbruptBrake -> RobotPose(
                eyes = EyeExpression.Wide,
                mouth = MouthExpression.O,
                offsetX = if (t < 0.4f) 0.9f * (t / 0.4f) else -0.45f * (1f - t),
                rotation = if (t < 0.4f) 4.5f * (t / 0.4f) else -2f * (1f - t),
            )

            EventAction.StopObedientMute -> RobotPose(
                eyes = if (t in 0.25f..0.60f) EyeExpression.Closed else EyeExpression.Open,
                mouth = MouthExpression.Flat,
                offsetY = 0.85f * bell,
            )

            EventAction.StopQuestionTilt -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = 0.6f,
                pupilY = -0.4f,
                mouth = MouthExpression.O,
                rotation = 5.5f * bell,
                antenna = 0.75f * bell,
            )

            EventAction.StopCalmReset -> RobotPose(
                eyes = if (t in 0.15f..0.35f || t in 0.58f..0.75f) {
                    EyeExpression.Closed
                } else {
                    EyeExpression.Open
                },
                mouth = MouthExpression.Neutral,
            )

            // --- ErrorOccurred ---
            EventAction.ErrorCrossShake -> errorPose(ErrorAction.CrossEyedShake, t)
            EventAction.ErrorGlitchBurst -> errorPose(ErrorAction.GlitchMeltdown, t)
            EventAction.ErrorDizzySpin -> errorPose(ErrorAction.DizzyKnockout, t)
            EventAction.ErrorSadDrop -> errorPose(ErrorAction.SadSlump, t)
            EventAction.ErrorAngryFume -> errorPose(ErrorAction.FrustratedFume, t)

            // --- ModelLoaded ---
            EventAction.WakePowerStretch -> RobotPose(
                eyes = if (t < 0.25f) EyeExpression.Closed else EyeExpression.Wide,
                mouth = MouthExpression.Smile,
                offsetY = -1.9f * bell,
                scale = 1f + 0.055f * bell,
                antenna = 1f,
            )

            EventAction.WakeBootBlink -> RobotPose(
                eyes = if (((t * 6f).toInt()) % 2 == 0) EyeExpression.Closed else EyeExpression.Open,
                mouth = MouthExpression.Smile,
                antenna = triangleWave(t * 3f),
            )

            EventAction.WakeReadyHop -> RobotPose(
                eyes = EyeExpression.Happy,
                mouth = MouthExpression.Open,
                offsetY = -2.3f * bell,
                scale = 1f + 0.04f * bell,
                antenna = 0.9f * bell,
            )

            EventAction.WakeSelfCheck -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = when {
                    t < 0.32f -> -1f
                    t < 0.64f -> 1f
                    else -> 0f
                },
                mouth = MouthExpression.Smile,
                offsetY = if (t > 0.65f) 0.9f * sin(PI_F * (t - 0.65f) / 0.35f).toFloat() else 0f,
                antenna = 0.7f * bell,
            )

            // --- UserTyping ---
            EventAction.TypingPeekDown -> RobotPose(
                eyes = EyeExpression.Open,
                pupilY = 0.95f,
                mouth = MouthExpression.Smile,
                offsetY = 0.65f * bell,
                scale = 1f + 0.02f * bell,
            )

            EventAction.TypingTrackLine -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = -0.85f + 1.7f * t,
                pupilY = 0.85f,
                mouth = MouthExpression.Neutral,
                offsetX = (-0.3f + 0.6f * t) * bell,
                offsetY = 0.45f * bell,
            )

            EventAction.TypingEagerListen -> RobotPose(
                eyes = EyeExpression.Happy,
                pupilY = 0.75f,
                mouth = MouthExpression.Smile,
                rotation = 3.6f * bell,
                offsetY = 0.4f * bell,
                antenna = 0.6f * bell,
            )

            EventAction.TypingInspectCurious -> RobotPose(
                eyes = if (t in 0.2f..0.75f) EyeExpression.Wide else EyeExpression.Open,
                pupilX = 0.4f * oscillate,
                pupilY = 0.8f,
                mouth = MouthExpression.O,
                scale = 1f + 0.04f * bell,
                antenna = 0.85f * bell,
            )

            // --- ScrollFinished ---
            EventAction.ScrollSettleBlink -> RobotPose(
                eyes = if (t in 0.15f..0.38f || t in 0.60f..0.80f) {
                    EyeExpression.Closed
                } else {
                    EyeExpression.Open
                },
                mouth = MouthExpression.Smile,
            )

            EventAction.ScrollFastDizzy -> RobotPose(
                eyes = EyeExpression.Open,
                pupilX = cos(TWO_PI * t),
                pupilY = sin(TWO_PI * t),
                mouth = MouthExpression.O,
                rotation = 4.5f * oscillate * (1f - 0.4f * t),
            )

            EventAction.ScrollFoundNod -> RobotPose(
                eyes = EyeExpression.Happy,
                mouth = MouthExpression.Smile,
                offsetY = 1.05f * sin(TWO_PI * t).toFloat(),
            )

            EventAction.ScrollShakeReset -> RobotPose(
                eyes = EyeExpression.Open,
                mouth = MouthExpression.Flat,
                rotation = 4f * sin(TWO_PI * 2f * t).toFloat() * (1f - 0.3f * t),
                offsetX = 0.4f * sin(TWO_PI * 2f * t).toFloat() * (1f - 0.3f * t),
            )
        }
    }

    /**
     * Zero-cost static pose while the user is actively dragging/flinging the
     * message list ([direction] < 0 = scrolling up to older messages, > 0 =
     * scrolling down to newer messages). No ticker runs during the gesture;
     * [variant] rotates on each scroll start so consecutive scrolls vary.
     */
    fun scrollGazePose(direction: Int, variant: Int): RobotPose {
        val up = direction < 0
        val v = (variant and 0x7fffffff) % 3
        return if (up) {
            when (v) {
                0 -> RobotPose(
                    eyes = EyeExpression.Open,
                    pupilY = -0.95f,
                    offsetY = -0.55f,
                )
                1 -> RobotPose(
                    eyes = EyeExpression.Squint,
                    pupilX = -0.45f,
                    pupilY = -0.9f,
                    mouth = MouthExpression.Flat,
                    rotation = -2.5f,
                    offsetY = -0.45f,
                )
                else -> RobotPose(
                    eyes = EyeExpression.Wide,
                    pupilY = -0.95f,
                    mouth = MouthExpression.O,
                    offsetY = -0.65f,
                    antenna = 0.7f,
                )
            }
        } else {
            when (v) {
                0 -> RobotPose(
                    eyes = EyeExpression.Open,
                    pupilY = 0.95f,
                    offsetY = 0.55f,
                )
                1 -> RobotPose(
                    eyes = EyeExpression.Happy,
                    pupilY = 0.9f,
                    mouth = MouthExpression.Smile,
                    offsetY = 0.5f,
                )
                else -> RobotPose(
                    eyes = EyeExpression.Open,
                    pupilX = 0.4f,
                    pupilY = 0.95f,
                    rotation = 2.5f,
                    offsetY = 0.55f,
                )
            }
        }
    }

    // -------------------------------------------------------------- reactions

    fun reactionPose(
        reaction: TapReaction,
        progress: Float,
        tapX: Float,
        tapY: Float,
    ): RobotPose {
        val t = progress.coerceIn(0f, 1f)
        val bell = sin(PI_F * t).toFloat()
        val nx = tapX.coerceIn(-1f, 1f)
        val ny = tapY.coerceIn(-1f, 1f)
        return when (reaction) {
            TapReaction.Hop -> RobotPose(
                eyes = EyeExpression.Happy,
                mouth = MouthExpression.Smile,
                offsetY = -2.4f * bell,
                scale = 1f + 0.04f * bell,
                antenna = 0.8f * bell,
            )

            TapReaction.Giggle -> RobotPose(
                eyes = EyeExpression.Happy,
                mouth = MouthExpression.Open,
                offsetY = -1.5f * abs(sin(TWO_PI * 2f * t)).toFloat() * (1f - 0.3f * t),
                scale = 1f + 0.025f * abs(sin(PI_F * t)).toFloat(),
            )

            TapReaction.Wink -> RobotPose(
                eyes = if (t in 0.12f..0.82f) EyeExpression.WinkRight else EyeExpression.Open,
                mouth = MouthExpression.Smirk,
                rotation = 2.5f * bell,
            )

            TapReaction.LookAtTap -> RobotPose(
                pupilX = nx * 1.1f,
                pupilY = ny * 1.1f,
                mouth = MouthExpression.Smile,
                rotation = nx * 5f * bell,
                offsetX = nx * 0.6f * bell,
                offsetY = ny * 0.3f * bell,
            )

            TapReaction.Surprised -> RobotPose(
                eyes = EyeExpression.Wide,
                mouth = MouthExpression.O,
                offsetY = -0.5f * bell,
                scale = 1f + 0.07f * bell,
                antenna = 1f,
            )

            TapReaction.Dizzy -> RobotPose(
                pupilX = cos(TWO_PI * 1.5f * t),
                pupilY = sin(TWO_PI * 1.5f * t),
                mouth = MouthExpression.Open,
                rotation = 6f * sin(TWO_PI * 2f * t).toFloat() * (1f - 0.4f * t),
                brightness = 0.95f,
            )

            TapReaction.Annoyed -> RobotPose(
                eyes = EyeExpression.Squint,
                mouth = MouthExpression.Frown,
                offsetX = 0.3f * sin(TWO_PI * 2f * t).toFloat(),
                rotation = 3f * sin(TWO_PI * 2f * t).toFloat(),
                antenna = 0.2f,
            )

            TapReaction.Shy -> RobotPose(
                eyes = EyeExpression.Happy,
                mouth = MouthExpression.Smile,
                offsetY = 0.8f * bell,
                scale = 1f - 0.04f * bell,
                rotation = -1.5f * bell,
                brightness = 0.9f,
            )

            TapReaction.Laugh -> RobotPose(
                eyes = EyeExpression.Happy,
                mouth = MouthExpression.Open,
                offsetY = -1.8f * abs(sin(TWO_PI * 3f * t)).toFloat() * (1f - 0.25f * t),
                scale = 1f + 0.035f * abs(sin(PI_F * t)).toFloat(),
                antenna = 0.6f,
            )

            TapReaction.No -> RobotPose(
                eyes = EyeExpression.Open,
                mouth = MouthExpression.Flat,
                rotation = 5f * sin(TWO_PI * 2f * t).toFloat(),
                offsetX = 0.5f * sin(TWO_PI * 2f * t).toFloat(),
            )

            TapReaction.Yes -> RobotPose(
                eyes = EyeExpression.Happy,
                mouth = MouthExpression.Smile,
                offsetY = 1f * sin(TWO_PI * 2f * t).toFloat(),
            )

            TapReaction.RollEyes -> RobotPose(
                pupilX = cos(TWO_PI * t),
                pupilY = sin(TWO_PI * t),
                mouth = MouthExpression.Flat,
            )

            TapReaction.Glitch -> RobotPose(
                eyes = EyeExpression.Wide,
                mouth = MouthExpression.Flat,
                offsetX = 0.8f * sin(TWO_PI * 5f * t).toFloat() * (1f - t),
                glitch = 1f,
                brightness = 0.94f,
            )

            TapReaction.Sleepy -> RobotPose(
                eyes = if (t > 0.25f) EyeExpression.Closed else EyeExpression.Open,
                mouth = MouthExpression.Neutral,
                offsetY = 1.2f * bell,
                antenna = 0f,
                brightness = 0.8f,
            )

            TapReaction.Spark -> RobotPose(
                eyes = EyeExpression.Wide,
                mouth = MouthExpression.O,
                offsetY = -1f * bell,
                scale = 1f + 0.05f * bell,
                antenna = 1f,
            )

            TapReaction.Tilt -> RobotPose(
                pupilX = nx,
                pupilY = ny,
                mouth = MouthExpression.Smile,
                rotation = 6f * bell,
                offsetX = nx * 0.4f * bell,
                antenna = 0.3f * bell,
            )
        }
    }

    private fun triangleWave(value: Float): Float {
        val phase = value % 1f
        return 1f - abs(2f * phase - 1f)
    }
}
