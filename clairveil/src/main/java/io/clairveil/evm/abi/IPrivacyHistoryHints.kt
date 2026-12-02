package io.clairveil.evm.abi

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Hex
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.types.Bytes32
import java.util.Collections

/** Public lookup hints, not proof of ownership, inclusion or spending. Use receipts and height-pinned scans for those. */
public class IPrivacyHistoryHints internal constructor(public val kind: AuditKind, inputs: Set<Bytes32>, outputs: Set<Bytes32>) {
    public val nullifiers: Set<Bytes32> = Collections.unmodifiableSet(LinkedHashSet(inputs))
    public val commitments: Set<Bytes32> = Collections.unmodifiableSet(LinkedHashSet(outputs))
}

/** Only decodes the public identifiers of this ABI; unknown selectors and malformed offsets have no hints. */
public fun IPrivacyV2Abi.decodeHistoryHints(input: String): IPrivacyHistoryHints? {
    if (input.length > 2_097_154) return null
    val hex = input.removePrefix("0x").removePrefix("0X")
    if (hex.length < 8 || (hex.length - 8) % 64 != 0) return null
    val kind = IPrivacyMethod.entries.firstOrNull { hex.startsWith(it.selector, ignoreCase = true) }?.kind ?: return null
    return try {
        IPrivacyHistoryWords(Hex.decode(hex.substring(8))).read(kind)
    } catch (_: IllegalArgumentException) { null } catch (_: ClairveilException) { null }
}
