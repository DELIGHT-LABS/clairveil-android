package verifier

import (
	"bytes"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"os"
	"sync"
	"testing"

	curve "github.com/consensys/gnark-crypto/ecc/bn254"
	"github.com/consensys/gnark-crypto/ecc/bn254/fr"
)

type vector struct {
	Kind   string `json:"kind"`
	Key    string `json:"verifying_key_hex"`
	Public string `json:"public_witness_hex"`
	Proof  string `json:"proof_hex"`
}

func vectors(t testing.TB) []vector {
	t.Helper()
	raw, err := os.ReadFile("../../../../src/test/resources/conformance/privacy_groth16_v2_go_v0_6_1.json")
	if err != nil {
		t.Fatal(err)
	}
	var fixture struct {
		Cases []vector `json:"cases"`
	}
	if err := json.Unmarshal(raw, &fixture); err != nil {
		t.Fatal(err)
	}
	if len(fixture.Cases) != 4 {
		t.Fatal("real proof vectors for every supported circuit are required")
	}
	return fixture.Cases
}
func unhex(t testing.TB, raw string) []byte {
	t.Helper()
	decoded, err := hex.DecodeString(raw)
	if err != nil {
		t.Fatal(err)
	}
	return decoded
}

func TestRealAuditProofsAndAllPublicFields(t *testing.T) {
	for i, v := range vectors(t) {
		t.Run(v.Kind, func(t *testing.T) {
			key, public, proof := unhex(t, v.Key), unhex(t, v.Public), unhex(t, v.Proof)
			if !Verify(i+1, key, public, proof) {
				t.Fatal("actual upstream Groth16 proof rejected")
			}
			for field := 0; field < PublicCount; field++ {
				changed := bytes.Clone(public)
				changed[12+(field+1)*32-1] ^= 1
				if Verify(i+1, key, changed, proof) {
					t.Fatalf("changed public field %d accepted", field)
				}
			}
		})
	}
}

func TestValidButWrongCurvePointsAndCircuitKeysFailThePairingEquation(t *testing.T) {
	all := vectors(t)
	for i, v := range all {
		key, public, proof := unhex(t, v.Key), unhex(t, v.Public), unhex(t, v.Proof)
		other := all[(i+1)%len(all)]
		otherKey, otherProof := unhex(t, other.Key), unhex(t, other.Proof)
		if Verify(i+1, otherKey, public, proof) {
			t.Fatal("wrong circuit VK accepted")
		}
		for _, pair := range [][2]int{{0, 32}, {32, 96}, {96, 128}} {
			changed := bytes.Clone(proof)
			copy(changed[pair[0]:pair[1]], otherProof[pair[0]:pair[1]])
			if Verify(i+1, key, public, changed) {
				t.Fatal("on-curve but wrong proof point accepted")
			}
		}
		changed := bytes.Clone(key)
		copy(changed[:32], otherKey[:32])
		if Verify(i+1, changed, public, proof) {
			t.Fatal("changed on-curve VK alpha accepted")
		}
	}
}

func TestConcurrentIndependentProofVerification(t *testing.T) {
	all := vectors(t)
	keys, publics, proofs := make([][]byte, 4), make([][]byte, 4), make([][]byte, 4)
	for i, v := range all {
		keys[i], publics[i], proofs[i] = unhex(t, v.Key), unhex(t, v.Public), unhex(t, v.Proof)
	}
	var workers sync.WaitGroup
	failed := make(chan int, 16)
	for i := 0; i < 16; i++ {
		workers.Add(1)
		go func(index int) {
			defer workers.Done()
			if !Verify(index+1, keys[index], publics[index], proofs[index]) {
				failed <- index
			}
		}(i % 4)
	}
	workers.Wait()
	close(failed)
	for index := range failed {
		t.Errorf("concurrent proof %d rejected", index)
	}
}

func TestBoundedFramingRejectsMalformedCountsFieldsAndTrailingData(t *testing.T) {
	v := vectors(t)[0]
	key, public, proof := unhex(t, v.Key), unhex(t, v.Public), unhex(t, v.Proof)
	for _, position := range []int{288, 1060, 1064} {
		changed := bytes.Clone(key)
		binary.BigEndian.PutUint32(changed[position:], ^uint32(0))
		if Verify(1, changed, public, proof) {
			t.Fatal("forged VK allocation count accepted")
		}
	}
	for _, position := range []int{0, 4, 8} {
		changed := bytes.Clone(public)
		binary.BigEndian.PutUint32(changed[position:], ^uint32(0))
		if Verify(1, key, changed, proof) {
			t.Fatal("forged public witness count accepted")
		}
	}
	changed := bytes.Clone(public)
	fr.Modulus().FillBytes(changed[12:44])
	if Verify(1, key, changed, proof) {
		t.Fatal("noncanonical field was reduced modulo Fr")
	}
	for _, size := range []int{0, 1, ProofSize - 1, ProofSize + 1, 4097} {
		if Verify(1, key, public, make([]byte, size)) {
			t.Fatal("bad proof length accepted")
		}
	}
	if Verify(0, key, public, proof) || Verify(5, key, public, proof) {
		t.Fatal("unsupported circuit accepted")
	}
	if Verify(1, append(key, 0), public, proof) || Verify(1, key, append(public, 0), proof) {
		t.Fatal("trailing bytes accepted")
	}
	changed = bytes.Clone(proof)
	binary.BigEndian.PutUint32(changed[128:], 1)
	if Verify(1, key, public, changed) {
		t.Fatal("commitment extension accepted")
	}
	changed = bytes.Clone(proof)
	changed[0] &= 0x3f
	if Verify(1, key, public, changed) {
		t.Fatal("uncompressed proof accepted")
	}
}

func TestNonSubgroupG2AndDegenerateKeysAreRejected(t *testing.T) {
	v := vectors(t)[0]
	key, public, proof := unhex(t, v.Key), unhex(t, v.Public), unhex(t, v.Proof)
	var point curve.G2Affine
	found := false
	for x := 0; x < 256; x++ {
		var candidate [64]byte
		candidate[0], candidate[63] = 0x80, byte(x)
		err := curve.NewDecoder(bytes.NewReader(candidate[:]), curve.NoSubgroupChecks()).Decode(&point)
		if err == nil && point.IsOnCurve() && !point.IsInSubGroup() {
			found = true
			break
		}
	}
	if !found {
		t.Fatal("could not create adversarial G2 vector")
	}
	bad := bytes.Clone(proof)
	g2 := point.Bytes()
	copy(bad[32:96], g2[:])
	if Verify(1, key, public, bad) {
		t.Fatal("G2 outside prime-order subgroup accepted")
	}
	for _, offset := range []int{0, 64, 128, 224} {
		badKey := bytes.Clone(key)
		length := 64
		if offset == 0 {
			length = 32
		}
		clear(badKey[offset : offset+length])
		badKey[offset] = 0x40
		if Verify(1, badKey, public, proof) {
			t.Fatal("degenerate VK accepted")
		}
	}
}

func FuzzVerifyBoundedUntrustedFrames(f *testing.F) {
	v := vectors(f)[0]
	f.Add(unhex(f, v.Key), unhex(f, v.Public), unhex(f, v.Proof))
	f.Add([]byte{1}, []byte{2}, []byte{3})
	f.Fuzz(func(t *testing.T, key, public, proof []byte) { Verify(1, key, public, proof) })
}
