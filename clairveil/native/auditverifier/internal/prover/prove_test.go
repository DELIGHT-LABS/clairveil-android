package prover

import (
	"bytes"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"io"
	"math/bits"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/DELIGHT-LABS/clairveil-android/auditverifier/internal/verifier"
	"github.com/consensys/gnark-crypto/ecc/bn254/fr"
)

func TestSupportedKindsExcludeBatchOn32Bit(t *testing.T) {
	if got := supportedKindsForWordSize(32); got != 0b0111 {
		t.Fatalf("32-bit capability mask = %04b; want deposit, withdraw and transfer only", got)
	}
	if got := supportedKindsForWordSize(64); got != 0b1111 {
		t.Fatalf("64-bit capability mask = %04b; want all four circuits", got)
	}
	if supportsKind(0) || supportsKind(5) || !supportsKind(1) || !supportsKind(2) ||
		!supportsKind(3) || supportsKind(4) != (bits.UintSize == 64) {
		t.Fatal("native prover does not match the current ABI capabilities")
	}
}

func TestFullWitnessFramingAndBinding(t *testing.T) {
	for kind, size := range []int{0, 1004, 3148, 6092, 46124} {
		if FullWitnessSize(kind) != size {
			t.Fatalf("unexpected JNI size for kind %d", kind)
		}
	}
	makeWitness := func(secrets int) []byte {
		out := make([]byte, witnessHeaderSize+(verifier.PublicCount+secrets)*fr.Bytes)
		binary.BigEndian.PutUint32(out, verifier.PublicCount)
		binary.BigEndian.PutUint32(out[4:], uint32(secrets))
		binary.BigEndian.PutUint32(out[8:], uint32(verifier.PublicCount+secrets))
		out[len(out)-1] = 1
		return out
	}
	public, raw := makeWitness(0), makeWitness(8)
	copy(raw[witnessHeaderSize:], public[witnessHeaderSize:])
	full := readWitness(public, raw, 8)
	if full == nil {
		t.Fatal("rejected valid bounded witness")
	}
	values := full.Vector().(fr.Vector)
	if len(values) != 31 || values[22].IsZero() || values[30].IsZero() {
		t.Fatal("decoded wrong fields")
	}
	clearWitness(full)
	for _, element := range values {
		if !element.IsZero() {
			t.Fatal("owned witness was not cleared")
		}
	}
	for name, change := range map[string]func([]byte) []byte{
		"length":           func(b []byte) []byte { return append(b, 0) },
		"public binding":   func(b []byte) []byte { b[43] = 1; return b },
		"wrong kind":       func(b []byte) []byte { b[7]++; return b },
		"oversized vector": func(b []byte) []byte { binary.BigEndian.PutUint32(b[8:], 0xffffffff); return b },
		"scalar modulus":   func(b []byte) []byte { fr.Modulus().FillBytes(b[len(b)-32:]); return b },
	} {
		t.Run(name, func(t *testing.T) {
			if readWitness(public, change(bytes.Clone(raw)), 8) != nil {
				t.Fatal("accepted malformed or mismatched full witness")
			}
		})
	}
	// Matching public bytes are not enough: they also have to be canonical.
	fr.Modulus().FillBytes(public[witnessHeaderSize : witnessHeaderSize+32])
	copy(raw[witnessHeaderSize:], public[witnessHeaderSize:])
	if readWitness(public, raw, 8) != nil {
		t.Fatal("accepted noncanonical public input")
	}
}

func TestArtifactReadChecks(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "artifact.bin")
	content := bytes.Repeat([]byte{0xab, 0xcd, 0xef}, artifactBlockSize)
	expected := sha256.Sum256(content)
	scratch := make([]byte, artifactBlockSize)
	if err := os.WriteFile(path, content, 0600); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"bad hash", "oversized", "directory", "symlink", "relative"} {
		t.Run(name, func(t *testing.T) {
			candidate, limit, hash := path, int64(len(content)), expected
			switch name {
			case "bad hash":
				hash[0] ^= 1
			case "oversized":
				limit--
			case "directory":
				candidate = dir
			case "symlink":
				candidate = filepath.Join(dir, "link.bin")
				if err := os.Symlink(path, candidate); err != nil {
					t.Fatal(err)
				}
			case "relative":
				candidate = "artifact.bin"
			}
			if artifact := openVerifiedArtifact(candidate, hash, limit, scratch); artifact != nil {
				_ = artifact.file.Close()
				t.Fatal("opened an invalid or unauthenticated artifact")
			}
		})
	}
	artifact := openVerifiedArtifact(path, expected, int64(len(content)), scratch)
	if artifact == nil {
		t.Fatal("authentic artifact was rejected")
	}
	defer artifact.file.Close()
	// An atomic replacement cannot affect reads of the authenticated open file.
	oldPath := filepath.Join(dir, "opened.bin")
	if err := os.Rename(path, oldPath); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte("untrusted"), 0600); err != nil {
		t.Fatal(err)
	}
	r := artifact.reader(scratch)
	loaded, err := io.ReadAll(r)
	if err != nil || !bytes.Equal(loaded, content) || !r.consumed() {
		t.Fatal("decode did not consume the original authenticated file")
	}
	// An in-place write on the same inode must not reach the decoder either.
	file, err := os.OpenFile(oldPath, os.O_WRONLY, 0600)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := file.WriteAt([]byte{0x11}, artifactBlockSize); err != nil {
		t.Fatal(err)
	}
	if err := file.Close(); err != nil {
		t.Fatal(err)
	}
	r = artifact.reader(scratch)
	out := []byte{0x22, 0x22}
	if n, err := r.readAt(out, artifactBlockSize-1); err != errChangedArtifact || n != 1 ||
		out[0] != content[artifactBlockSize-1] || out[1] != 0x22 {
		t.Fatal("read delivered bytes from a changed artifact block")
	}
}

func TestFrameChecksBoundLengthsBeforeDecode(t *testing.T) {
	for _, test := range []struct {
		name string
		data []byte
		read func(*artifactReader) bool
	}{
		{"r1cs length", []byte(strings.Repeat("\xff", 64)), func(r *artifactReader) bool { return r1csFrame(r, 41975) }},
		{"key domain", []byte(strings.Repeat("\xff", 169)), func(r *artifactReader) bool { return pkFrame(r, 41766, 65536, false) }},
	} {
		t.Run(test.name, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "length.bin")
			if err := os.WriteFile(path, test.data, 0600); err != nil {
				t.Fatal(err)
			}
			scratch := make([]byte, artifactBlockSize)
			artifact := openVerifiedArtifact(path, sha256.Sum256(test.data), 4096, scratch)
			if artifact == nil {
				t.Fatal("authenticated the wrong bytes")
			}
			defer artifact.file.Close()
			if test.read(artifact.reader(scratch)) {
				t.Fatal("accepted an oversized length before decoding")
			}
		})
	}
}

func TestBusyEngineDoesNotQueue(t *testing.T) {
	var e engine
	e.mu.Lock()
	defer e.mu.Unlock()
	zero := strings.Repeat("0", 64)
	result := make(chan bool, 2)
	go func() {
		result <- e.prove(1, "unused", zero, "unused", zero, "", make([]byte, 748), make([]byte, 1004), make([]byte, 164))
	}()
	go func() { result <- e.warmUp(1, "unused", zero, "unused", zero, "") }()
	for range 2 {
		select {
		case accepted := <-result:
			if accepted {
				t.Fatal("busy prover accepted another operation")
			}
		case <-time.After(2 * time.Second):
			t.Fatal("busy prover queued another operation")
		}
	}
}

func TestWarmUpRejectsInvalidPinsAndMalformedArtifacts(t *testing.T) {
	var e engine
	dir := t.TempDir()
	data := []byte("not a gnark artifact")
	r1csPath, pkPath := filepath.Join(dir, "r1cs.bin"), filepath.Join(dir, "pk.bin")
	for _, path := range []string{r1csPath, pkPath} {
		if err := os.WriteFile(path, data, 0600); err != nil {
			t.Fatal(err)
		}
	}
	sum := sha256.Sum256(data)
	pin := hex.EncodeToString(sum[:])
	if e.warmUp(0, r1csPath, pin, pkPath, pin, "") ||
		e.warmUp(1, r1csPath, strings.ToUpper(pin), pkPath, pin, "") ||
		e.warmUp(1, r1csPath, pin, pkPath, strings.Repeat("0", 64), "") ||
		e.warmUp(1, r1csPath, pin, pkPath, pin, "") || e.current != nil || e.lastTimings() != (Timings{}) {
		t.Fatal("warm-up accepted or retained untrusted or malformed artifacts")
	}
}

func TestRawKeyPinsAreDistinctAndPartOfCacheIdentity(t *testing.T) {
	r1cs, pk, raw := strings.Repeat("1", 64), strings.Repeat("2", 64), strings.Repeat("3", 64)
	original, ok := circuitKey(1, r1cs, pk, "")
	if !ok || original.rawPK || original.pkFile != original.pk {
		t.Fatal("compressed key must use the original pin")
	}
	key, ok := circuitKey(1, r1cs, pk, raw)
	if !ok || !key.rawPK || key == original || key.pk != original.pk || key.pkFile == original.pk {
		t.Fatal("raw key must bind both digests")
	}
	for _, wrong := range []string{pk, raw[:63], strings.Repeat("g", 64)} {
		if _, ok := circuitKey(1, r1cs, pk, wrong); ok {
			t.Fatal("invalid raw pin accepted")
		}
	}
}

// Heavy opt-in test. The generated development PKs/R1CS are never bundled.
// Set CLAIRVEIL_NATIVE_TEST_ARTIFACTS to the real-proof fixture output directory.
// To test a different trusted setup, also pin CLAIRVEIL_NATIVE_TEST_MANIFEST_SHA256.
func TestRealAuditCircuits(t *testing.T) {
	dir := os.Getenv("CLAIRVEIL_NATIVE_TEST_ARTIFACTS")
	if dir == "" {
		t.Skip("set CLAIRVEIL_NATIVE_TEST_ARTIFACTS to the development artifact directory")
	}
	absolute, err := filepath.Abs(dir)
	if err != nil {
		t.Fatal(err)
	}
	// Keep the upstream fixture authoritative for expected digests and exact PI23.
	var fixture struct {
		Manifest string `json:"manifest_hex"`
		Cases    []struct {
			Kind    string `json:"kind"`
			Circuit string `json:"circuit_id"`
			Full    string `json:"full_witness_hex"`
			Public  string `json:"public_witness_hex"`
		} `json:"cases"`
	}
	fixtureBytes, err := os.ReadFile("../../../../src/test/resources/conformance/privacy_groth16_v2_go_v0_6_1.json")
	if err != nil {
		t.Fatal(err)
	}
	defer clear(fixtureBytes)
	if err := json.Unmarshal(fixtureBytes, &fixture); err != nil || len(fixture.Cases) != 4 {
		t.Fatal("missing four fixture circuits")
	}
	decode := func(t *testing.T, s string) []byte {
		t.Helper()
		b, err := hex.DecodeString(s)
		if err != nil {
			t.Fatal("invalid fixture bytes")
		}
		return b
	}
	var manifest struct {
		Artifacts []struct {
			Circuit  string `json:"circuit_id"`
			Type     string `json:"artifact_type"`
			Filename string `json:"filename"`
			SHA      string `json:"sha256"`
		} `json:"artifacts"`
	}
	manifestBytes := decode(t, fixture.Manifest)
	if pin := os.Getenv("CLAIRVEIL_NATIVE_TEST_MANIFEST_SHA256"); pin != "" {
		manifestBytes, err = os.ReadFile(filepath.Join(absolute, "privacy_zk_manifest.json"))
		if expected, ok := parseDigest(pin); err != nil || !ok || sha256.Sum256(manifestBytes) != expected {
			t.Fatal("test manifest does not match its SHA-256 pin")
		}
	}
	if err := json.Unmarshal(manifestBytes, &manifest); err != nil || len(manifest.Artifacts) != 12 {
		t.Fatal("invalid fixture manifest")
	}
	var e engine
	defer e.clearCache()
	for i, c := range fixture.Cases {
		t.Run(c.Kind, func(t *testing.T) {
			if !supportsKind(i + 1) {
				t.Skip("proving this circuit requires a 64-bit process")
			}
			r1cs, pk, vkInfo := manifest.Artifacts[3*i], manifest.Artifacts[3*i+1], manifest.Artifacts[3*i+2]
			if r1cs.Circuit != c.Circuit || pk.Circuit != c.Circuit || vkInfo.Circuit != c.Circuit ||
				r1cs.Type != "r1cs" || pk.Type != "proving_key" || vkInfo.Type != "verifying_key" {
				t.Fatal("incorrect fixture artifact selection")
			}
			vk, err := os.ReadFile(filepath.Join(absolute, vkInfo.Filename))
			if expected, ok := parseDigest(vkInfo.SHA); err != nil || !ok || sha256.Sum256(vk) != expected {
				t.Fatal("test VK does not match its SHA-256 pin")
			}
			raw, public := decode(t, c.Full), decode(t, c.Public)
			defer clear(raw)
			proof := make([]byte, verifier.ProofSize)
			r1csPath, pkPath := filepath.Join(absolute, r1cs.Filename), filepath.Join(absolute, pk.Filename)
			if !e.prove(i+1, r1csPath, r1cs.SHA, pkPath, pk.SHA, "", public, raw, proof) {
				if e.current == nil {
					t.Fatal("fixture artifact pair did not load")
				}
				t.Fatal("loaded fixture could not produce a proof")
			}
			if !verifier.Verify(i+1, vk, public, proof) {
				t.Fatal("new proof was not accepted by the pinned VK")
			}
			timings := e.lastTimings()
			t.Logf("checksum=%v, decode=%v, prove=%v", time.Duration(timings[0]), time.Duration(timings[1]), time.Duration(timings[2]))
			if timings[0] <= 0 || timings[1] <= 0 || timings[2] <= 0 {
				t.Fatal("cold operation did not report all three phases")
			}
			if i == 0 {
				e.clearCache()
				missing := filepath.Join(t.TempDir(), "not-on-disk")
				if e.warmUp(i+1, missing, r1cs.SHA, pkPath, pk.SHA, "") ||
					e.warmUp(i+1, r1csPath, r1cs.SHA, pkPath, strings.Repeat("0", 64), "") || e.current != nil {
					t.Fatal("warm-up after trim found a cache hit or decoded an unpinned pair")
				}
				if !e.warmUp(i+1, r1csPath, r1cs.SHA, pkPath, pk.SHA, "") || e.lastTimings() != (Timings{}) {
					t.Fatal("could not warm the pinned pair without proving")
				}
				if !e.warmUp(i+1, missing, r1cs.SHA, missing, pk.SHA, "") ||
					e.warmUp(i+1, missing, strings.Repeat("0", 64), missing, pk.SHA, "") ||
					e.warmUp(2, missing, r1cs.SHA, missing, pk.SHA, "") {
					t.Fatal("warm-up cache did not match just the exact pinned circuit")
				}
				if !e.prove(i+1, missing, r1cs.SHA, missing, pk.SHA, "", public, raw, proof) ||
					!verifier.Verify(i+1, vk, public, proof) {
					t.Fatal("prove did not reuse the authenticated warmed pair")
				}
				if times := e.lastTimings(); times[0] != 0 || times[1] != 0 || times[2] <= 0 {
					t.Fatal("cache hit reloaded the artifacts")
				}
				if e.prove(i+1, r1csPath, r1cs.SHA, pkPath, strings.Repeat("0", 64), "", public, raw, proof) {
					t.Fatal("cached pair masked a mismatched PK digest")
				}
				raw[len(raw)-1] ^= 1
				if e.prove(i+1, r1csPath, r1cs.SHA, pkPath, pk.SHA, "", public, raw, proof) {
					t.Fatal("accepted unrelated private inputs")
				}
			}
		})
	}
	e.clearCache()
	if e.current != nil || e.lastTimings() != (Timings{}) {
		t.Fatal("explicit trim did not clear the engine state")
	}
}
