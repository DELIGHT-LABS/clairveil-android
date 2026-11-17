// Prepares disposable local-only identities. Never use its files with real funds.
package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"time"

	ct "github.com/DELIGHT-LABS/clairveil/types"
	pc "github.com/DELIGHT-LABS/clairveil/x/privacy/crypto"
	"github.com/DELIGHT-LABS/clairveil/x/privacy/crypto/auditfield"
	pt "github.com/DELIGHT-LABS/clairveil/x/privacy/types"
	"github.com/DELIGHT-LABS/clairveil/x/privacy/zk"
	"github.com/cosmos/cosmos-sdk/crypto/keys/secp256k1"
	sdk "github.com/cosmos/cosmos-sdk/types"
)

func must[T any](v T, err error) T {
	if err != nil {
		panic(err)
	}
	return v
}
func write(path string, raw []byte) {
	if err := os.WriteFile(path, raw, 0600); err != nil {
		panic(err)
	}
}
func main() {
	ct.SetConfig()
	root, artifacts, fixture := os.Args[1], os.Args[2], os.Args[3]
	if err := os.MkdirAll(root, 0700); err != nil {
		panic(err)
	}
	if _, err := os.Stat(filepath.Join(root, "wallets.json")); !os.IsNotExist(err) {
		panic("refusing to replace existing local identities")
	}
	manifest, err := os.ReadFile(filepath.Join(artifacts, zk.ArtifactManifestFile))
	if os.IsNotExist(err) {
		var source struct {
			Manifest string `json:"manifest_hex"`
		}
		if err := json.Unmarshal(must(os.ReadFile(fixture)), &source); err != nil {
			panic(err)
		}
		manifest = must(hex.DecodeString(source.Manifest))
	} else if err != nil {
		panic(err)
	}
	var parsed struct {
		Identity  *pt.CircuitSetIdentity `json:"circuit_set_identity"`
		Artifacts []struct {
			Filename string `json:"filename"`
			Hash     string `json:"sha256"`
		} `json:"artifacts"`
	}
	if err := json.Unmarshal(manifest, &parsed); err != nil {
		panic(err)
	}
	if err := pt.ValidateAuditCircuitSetIdentity(parsed.Identity); err != nil {
		panic(err)
	}
	if len(parsed.Artifacts) != 12 {
		panic("expected four complete circuit artifact sets")
	}
	for _, descriptor := range parsed.Artifacts {
		if filepath.Base(descriptor.Filename) != descriptor.Filename {
			panic("invalid artifact filename")
		}
		file := must(os.Open(filepath.Join(artifacts, descriptor.Filename)))
		h := sha256.New()
		_, err := io.Copy(h, file)
		file.Close()
		if err != nil {
			panic(err)
		}
		if hex.EncodeToString(h.Sum(nil)) != descriptor.Hash {
			panic("artifact checksum mismatch: " + descriptor.Filename)
		}
	}
	write(filepath.Join(artifacts, zk.ArtifactManifestFile), manifest)
	chain := fmt.Sprintf("android-v2-e2e-%d", time.Now().Unix())
	var nonce [32]byte
	if _, err := rand.Read(nonce[:]); err != nil {
		panic(err)
	}
	network := must(auditfield.NetworkDigest(chain, nonce))
	secret := must(pc.SampleAuditSecretKey(rand.Reader))
	key := must(pc.AuditKeyFromSecret(secret))
	pop := must(pc.CreateAuditPoP96(secret, network, 1, 0))
	point := key.Point().Bytes()
	config := map[string]any{
		"chain_id": chain, "network_nonce32": nonce[:], "initial_height": 1,
		"circuit_set_identity": parsed.Identity,
		"initial_audit_key":    pt.InitialAuditKeyV4{Epoch: 1, Suite: 2, KeyID: key.IDBytes(), PublicKey: point[:], PoP: must(pop.Bytes())},
	}
	write(filepath.Join(root, "audit-config.json"), must(json.MarshalIndent(config, "", "  ")))
	accounts := map[string]any{}
	for _, role := range []string{"alice", "bob", "relayer", "direct_recipient", "relay_recipient"} {
		private := secp256k1.GenPrivKey()
		accounts[role] = map[string]string{"address": sdk.AccAddress(private.PubKey().Address()).String(), "private_key_hex": hex.EncodeToString(private.Bytes())}
	}
	write(filepath.Join(root, "wallets.json"), must(json.MarshalIndent(accounts, "", "  ")))
	fmt.Println("Prepared checksum-verified development artifacts and disposable local identities.")
}
