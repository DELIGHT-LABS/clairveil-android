package prover

import (
	"bytes"
	"encoding/binary"
	"testing"

	"github.com/consensys/gnark-crypto/ecc/bn254"
	"github.com/consensys/gnark-crypto/ecc/bn254/fp"
)

func TestBN254BulkDecodingMatchesSetBytes(t *testing.T) {
	// Spill across multiple ranges, including a short final range.
	const n = 193
	_, _, g1, g2 := bn254.Generators()
	p1, p2 := g1, g2
	want1, want2 := make([]bn254.G1Affine, n), make([]bn254.G2Affine, n)
	wire1, wire2 := binary.BigEndian.AppendUint32(nil, n), binary.BigEndian.AppendUint32(nil, n)
	for i := 0; i < n; i++ {
		q1, q2 := p1, p2
		if i%2 == 1 {
			q1.Neg(&q1)
			q2.Neg(&q2)
		}
		if i%11 == 0 {
			q1, q2 = bn254.G1Affine{}, bn254.G2Affine{}
		}
		b1, b2 := q1.Bytes(), q2.Bytes()
		r1, r2 := q1.RawBytes(), q2.RawBytes()
		point1, point2 := b1[:], b2[:]
		if i%3 == 0 {
			point1, point2 = r1[:], r2[:]
		}
		if read, err := want1[i].SetBytes(point1); err != nil || read != len(point1) {
			t.Fatalf("G1 reference point %d read %d bytes: %v", i, read, err)
		}
		if read, err := want2[i].SetBytes(point2); err != nil || read != len(point2) {
			t.Fatalf("G2 reference point %d read %d bytes: %v", i, read, err)
		}
		wire1, wire2 = append(wire1, point1...), append(wire2, point2...)
		if i%2 == 1 {
			p1.Add(&p1, &g1)
			p2.Add(&p2, &g2)
		}
	}
	out1, out2 := make([]bn254.G1Affine, n), make([]bn254.G2Affine, n)
	for i := range out1 {
		out1[i], out2[i] = g1, g2 // infinity must replace an existing nonzero slot
	}
	for _, group := range []struct {
		wire []byte
		out  any
	}{{wire1, &out1}, {wire2, &out2}} {
		dec := bn254.NewDecoder(bytes.NewReader(group.wire))
		if err := dec.Decode(group.out); err != nil || dec.BytesRead() != int64(len(group.wire)) {
			t.Fatalf("%T: read %d of %d bytes: %v", group.out, dec.BytesRead(), len(group.wire), err)
		}
	}
	if len(out1) != n || len(out2) != n {
		t.Fatalf("wrong output lengths: G1=%d, G2=%d", len(out1), len(out2))
	}
	for i := 0; i < n; i++ {
		if !out1[i].Equal(&want1[i]) || out1[i].Bytes() != want1[i].Bytes() ||
			!out2[i].Equal(&want2[i]) || out2[i].Bytes() != want2[i].Bytes() {
			t.Fatalf("point %d differs from SetBytes", i)
		}
	}
}

func TestBN254BulkDecodingRejectsInvalidPoints(t *testing.T) {
	const (
		n            = 193
		smallestRoot = 0x80
		infinity     = 0x40
	)
	_, _, g1, g2 := bn254.Generators()
	b1, b2 := g1.Bytes(), g2.Bytes()
	var p1 bn254.G1Affine
	var p2 bn254.G2Affine
	var out1 []bn254.G1Affine
	var out2 []bn254.G2Affine
	unchecked := bn254.NoSubgroupChecks()
	for _, group := range []struct {
		name      string
		valid     []byte
		reference func([]byte) (int, error)
		out       any
	}{
		{"G1", b1[:], p1.SetBytes, &out1},
		{"G2", b2[:], p2.SetBytes, &out2},
	} {
		badInf := make([]byte, len(group.valid))
		badInf[0], badInf[len(badInf)-1] = infinity, 1
		noncanonical := make([]byte, len(group.valid))
		fp.Modulus().FillBytes(noncanonical[:fp.Bytes])
		noncanonical[0] |= smallestRoot
		noRoot := make([]byte, len(group.valid))
		noRoot[0] = smallestRoot // X = 0 has no Y on either BN254 curve.
		offCurve := make([]byte, 2*len(group.valid))
		offCurve[len(group.valid)-1], offCurve[len(offCurve)-1] = 1, 1
		for _, bad := range []struct {
			name               string
			wire               []byte
			at                 int
			requiresGroupCheck bool
		}{
			{"infinity with nonzero coordinate", badInf, 64, false},
			{"coordinate equal to the modulus", noncanonical, 127, false},
			{"compressed X without a root", noRoot, 128, false},
			{"raw point not on the curve", offCurve, 128, true},
			{"truncated final point", group.valid[:len(group.valid)-1], n - 1, false},
		} {
			t.Run(group.name+"/"+bad.name, func(t *testing.T) {
				if _, err := group.reference(bad.wire); err == nil {
					t.Fatal("invalid test fixture accepted by SetBytes")
				}
				wire := bn254VectorWithPoint(n, bad.at, group.valid, bad.wire)
				if err := bn254.NewDecoder(bytes.NewReader(wire)).Decode(group.out); err == nil {
					t.Fatal("bulk decoder accepted malformed point")
				}
				if !bad.requiresGroupCheck {
					if err := bn254.NewDecoder(bytes.NewReader(wire), unchecked).Decode(group.out); err == nil {
						t.Fatal("disabled subgroup checks also disabled mandatory encoding checks")
					}
				}
			})
		}
	}

	// Compressed G2 X = 1 + 0*i has a Y, but is outside the prime-order subgroup.
	offGroup := make([]byte, bn254.SizeOfG2AffineCompressed)
	offGroup[0], offGroup[len(offGroup)-1] = smallestRoot, 1
	if _, err := p2.SetBytes(offGroup); err == nil {
		t.Fatal("SetBytes accepted a point outside the G2 subgroup")
	}
	if err := bn254.NewDecoder(bytes.NewReader(offGroup), unchecked).Decode(&p2); err != nil ||
		!p2.IsOnCurve() || p2.IsInSubGroup() {
		t.Fatalf("invalid outside-subgroup fixture: %v", err)
	}
	raw := p2.RawBytes()
	for _, point := range [][]byte{offGroup, raw[:]} {
		wire := bn254VectorWithPoint(n, 128, b2[:], point)
		if err := bn254.NewDecoder(bytes.NewReader(wire)).Decode(&out2); err == nil {
			t.Fatal("bulk decoder accepted a point outside the G2 subgroup")
		}
		if err := bn254.NewDecoder(bytes.NewReader(wire), unchecked).Decode(&out2); err != nil || len(out2) != n || !out2[128].Equal(&p2) {
			t.Fatalf("bulk decoder did not honor explicit no-subgroup option: %v", err)
		}
	}
}

func bn254VectorWithPoint(n, at int, valid, special []byte) []byte {
	wire := binary.BigEndian.AppendUint32(nil, uint32(n))
	for i := 0; i < n; i++ {
		if i == at {
			wire = append(wire, special...)
		} else {
			wire = append(wire, valid...)
		}
	}
	return wire
}
