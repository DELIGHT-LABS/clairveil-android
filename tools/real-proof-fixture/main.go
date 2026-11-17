// Generates development-only Groth16 fixtures from Android's actual synthetic note witnesses.
// Proving keys, R1CS and full witnesses stay in ignored build directories, not the AAR.
package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"runtime"
	"time"

	circuit "github.com/DELIGHT-LABS/clairveil/x/privacy/circuit"
	pt "github.com/DELIGHT-LABS/clairveil/x/privacy/client/sdk/provertransport"
	zk "github.com/DELIGHT-LABS/clairveil/x/privacy/zk"
	"github.com/consensys/gnark-crypto/ecc"
	"github.com/consensys/gnark/backend/groth16"
	"github.com/consensys/gnark/constraint"
	"github.com/consensys/gnark/frontend"
	"github.com/consensys/gnark/frontend/cs/r1cs"
	"github.com/consensys/gnark/logger"
)

func must[T any](value T, err error) T {
	if err != nil {
		panic(err)
	}
	return value
}
func digest(raw []byte) string { sum := sha256.Sum256(raw); return hex.EncodeToString(sum[:]) }
func write(path string, value io.WriterTo) string {
	file := must(os.Create(path))
	hash := sha256.New()
	_, err := value.WriteTo(io.MultiWriter(file, hash))
	closeErr := file.Close()
	if err != nil {
		panic(err)
	}
	if closeErr != nil {
		panic(closeErr)
	}
	return hex.EncodeToString(hash.Sum(nil))
}
func main() {
	logger.Disable()
	inputDir, artifactDir, output := os.Args[1], os.Args[2], os.Args[3]
	if err := os.MkdirAll(artifactDir, 0700); err != nil {
		panic(err)
	}
	names := []string{"DEPOSIT", "WITHDRAW", "TRANSFER", "BATCH_TRANSFER"}
	checksums := map[string]string{}
	var cases []any
	for i, id := range zk.AuditFieldCircuitIDs() {
		entry, sums := generate(id, names[i], inputDir, artifactDir)
		cases = append(cases, entry)
		for key, value := range sums {
			checksums[key] = value
		}
		runtime.GC()
	}
	manifest := must(zk.AuditFieldManifestFromChecksums("", "", checksums))
	manifestBytes := must(json.Marshal(manifest))
	result := map[string]any{
		"tag": "v0.6.1", "commit": "fad307abddd0daa1c880f2e423668f5c58a0e578",
		"scope": "real_groth16_proofs_development_setup_not_production_artifacts",
		"gnark": "v0.14.0", "gnark_crypto": "v0.19.2", "go_version": runtime.Version(),
		"manifest_hex": hex.EncodeToString(manifestBytes), "artifact_hash": digest(manifestBytes), "cases": cases,
	}
	raw := must(json.MarshalIndent(result, "", "  "))
	temporary := output + ".tmp"
	if err := os.WriteFile(temporary, append(raw, '\n'), 0600); err != nil {
		panic(err)
	}
	if err := os.Rename(temporary, output); err != nil {
		panic(err)
	}
	fmt.Fprintln(os.Stderr, "wrote four actual Groth16 proof vectors:", output)
}

func generate(id zk.CircuitID, name, inputDir, dir string) (any, map[string]string) {
	start := time.Now()
	requestRaw := must(os.ReadFile(filepath.Join(inputDir, name+".json")))
	request := must(pt.DecodeAuditFieldProofRequestJSON(requestRaw))
	metadata := must(os.ReadFile(filepath.Join(inputDir, "metadata", name+".json")))
	if request.CircuitID != string(id) {
		panic("unexpected witness circuit")
	}
	full := must(pt.DecodeAuditFieldProofWitness(*request))
	defer pt.ClearAuditWitness(full)
	var shape frontend.Circuit
	switch name {
	case "DEPOSIT":
		shape = &circuit.DepositAuditFieldV1{}
	case "WITHDRAW":
		shape = &circuit.SpendAuditFieldV1{}
	case "TRANSFER":
		shape = &circuit.JoinSplitAuditFieldV1{}
	case "BATCH_TRANSFER":
		shape = &circuit.BatchJoinSplitAuditFieldV1{}
	}
	var descriptors []zk.ArtifactDescriptor
	for _, descriptor := range zk.AuditFieldArtifactDescriptors() {
		if descriptor.CircuitID == string(id) {
			descriptors = append(descriptors, descriptor)
		}
	}
	if len(descriptors) != 3 {
		panic("unexpected descriptors")
	}
	paths := make([]string, 3)
	for i, descriptor := range descriptors {
		paths[i] = filepath.Join(dir, descriptor.Filename)
	}
	// Regeneration deliberately creates a fresh development setup rather than trusting a previous
	// build directory's R1CS/key pair. Production artifact distribution is not part of this tool.
	fmt.Fprintln(os.Stderr, "compiling real audit circuit:", id)
	ccs := must(frontend.Compile(ecc.BN254.ScalarField(), r1cs.NewBuilder, shape))
	if err := ccs.IsSolved(full); err != nil {
		panic(err)
	}
	write(paths[0], ccs)
	fmt.Fprintln(os.Stderr, "development setup:", id, "constraints=", ccs.GetNbConstraints())
	pk, vk := mustSetup(ccs)
	write(paths[1], pk)
	write(paths[2], vk)
	public := must(full.Public())
	fmt.Fprintln(os.Stderr, "proving actual Android witness:", id)
	proof := must(groth16.Prove(ccs, pk, full))
	if err := groth16.Verify(proof, vk, public); err != nil {
		panic(err)
	}
	var encodedProof, encodedPublic, encodedKey bytes.Buffer
	_, err := proof.WriteTo(&encodedProof)
	if err != nil {
		panic(err)
	}
	_, err = public.WriteTo(&encodedPublic)
	if err != nil {
		panic(err)
	}
	_, err = vk.WriteTo(&encodedKey)
	if err != nil {
		panic(err)
	}
	if err := zk.ValidateCanonicalProofBN254(encodedProof.Bytes()); err != nil {
		panic(err)
	}
	sums := map[string]string{}
	for i, descriptor := range descriptors {
		file := must(os.Open(paths[i]))
		hash := sha256.New()
		_, err := io.Copy(hash, file)
		closeErr := file.Close()
		if err != nil {
			panic(err)
		}
		if closeErr != nil {
			panic(closeErr)
		}
		sums[descriptor.ChecksumEnv] = hex.EncodeToString(hash.Sum(nil))
	}
	fmt.Fprintln(os.Stderr, "real proof verified by upstream:", id, "elapsed=", time.Since(start))
	return map[string]any{
		"kind": name, "circuit_id": string(id), "schema_sha256": must(zk.PublicInputSchemaSHA256(string(id))),
		"constraints": ccs.GetNbConstraints(), "verifying_key_hex": hex.EncodeToString(encodedKey.Bytes()),
		"public_witness_hex": hex.EncodeToString(encodedPublic.Bytes()), "proof_hex": hex.EncodeToString(encodedProof.Bytes()),
		"source_request_sha256": digest(requestRaw),
		"full_witness_hex":      hex.EncodeToString(request.Witness), "preparation": json.RawMessage(metadata),
	}, sums
}

func mustSetup(ccs constraint.ConstraintSystem) (groth16.ProvingKey, groth16.VerifyingKey) {
	pk, vk, err := groth16.Setup(ccs)
	if err != nil {
		panic(err)
	}
	return pk, vk
}
