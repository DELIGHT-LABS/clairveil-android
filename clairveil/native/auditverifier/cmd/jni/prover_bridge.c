#include <jni.h>
#include <stdint.h>
#include <stddef.h>
#include <stdlib.h>

extern int ClairveilAuditProve(int kind, char *r1cs_path, size_t r1cs_len, char *r1cs_sha,
    char *pk_path, size_t pk_len, char *pk_sha, char *raw_sha, unsigned char *public, size_t public_len,
    unsigned char *full, size_t full_len, unsigned char *out, size_t out_len);
extern int ClairveilAuditProverWarmUp(int kind, char *r1cs_path, size_t r1cs_len, char *r1cs_sha,
    char *pk_path, size_t pk_len, char *pk_sha, char *raw_sha);
extern uint32_t ClairveilAuditProverSupportedKinds(void);
extern void ClairveilAuditProverClearCache(void);
extern int ClairveilAuditProverLastTimings(int64_t *out, size_t count);

enum { PATH_BYTES = 4096, SHA_CHARS = 64, PI23_BYTES = 748, PROOF_BYTES = 164 };

// These sizes agree with the pinned PI23 and four secret schema lengths in Go.
static const jsize full_witness_sizes[] = {0, 1004, 3148, 6092, 46124};

static void erase_witness(void *buffer, size_t size) {
    volatile unsigned char *p = buffer;
    while (size-- != 0) *p++ = 0;
}

static int copy_sha(JNIEnv *env, jstring input, char output[SHA_CHARS]) {
    if (input == NULL || (*env)->GetStringLength(env, input) != SHA_CHARS) return 0;
    jchar units[SHA_CHARS];
    (*env)->GetStringRegion(env, input, 0, SHA_CHARS, units);
    if ((*env)->ExceptionCheck(env)) return 0;
    for (size_t i = 0; i < SHA_CHARS; i++) {
        const jchar c = units[i];
        if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) return 0;
        output[i] = (char)c;
    }
    return 1;
}

// POSIX consumes standard UTF-8 paths, not JNI's modified UTF-8. Bound both
// encodings and reject NUL and unpaired surrogates instead of altering a path.
static size_t copy_path(JNIEnv *env, jstring input, char output[PATH_BYTES]) {
    if (input == NULL) return 0;
    const jsize count = (*env)->GetStringLength(env, input);
    if (count <= 0 || count >= PATH_BYTES) return 0;
    jchar units[PATH_BYTES];
    (*env)->GetStringRegion(env, input, 0, count, units);
    if ((*env)->ExceptionCheck(env) || units[0] != '/') return 0;
    size_t size = 0;
    for (jsize i = 0; i < count; i++) {
        uint32_t cp = units[i];
        if (cp == 0 || (cp >= 0xdc00 && cp <= 0xdfff)) return 0;
        if (cp >= 0xd800 && cp <= 0xdbff) {
            if (++i >= count || units[i] < 0xdc00 || units[i] > 0xdfff) return 0;
            cp = 0x10000 + ((cp - 0xd800) << 10) + (units[i] - 0xdc00);
        }
        const size_t width = cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
        if (size + width >= PATH_BYTES) return 0;
        if (width == 1) {
            output[size++] = (char)cp;
        } else {
            static const unsigned char leading[] = {0, 0, 0xc0, 0xe0, 0xf0};
            output[size++] = (char)(leading[width] | (cp >> (6 * (width - 1))));
            for (size_t j = width - 1; j > 0; j--) {
                output[size++] = (char)(0x80 | ((cp >> (6 * (j - 1))) & 0x3f));
            }
        }
    }
    output[size] = '\0';
    return size;
}

JNIEXPORT jint JNICALL
Java_io_clairveil_prover_v2_gnark_NativeAuditProver_supportedKindsNative(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return (jint)ClairveilAuditProverSupportedKinds();
}

JNIEXPORT jboolean JNICALL
Java_io_clairveil_prover_v2_gnark_NativeAuditProver_warmUpPinnedNative(JNIEnv *env, jobject self,
    jint kind, jstring r1cs, jstring r1cs_digest, jstring pk, jstring pk_digest, jstring raw_digest) {
    (void)self;
    if (kind < 1 || kind > 4 ||
        (ClairveilAuditProverSupportedKinds() & (UINT32_C(1) << (kind - 1))) == 0) return JNI_FALSE;
    char r1cs_digest_ascii[SHA_CHARS], pk_digest_ascii[SHA_CHARS], raw_digest_ascii[SHA_CHARS];
    if (!copy_sha(env, r1cs_digest, r1cs_digest_ascii) || !copy_sha(env, pk_digest, pk_digest_ascii) ||
        (raw_digest && !copy_sha(env, raw_digest, raw_digest_ascii))) return JNI_FALSE;
    char r1cs_path[PATH_BYTES], pk_path[PATH_BYTES];
    const size_t r1cs_len = copy_path(env, r1cs, r1cs_path);
    if (r1cs_len == 0) return JNI_FALSE;
    const size_t pk_len = copy_path(env, pk, pk_path);
    if (pk_len == 0) return JNI_FALSE;
    return ClairveilAuditProverWarmUp(kind, r1cs_path, r1cs_len, r1cs_digest_ascii,
        pk_path, pk_len, pk_digest_ascii, raw_digest ? raw_digest_ascii : NULL) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_io_clairveil_prover_v2_gnark_NativeAuditProver_provePinnedNative(JNIEnv *env, jobject self,
    jint kind, jstring r1cs, jstring r1cs_digest, jstring pk, jstring pk_digest, jstring raw_digest,
    jbyteArray public, jbyteArray full) {
    (void)self;
    if (kind < 1 || kind > 4 || public == NULL || full == NULL ||
        (ClairveilAuditProverSupportedKinds() & (UINT32_C(1) << (kind - 1))) == 0) return NULL;
    const jsize full_len = full_witness_sizes[kind];
    if ((*env)->GetArrayLength(env, public) != PI23_BYTES || (*env)->GetArrayLength(env, full) != full_len) return NULL;

    char r1cs_digest_ascii[SHA_CHARS], pk_digest_ascii[SHA_CHARS], raw_digest_ascii[SHA_CHARS];
    if (!copy_sha(env, r1cs_digest, r1cs_digest_ascii) || !copy_sha(env, pk_digest, pk_digest_ascii) ||
        (raw_digest && !copy_sha(env, raw_digest, raw_digest_ascii))) return NULL;
    char r1cs_path[PATH_BYTES], pk_path[PATH_BYTES];
    const size_t r1cs_len = copy_path(env, r1cs, r1cs_path);
    if (r1cs_len == 0) return NULL;
    const size_t pk_len = copy_path(env, pk, pk_path);
    if (pk_len == 0) return NULL;

    unsigned char public_bytes[PI23_BYTES], proof_bytes[PROOF_BYTES];
    (*env)->GetByteArrayRegion(env, public, 0, PI23_BYTES, (jbyte *)public_bytes);
    if ((*env)->ExceptionCheck(env)) return NULL;
    // Do not pin Java arrays while Go can schedule and run for many seconds.
    unsigned char *full_bytes = malloc((size_t)full_len);
    if (full_bytes == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, full, 0, full_len, (jbyte *)full_bytes);
    const int valid = !(*env)->ExceptionCheck(env) && ClairveilAuditProve(kind, r1cs_path,
        r1cs_len, r1cs_digest_ascii, pk_path, pk_len, pk_digest_ascii, raw_digest ? raw_digest_ascii : NULL, public_bytes,
        sizeof(public_bytes), full_bytes, (size_t)full_len, proof_bytes, sizeof(proof_bytes));
    erase_witness(full_bytes, (size_t)full_len);
    free(full_bytes);
    if (!valid) return NULL;

    jbyteArray encoded = (*env)->NewByteArray(env, PROOF_BYTES);
    if (encoded == NULL) return NULL;
    (*env)->SetByteArrayRegion(env, encoded, 0, PROOF_BYTES, (const jbyte *)proof_bytes);
    return (*env)->ExceptionCheck(env) ? NULL : encoded;
}

JNIEXPORT void JNICALL
Java_io_clairveil_prover_v2_gnark_NativeAuditProver_clearCacheNative(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    ClairveilAuditProverClearCache();
}

JNIEXPORT jlongArray JNICALL
Java_io_clairveil_prover_v2_gnark_NativeAuditProver_lastTimingsNative(JNIEnv *env, jobject self) {
    (void)self;
    enum { phase_count = 4 };
    int64_t times[phase_count] = {0};
    if (!ClairveilAuditProverLastTimings(times, phase_count)) return (*env)->NewLongArray(env, 0);
    jlong values[phase_count];
    for (int i = 0; i < phase_count; i++) values[i] = (jlong)times[i];
    jlongArray result = (*env)->NewLongArray(env, phase_count);
    if (result == NULL) return NULL;
    (*env)->SetLongArrayRegion(env, result, 0, phase_count, values);
    return (*env)->ExceptionCheck(env) ? NULL : result;
}
