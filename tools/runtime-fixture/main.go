// Generate inside x/privacy/crypto in the pinned v0.6.1 module to access its scalar boundary.
package main

import (
	"bytes"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"math/big"
	"os"
	"strings"

	sdk "github.com/DELIGHT-LABS/clairveil/x/privacy/client/sdk/audit"
	c "github.com/DELIGHT-LABS/clairveil/x/privacy/crypto"
	a "github.com/DELIGHT-LABS/clairveil/x/privacy/crypto/auditfield"
	"github.com/DELIGHT-LABS/clairveil/x/privacy/crypto/internal/ctbn254/scalarct"
	t "github.com/DELIGHT-LABS/clairveil/x/privacy/types"
	v2 "github.com/DELIGHT-LABS/clairveil/x/privacy/types/v2"
	ed "github.com/consensys/gnark-crypto/ecc/bn254/twistededwards"
	"github.com/cosmos/gogoproto/jsonpb"
	"github.com/cosmos/gogoproto/proto"
)

func must[T any](value T, err error) T {
	if err != nil {
		panic(err)
	}
	return value
}
func f(n *big.Int) []byte { return n.FillBytes(make([]byte, 32)) }
func h(b []byte) string   { return hex.EncodeToString(b) }
func gateway(m proto.Message) json.RawMessage {
	var out bytes.Buffer
	encoder := jsonpb.Marshaler{OrigName: true, EmitDefaults: true}
	if err := encoder.Marshal(&out, m); err != nil {
		panic(err)
	}
	return out.Bytes()
}
func main() {
	const chain = "fixture-chain-1"
	nonce := [32]byte{1, 2, 3}
	network := must(a.NetworkDigest(chain, nonce))
	identity := &t.CircuitSetIdentity{SchemaVersion: "v1", CircuitSetId: "privacy-note-v1-u128-audit-field-v1", Curve: "BN254"}
	for _, id := range []string{"deposit-audit-field-u128-v1", "spend-audit-field-u128-v1", "joinsplit-2x2-audit-field-u128-v1", "batch-joinsplit-16x32-audit-field-u128-v1"} {
		identity.Circuits = append(identity.Circuits, &t.CircuitIdentity{CircuitId: id, VerifyingKeySha256: strings.Repeat("a", 64), PublicInputSchemaSha256: strings.Repeat("b", 64)})
	}
	encoded := must(identity.Marshal())
	curve := ed.GetEdwardsCurve()
	var pk ed.PointAffine
	pk.ScalarMultiplication(&curve.Base, big.NewInt(37))
	x, y := new(big.Int), new(big.Int)
	pk.X.BigInt(x)
	pk.Y.BigInt(y)
	point := append(f(x), f(y)...)
	key := must(a.NewAuditKeyFromPoint64(point))
	var records []any
	for _, epoch := range []uint64{1, 2, 18446744073709551615} {
		activation, registered, origin := uint64(0), uint64(0), byte(3)
		if epoch != 1 {
			activation, registered, origin = 5, 2, 1
		}
		secret := must(scalarct.ParseNonzeroScalarBE32(f(big.NewInt(37))))
		salt := must(scalarct.ParseNonzeroScalarBE32(f(new(big.Int).SetUint64(epoch))))
		proof := must(a.CreatePoP96(key, secret, salt, network, epoch, activation))
		var record bytes.Buffer
		write := func(v any) {
			if err := binary.Write(&record, binary.BigEndian, v); err != nil {
				panic(err)
			}
		}
		write(uint16(1))
		write(epoch)
		record.Write(key.IDBytes())
		write(uint16(2))
		record.Write(point)
		write(activation)
		write(registered)
		write(origin)
		record.Write(make([]byte, 32))
		write(registered)
		record.Write(must(proof.Bytes()))
		// Independently check the state codec and PoP with the public Go SDK parser.
		_ = must(sdk.ParseKeyRecord(record.Bytes(), network, 1))
		storeKey := make([]byte, 9)
		storeKey[0] = 0x16
		binary.BigEndian.PutUint64(storeKey[1:], epoch)
		records = append(records, map[string]any{"epoch": new(big.Int).SetUint64(epoch).String(), "response": gateway(&v2.QueryAuditRecordResponse{Record: record.Bytes(), StoreKey: storeKey, StateHeight: 20}),
			"schedule": gateway(&v2.QueryAuditKeyScheduleResponse{ActiveEpoch: epoch, StateHeight: 20})})
	}
	var source struct {
		Vectors []struct {
			Note    string `json:"note_hex"`
			Deposit string `json:"deposit_hex"`
		} `json:"vectors"`
	}
	if err := json.Unmarshal(must(os.ReadFile(os.Args[1])), &source); err != nil {
		panic(err)
	}
	note := must(t.UnmarshalNotePlaintextV1(must(hex.DecodeString(source.Vectors[1].Note))))
	deposit := must(hex.DecodeString(source.Vectors[1].Deposit))
	var view ed.PointAffine
	view.X.SetBigInt(note.ReceiverViewPubKeyX)
	view.Y.SetBigInt(note.ReceiverViewPubKeyY)
	makeEvent := func(kind string, seq uint64, count int) (*t.PrivacyScanSummaryV2, []*t.PrivacyScanOutputV2) {
		summary := &t.PrivacyScanSummaryV2{Height: int64(seq) + 1, GlobalSequence: seq, EventType: kind, OutputCount: uint32(count), CircuitSetId: identity.CircuitSetId, PayloadVersion: "privacy-fixed-v2", ScanSchemaVersion: "privacy-scan-v2", AuditKeyId: h(key.IDBytes()), AuditKeyEpoch: 1, AuditTargetPubkey: point, EffectId: f(new(big.Int).SetUint64(seq)), TxHash: bytes.Repeat([]byte{byte(seq)}, 32)}
		inputs := 0
		if kind == "shielded_transfer" {
			inputs = 2
		}
		if kind == "batch_transfer" || kind == "withdraw" {
			inputs = 1
		}
		for i := 0; i < inputs; i++ {
			summary.Nullifiers = append(summary.Nullifiers, f(big.NewInt(int64(100+int(seq)*10+i))))
		}
		var outputs []*t.PrivacyScanOutputV2
		for i := 0; i < count; i++ {
			copyNote := *note
			if kind != "deposit" {
				copyNote.Randomness = big.NewInt(int64(200 + int(seq)*10 + i))
			}
			commitment := f(copyNote.ComputeCommitment())
			out := &t.PrivacyScanOutputV2{Height: summary.Height, GlobalSequence: seq, OutputIndex: uint32(i), Commitment: commitment, LeafIndex: uint64(seq*10 + uint64(i)), LeafIndexFound: true, EventType: kind, CircuitSetId: summary.CircuitSetId, PayloadVersion: summary.PayloadVersion, ScanSchemaVersion: summary.ScanSchemaVersion, AuditKeyId: summary.AuditKeyId, AuditKeyEpoch: 1, AuditTargetPubkey: point, EffectId: summary.EffectId, TxHash: summary.TxHash}
			if kind == "deposit" {
				out.EncryptedNote = deposit
			} else {
				raw, tag, err := c.AsymEncryptWithViewTag(must(t.MarshalNotePlaintextV1(&copyNote)), view, commitment, uint32(i))
				if err != nil {
					panic(err)
				}
				out.Ciphertext = must(t.WrapEncryptedEnvelopeV1(t.EnvelopeTransferNoteV1, raw))
				out.ViewTag = tag
				if kind == "batch_transfer" || i == 0 {
					out.UserDisclosureMode = t.UserDisclosureMode(0).String()
					out.FullDisclosureDigest = f(big.NewInt(9))
				}
			}
			outputs = append(outputs, out)
		}
		return summary, outputs
	}
	var pages []any
	seq := uint64(1)
	for _, kind := range []string{"deposit", "shielded_transfer", "batch_transfer", "withdraw"} {
		count := 2
		if kind == "deposit" {
			count = 1
		}
		if kind == "withdraw" {
			count = 0
		}
		summary, outputs := makeEvent(kind, seq, count)
		// Split both multi-output events at index zero to exercise durable continuation.
		if count == 2 {
			pages = append(pages, gateway(&t.QueryPrivacyScanResponse{Summaries: []*t.PrivacyScanSummaryV2{summary}, Outputs: outputs[:1], NextCursor: &t.PrivacyScanCursorV1{Height: summary.Height, GlobalSequence: seq, OutputIndex: 0}, HasMore: true, ScannedEventCount: 1, ScanSchemaVersion: "privacy-scan-v2"}))
			outputs = outputs[1:]
		}
		last := uint32(0)
		if count > 0 {
			last = uint32(count - 1)
		}
		pages = append(pages, gateway(&t.QueryPrivacyScanResponse{Summaries: []*t.PrivacyScanSummaryV2{summary}, Outputs: outputs, NextCursor: &t.PrivacyScanCursorV1{Height: summary.Height, GlobalSequence: seq, OutputIndex: last}, HasMore: kind != "withdraw", ScannedEventCount: 1, ScanSchemaVersion: "privacy-scan-v2"}))
		seq++
	}
	result := map[string]any{"tag": "v0.6.1", "commit": "fad307abddd0daa1c880f2e423668f5c58a0e578", "chain_id": chain, "network_nonce": h(nonce[:]), "network_digest": h(network[:]), "identity": gateway(identity), "identity_hex": h(encoded), "configuration": gateway(&v2.QueryAuditConfigurationResponse{NetworkNonce: nonce[:], InitialHeight: 1, CircuitIdentity: encoded, StateHeight: 20}), "records": records, "scan_pages": pages}
	encoder := json.NewEncoder(os.Stdout)
	encoder.SetIndent("", "  ")
	if err := encoder.Encode(result); err != nil {
		panic(err)
	}
}
