#include <jni.h>
#include <stdint.h>
#include <stddef.h>

extern int ClairveilAuditVerify(int kind, unsigned char *key, size_t key_len,
    unsigned char *public, size_t public_len, unsigned char *proof, size_t proof_len);

JNIEXPORT jint JNICALL
Java_io_clairveil_prover_v2_gnark_NativeAuditVerifier_verifyNative(
    JNIEnv *env, jobject self, jint kind, jbyteArray key, jbyteArray public, jbyteArray proof) {
    (void)self;
    if (key == NULL || public == NULL || proof == NULL || kind < 1 || kind > 4) return 0;
    if ((*env)->GetArrayLength(env, key) != 1068 ||
        (*env)->GetArrayLength(env, public) != 748 ||
        (*env)->GetArrayLength(env, proof) != 164) return 0;
    // Bounded copies, not critical-array pins: Go can schedule/GC during the pairing operation.
    unsigned char key_bytes[1068], public_bytes[748], proof_bytes[164];
    (*env)->GetByteArrayRegion(env, key, 0, 1068, (jbyte *)key_bytes);
    if ((*env)->ExceptionCheck(env)) return 0;
    (*env)->GetByteArrayRegion(env, public, 0, 748, (jbyte *)public_bytes);
    if ((*env)->ExceptionCheck(env)) return 0;
    (*env)->GetByteArrayRegion(env, proof, 0, 164, (jbyte *)proof_bytes);
    if ((*env)->ExceptionCheck(env)) return 0;
    return ClairveilAuditVerify(kind, key_bytes, sizeof(key_bytes),
        public_bytes, sizeof(public_bytes), proof_bytes, sizeof(proof_bytes));
}
