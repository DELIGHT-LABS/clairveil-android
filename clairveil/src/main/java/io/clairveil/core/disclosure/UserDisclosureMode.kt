package io.clairveil.core.disclosure

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException

public enum class UserDisclosureMode(public val wireValue: Int) {
    NONE(0),
    PUBLIC(1),
    RECIPIENT_ENCRYPTED(2);

    public companion object {
        public fun fromWireValue(value: Int): UserDisclosureMode =
            values().firstOrNull { it.wireValue == value }
                ?: throw ClairveilException(
                    ClairveilErrorCode.INVALID_PAYLOAD,
                    "Unsupported user disclosure mode wire value: $value"
                )
    }
}
