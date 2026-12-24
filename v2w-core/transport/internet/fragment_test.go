package internet

import (
	"bytes"
	"net"
	"sync"
	"testing"
	"time"
)

type recordingConn struct {
	net.Conn
	mu     sync.Mutex
	chunks [][]byte
}

func (c *recordingConn) Write(p []byte) (int, error) {
	cp := make([]byte, len(p))
	copy(cp, p)
	c.mu.Lock()
	c.chunks = append(c.chunks, cp)
	c.mu.Unlock()
	return len(p), nil
}

func (c *recordingConn) snapshot() [][]byte {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := make([][]byte, len(c.chunks))
	copy(out, c.chunks)
	return out
}

func (c *recordingConn) Close() error                       { return nil }
func (c *recordingConn) LocalAddr() net.Addr                { return &net.TCPAddr{} }
func (c *recordingConn) RemoteAddr() net.Addr               { return &net.TCPAddr{} }
func (c *recordingConn) SetDeadline(time.Time) error        { return nil }
func (c *recordingConn) SetReadDeadline(time.Time) error    { return nil }
func (c *recordingConn) SetWriteDeadline(time.Time) error   { return nil }

func TestFragmentTCPMultiChunkClientHello(t *testing.T) {
	// Синтетический TLS ClientHello длиной 517 байт
	hello := make([]byte, 517)
	hello[0] = 0x16 // Handshake
	hello[1] = 0x03 // TLS 1.x
	hello[2] = 0x01
	hello[3] = byte((len(hello) - 5) >> 8)
	hello[4] = byte((len(hello) - 5) & 0xff)
	hello[5] = 0x01 // ClientHello
	for i := 6; i < len(hello); i++ {
		hello[i] = byte(i % 251)
	}

	rec := &recordingConn{}
	fc := NewFragmentConn(rec, FragmentTCP)

	n, err := fc.Write(hello)
	if err != nil {
		t.Fatalf("unexpected write error: %v", err)
	}
	if n != len(hello) {
		t.Fatalf("expected written=%d, got %d", len(hello), n)
	}

	chunks := rec.snapshot()
	if len(chunks) < 4 {
		t.Fatalf("expected >= 4 fragmented chunks for 517-byte ClientHello, got %d", len(chunks))
	}

	var reassembled []byte
	for i, ch := range chunks {
		if len(ch) > 150 {
			t.Fatalf("chunk %d exceeded maxSplit=150: len=%d", i, len(ch))
		}
		reassembled = append(reassembled, ch...)
	}
	if !bytes.Equal(reassembled, hello) {
		t.Fatal("reassembled ClientHello does not match original payload byte-for-byte")
	}

	// Второй Write (не ClientHello) должен уйти целиком одним куском без задержки.
	after := bytes.Repeat([]byte("A"), 300)
	start := time.Now()
	n2, err := fc.Write(after)
	if err != nil {
		t.Fatalf("unexpected second write error: %v", err)
	}
	if n2 != len(after) {
		t.Fatalf("expected second written=%d, got %d", len(after), n2)
	}
	if time.Since(start) > 10*time.Millisecond {
		t.Fatalf("second non-ClientHello write should not sleep")
	}
	chunks2 := rec.snapshot()
	if len(chunks2) != len(chunks)+1 {
		t.Fatalf("expected exactly 1 extra write for non-ClientHello, got %d", len(chunks2)-len(chunks))
	}
}
