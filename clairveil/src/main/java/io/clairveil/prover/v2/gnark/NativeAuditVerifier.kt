package io.clairveil.prover.v2.gnark

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException

/** Fixed public-data JNI boundary, shared by the JVM and Android artifact tests. */
internal object NativeAuditVerifier {
    private val loaded: Unit by lazy {
        try {
            System.loadLibrary("clairveil_audit_verifier")
        } catch (error: UnsatisfiedLinkError) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Bundled audit proof verifier is unavailable for this runtime; no verification fallback is allowed",
                error
            )
        }
    }

    fun verify(kind: Int, key: ByteArray, publicWitness: ByteArray, proof: ByteArray): Boolean {
        loaded
        return verifyNative(kind, key, publicWitness, proof) == 1
    }

    private external fun verifyNative(kind: Int, key: ByteArray, publicWitness: ByteArray, proof: ByteArray): Int
}
