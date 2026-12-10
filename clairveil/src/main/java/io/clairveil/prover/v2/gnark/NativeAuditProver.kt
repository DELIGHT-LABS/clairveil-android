package io.clairveil.prover.v2.gnark

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException

/** Private, in-process JNI boundary. Witness arrays are owned and cleared by the caller. */
internal object NativeAuditProver {
    private val supportedKinds: Int by lazy {
        try {
            System.loadLibrary("clairveil_audit_verifier")
            supportedKindsNative()
        } catch (_: LinkageError) {
            0
        } catch (_: SecurityException) {
            0
        }
    }

    internal fun isAvailable(kind: Int): Boolean = kind in 1..4 && (supportedKinds and (1 shl (kind - 1))) != 0

    internal fun requireAvailable(kind: Int) {
        if (!isAvailable(kind)) throw unavailable()
    }

    internal fun warmUp(
        kind: Int,
        r1csPath: String,
        r1csSha256: String,
        pkPath: String,
        pkSha256: String
    ): Boolean {
        if (!isAvailable(kind)) return false
        return try {
            warmUpNative(kind, r1csPath, r1csSha256, pkPath, pkSha256)
        } catch (_: LinkageError) {
            false
        }
    }

    internal fun prove(
        kind: Int,
        r1csPath: String,
        r1csSha256: String,
        pkPath: String,
        pkSha256: String,
        publicWitness: ByteArray,
        fullWitness: ByteArray
    ): ByteArray? {
        requireAvailable(kind)
        return try {
            proveNative(kind, r1csPath, r1csSha256, pkPath, pkSha256, publicWitness, fullWitness)
        } catch (_: LinkageError) {
            throw unavailable()
        }
    }

    internal fun clearCache() {
        if (supportedKinds != 0) clearCacheNative()
    }

    internal fun lastTimings(): LongArray {
        if (supportedKinds == 0) throw unavailable()
        return lastTimingsNative()
    }

    private fun unavailable() = ClairveilException(
        ClairveilErrorCode.UNSUPPORTED_OPERATION,
        "Bundled audit proof prover is unavailable for this circuit on this runtime"
    )

    private external fun supportedKindsNative(): Int
    private external fun clearCacheNative()
    private external fun lastTimingsNative(): LongArray
    private external fun warmUpNative(
        kind: Int,
        r1csPath: String,
        r1csSha256: String,
        pkPath: String,
        pkSha256: String
    ): Boolean
    private external fun proveNative(
        kind: Int,
        r1csPath: String,
        r1csSha256: String,
        pkPath: String,
        pkSha256: String,
        publicWitness: ByteArray,
        fullWitness: ByteArray
    ): ByteArray?
}
