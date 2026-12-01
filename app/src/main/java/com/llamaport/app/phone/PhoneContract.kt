package com.llamaport.app.phone

/** Capability is granted to a single visible run, never to a model or a package globally.
 *
 * [AUTONOMOUS] removes both the read-only limits and every confirmation: the run keeps acting on
 * its own. It is a deliberate, per-run choice, and the panic Stop stays the only control. */
internal enum class PhoneTrust { READ_ONLY, FULL_INPUT, AUTONOMOUS }
internal enum class PhonePhase { IDLE, RUNNING, PAUSED, CONFIRMING, FINISHED, STOPPED, FAILED }

internal data class PhoneConfig(
    val sessionId: String,
    val modelLabel: String,
    val trust: PhoneTrust,
    val images: Boolean,
)

internal data class PhoneState(
    val connected: Boolean = false,
    val phase: PhonePhase = PhonePhase.IDLE,
    val sessionId: String? = null,
    val runId: String? = null,
    val bubble: String = "",
    val confirmation: String? = null,
    val approvalId: Long = 0,
    val busyQuestion: Boolean = false,
    /** Level this run was started with; shown by the overlay and consulted by the bridge. */
    val trust: PhoneTrust = PhoneTrust.READ_ONLY,
) {
    val active: Boolean get() = phase == PhonePhase.RUNNING || phase == PhonePhase.PAUSED || phase == PhonePhase.CONFIRMING
}

/** Durable, user-visible record. Do not put raw screen payloads or model reasoning here. */
internal data class PhoneEvent(
    val id: Long,
    val runId: String,
    val sessionId: String,
    val role: String,
    val text: String,
    val tool: String? = null,
    val terminal: Boolean = false,
    val failed: Boolean = false,
)

internal data class PhoneTurn(val role: String, val text: String, val isCurrentTask: Boolean = false)
internal data class PhoneImage(val mime: String, val bytes: ByteArray)
internal data class PhoneNode(
    val id: Int,
    val role: String,
    val label: String,
    val actions: Set<String>,
    val editable: Boolean = false,
    val checked: Boolean? = null,
    val selected: Boolean = false,
    val navigation: Boolean = false,
    /** Local confirmation evidence: never substitute a placeholder or an accessibility label. */
    val inputValue: String? = null,
)

/** stamp identifies both the target window and the actionable contents. */
internal data class PhoneScreen(
    val stamp: String,
    val windowId: Int,
    val packageName: String,
    val surface: String,
    val nodes: List<PhoneNode>,
    val blocked: Boolean = false,
    val sensitive: Boolean = false,
    val truncated: Boolean = false,
)

internal data class PhoneAction(
    val name: String,
    val target: String = "",
    val node: Int = -1,
    val operation: String = "",
    val text: String = "",
    val stamp: String = "",
)
/** [dispatched] tells "nothing reached Android" (the model may correct itself) from an
 * uncertain outcome after a real dispatch, which must never be retried automatically. */
internal data class PhoneResult(val ok: Boolean, val message: String, val dispatched: Boolean = true)

/** All device dispatches and run-state transitions happen on the main thread. */
internal interface PhoneDevice {
    fun showControls(): Boolean
    fun controlsReady(): Boolean
    fun hideControls()
    /** Already disarmed; optionally leave the final answer visible briefly. */
    fun retireControls() = hideControls()
    fun observe(): PhoneScreen
    fun act(action: PhoneAction, expected: PhoneScreen): PhoneResult
    suspend fun capture(expected: PhoneScreen, active: () -> Boolean): PhoneImage?
}

/** The model backend itself failed (network, quota, provider error). Nothing was observed or
 * dispatched, so the run pauses with an explanation instead of failing silently. */
internal class PhoneBrainException(message: String) : Exception(message)

internal interface PhoneBrain {
    suspend fun reply(history: List<PhoneTurn>, screen: PhoneScreen?, image: PhoneImage?, allowActions: Boolean, active: () -> Boolean): String
    fun abort()
}
