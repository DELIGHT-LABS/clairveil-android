package prover

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"io"
	"os"
	"path/filepath"
	"syscall"
)

const artifactBlockSize = 128 << 10

type digest [sha256.Size]byte

func parseDigest(value string) (sum digest, ok bool) {
	if len(value) != 2*sha256.Size {
		return sum, false
	}
	for i := range value {
		c := value[i]
		if (c < '0' || c > '9') && (c < 'a' || c > 'f') {
			return sum, false
		}
	}
	_, err := hex.Decode(sum[:], []byte(value))
	return sum, err == nil
}

// verifiedArtifact owns one regular file opened from the host's app-private
// storage. It never opens the path a second time. The initial streamed SHA-256
// authenticates the entire file and captures bounded per-block digests so even
// an in-place write cannot feed unverified bytes into the gnark decoder.
type verifiedArtifact struct {
	file   *os.File
	size   int64
	blocks []digest
}

func openVerifiedArtifact(path string, expected digest, limit int64, scratch []byte) *verifiedArtifact {
	if len(path) > 4095 || !filepath.IsAbs(path) || len(scratch) != artifactBlockSize {
		return nil
	}
	// O_NONBLOCK avoids blocking before fstat if the supplied path is a FIFO.
	fd, err := syscall.Open(path, syscall.O_RDONLY|syscall.O_CLOEXEC|syscall.O_NOFOLLOW|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil
	}
	// The caller must not receive errors that expose paths or decoder internals.
	file := os.NewFile(uintptr(fd), "audit artifact")
	if file == nil {
		_ = syscall.Close(fd)
		return nil
	}
	ok := false
	defer func() {
		if !ok {
			_ = file.Close()
		}
	}()
	st, err := file.Stat()
	if err != nil || !st.Mode().IsRegular() || st.Size() <= 0 || st.Size() > limit {
		return nil
	}
	artifact := &verifiedArtifact{
		file:   file,
		size:   st.Size(),
		blocks: make([]digest, (st.Size()+artifactBlockSize-1)/artifactBlockSize),
	}
	whole := sha256.New()
	for i := range artifact.blocks {
		off := int64(i) * artifactBlockSize
		block := scratch[:min(artifact.size-off, artifactBlockSize)]
		if _, err := file.ReadAt(block, off); err != nil {
			return nil
		}
		_, _ = whole.Write(block)
		artifact.blocks[i] = sha256.Sum256(block)
	}
	var actual digest
	whole.Sum(actual[:0])
	if actual != expected || !artifact.sameSize() {
		return nil
	}
	ok = true
	return artifact
}

func (a *verifiedArtifact) sameSize() bool {
	st, err := a.file.Stat()
	return err == nil && st.Size() == a.size
}

func (a *verifiedArtifact) reader(scratch []byte) *artifactReader {
	return &artifactReader{artifact: a, scratch: scratch, blockIndex: -1}
}

var errChangedArtifact = errors.New("audit artifact changed during load")

// artifactReader authenticates a small local copy of each block before
// delivering it, including for the small frame checks before deserialization.
// One reader at a time uses the shared scratch buffer.
type artifactReader struct {
	artifact   *verifiedArtifact
	scratch    []byte
	offset     int64
	blockIndex int64
	block      []byte
}

func (r *artifactReader) readAt(out []byte, offset int64) (n int, err error) {
	if offset < 0 {
		return 0, io.EOF
	}
	for len(out) != 0 && offset < r.artifact.size {
		index := offset / artifactBlockSize
		if index != r.blockIndex {
			start := index * artifactBlockSize
			block := r.scratch[:min(r.artifact.size-start, artifactBlockSize)]
			r.blockIndex = -1
			if _, err := r.artifact.file.ReadAt(block, start); err != nil || sha256.Sum256(block) != r.artifact.blocks[index] {
				return n, errChangedArtifact
			}
			r.blockIndex, r.block = index, block
		}
		copied := copy(out, r.block[offset%artifactBlockSize:])
		offset += int64(copied)
		n += copied
		out = out[copied:]
	}
	if len(out) != 0 {
		return n, io.EOF
	}
	return n, nil
}

func (r *artifactReader) Read(out []byte) (int, error) {
	// gnark reads individual coordinates. Serve reads within the current
	// authenticated block without re-entering the cross-block loop.
	if r.blockIndex == r.offset/artifactBlockSize && r.blockIndex >= 0 {
		start := r.offset % artifactBlockSize
		if len(out) <= len(r.block)-int(start) {
			copy(out, r.block[start:])
			r.offset += int64(len(out))
			return len(out), nil
		}
	}
	n, err := r.readAt(out, r.offset)
	r.offset += int64(n)
	return n, err
}

func (r *artifactReader) consumed() bool {
	return r.offset == r.artifact.size && r.artifact.sameSize()
}
