package main

import (
	a "clairveil-amount128-reference/amount"
	"encoding/hex"
	"encoding/json"
	"os"
)

func main() {
	values := []string{"0", "1", "18446744073709551615", "18446744073709551616", "100000000000000000000", "170141183460469231731687303715884105728", "340282366920938463463374607431768211454", a.MaxDecimal}
	vectors := []any{}
	arithmetic := []any{}
	for _, s := range values {
		x, err := a.Parse(s)
		if err != nil {
			panic(err)
		}
		b16, b32 := x.Bytes16(), x.Bytes32()
		vectors = append(vectors, map[string]any{"decimal": s, "bytes16_hex": hex.EncodeToString(b16[:]), "bytes32_hex": hex.EncodeToString(b32[:])})
		for _, t := range values {
			y, err := a.Parse(t)
			if err != nil {
				panic(err)
			}
			var sum, difference any
			if result, err := x.Add(y); err == nil {
				sum = result.String()
			}
			if result, err := x.Sub(y); err == nil {
				difference = result.String()
			}
			arithmetic = append(arithmetic, map[string]any{"left": s, "right": t, "sum": sum, "difference": difference, "comparison": x.Cmp(y)})
		}
	}
	invalid := []string{"", "00", "01", "-1", "+1", " 1", "1 ", "1.0", "1e2", "١", "０", "340282366920938463463374607431768211456"}
	for _, s := range invalid {
		if _, err := a.Parse(s); err == nil {
			panic("invalid decimal accepted: " + s)
		}
	}
	invalidFields := []string{}
	for i := 0; i < 16; i++ {
		var field [32]byte
		field[i] = 1
		if _, err := a.FromBytes32(field); err == nil {
			panic("invalid field accepted")
		}
		invalidFields = append(invalidFields, hex.EncodeToString(field[:]))
	}
	result := map[string]any{
		"schema_version": "clairveil.android.amount128.go-vectors.v1",
		"provenance": map[string]any{
			"repository": "DELIGHT-LABS/clairveil", "tag": "v0.6.1", "commit": "fad307abddd0daa1c880f2e423668f5c58a0e578",
			"source_path": "x/privacy/amount/amount.go", "source_sha256": "3c8b3e14422ab356e3183d75a2ea3383095f7fe7769eb12f6684c51755ca5449",
			"scope": "Generated directly from the tagged Go Amount128 implementation; not an upstream prover fixture.",
		},
		"vectors": vectors, "arithmetic": arithmetic, "invalid_decimals": invalid, "invalid_fields32_hex": invalidFields,
	}
	enc := json.NewEncoder(os.Stdout)
	enc.SetIndent("", "  ")
	if err := enc.Encode(result); err != nil {
		panic(err)
	}
}
