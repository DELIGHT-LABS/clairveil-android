package prover_test

import (
	"encoding/binary"
	"math/big"
	"math/rand"
	"testing"

	"github.com/consensys/gnark-crypto/ecc/bn254/fp"
	"github.com/consensys/gnark-crypto/ecc/bn254/fr"
)

func TestBN254FieldMontgomeryOperations(t *testing.T) {
	t.Run("Fp", func(t *testing.T) {
		checkBN254Field(t, fp.Modulus(), (*fp.Element).Mul, (*fp.Element).Square)
	})
	t.Run("Fr", func(t *testing.T) {
		checkBN254Field(t, fr.Modulus(), (*fr.Element).Mul, (*fr.Element).Square)
	})
}

func checkBN254Field[E ~[4]uint64](t *testing.T, q *big.Int, mul func(z, x, y *E) *E, square func(z, x *E) *E) {
	t.Helper()
	// Compare raw canonical Montgomery limbs; don't use the field routines
	// to convert into/out of Montgomery form or to compute the expected value.
	radix := new(big.Int).Lsh(big.NewInt(1), 256)
	inv := new(big.Int).ModInverse(radix, q)
	words := func(x *big.Int) (out E) {
		var buf [32]byte
		x.FillBytes(buf[:])
		for i := range out {
			out[i] = binary.BigEndian.Uint64(buf[(3-i)*8:])
		}
		return out
	}
	product := func(a, b *big.Int) E {
		p := new(big.Int).Mul(a, b)
		p.Mul(p, inv).Mod(p, q)
		return words(p)
	}

	vector := 0
	check := func(a, b *big.Int) {
		x, y := words(a), words(b)
		wantMul, wantSquare := product(a, b), product(a, a)
		assert := func(op string, got, want E, ok bool) {
			if got != want || !ok {
				t.Fatalf("vector %d %s: got %016x, want %016x (receiver and untouched inputs valid: %t)", vector, op, got, want, ok)
			}
		}
		var z E
		l, r := x, y
		ret := mul(&z, &l, &r)
		assert("Mul", z, wantMul, ret == &z && l == x && r == y)
		l, r = x, y
		ret = mul(&l, &l, &r)
		assert("Mul/alias-left", l, wantMul, ret == &l && r == y)
		l, r = x, y
		ret = mul(&r, &l, &r)
		assert("Mul/alias-right", r, wantMul, ret == &r && l == x)
		l = x
		ret = mul(&l, &l, &l)
		assert("Mul/alias-all", l, wantSquare, ret == &l)
		l = x
		ret = square(&z, &l)
		assert("Square", z, wantSquare, ret == &z && l == x)
		l = x
		ret = square(&l, &l)
		assert("Square/alias", l, wantSquare, ret == &l)
		vector++
	}

	edges := []*big.Int{big.NewInt(0), big.NewInt(1), big.NewInt(2), new(big.Int).Sub(q, big.NewInt(1)), new(big.Int).Sub(q, big.NewInt(2))}
	for limb := uint(1); limb <= 8; limb++ {
		for _, bit := range []uint{32*limb - 1, 32 * limb} {
			for _, delta := range []int64{-1, 0, 1} {
				p := new(big.Int).Lsh(big.NewInt(1), bit)
				p.Add(p, big.NewInt(delta)).Mod(p, q)
				edges = append(edges, p, new(big.Int).Mod(new(big.Int).Neg(p), q))
			}
		}
	}
	for _, a := range edges {
		for _, b := range edges {
			check(a, b)
		}
	}
	rng := rand.New(rand.NewSource(12345))
	for i := 0; i < 10000; i++ {
		check(new(big.Int).Rand(rng, q), new(big.Int).Rand(rng, q))
	}
}
