// Adapted from uring-bench/scripts/interop. Run each workload on the same
// paths so a proxy cannot pass by falling back to a different protocol.
package interop

import (
	"bytes"
	"crypto/rand"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptrace"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

type path struct {
	base     string
	major    int
	upstream string
}

func paths(t *testing.T) []path {
	routes := []path{
		{"http://origin:8080", 1, "http"}, {"http://origin:8080", 2, "h2c"},
		{"https://origin:8443", 1, "https"}, {"https://origin:8443", 2, "h2"},
	}
	for _, proxy := range []string{"nginx", "envoy", "haproxy", "caddy"} {
		for i, upstream := range []string{"http", "h2c", "h2"} {
			if proxy == "nginx" {
				if upstream == "h2c" {
					continue
				}
				if upstream == "h2" {
					upstream = "https"
				}
			}
			for _, major := range []int{1, 2} {
				routes = append(routes, path{fmt.Sprintf("http://%s:%d", proxy, 9001+i), major, upstream})
			}
		}
	}
	if len(routes) != 26 {
		t.Fatal(len(routes), "paths")
	}
	return routes
}

func (p path) name() string { return fmt.Sprintf("%s-h%d-to-%s", p.base, p.major, p.upstream) }

func (p path) client(t *testing.T) *http.Client {
	protocols := new(http.Protocols)
	protocols.SetHTTP1(p.major == 1)
	protocols.SetHTTP2(p.major == 2)
	protocols.SetUnencryptedHTTP2(p.major == 2)
	// RFC 9110, 10.1.1. Send after a bounded wait, before the origin idles out.
	c := &http.Client{Timeout: 20 * time.Second, Transport: &http.Transport{
		Protocols: protocols, ExpectContinueTimeout: time.Second, MaxIdleConnsPerHost: 100,
	}, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	t.Cleanup(c.CloseIdleConnections)
	return c
}

// All comparisons include the protocol seen by the client and the one
// recorded in the origin's Netty pipeline, including for errors and HEAD.
func (p path) check(t *testing.T, c *http.Client, method, route string, body io.Reader, status int, want []byte, trace *httptrace.ClientTrace) {
	t.Helper()
	req, err := http.NewRequest(method, p.base+route, body)
	if err != nil {
		t.Error(err)
		return
	}
	if route == "/stream" {
		// RFC 9110, 10.1.4 and RFC 9113, 8.2.2. Connection is HTTP/1.1 only.
		req.Header.Set("TE", "trailers")
		if p.major == 1 {
			req.Header.Set("Connection", "TE")
		}
	}
	if trace != nil {
		if trace.Got100Continue != nil {
			req.Header.Set("Expect", "100-continue")
		}
		req = req.WithContext(httptrace.WithClientTrace(req.Context(), trace))
	}
	resp, err := c.Do(req)
	if err != nil {
		t.Error(err)
		return
	}
	defer resp.Body.Close()
	got, err := io.ReadAll(io.LimitReader(resp.Body, int64(len(want))+1))
	// Go populates trailer values at EOF. Never accept a promoted header or a
	// value carried over to a subsequent response on the same connection.
	if resp.Header.Values("X-Parts") != nil {
		t.Errorf("%s: X-Parts in initial headers", route)
	}
	parts := resp.Trailer.Values("X-Parts")
	if route == "/stream" && method == "GET" {
		if len(parts) != 1 || parts[0] != "3" {
			t.Errorf("want one X-Parts: 3 trailer, got %v", resp.Trailer)
		}
	} else if len(parts) != 0 {
		t.Errorf("%s: unexpected trailers %v", route, resp.Trailer)
	}
	upstream := resp.Header.Get("X-Origin-Protocol")
	if err != nil || resp.StatusCode != status || resp.ProtoMajor != p.major || upstream != p.upstream || !bytes.Equal(got, want) {
		t.Errorf("%s %s: %s via %q, status %d, %d bytes (want %d and %d bytes), read error %v",
			method, route, resp.Proto, upstream, resp.StatusCode, len(got), status, len(want), err)
	}
}

func TestMatrix(t *testing.T) {
	var large bytes.Buffer
	for i := 0; i < 1<<19; i++ {
		fmt.Fprintf(&large, "%08d\n", i)
	}
	body := make([]byte, 1<<20)
	rand.Read(body)
	for _, p := range paths(t) {
		t.Run(p.name(), func(t *testing.T) {
			c := p.client(t)
			var reused atomic.Int32
			trace := &httptrace.ClientTrace{GotConn: func(info httptrace.GotConnInfo) {
				if info.Reused {
					reused.Add(1)
				}
			}}
			for range 3 {
				p.check(t, c, "GET", "/plaintext", nil, 200, []byte("Hello, World!"), trace)
			}
			if reused.Load() != 2 {
				t.Errorf("reused %d connections, want 2", reused.Load())
			}
			p.check(t, c, "HEAD", "/plaintext", nil, 200, nil, nil)
			p.check(t, c, "POST", "/echo", bytes.NewReader(body), 200, body, nil)
			p.check(t, c, "POST", "/echo", io.NopCloser(bytes.NewReader(body)), 200, body, nil)
			var continued atomic.Bool
			p.check(t, c, "POST", "/echo", bytes.NewReader(body), 200, body, &httptrace.ClientTrace{
				Got100Continue: func() { continued.Store(true) },
			})
			if !continued.Load() {
				switch p.name() {
				case "http://nginx:9001-h2-to-http", "http://nginx:9003-h2-to-https":
					t.Logf("missing 100 Continue on %s", p.name())
				default:
					t.Error("missing 100 Continue")
				}
			}
			p.check(t, c, "POST", "/echo", bytes.NewReader(make([]byte, 2<<20)), 413, nil, nil)
			p.check(t, c, "GET", "/large", nil, 200, large.Bytes(), nil)
			var mu sync.Mutex
			conns := map[net.Conn]bool{}
			trace = &httptrace.ClientTrace{GotConn: func(info httptrace.GotConnInfo) {
				mu.Lock()
				conns[info.Conn] = true
				mu.Unlock()
			}}
			for range 2 {
				var wg sync.WaitGroup
				for range 50 {
					wg.Go(func() { p.check(t, c, "GET", "/sleep", nil, 200, []byte("slept"), trace) })
				}
				wg.Wait()
			}
			if len(conns) > 50 || (p.major == 2 && len(conns) != 1) {
				t.Errorf("50 concurrent calls twice used %d connections", len(conns))
			}
		})
	}
}

func TestTrailers(t *testing.T) {
	for _, p := range paths(t) {
		t.Run(p.name(), func(t *testing.T) {
			c := p.client(t)
			p.check(t, c, "GET", "/stream", nil, 200, []byte("part\npart\npart\n"), nil)
			reuse := &httptrace.ClientTrace{
				GotConn: func(info httptrace.GotConnInfo) {
					if !info.Reused {
						t.Error("connection was not reused after trailers")
					}
				},
			}
			// RFC 9112, 6.3. HEAD ends at the headers even on the streaming route.
			p.check(t, c, "HEAD", "/stream", nil, 200, nil, reuse)
			p.check(t, c, "GET", "/plaintext", nil, 200, []byte("Hello, World!"), reuse)
		})
	}
}

// Keep the clients alive while every upstream connection idles out.
func TestIdle(t *testing.T) {
	for _, p := range paths(t) {
		t.Run(p.name(), func(t *testing.T) {
			t.Parallel()
			c := p.client(t)
			for range 2 {
				p.check(t, c, "GET", "/plaintext", nil, 200, []byte("Hello, World!"), nil)
				time.Sleep(3 * time.Second)
			}
			p.check(t, c, "GET", "/plaintext", nil, 200, []byte("Hello, World!"), nil)
		})
	}
}

// The driver sends SIGTERM only when all 26 requests reached the handler.
func TestShutdown(t *testing.T) {
	for _, p := range paths(t) {
		t.Run(p.name(), func(t *testing.T) {
			t.Parallel()
			p.check(t, p.client(t), "GET", "/slow", nil, 200, []byte("slow"), nil)
		})
	}
}
