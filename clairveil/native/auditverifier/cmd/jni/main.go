package main

/*
#include <stdint.h>
#include <stddef.h>
*/
import "C"

import (
	"github.com/DELIGHT-LABS/clairveil-android/auditverifier/internal/verifier"
	"unsafe"
)

//export ClairveilAuditVerify
func ClairveilAuditVerify(kind C.int, key *C.uchar, keyLen C.size_t, public *C.uchar, publicLen C.size_t, proof *C.uchar, proofLen C.size_t) C.int {
	if key == nil || public == nil || proof == nil || keyLen != verifier.VerifyingKeySize || publicLen != verifier.PublicWitnessSize || proofLen != verifier.ProofSize {
		return 0
	}
	if verifier.Verify(int(kind), unsafe.Slice((*byte)(unsafe.Pointer(key)), verifier.VerifyingKeySize), unsafe.Slice((*byte)(unsafe.Pointer(public)), verifier.PublicWitnessSize), unsafe.Slice((*byte)(unsafe.Pointer(proof)), verifier.ProofSize)) {
		return 1
	}
	return 0
}

func main() {}
