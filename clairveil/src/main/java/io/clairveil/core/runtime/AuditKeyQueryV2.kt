package io.clairveil.core.runtime

public class AuditKeyQueryV2(record: ByteArray, storeKey: ByteArray, public val stateHeight: Long) {
    private val raw = record.copyOf()
    private val key = storeKey.copyOf()
    public val record: ByteArray get() = raw.copyOf()
    public val storeKey: ByteArray get() = key.copyOf()
    init { require(raw.size == 261 && key.size == 9 && stateHeight >= 0) }
}
