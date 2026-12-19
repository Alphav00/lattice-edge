package dev.lattice.edge.context

import dev.lattice.edge.ime.CloudRule
import dev.lattice.edge.ime.ImeAction
import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.Sensitivity
import dev.lattice.edge.ime.SensitivityGate
import dev.lattice.edge.screen.ScreenDenyList
import dev.lattice.edge.screen.ScreenRedactor
import dev.lattice.edge.screen.ScreenRefusal

/** The app's stored privacy state, read fresh for each run. [neverAi] is null until the list has loaded. */
data class PrivacyState(
    val neverAi: Set<String>?,
    val ownPackage: String,
    val denyList: Set<String> = ScreenDenyList.DEFAULT,
    val rules: List<CloudRule> = emptyList(),
    val privateMode: Boolean,
)

sealed interface ContextPrep {
    data class Ready(val envelope: ContextEnvelope) : ContextPrep
    data class Refused(val reason: ScreenRefusal) : ContextPrep
    /** The never-AI list has not loaded, so nothing may be read yet. */
    data object NotLoaded : ContextPrep
}

/**
 * The one way from [RawContext] to a [ContextEnvelope]. It holds no privacy rules of its own:
 * [ScreenRedactor.refusal] decides whether the app may be read, [SensitivityGate] judges the field,
 * [ScreenRedactor.redactLine] masks, and [ImeRouterPolicy] decides what may leave the phone.
 */
object ContextGate {
    const val MAX_MESSAGES = 25
    const val MESSAGE_MAX_CHARS = 600
    const val SENDER_MAX_CHARS = 32
    const val DRAFT_MAX_CHARS = 1_000
    const val INTENT_MAX_CHARS = 1_000

    /** Invisible characters between two digits, which would hide a card number or code from the mask. */
    private val HIDDEN_IN_DIGITS = Regex("(?<=\\d)[\\u00AD\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]+(?=\\d)")

    fun prepare(raw: RawContext, privacy: PrivacyState): ContextPrep {
        val neverAi = privacy.neverAi ?: return ContextPrep.NotLoaded
        val host = raw.hostPackage?.trim()
        val sensitive = raw.draft?.let {
            SensitivityGate.classify(it.inputType, it.imeOptions, true, host, neverAi) == Sensitivity.SENSITIVE
        } ?: false
        ScreenRedactor.refusal(host, neverAi, privacy.ownPackage, privacy.denyList, sensitive)
            ?.let { return ContextPrep.Refused(it) }
        return ContextPrep.Ready(
            ContextEnvelope(
                hostPackage = host.orEmpty(),
                recentMessages = raw.messages.takeLast(MAX_MESSAGES)
                    .map { it.copy(sender = clean(it.sender, SENDER_MAX_CHARS), text = clean(it.text, MESSAGE_MAX_CHARS)) }
                    .filter { it.text.isNotEmpty() },
                currentDraft = clean(raw.draft?.text.orEmpty(), DRAFT_MAX_CHARS),
                userIntent = clean(raw.userIntent, INTENT_MAX_CHARS),
                mode = raw.mode,
            ),
        )
    }

    /** Whether a typed swarm task may leave the phone: never in Private mode, else only by a rule for this very app. */
    fun swarmAllowed(hostPackage: String, privacy: PrivacyState): Boolean =
        ImeRouterPolicy.cloudAllowed(privacy.rules, hostPackage, ImeAction.Swarm, privateMode = privacy.privateMode)

    /** One line, masked by the screen rules, then cut. Masking comes first so a cut can't split a number out of the mask. */
    internal fun clean(text: String, maxChars: Int): String =
        ScreenRedactor.redactLine(text.replace(HIDDEN_IN_DIGITS, "").replace("\u0000", ""), maxChars)
}
