package io.clairveil.operation

/** Chain adapters call these in order, immediately before network I/O and immediately on acceptance. */
public interface PrivacySubmissionObserver {
    public suspend fun beforeBroadcast(signedTransaction: ByteArray, expectedTxHash: String = "")
    public suspend fun accepted(txHash: String)

    public companion object {
        /** Only for low-level submissions whose lifecycle is tracked by the host. */
        public val untracked: PrivacySubmissionObserver = object : PrivacySubmissionObserver {
            override suspend fun beforeBroadcast(signedTransaction: ByteArray, expectedTxHash: String) = Unit
            override suspend fun accepted(txHash: String) = Unit
        }
    }
}
