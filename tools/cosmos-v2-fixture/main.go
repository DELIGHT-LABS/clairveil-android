// Serializes frozen synthetic effects with the tagged generated protobuf and Cosmos SDK types.
// The infinity proof is framing-only test data, never a successful Groth16 proof or chain transaction.
package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"math/big"
	"os"

	v2 "github.com/DELIGHT-LABS/clairveil/x/privacy/types/v2"
	codectypes "github.com/cosmos/cosmos-sdk/codec/types"
	"github.com/cosmos/cosmos-sdk/crypto/keys/secp256k1"
	sdk "github.com/cosmos/cosmos-sdk/types"
	tx "github.com/cosmos/cosmos-sdk/types/tx"
	"github.com/cosmos/cosmos-sdk/types/tx/signing"
	"github.com/cosmos/gogoproto/proto"
)

func must[T any](value T, err error) T {
	if err != nil {
		panic(err)
	}
	return value
}
func wire(value proto.Message) string { return hex.EncodeToString(must(proto.Marshal(value))) }

func main() {
	sdk.GetConfig().SetBech32PrefixForAccount("clair", "clairpub")
	var frozen struct {
		Cases []struct {
			Kind   int `json:"kind"`
			Intent struct {
				Amount        string
				Root          []byte
				Inputs        [][]byte
				Outputs       []*v2.OutputEffect
				ExpiresAtUnix int64
				Principal     []byte
			} `json:"intent"`
			Envelope string `json:"envelope_hex"`
			Response struct {
				PublicInputs [][]byte `json:"public_inputs"`
				Proof        []byte   `json:"proof"`
			} `json:"response"`
		} `json:"cases"`
	}
	if err := json.Unmarshal(must(os.ReadFile(os.Args[1])), &frozen); err != nil {
		panic(err)
	}
	public := append([]byte{2}, bytes.Repeat([]byte{0x11}, 32)...)
	pubAny := must(codectypes.NewAnyWithValue(&secp256k1.PubKey{Key: public}))
	auth := &tx.AuthInfo{
		SignerInfos: []*tx.SignerInfo{{PublicKey: pubAny, ModeInfo: &tx.ModeInfo{Sum: &tx.ModeInfo_Single_{Single: &tx.ModeInfo_Single{Mode: signing.SignMode_SIGN_MODE_DIRECT}}}, Sequence: 3}},
		Fee:         &tx.Fee{Amount: sdk.NewCoins(sdk.NewInt64Coin("uclair", 1)), GasLimit: 300000},
	}
	authBytes := must(proto.Marshal(auth))
	var cases []any
	var maxAuth string
	for _, c := range frozen.Cases {
		i := c.Intent
		creator := sdk.AccAddress(bytes.Repeat([]byte{0x62}, 20)).String()
		if c.Kind == 1 {
			creator = sdk.AccAddress(i.Principal).String()
		}
		recipient := ""
		if c.Kind == 2 {
			recipient = sdk.AccAddress(i.Principal).String()
		}
		pi := c.Response.PublicInputs
		keyID := append(append([]byte(nil), pi[2][16:]...), pi[3][16:]...)
		audit := &v2.AuditAuthorization{KeyId: keyID, Epoch: new(big.Int).SetBytes(pi[4]).Uint64(), Envelope: must(hex.DecodeString(c.Envelope))}
		var message proto.Message
		switch c.Kind {
		case 1:
			message = &v2.MsgDeposit{Creator: creator, Amount: i.Amount, Output: i.Outputs[0], Proof: c.Response.Proof, ExpiresAtUnix: i.ExpiresAtUnix, Audit: audit}
		case 2:
			message = &v2.MsgWithdraw{Creator: creator, Amount: i.Amount, Recipient: recipient, Root: i.Root, Nullifier: i.Inputs[0], Proof: c.Response.Proof, ExpiresAtUnix: i.ExpiresAtUnix, Audit: audit}
		case 3:
			message = &v2.MsgTransfer{Creator: creator, Root: i.Root, Nullifiers: i.Inputs, Outputs: i.Outputs, Proof: c.Response.Proof, ExpiresAtUnix: i.ExpiresAtUnix, Audit: audit}
		case 4:
			message = &v2.MsgBatchTransfer{Creator: creator, Root: i.Root, Nullifiers: i.Inputs, Outputs: i.Outputs, Proof: c.Response.Proof, ExpiresAtUnix: i.ExpiresAtUnix, Audit: audit}
		}
		packed := must(codectypes.NewAnyWithValue(message))
		body := &tx.TxBody{Messages: []*codectypes.Any{packed}, Memo: "v2 fixture"}
		bodyBytes := must(proto.Marshal(body))
		doc := &tx.SignDoc{BodyBytes: bodyBytes, AuthInfoBytes: authBytes, ChainId: "fixture-chain-1", AccountNumber: 7}
		raw := &tx.TxRaw{BodyBytes: bodyBytes, AuthInfoBytes: authBytes, Signatures: [][]byte{bytes.Repeat([]byte{0x33}, 64)}}
		rawBytes := must(proto.Marshal(raw))
		hash := sha256.Sum256(rawBytes)
		cases = append(cases, map[string]any{"kind": c.Kind, "creator": creator, "recipient": recipient, "type_url": packed.TypeUrl,
			"message_hex": wire(message), "body_hex": hex.EncodeToString(bodyBytes), "auth_hex": hex.EncodeToString(authBytes),
			"sign_doc_hex": wire(doc), "tx_raw_hex": hex.EncodeToString(rawBytes), "tx_hash": fmt.Sprintf("%X", hash)})
		if c.Kind == 1 {
			audit.Epoch = ^uint64(0)
			maxAuth = wire(audit)
		}
	}
	// Exercise every optional wire field independently of semantic proof/disclosure validation.
	populated := *frozen.Cases[2].Intent.Outputs[0]
	populated.UserPrivacyPolicy = 7
	populated.UserDisclosureMode = 2
	populated.UserDisclosureDigest = bytes.Repeat([]byte{8}, 32)
	populated.UserDisclosureTargetPubkey = bytes.Repeat([]byte{9}, 32)
	populated.UserDisclosurePayload = []byte{10, 11, 12}
	populated.SelfViewDisclosurePayload = []byte{13, 14}
	result := map[string]any{"tag": "v0.6.1", "commit": "fad307abddd0daa1c880f2e423668f5c58a0e578", "scope": "protobuf_serialization_only_not_valid_proofs_or_transactions", "cases": cases, "epoch_max_audit_hex": maxAuth,
		"populated_output": &populated, "populated_output_hex": wire(&populated)}
	encoder := json.NewEncoder(os.Stdout)
	encoder.SetIndent("", "  ")
	if err := encoder.Encode(result); err != nil {
		panic(err)
	}
}
