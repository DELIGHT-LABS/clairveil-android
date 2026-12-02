package io.clairveil.evm.abi

import java.util.Collections

/** Public log fields for the host's authenticated submission journal, not evidence that a transaction succeeded. */
public class EvmPrivacyEvent(topics: List<String>, public val data: String) {
    public val topics: List<String> = Collections.unmodifiableList(ArrayList(topics))

    init {
        require(this.topics.size <= 4 && this.topics.all { TOPIC.matches(it) }) { "Invalid EVM log topics" }
        require(data.startsWith("0x") && data.length % 2 == 0 && data.drop(2).all { it in "0123456789abcdefABCDEF" }) {
            "Invalid EVM log data"
        }
    }

    private companion object {
        val TOPIC = Regex("0x[0-9a-fA-F]{64}")
    }
}
