package main

/*
#include <stdint.h>
#include <stddef.h>
*/
import "C"

import (
	"unsafe"

	"github.com/DELIGHT-LABS/clairveil-android/auditverifier/internal/prover"
	"github.com/DELIGHT-LABS/clairveil-android/auditverifier/internal/verifier"
)

//export ClairveilAuditProverSupportedKinds
func ClairveilAuditProverSupportedKinds() C.uint32_t { return C.uint32_t(prover.SupportedKinds()) }

//export ClairveilAuditProverWarmUp
func ClairveilAuditProverWarmUp(kind C.int, r1csPath *C.char, r1csLen C.size_t, r1csSHA *C.char,
	pkPath *C.char, pkLen C.size_t, pkSHA *C.char) C.int {
	if r1csPath == nil || r1csLen == 0 || r1csLen > 4095 || r1csSHA == nil ||
		pkPath == nil || pkLen == 0 || pkLen > 4095 || pkSHA == nil {
		return 0
	}
	if !prover.WarmUp(int(kind), C.GoStringN(r1csPath, C.int(r1csLen)), C.GoStringN(r1csSHA, 64),
		C.GoStringN(pkPath, C.int(pkLen)), C.GoStringN(pkSHA, 64)) {
		return 0
	}
	return 1
}

//export ClairveilAuditProve
func ClairveilAuditProve(kind C.int, r1csPath *C.char, r1csLen C.size_t, r1csSHA *C.char,
	pkPath *C.char, pkLen C.size_t, pkSHA *C.char, public *C.uchar, publicLen C.size_t,
	full *C.uchar, fullLen C.size_t, out *C.uchar, outLen C.size_t) C.int {
	fullSize := prover.FullWitnessSize(int(kind))
	if r1csPath == nil || r1csLen == 0 || r1csLen > 4095 || r1csSHA == nil ||
		pkPath == nil || pkLen == 0 || pkLen > 4095 || pkSHA == nil || public == nil || full == nil || out == nil ||
		fullSize == 0 || fullLen != C.size_t(fullSize) || publicLen != verifier.PublicWitnessSize || outLen != verifier.ProofSize {
		return 0
	}
	if !prover.Prove(int(kind), C.GoStringN(r1csPath, C.int(r1csLen)), C.GoStringN(r1csSHA, 64),
		C.GoStringN(pkPath, C.int(pkLen)), C.GoStringN(pkSHA, 64),
		unsafe.Slice((*byte)(unsafe.Pointer(public)), verifier.PublicWitnessSize),
		unsafe.Slice((*byte)(unsafe.Pointer(full)), fullSize), unsafe.Slice((*byte)(unsafe.Pointer(out)), verifier.ProofSize)) {
		return 0
	}
	return 1
}

//export ClairveilAuditProverClearCache
func ClairveilAuditProverClearCache() { prover.ClearCache() }

//export ClairveilAuditProverLastTimings
func ClairveilAuditProverLastTimings(out *C.int64_t) {
	if out == nil {
		return
	}
	values := unsafe.Slice(out, 3)
	for i, value := range prover.LastTimings() {
		values[i] = C.int64_t(value)
	}
}
