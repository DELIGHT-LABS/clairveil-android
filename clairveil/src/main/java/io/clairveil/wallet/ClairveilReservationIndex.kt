package io.clairveil.wallet

import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.Hex
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.ClairveilNoteReservationStore
import io.clairveil.storage.PrivacyNoteScope

/** Connects reads to the same durable reservations as the spending wallet, without a signer or journal. */
public class ClairveilReservationIndex(private val store: ClairveilNoteReservationStore, indexKey: ByteArray) : AutoCloseable {
    private val key = indexKey.also { require(it.size >= 32) { "A persistent reservation index key of at least 32 bytes is required" } }.copyOf()
    private var closed = false

    @Synchronized
    internal fun manager(scope: PrivacyNoteScope): ClairveilNoteReservationManager {
        check(!closed) { "Reservation index is closed" }
        val owner = Hex.encode(CryptoPrimitives.sha256(("clairveil.wallet.reservation.v2\n${scope.networkDigest?.toHex()}\n${scope.chainId}\n${scope.pool}\n${scope.shieldedAddress}").encodeToByteArray()))
        return ClairveilNoteReservationManager(owner, key, store)
    }

    /** Wipes the factory's copy; does not close the app's database or invalidate already-open sessions. */
    @Synchronized
    override fun close() { closed = true; key.fill(0) }
    override fun toString(): String = "ClairveilReservationIndex(<redacted>)"
}
