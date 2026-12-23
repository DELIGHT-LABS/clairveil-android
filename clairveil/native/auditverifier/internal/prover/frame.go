package prover

import (
	"encoding/binary"

	"github.com/DELIGHT-LABS/clairveil-android/auditverifier/internal/verifier"
	curve "github.com/consensys/gnark-crypto/ecc/bn254"
	"github.com/consensys/gnark-crypto/ecc/bn254/fr"
)

// Check the allocation-bearing outer frames of the pinned gnark serializers
// before passing the already authenticated bytes to gnark. The SHA-256 pins,
// not these checks, authorize deserializing a circuit for local proving.
func r1csFrame(r *artifactReader, constraints int) bool {
	// Four uint64 values (length, major, minor, patch), then four section sizes.
	var prefix [64]byte
	if _, err := r.readAt(prefix[:], 0); err != nil {
		return false
	}
	value := func(at int) uint64 { return binary.LittleEndian.Uint64(prefix[at : at+8]) }
	if value(0) != uint64(r.artifact.size-32) || value(8) != 0 || value(16) != 14 || value(24) != 0 {
		return false
	}
	remaining := uint64(r.artifact.size) - uint64(len(prefix))
	levels, instructions, calldata, cbor := value(32), value(40), value(48), value(56)
	for _, size := range []uint64{levels, instructions, calldata, cbor} {
		if size > remaining {
			return false
		}
		remaining -= size
	}
	if levels < 8 || instructions < 32 || calldata < 8 || cbor == 0 || cbor > 1<<20 ||
		remaining < 8 || (remaining-8)%fr.Bytes != 0 {
		return false
	}
	var buf [8]byte
	if _, err := r.readAt(buf[:], int64(len(prefix))); err != nil {
		return false
	}
	if n := binary.LittleEndian.Uint64(buf[:]); n > uint64(constraints) || n > (levels-8)/8 {
		return false
	}
	if _, err := r.readAt(buf[:], int64(len(prefix))+int64(levels+instructions)); err != nil {
		return false
	}
	if n := binary.LittleEndian.Uint64(buf[:]); n > calldata-8 || n > 80*uint64(constraints) {
		return false
	}
	if _, err := r.readAt(buf[:], r.artifact.size-int64(remaining)); err != nil {
		return false
	}
	return binary.LittleEndian.Uint64(buf[:]) == (remaining-8)/fr.Bytes
}

func pkFrame(r *artifactReader, wires, domain int, raw bool) bool {
	// gnark-crypto's FFT-domain cardinality, five Fr elements, and a bool.
	// ReadFrom will allocate FFT tables using the declared cardinality.
	var fft [8 + 5*fr.Bytes + 1]byte
	if _, err := r.readAt(fft[:], 0); err != nil || binary.BigEndian.Uint64(fft[:8]) != uint64(domain) || fft[len(fft)-1] > 1 {
		return false
	}
	// The pinned encoding, not the filename or file length, determines point
	// widths. Count prefixes must match the corresponding R1CS dimensions.
	at := int64(len(fft))
	point := func(width int64) bool {
		var flag [1]byte
		_, err := r.readAt(flag[:], at)
		at += width
		return err == nil && (flag[0]&0xc0 == 0) == raw
	}
	points := func(limit int, width int64) (int, bool) {
		var count [4]byte
		if _, err := r.readAt(count[:], at); err != nil {
			return 0, false
		}
		n := binary.BigEndian.Uint32(count[:])
		if n > uint32(limit) {
			return 0, false
		}
		at += 4 + int64(n)*width
		return int(n), at < r.artifact.size
	}
	g1, g2 := int64(curve.SizeOfG1AffineCompressed), int64(curve.SizeOfG2AffineCompressed)
	if raw {
		g1, g2 = curve.SizeOfG1AffineUncompressed, curve.SizeOfG2AffineUncompressed
	}
	if !point(g1) || !point(g1) || !point(g1) {
		return false
	}
	a, ok := points(wires, g1)
	if !ok {
		return false
	}
	b, ok := points(wires, g1)
	if !ok {
		return false
	}
	if n, ok := points(domain-1, g1); !ok || n != domain-1 {
		return false
	}
	privateWires := wires - (verifier.PublicCount + 1)
	if n, ok := points(privateWires, g1); !ok || n != privateWires || !point(g2) || !point(g2) {
		return false
	}
	if n, ok := points(b, g2); !ok || n != b {
		return false
	}
	var header [24]byte
	if _, err := r.readAt(header[:], at); err != nil || binary.BigEndian.Uint64(header[:8]) != uint64(wires) ||
		binary.BigEndian.Uint64(header[8:16]) != uint64(wires-a) || binary.BigEndian.Uint64(header[16:]) != uint64(wires-b) {
		return false
	}
	// The two fixed-length bool arrays are followed by a zero commitment count.
	at += int64(len(header)) + 2*int64(wires)
	var commitments [4]byte
	if _, err := r.readAt(commitments[:], at); err != nil {
		return false
	}
	return at+int64(len(commitments)) == r.artifact.size && binary.BigEndian.Uint32(commitments[:]) == 0
}
