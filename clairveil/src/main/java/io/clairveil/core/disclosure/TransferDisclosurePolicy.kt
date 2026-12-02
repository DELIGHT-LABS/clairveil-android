package io.clairveil.core.disclosure

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException

public enum class TransferDisclosurePolicy(public val wireValue: Int) {
    ALL_PRIVATE(0),
    AMOUNT(1),
    TO(2),
    AMOUNT_TO(3),
    FROM(4),
    AMOUNT_FROM(5),
    FROM_TO(6),
    AMOUNT_FROM_TO(7);

    public val disclosesAmount: Boolean
        get() = (wireValue and AMOUNT.wireValue) != 0

    public val disclosesTo: Boolean
        get() = (wireValue and TO.wireValue) != 0

    public val disclosesFrom: Boolean
        get() = (wireValue and FROM.wireValue) != 0

    public companion object {
        public fun fromFields(amount: Boolean, recipient: Boolean, sender: Boolean): TransferDisclosurePolicy =
            fromWireValue((if (amount) AMOUNT.wireValue else 0) or (if (recipient) TO.wireValue else 0) or (if (sender) FROM.wireValue else 0))

        public fun fromWireValue(value: Int): TransferDisclosurePolicy =
            values().firstOrNull { it.wireValue == value }
                ?: throw ClairveilException(
                    ClairveilErrorCode.INVALID_PAYLOAD,
                    "Unsupported transfer disclosure policy wire value: $value"
                )
    }
}
