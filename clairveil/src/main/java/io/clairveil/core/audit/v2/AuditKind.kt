package io.clairveil.core.audit.v2

public enum class AuditKind(public val wireValue: Int, public val plaintextFields: Int, public val envelopeSize: Int) {
    DEPOSIT(1, 6, 336), WITHDRAW(2, 2, 208), TRANSFER(3, 13, 560), BATCH_TRANSFER(4, 177, 5808);
    public fun validateCounts(inputs: Int, outputs: Int) {
        require(
            when (this) {
                DEPOSIT -> inputs == 0 && outputs == 1
                WITHDRAW -> inputs == 1 && outputs == 0
                TRANSFER -> inputs == 2 && outputs == 2
                BATCH_TRANSFER -> inputs in 1..16 && outputs in 1..32
            }
        ) { "Audit kind/count mismatch" }
    }
}
