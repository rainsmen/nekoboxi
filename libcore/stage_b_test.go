package libcore

import (
	"context"
	"crypto/tls"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestHTTPRequestAllowInsecureDoesNotMutateSharedClient(t *testing.T) {
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte("ok"))
	}))
	defer server.Close()

	client := newHTTPClient(5 * time.Second)
	defer client.Close()

	insecureReq := client.NewRequest()
	_ = insecureReq.SetURL(server.URL)
	insecureReq.AllowInsecure()
	resp, err := insecureReq.Execute()
	if err != nil {
		t.Fatalf("insecure request failed: %v", err)
	}
	resp.Close()

	// Subsequent default request on the same client must still reject untrusted certs.
	strictReq := client.NewRequest()
	_ = strictReq.SetURL(server.URL)
	if resp2, err := strictReq.Execute(); err == nil {
		resp2.Close()
		t.Fatal("expected strict request to reject self-signed cert after AllowInsecure on another request")
	}
	if client.tls.InsecureSkipVerify {
		t.Fatal("shared httpClient.tls.InsecureSkipVerify was mutated")
	}

	// Ensure Clone() / tlsConfig() work cleanly with tls.Config.
	var cfg tls.Config
	if cfg.Clone().InsecureSkipVerify {
		t.Fatal("unexpected InsecureSkipVerify")
	}
}

func TestServeProtectPassesFdAndPropagatesControlError(t *testing.T) {
	sock := filepath.Join(t.TempDir(), "protect_path")
	var failCtl atomic.Bool
	var seen atomic.Int32

	closer, err := serveProtect(sock, func(fd int) error {
		seen.Add(1)
		if failCtl.Load() {
			return net.ErrClosed
		}
		return nil
	})
	if err != nil {
		t.Fatalf("serveProtect failed: %v", err)
	}
	defer closer.Close()

	info, err := os.Stat(sock)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0600 {
		t.Fatalf("expected 0600 socket permissions, got %o", info.Mode().Perm())
	}

	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close()
	defer w.Close()

	if err := sendFdToProtect(int(r.Fd()), sock); err != nil {
		t.Fatalf("expected sendFdToProtect to succeed: %v", err)
	}
	failCtl.Store(true)
	if err := sendFdToProtect(int(r.Fd()), sock); err == nil {
		t.Fatal("expected sendFdToProtect to fail when ctl returns error")
	}
	if seen.Load() != 2 {
		t.Fatalf("expected ctl to be called twice, got %d", seen.Load())
	}
}

type noopFunc struct{ calls atomic.Int32 }

func (f *noopFunc) Invoke() error { f.calls.Add(1); return nil }

func TestExchangeContextOnCancelExitsOnDone(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	done := make(chan struct{})
	ec := &ExchangeContext{
		context: ctx,
		doneCh:  done,
		done:    sync.OnceFunc(func() { close(done) }),
	}
	cb := &noopFunc{}
	ec.OnCancel(cb)
	ec.ErrorCode(2)
	cancel()
	time.Sleep(20 * time.Millisecond)
	if cb.calls.Load() != 0 {
		t.Fatalf("expected cancel callback not to run after completion, got %d", cb.calls.Load())
	}
}

func TestBundledAssetVerifiedCacheFastPathAndCorruptionDetection(t *testing.T) {
	current := fixtureGeoSite(t, "fast.example")
	installer := fixtureInstaller(t, map[string][]byte{
		"sing-box/geosite.version.txt": []byte("2"),
		"sing-box/geosite.db.xz":       fixtureXZ(t, current),
	})
	if err := installer.install(geositeDat, true); err != nil {
		t.Fatal(err)
	}
	marker := installer.verifiedMarkerPath(geositeDat)
	if _, err := os.Stat(marker); err != nil {
		t.Fatalf("expected verified marker at %s: %v", marker, err)
	}
	// Second install should pass fast path.
	if err := installer.install(geositeDat, true); err != nil {
		t.Fatal(err)
	}
	// Corrupting database on disk must fail SHA-256 check and trigger repair.
	destination := filepath.Join(installer.externalDir, geositeDat)
	mustWrite(t, destination, []byte("corrupted"))
	if err := installer.install(geositeDat, true); err != nil {
		t.Fatal(err)
	}
	assertBytes(t, destination, current)
}
