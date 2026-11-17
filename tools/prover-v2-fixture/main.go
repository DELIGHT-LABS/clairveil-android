// Emits binding/serialization vectors, not successful audit-circuit proofs.
package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"math/big"
	"os"
	"path/filepath"
	"reflect"

	circuit "github.com/DELIGHT-LABS/clairveil/x/privacy/circuit"
	audit "github.com/DELIGHT-LABS/clairveil/x/privacy/client/sdk/audit"
	pt "github.com/DELIGHT-LABS/clairveil/x/privacy/client/sdk/provertransport"
	a "github.com/DELIGHT-LABS/clairveil/x/privacy/crypto/auditfield"
	t "github.com/DELIGHT-LABS/clairveil/x/privacy/types"
	v2 "github.com/DELIGHT-LABS/clairveil/x/privacy/types/v2"
	zk "github.com/DELIGHT-LABS/clairveil/x/privacy/zk"
	"github.com/consensys/gnark-crypto/ecc"
	fr "github.com/consensys/gnark-crypto/ecc/bn254/fr"
	ed "github.com/consensys/gnark-crypto/ecc/bn254/twistededwards"
	"github.com/consensys/gnark/backend/groth16"
	"github.com/consensys/gnark/backend/witness"
	"github.com/consensys/gnark/frontend"
	"github.com/consensys/gnark/frontend/schema"
	"github.com/consensys/gnark/test"
)

func must[T any](v T, err error) T {
	if err != nil {
		panic(err)
	}
	return v
}
func f(n int64) []byte  { return big.NewInt(n).FillBytes(make([]byte, 32)) }
func h(b []byte) string { return hex.EncodeToString(b) }
func main() {
	if len(os.Args) == 2 {
		checkWitnesses(os.Args[1])
		return
	}
	checksums := map[string]string{}
	keys := map[string]string{}
	for _, d := range zk.AuditFieldArtifactDescriptors() {
		raw := []byte("fixture-only-not-a-real-artifact/" + d.Filename)
		sum := sha256.Sum256(raw)
		checksums[d.ChecksumEnv] = h(sum[:])
		if d.ArtifactType == "verifying_key" {
			keys[d.CircuitID] = h(raw)
		}
	}
	manifest := must(zk.AuditFieldManifestFromChecksums("", "", checksums))
	manifestBytes := must(json.Marshal(manifest))
	artifact := sha256.Sum256(manifestBytes)
	var nonce [32]byte
	copy(nonce[:], []byte{1, 2, 3})
	network := must(a.NetworkDigest("fixture-chain-1", nonce))
	curve := ed.GetEdwardsCurve()
	var point ed.PointAffine
	point.ScalarMultiplication(&curve.Base, big.NewInt(37))
	x, y := new(big.Int), new(big.Int)
	point.X.BigInt(x)
	point.Y.BigInt(y)
	key := must(a.NewAuditKeyFromPoint64(append(x.FillBytes(make([]byte, 32)), y.FillBytes(make([]byte, 32))...)))
	snapshot := audit.Snapshot{Network: network, Epoch: 1, Key: key, StateHeight: 20, ArtifactHash: artifact}
	proof := groth16.NewProof(ecc.BN254)
	var proofBytes bytes.Buffer
	_, err := proof.WriteTo(&proofBytes)
	if err != nil {
		panic(err)
	}
	if err := zk.ValidateCanonicalProofBN254(proofBytes.Bytes()); err != nil {
		panic(err)
	}
	shapes := []any{&circuit.DepositAuditFieldV1{}, &circuit.SpendAuditFieldV1{}, &circuit.JoinSplitAuditFieldV1{}, &circuit.BatchJoinSplitAuditFieldV1{}}
	var cases []any
	for i, shape := range shapes {
		kind := a.Kind(i + 1)
		id := zk.AuditFieldCircuitIDs()[i]
		var secretNames []string
		count := must(schema.Walk(ecc.BN254.ScalarField(), shape, reflect.TypeOf((*frontend.Variable)(nil)).Elem(), func(info schema.LeafInfo, value reflect.Value) error {
			if info.Visibility == schema.Secret {
				secretNames = append(secretNames, info.FullName())
			}
			return nil
		}))
		inputCount, outputCount := 0, 1
		if kind == a.KindWithdraw {
			inputCount, outputCount = 1, 0
		}
		if kind == a.KindTransfer2x2 || kind == a.KindBatch16x32 {
			inputCount, outputCount = 2, 2
		}
		inputs := make([][]byte, inputCount)
		for j := range inputs {
			inputs[j] = f(int64(50 + j))
		}
		outputs := make([]*v2.OutputEffect, outputCount)
		for j := range outputs {
			envKind := t.EnvelopeTransferNoteV1
			if kind == a.KindDeposit {
				envKind = t.EnvelopeDepositNoteV1
			}
			size := must(t.EncryptedEnvelopeV1Size(envKind))
			output := &v2.OutputEffect{Commitment: f(int64(100 + j)), Ciphertext: must(t.WrapEncryptedEnvelopeV1(envKind, make([]byte, size-t.EncryptedEnvelopeV1HeaderSize)))}
			if kind != a.KindDeposit {
				output.ViewTag = []byte{1, 2}
			}
			if kind == a.KindBatch16x32 || kind == a.KindTransfer2x2 && j == 0 {
				output.SelfFullDisclosureDigest = f(int64(200 + j))
			}
			outputs[j] = output
		}
		input := audit.PrepareInput{Snapshot: snapshot, Kind: kind, Creator: "fixture-author", ExpiresAtUnix: 2000000000, Inputs: inputs, Outputs: outputs, Plaintext: make([]a.Field32, must(kind.PlaintextFieldCount()))}
		if inputCount > 0 {
			input.Root = f(9)
		}
		if kind == a.KindWithdraw || kind == a.KindDeposit {
			input.Amount = "18446744073709551616uclair"
			input.PublicAsset = t.ComputeAssetIDV1("uclair").FillBytes(make([]byte, 32))
			input.Principal = bytes.Repeat([]byte{0x31}, 20)
		}
		if kind == a.KindWithdraw {
			input.Recipient = "fixture-recipient"
		}
		prepared := must(audit.Prepare(input))
		pi := prepared.PublicInputs()
		scalar := must(prepared.ProverScalarBE32())
		envelope := must(prepared.EnvelopeBytes())
		frame := must(a.ParseEnvelopeFrame(kind, uint8(inputCount), uint8(outputCount), envelope))
		salt := frame.Nonce()
		values := make(chan any, count.Public+count.Secret)
		for _, p := range pi {
			values <- new(big.Int).SetBytes(p[:])
		}
		private := make([][]byte, count.Secret)
		for j := range private {
			private[j] = f(int64(j + 1))
			if j == 0 {
				private[j] = append([]byte(nil), scalar[:]...)
			}
			if j == 1 {
				private[j] = new(big.Int).SetBytes(salt[:]).FillBytes(make([]byte, 32))
			}
			values <- new(big.Int).SetBytes(private[j])
		}
		close(values)
		full := must(witness.New(ecc.BN254.ScalarField()))
		if err := full.Fill(count.Public, count.Secret, values); err != nil {
			panic(err)
		}
		request := must(pt.NewAuditFieldProofRequest(prepared, full))
		response := must(pt.NewAuditFieldProofResponse(*request, proofBytes.Bytes()))
		intent := ""
		if kind != a.KindDeposit {
			digest := must(prepared.OwnerIntent())
			intent = h(digest[:])
		}
		schemaHash := must(zk.PublicInputSchemaSHA256(string(id)))
		cases = append(cases, map[string]any{"kind": i + 1, "circuit_id": id, "secret_count": count.Secret, "secret_names": secretNames, "schema_sha256": schemaHash,
			"intent": input, "envelope_hex": h(envelope), "owner_intent": intent, "private_hex": h(bytes.Join(private, nil)), "request": request, "response": response})
		prepared.Clear()
		pt.ClearAuditWitness(full)
		clear(scalar[:])
	}
	result := map[string]any{"tag": "v0.6.1", "commit": "fad307abddd0daa1c880f2e423668f5c58a0e578", "scope": "binding_and_serialization_only_not_valid_audit_proofs", "manifest_hex": h(manifestBytes), "artifact_hash": h(artifact[:]), "verifying_keys": keys, "cases": cases}
	encoder := json.NewEncoder(os.Stdout)
	encoder.SetIndent("", "  ")
	if err := encoder.Encode(result); err != nil {
		panic(err)
	}
}

// Checks Android-generated, test-only synthetic witnesses against all four real Go circuit relations.
func checkWitnesses(dir string) {
	files := must(filepath.Glob(filepath.Join(dir, "*.json")))
	if len(files) != 4 {
		panic("expected all four Android witness exports")
	}
	for _, file := range files {
		request := must(pt.DecodeAuditFieldProofRequestJSON(must(os.ReadFile(file))))
		full := must(pt.DecodeAuditFieldProofWitness(*request))
		var assignment frontend.Circuit
		switch zk.CircuitID(request.CircuitID) {
		case zk.CircuitDepositAuditField:
			assignment = &circuit.DepositAuditFieldV1{}
		case zk.CircuitSpendAuditField:
			assignment = &circuit.SpendAuditFieldV1{}
		case zk.CircuitJoinSplitAuditField:
			assignment = &circuit.JoinSplitAuditFieldV1{}
		case zk.CircuitBatchJoinSplitAuditField:
			assignment = &circuit.BatchJoinSplitAuditFieldV1{}
		default:
			panic("unknown circuit")
		}
		vector := full.Vector().(fr.Vector)
		pub, secret := 0, 23
		_, err := schema.Walk(ecc.BN254.ScalarField(), assignment, reflect.TypeOf((*frontend.Variable)(nil)).Elem(), func(info schema.LeafInfo, value reflect.Value) error {
			index := pub
			if info.Visibility == schema.Secret {
				index = secret
				secret++
			} else {
				pub++
			}
			var number big.Int
			vector[index].BigInt(&number)
			value.Set(reflect.ValueOf(new(big.Int).Set(&number)))
			return nil
		})
		if err != nil {
			panic(err)
		}
		if err := test.IsSolved(assignment, assignment, ecc.BN254.ScalarField()); err != nil {
			panic(fmt.Errorf("Android witness %s: %w", request.CircuitID, err))
		}
		pt.ClearAuditWitness(full)
		fmt.Println("constraint relation passed:", request.CircuitID)
	}
}
