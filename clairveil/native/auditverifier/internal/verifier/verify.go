// The verification equation and point/subgroup decoding come from the exact gnark versions
// used by Clairveil v0.6.1. This wrapper only narrows the accepted wire contract and resource bounds.
package verifier

import (
	"bytes"
	"encoding/binary"
	"io"

	"github.com/consensys/gnark-crypto/ecc/bn254/fr"
	groth16 "github.com/consensys/gnark/backend/groth16/bn254"
	"github.com/consensys/gnark/logger"
)

const (
	PublicCount       = 23
	PublicWitnessSize = 12 + PublicCount*32
	ProofSize         = 164
	// Six compressed fixed points, 24 public-wire G1 points, and three uint32 counts.
	VerifyingKeySize = 288 + 4 + 24*32 + 4 + 4
)

func init() { logger.Disable() }

// Verify does not authenticate a key's provenance. AuditFieldProofSession independently selects
// its circuit-specific VK from the host's pinned manifest/consensus identity before calling here.
func Verify(kind int, key, public, encoded []byte) (valid bool) {
	defer func() {
		if recover() != nil {
			valid = false
		}
	}()
	if kind < 1 || kind > 4 || !keyFrame(key) || !proofFrame(encoded) || len(public) != PublicWitnessSize {
		return false
	}
	if binary.BigEndian.Uint32(public[:4]) != PublicCount || binary.BigEndian.Uint32(public[4:8]) != 0 || binary.BigEndian.Uint32(public[8:12]) != PublicCount {
		return false
	}
	vector := make(fr.Vector, PublicCount)
	for i := range vector {
		if err := vector[i].SetBytesCanonical(public[12+i*32 : 12+(i+1)*32]); err != nil {
			return false
		}
	}
	var vk groth16.VerifyingKey
	if !canonical(key, vk.ReadFrom, vk.WriteTo) {
		return false
	}
	if len(vk.G1.K) != 24 || len(vk.CommitmentKeys) != 0 || len(vk.PublicAndCommitmentCommitted) != 0 {
		return false
	}
	if vk.G1.Alpha.IsInfinity() || vk.G2.Beta.IsInfinity() || vk.G2.Gamma.IsInfinity() || vk.G2.Delta.IsInfinity() {
		return false
	}
	var proof groth16.Proof
	if !canonical(encoded, proof.ReadFrom, proof.WriteTo) || len(proof.Commitments) != 0 {
		return false
	}
	return groth16.Verify(&proof, &vk, vector) == nil
}

func canonical(raw []byte, read func(io.Reader) (int64, error), write func(io.Writer) (int64, error)) bool {
	reader := bytes.NewReader(raw)
	count, err := read(reader)
	if err != nil || count != int64(len(raw)) || reader.Len() != 0 {
		return false
	}
	var encoded bytes.Buffer
	if _, err := write(&encoded); err != nil {
		return false
	}
	return bytes.Equal(raw, encoded.Bytes())
}

func keyFrame(raw []byte) bool {
	if len(raw) != VerifyingKeySize {
		return false
	}
	if binary.BigEndian.Uint32(raw[288:292]) != 24 || binary.BigEndian.Uint32(raw[1060:1064]) != 0 || binary.BigEndian.Uint32(raw[1064:1068]) != 0 {
		return false
	}
	offsets := []int{0, 32, 64, 128, 192, 224}
	for i := 0; i < 24; i++ {
		offsets = append(offsets, 292+32*i)
	}
	for _, offset := range offsets {
		if raw[offset]&0xc0 == 0 {
			return false
		}
	}
	return true
}

func proofFrame(raw []byte) bool {
	if len(raw) != ProofSize || binary.BigEndian.Uint32(raw[128:132]) != 0 {
		return false
	}
	for _, offset := range []int{0, 32, 96, 132} {
		if raw[offset]&0xc0 == 0 {
			return false
		}
	}
	return true
}
