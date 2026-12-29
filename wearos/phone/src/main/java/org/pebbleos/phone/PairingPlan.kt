package org.pebbleos.phone

internal enum class PairingStep {
    FIND, ENABLE, INSTALL, OPEN_FIRST, REGISTER, FINISH, CONNECTED
}

internal enum class ShizukuAccess {
    UNAVAILABLE, OUTDATED, BLOCKED, ASK, GRANTED
}

internal data class PairingPlan(
    val selected: Boolean,
    val enabled: Boolean,
    val installed: Boolean,
    val stopped: Boolean,
    val requested: Boolean,
    val confirmed: Boolean,
    val client: Boolean,
    val linked: Boolean,
    val registeringAgain: Boolean
) {
    val step: PairingStep
        get() = when {
            !selected -> PairingStep.FIND
            !enabled -> PairingStep.ENABLE
            linked -> PairingStep.CONNECTED
            !installed -> PairingStep.INSTALL
            stopped -> PairingStep.OPEN_FIRST
            !registeringAgain && (requested || confirmed || client) -> PairingStep.FINISH
            else -> PairingStep.REGISTER
        }
}
