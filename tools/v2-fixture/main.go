// Run inside an isolated checkout of the pinned v0.6.1 source, not a newer main.
package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"math/big"
	"os"

	c "github.com/DELIGHT-LABS/clairveil/x/privacy/crypto"
	a "github.com/DELIGHT-LABS/clairveil/x/privacy/crypto/auditfield"
	t "github.com/DELIGHT-LABS/clairveil/x/privacy/types"
	ed "github.com/consensys/gnark-crypto/ecc/bn254/twistededwards"
)

func must[T any](v T, err error) T {
	if err != nil {
		panic(err)
	}
	return v
}
func h(b []byte) string      { return hex.EncodeToString(b) }
func f(n *big.Int) []byte    { return n.FillBytes(make([]byte, 32)) }
func digest(b []byte) string { d := sha256.Sum256(b); return h(d[:]) }

func main() {
	curve := ed.GetEdwardsCurve()
	var spend, view ed.PointAffine
	spend.ScalarMultiplication(&curve.Base, big.NewInt(17))
	view.ScalarMultiplication(&curve.Base, big.NewInt(19))
	sx, sy, vx, vy := new(big.Int), new(big.Int), new(big.Int), new(big.Int)
	spend.X.BigInt(sx)
	spend.Y.BigInt(sy)
	view.X.BigInt(vx)
	view.Y.BigInt(vy)
	seed := make([]byte, 32)
	for i := range seed {
		seed[i] = byte(i)
	}
	result := map[string]any{"tag": "v0.6.1", "commit": "fad307abddd0daa1c880f2e423668f5c58a0e578", "seed_hex": h(seed), "spend_scalar": "17", "view_scalar": "19"}
	var vectors []any
	for _, amount := range []string{"123", "18446744073709551616", "340282366920938463463374607431768211455"} {
		value, _ := new(big.Int).SetString(amount, 10)
		note := &t.Note{ReceiverSpendPubKeyX: sx, ReceiverSpendPubKeyY: sy, ReceiverViewPubKeyX: vx, ReceiverViewPubKeyY: vy,
			Amount: value, AssetID: t.ComputeAssetIDV1("uclair"), Randomness: big.NewInt(29), Memo: "fixed-v1"}
		plain := must(t.MarshalNotePlaintextV1(note))
		deposit := must(t.WrapEncryptedEnvelopeV1(t.EnvelopeDepositNoteV1, must(c.Encrypt(plain, seed))))
		transfer, tag, err := c.AsymEncryptWithViewTag(plain, view, f(note.ComputeCommitment()), 0)
		if err != nil {
			panic(err)
		}
		recovery := must(t.WrapEncryptedEnvelopeV1(t.EnvelopeTransferNoteV1, transfer))
		vec := map[string]any{"amount": amount, "note_hex": h(plain), "note_sha256": digest(plain), "commitment": h(f(note.ComputeCommitment())), "nullifier": h(f(note.ComputeNullifier())),
			"deposit_hex": h(deposit), "transfer_hex": h(recovery), "view_tag_hex": h(tag)}
		var disclosures []any
		for policy := uint32(1); policy <= 8; policy++ {
			full := policy == 8
			p := &t.DisclosurePlaintextV1{Plane: t.DisclosurePlaneUserV1, OutputIndex: 0, Policy: policy, DisclosedFieldBitmap: policy, Commitment: note.ComputeCommitment(),
				Amount: new(big.Int), AssetID: note.AssetID, SenderSpendKeyX: new(big.Int), SenderSpendKeyY: new(big.Int), SenderViewKeyX: new(big.Int), SenderViewKeyY: new(big.Int),
				RecipientSpendKeyX: new(big.Int), RecipientSpendKeyY: new(big.Int), RecipientViewKeyX: new(big.Int), RecipientViewKeyY: new(big.Int), DisclosureBlinding: big.NewInt(47)}
			bitmap := policy
			if full {
				p.Plane = t.DisclosurePlaneFullV1
				p.Policy = t.DisclosureFullMarkerV1
				p.DisclosedFieldBitmap = 7
				bitmap = 7
			}
			if bitmap&1 != 0 {
				p.Amount = note.Amount
			}
			if bitmap&4 != 0 {
				p.SenderSpendKeyX = sx
				p.SenderSpendKeyY = sy
				p.SenderViewKeyX = vx
				p.SenderViewKeyY = vy
			}
			if bitmap&2 != 0 {
				p.RecipientSpendKeyX = sx
				p.RecipientSpendKeyY = sy
				p.RecipientViewKeyX = vx
				p.RecipientViewKeyY = vy
			}
			bytes := must(t.MarshalDisclosurePlaintextV1(p))
			var td []byte
			var bd *big.Int
			if full {
				td = must(t.ComputeFullTransferDisclosureDigestBytes(0, f(note.ComputeCommitment()), value, note.AssetID, sx, sy, vx, vy, sx, sy, vx, vy, big.NewInt(47)))
				bd = must(t.ComputeBatchFullDisclosureDigestV1(t.BatchFullDisclosureV1Input{OutputIndex: 0, Commitment: note.ComputeCommitment(), Amount: value, AssetID: note.AssetID,
					SenderSpendKeyX: sx, SenderSpendKeyY: sy, SenderViewKeyX: vx, SenderViewKeyY: vy, RecipientSpendKeyX: sx, RecipientSpendKeyY: sy, RecipientViewKeyX: vx, RecipientViewKeyY: vy, FullDisclosureBlinding: big.NewInt(47)}))
			} else {
				td = must(t.ComputeTransferDisclosureDigestBytes(policy, 0, f(note.ComputeCommitment()), value, note.AssetID, sx, sy, vx, vy, sx, sy, vx, vy, big.NewInt(47)))
				bd = must(t.ComputeBatchUserDisclosureDigestV1(t.BatchUserDisclosureV1Input{OutputIndex: 0, Commitment: note.ComputeCommitment(), Policy: policy, DisclosedFieldBitmap: policy,
					SelectedAmount: p.Amount, SelectedFromSpendKeyX: p.SenderSpendKeyX, SelectedFromSpendKeyY: p.SenderSpendKeyY, SelectedFromViewKeyX: p.SenderViewKeyX, SelectedFromViewKeyY: p.SenderViewKeyY,
					SelectedToSpendKeyX: p.RecipientSpendKeyX, SelectedToSpendKeyY: p.RecipientSpendKeyY, SelectedToViewKeyX: p.RecipientViewKeyX, SelectedToViewKeyY: p.RecipientViewKeyY, AssetID: note.AssetID, UserDisclosureBlinding: big.NewInt(47)}))
			}
			kind := t.EnvelopeUserDisclosureV1
			if full {
				kind = t.EnvelopeSelfViewDisclosureV1
			}
			encrypted := must(t.WrapEncryptedEnvelopeV1(kind, must(c.AsymEncrypt(bytes, view))))
			disclosures = append(disclosures, map[string]any{"plain_hex": h(bytes), "encrypted_hex": h(encrypted), "transfer_digest": h(td), "batch_digest": h(f(bd))})
		}
		vec["disclosures"] = disclosures
		aux := must(a.EncodeAuxFrame(a.KindDeposit, []a.AuxOutput{{RecoveryCiphertext: deposit}}))
		vec["deposit_aux_hex"] = h(aux)
		vec["deposit_aux_digest"] = digest(append([]byte("clairveil.audit.aux.v1"), aux...))
		vectors = append(vectors, vec)
	}
	result["vectors"] = vectors
	json.NewEncoder(os.Stdout).Encode(result)
}
