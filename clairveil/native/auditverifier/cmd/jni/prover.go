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

func optionalPin(pin *C.char) string {
	if pin == nil {
		return ""
	}
	return C.GoStringN(pin, 64)
}

//export ClairveilAuditProverWarmUp
func ClairveilAuditProverWarmUp(kind C.int, r1csPath *C.char, r1csLen C.size_t, r1csSHA *C.char,
	pkPath *C.char, pkLen C.size_t, pkSHA, rawSHA *C.char) C.int {
	if r1csPath == nil || r1csLen == 0 || r1csLen > 4095 || r1csSHA == nil ||
		pkPath == nil || pkLen == 0 || pkLen > 4095 || pkSHA == nil {
		return 0
	}
	if !prover.WarmUp(int(kind), C.GoStringN(r1csPath, C.int(r1csLen)), C.GoStringN(r1csSHA, 64),
		C.GoStringN(pkPath, C.int(pkLen)), C.GoStringN(pkSHA, 64), optionalPin(rawSHA)) {
		return 0
	}
	return 1
}

//export ClairveilAuditProve
func ClairveilAuditProve(kind C.int, r1csPath *C.char, r1csLen C.size_t, r1csSHA *C.char,
	pkPath *C.char, pkLen C.size_t, pkSHA, rawSHA *C.char, public *C.uchar, publicLen C.size_t,
	full *C.uchar, fullLen C.size_t, out *C.uchar, outLen C.size_t) C.int {
	fullSize := prover.FullWitnessSize(int(kind))
	if r1csPath == nil || r1csLen == 0 || r1csLen > 4095 || r1csSHA == nil ||
		pkPath == nil || pkLen == 0 || pkLen > 4095 || pkSHA == nil || public == nil || full == nil || out == nil ||
		fullSize == 0 || fullLen != C.size_t(fullSize) || publicLen != verifier.PublicWitnessSize || outLen != verifier.ProofSize {
		return 0
	}
	if !prover.Prove(int(kind), C.GoStringN(r1csPath, C.int(r1csLen)), C.GoStringN(r1csSHA, 64),
		C.GoStringN(pkPath, C.int(pkLen)), C.GoStringN(pkSHA, 64), optionalPin(rawSHA),
		unsafe.Slice((*byte)(unsafe.Pointer(public)), verifier.PublicWitnessSize),
		unsafe.Slice((*byte)(unsafe.Pointer(full)), fullSize), unsafe.Slice((*byte)(unsafe.Pointer(out)), verifier.ProofSize)) {
		return 0
	}
	return 1
}

//export ClairveilAuditProverClearCache
func ClairveilAuditProverClearCache() { prover.ClearCache() }

//export ClairveilAuditProverLastTimings
func ClairveilAuditProverLastTimings(out *C.int64_t, count C.size_t) C.int {
	if out == nil || count != C.size_t(len(prover.Timings{})) {
		return 0
	}
	timings := prover.LastTimings()
	values := unsafe.Slice(out, len(timings))
	for i, value := range timings {
		values[i] = C.int64_t(value)
	}
	return 1
}
