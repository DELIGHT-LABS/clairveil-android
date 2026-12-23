// Android's local counterpart to the Clairveil v0.6.1 audit-field prover.
// Only the BN254 backend is linked. The host authenticates the manifest and
// final PI23 and verifies the result with its pinned VK, just as for HTTP.
package prover

import (
	"bytes"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/binary"
	"math/bits"
	"runtime"
	"runtime/debug"
	"sync"
	"sync/atomic"
	"time"

	"github.com/DELIGHT-LABS/clairveil-android/auditverifier/internal/verifier"
	"github.com/consensys/gnark-crypto/ecc/bn254/fr"
	edwards "github.com/consensys/gnark-crypto/ecc/bn254/twistededwards"
	"github.com/consensys/gnark/backend"
	groth16 "github.com/consensys/gnark/backend/groth16/bn254"
	"github.com/consensys/gnark/backend/witness"
	"github.com/consensys/gnark/constraint"
	bn254 "github.com/consensys/gnark/constraint/bn254"
	"github.com/consensys/gnark/constraint/solver"
	// Deserialized R1CS needs the same solver hints registered at compile time.
	_ "github.com/consensys/gnark/std/algebra/native/twistededwards"
	_ "github.com/consensys/gnark/std/math/bits"
)

const witnessHeaderSize = 12

type circuitShape struct {
	secrets, constraints int
	r1csLimit, pkLimit   int64
}

// Indexed by the audit kind wire number, not a host-selected curve or circuit.
// Constraints are from the four canonical v0.6.1 R1CS builds. File ceilings
// leave headroom for trusted setups without accepting arbitrary resource sizes.
var shapes = [...]circuitShape{
	{},
	{8, 41975, 8 << 20, 12 << 20},
	{75, 81854, 16 << 20, 24 << 20},
	{167, 143515, 24 << 20, 40 << 20},
	{1418, 1234739, 160 << 20, 256 << 20},
}

func FullWitnessSize(kind int) int {
	if kind <= 0 || kind >= len(shapes) {
		return 0
	}
	return witnessHeaderSize + (verifier.PublicCount+shapes[kind].secrets)*fr.Bytes
}

// SupportedKinds uses bit (kind-1) for each audit kind this ABI can attempt.
// Batch proving has a multi-GiB working set and is not exposed on 32-bit ABIs.
func SupportedKinds() uint32 { return supportedKindsForWordSize(bits.UintSize) }

func supportedKindsForWordSize(wordSize int) uint32 {
	if wordSize == 64 {
		return 0b1111
	}
	return 0b0111
}

func supportsKind(kind int) bool {
	return kind > 0 && kind < len(shapes) && SupportedKinds()&(1<<uint(kind-1)) != 0
}

type cacheKey struct {
	kind     int
	r1cs, pk digest
	rawPK    bool
	pkFile   digest
}

type decodedCircuit struct {
	key  cacheKey
	r1cs *bn254.R1CS
	pk   *groth16.ProvingKey
}

// Monotonic durations of the last successful proving operation. A warm cache
// hit does no file IO/decoding and has zero durations for those phases.
type Timings [4]int64

const (
	checksumPhase = iota
	decodePhase
	provePhase
	pkReadPhase // Subset of decodePhase: gnark ReadFrom, excluding the raw key's canonical hash check.
)

type engine struct {
	mu      sync.Mutex
	current *decodedCircuit
	timings atomic.Pointer[Timings]
}

var nativeEngine engine

func init() {
	// gnark v0.14's scalarMulHint uses gnark-crypto extended Edwards
	// arithmetic, which reads the curve parameters without initializing them.
	// Compiling a circuit normally initializes them, but loading R1CS does not.
	edwards.GetEdwardsCurve()
}

// Prove never exports error text or retains the witness. A caller must provide
// trusted artifact digests from its manifest, not hashes of arbitrary inputs.
// raw is borrowed from JNI; JNI erases its copy after this call returns.
func Prove(kind int, r1csPath, r1csSHA, pkPath, pkSHA, rawSHA string, public, raw, out []byte) bool {
	return nativeEngine.prove(kind, r1csPath, r1csSHA, pkPath, pkSHA, rawSHA, public, raw, out)
}

// WarmUp authenticates and decodes one pinned, public circuit without a
// witness or a solve. A busy engine doesn't queue speculative work.
func WarmUp(kind int, r1csPath, r1csSHA, pkPath, pkSHA, rawSHA string) bool {
	return nativeEngine.warmUp(kind, r1csPath, r1csSHA, pkPath, pkSHA, rawSHA)
}

func ClearCache() { nativeEngine.clearCache() }

func LastTimings() Timings { return nativeEngine.lastTimings() }

func (e *engine) clearCache() {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.timings.Store(nil)
	if e.current != nil {
		e.current = nil
		// This is an explicit memory-trim hook, not a per-proof cost.
		debug.FreeOSMemory()
	}
}

func (e *engine) lastTimings() Timings {
	if last := e.timings.Load(); last != nil {
		return *last
	}
	return Timings{}
}

func circuitKey(kind int, r1csSHA, pkSHA, rawSHA string) (cacheKey, bool) {
	if !supportsKind(kind) {
		return cacheKey{}, false
	}
	r1csSum, r1csOK := parseDigest(r1csSHA)
	pkSum, pkOK := parseDigest(pkSHA)
	key := cacheKey{kind: kind, r1cs: r1csSum, pk: pkSum, pkFile: pkSum, rawPK: rawSHA != ""}
	if key.rawPK {
		fileSum, ok := parseDigest(rawSHA)
		if !ok || fileSum == pkSum {
			return cacheKey{}, false
		}
		key.pkFile = fileSum
	}
	return key, r1csOK && pkOK
}

func (e *engine) warmUp(kind int, r1csPath, r1csSHA, pkPath, pkSHA, rawSHA string) (ok bool) {
	key, valid := circuitKey(kind, r1csSHA, pkSHA, rawSHA)
	if !valid || !e.mu.TryLock() {
		return false
	}
	defer e.mu.Unlock()
	defer func() {
		if recover() != nil {
			e.current = nil
			ok = false
		}
	}()
	return e.ensureLoaded(key, r1csPath, pkPath, new(Timings))
}

func (e *engine) prove(kind int, r1csPath, r1csSHA, pkPath, pkSHA, rawSHA string, public, raw, out []byte) (ok bool) {
	if len(out) != verifier.ProofSize || len(raw) != FullWitnessSize(kind) {
		return false
	}
	key, valid := circuitKey(kind, r1csSHA, pkSHA, rawSHA)
	if !valid || !e.mu.TryLock() {
		// A busy JNI caller cannot queue another solve or fill the cache.
		return false
	}
	defer e.mu.Unlock()
	defer func() {
		if recover() != nil {
			e.current = nil
			ok = false
		}
	}()

	shape := shapes[kind]
	full := readWitness(public, raw, shape.secrets)
	if full == nil {
		return false
	}
	defer clearWitness(full)

	var timings Timings
	if !e.ensureLoaded(key, r1csPath, pkPath, &timings) {
		return false
	}

	start := time.Now()
	proof, err := groth16.Prove(e.current.r1cs, e.current.pk, full,
		backend.WithSolverOptions(solver.WithNbTasks(min(runtime.NumCPU(), 4))))
	timings[provePhase] = time.Since(start).Nanoseconds()
	if err != nil || len(proof.Commitments) != 0 {
		return false
	}
	var encoded bytes.Buffer
	encoded.Grow(verifier.ProofSize)
	if n, err := proof.WriteTo(&encoded); err != nil || n != verifier.ProofSize || encoded.Len() != verifier.ProofSize {
		return false
	}
	copy(out, encoded.Bytes())
	e.timings.Store(&timings)
	return true
}

func witnessFrame(encoded []byte, secrets int) bool {
	total := verifier.PublicCount + secrets
	return len(encoded) == witnessHeaderSize+total*fr.Bytes &&
		binary.BigEndian.Uint32(encoded[0:4]) == verifier.PublicCount &&
		binary.BigEndian.Uint32(encoded[4:8]) == uint32(secrets) &&
		binary.BigEndian.Uint32(encoded[8:12]) == uint32(total)
}

func readWitness(public, raw []byte, secrets int) witness.Witness {
	if !witnessFrame(public, 0) || !witnessFrame(raw, secrets) ||
		subtle.ConstantTimeCompare(public[witnessHeaderSize:], raw[witnessHeaderSize:verifier.PublicWitnessSize]) != 1 {
		return nil
	}
	full, err := witness.New(fr.Modulus())
	if err != nil {
		return nil
	}
	// ReadFrom uses canonical field decoding; framing above bounds its allocation.
	r := bytes.NewReader(raw)
	if n, err := full.ReadFrom(r); err != nil || n != int64(len(raw)) || r.Len() != 0 {
		clearWitness(full)
		return nil
	}
	return full
}

func clearWitness(full witness.Witness) {
	// The gnark prover has its own internal solver scratch. This erases the
	// owned witness vector (including partially decoded vectors on failure).
	if values, ok := full.Vector().(fr.Vector); ok {
		clear(values)
	}
}

// Both callers use the same cache and decoder; a cache hit is keyed by the
// circuit kind and both pinned digests, not by filenames.
func (e *engine) ensureLoaded(key cacheKey, r1csPath, pkPath string, timings *Timings) bool {
	if e.current != nil && e.current.key == key {
		return true
	}
	shape := shapes[key.kind]
	start := time.Now()
	scratch := make([]byte, artifactBlockSize)
	r1cs := openVerifiedArtifact(r1csPath, key.r1cs, shape.r1csLimit, scratch)
	if r1cs == nil {
		return false
	}
	defer r1cs.file.Close()
	limit := shape.pkLimit
	if key.rawPK {
		limit *= 2 // WriteRawTo doubles the coordinate width, not the metadata.
	}
	pk := openVerifiedArtifact(pkPath, key.pkFile, limit, scratch)
	if pk == nil {
		return false
	}
	defer pk.file.Close()
	timings[checksumPhase] = time.Since(start).Nanoseconds()

	start = time.Now()
	// Do not hold the old decoded pair while allocating its replacement.
	if e.current != nil {
		e.current = nil
		runtime.GC()
	}
	ccs := decodeR1CS(r1cs.reader(scratch), shape)
	if ccs == nil {
		return false
	}
	// gnark's R1CS decoder allocates one native wire buffer; reclaim its
	// now-dead large buffer before decoding the batch key and FFT domain.
	if key.kind == 4 {
		runtime.GC()
	}
	wires := ccs.GetNbPublicVariables() + shape.secrets + ccs.GetNbInternalVariables()
	domain := 1 << bits.Len(uint(shape.constraints-1))
	provingKey := decodePK(pk.reader(scratch), wires, domain, key, timings)
	if provingKey == nil {
		return false
	}
	e.current = &decodedCircuit{key: key, r1cs: ccs, pk: provingKey}
	timings[decodePhase] = time.Since(start).Nanoseconds()
	return true
}

func decodeR1CS(r *artifactReader, shape circuitShape) *bn254.R1CS {
	if !r1csFrame(r, shape.constraints) {
		return nil
	}
	ccs := new(bn254.R1CS)
	if n, err := ccs.ReadFrom(r); err != nil || n != r.artifact.size || !r.consumed() {
		return nil
	}
	commitments, ok := ccs.CommitmentInfo.(constraint.Groth16Commitments)
	if !ok || len(commitments) != 0 || ccs.Type != constraint.SystemR1CS || ccs.Field().Cmp(fr.Modulus()) != 0 ||
		ccs.GetNbPublicVariables() != verifier.PublicCount+1 || ccs.GetNbSecretVariables() != shape.secrets ||
		ccs.GetNbConstraints() != shape.constraints || ccs.GetNbInternalVariables() < 0 ||
		ccs.GetNbInternalVariables() > shape.constraints {
		return nil
	}
	return ccs
}

func decodePK(r *artifactReader, wires, domain int, key cacheKey, timings *Timings) *groth16.ProvingKey {
	if !pkFrame(r, wires, domain, key.rawPK) {
		return nil
	}
	pk := new(groth16.ProvingKey)
	start := time.Now()
	if n, err := pk.ReadFrom(r); err != nil || n != r.artifact.size || !r.consumed() {
		return nil
	}
	timings[pkReadPhase] = time.Since(start).Nanoseconds()
	if len(pk.CommitmentKeys) != 0 || len(pk.InfinityA) != wires || len(pk.InfinityB) != wires ||
		pk.Domain.Cardinality != uint64(domain) || len(pk.G1.Z) != domain-1 || len(pk.G1.K) != wires-(verifier.PublicCount+1) ||
		len(pk.G1.B) != len(pk.G2.B) || !validWires(pk.InfinityA, pk.NbInfinityA, len(pk.G1.A)) ||
		!validWires(pk.InfinityB, pk.NbInfinityB, len(pk.G1.B)) || pk.G1.Alpha.IsInfinity() || pk.G1.Beta.IsInfinity() ||
		pk.G1.Delta.IsInfinity() || pk.G2.Beta.IsInfinity() || pk.G2.Delta.IsInfinity() {
		return nil
	}
	if key.rawPK {
		// The manifest pins WriteTo, not WriteRawTo. Stream the canonical
		// encoding into the digest without allocating a second encoded key.
		h := sha256.New()
		if _, err := pk.WriteTo(h); err != nil || !bytes.Equal(h.Sum(nil), key.pk[:]) {
			return nil
		}
	}
	return pk
}

func validWires(infinity []bool, declared uint64, points int) bool {
	var count int
	for _, absent := range infinity {
		if absent {
			count++
		}
	}
	return uint64(count) == declared && len(infinity)-count == points
}
