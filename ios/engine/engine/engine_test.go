package engine

import (
	"bufio"
	"bytes"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/crypto/ssh"
)

// This disposable server never opens an outbound connection. Its only channel
// type serves a tiny HTTP response naming the requested TCP endpoint.
type fixture struct {
	config   Config
	password string
	userKey  ed25519.PrivateKey
	auth     atomic.Int32
	channels atomic.Int32
}

func startFixture(t *testing.T) *fixture {
	t.Helper()
	_, hostKey, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	signer, err := ssh.NewSignerFromKey(hostKey)
	if err != nil {
		t.Fatal(err)
	}
	userPublic, userPrivate, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	pub, err := ssh.NewPublicKey(userPublic)
	if err != nil {
		t.Fatal(err)
	}
	l, err := listen(0)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	f := &fixture{
		config: Config{
			Host: "127.0.0.1", Port: l.Addr().(*net.TCPAddr).Port, Username: "demo",
			Pin:   ssh.FingerprintSHA256(signer.PublicKey()),
			Sites: []Site{{Host: "127.0.0.1", Port: 8080}, {Host: "portal.test", Port: 8443}},
		},
		password: rand.Text(), userKey: userPrivate,
	}
	config := &ssh.ServerConfig{
		AuthLogCallback: func(ssh.ConnMetadata, string, error) { f.auth.Add(1) },
		PasswordCallback: func(c ssh.ConnMetadata, password []byte) (*ssh.Permissions, error) {
			if c.User() == f.config.Username && string(password) == f.password {
				return nil, nil
			}
			return nil, errors.New("denied")
		},
		PublicKeyCallback: func(c ssh.ConnMetadata, key ssh.PublicKey) (*ssh.Permissions, error) {
			if c.User() == f.config.Username && bytes.Equal(key.Marshal(), pub.Marshal()) {
				return nil, nil
			}
			return nil, errors.New("denied")
		},
	}
	config.AddHostKey(signer)
	go func() {
		for {
			raw, err := l.Accept()
			if err != nil {
				return
			}
			go func() {
				defer raw.Close()
				conn, channels, requests, err := ssh.NewServerConn(raw, config)
				if err != nil {
					return
				}
				defer conn.Close()
				go ssh.DiscardRequests(requests)
				for ch := range channels {
					f.channels.Add(1)
					go serveTestPage(ch)
				}
			}()
		}
	}()
	return f
}

func serveTestPage(ch ssh.NewChannel) {
	var dest struct {
		Host       string
		Port       uint32
		Origin     string
		OriginPort uint32
	}
	if ch.ChannelType() != "direct-tcpip" || ssh.Unmarshal(ch.ExtraData(), &dest) != nil {
		ch.Reject(ssh.Prohibited, "denied")
		return
	}
	stream, requests, err := ch.Accept()
	if err != nil {
		return
	}
	defer stream.Close()
	go ssh.DiscardRequests(requests)
	req, err := http.ReadRequest(bufio.NewReader(stream))
	if err != nil {
		return
	}
	req.Body.Close()
	body := net.JoinHostPort(dest.Host, strconv.Itoa(int(dest.Port))) + req.RequestURI
	fmt.Fprintf(stream, "HTTP/1.0 200 OK\r\nContent-Length: %d\r\n\r\n%s", len(body), body)
}

func TestTrustBeforeAuthentication(t *testing.T) {
	f := startFixture(t)
	c := f.config
	c.Pin = ""
	_, err := Connect(c, f.password, nil)
	var trust *TrustRequired
	if !errors.As(err, &trust) || trust.Fingerprint != f.config.Pin {
		t.Fatalf("expected host fingerprint, got %v", err)
	}
	c.Pin = "SHA256:changed"
	_, err = Connect(c, f.password, nil)
	if !errors.Is(err, errHostKey) || f.auth.Load() != 0 {
		t.Fatalf("host not rejected before authentication: %v", err)
	}
	if _, err := Connect(f.config, "incorrect", nil); err == nil || f.auth.Load() == 0 {
		t.Fatal("expected password rejection after host verification")
	}
}

func TestKeyAuthentication(t *testing.T) {
	f := startFixture(t)
	plain, err := ssh.MarshalPrivateKey(f.userKey, "")
	if err != nil {
		t.Fatal(err)
	}
	encrypted, err := ssh.MarshalPrivateKeyWithPassphrase(f.userKey, "", []byte(f.password))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := Connect(f.config, "wrong", pem.EncodeToMemory(encrypted)); !errors.Is(err, errKey) {
		t.Fatalf("expected private key error, got %v", err)
	}
	for _, test := range []struct {
		block *pem.Block
		pass  string
	}{{plain, ""}, {encrypted, f.password}} {
		s, err := Connect(f.config, test.pass, pem.EncodeToMemory(test.block))
		if err != nil {
			t.Fatal(err)
		}
		s.Close()
	}
}

func loopback(port int) string {
	return net.JoinHostPort("127.0.0.1", strconv.Itoa(port))
}

func checkPage(t *testing.T, proxyPort int, address, want string) {
	t.Helper()
	transport := &http.Transport{DisableKeepAlives: true}
	if proxyPort != 0 {
		transport.Proxy = http.ProxyURL(&url.URL{Scheme: "socks5", Host: loopback(proxyPort)})
	}
	client := http.Client{Timeout: 3 * time.Second, Transport: transport}
	res, err := client.Get("http://" + address + "/?page=1")
	if err != nil {
		if want == "" {
			return
		}
		t.Fatal(err)
	}
	defer res.Body.Close()
	body, err := io.ReadAll(res.Body)
	if err != nil || want == "" || string(body) != want+"/?page=1" {
		t.Fatalf("unexpected destination for %s: %q (%v)", address, body, err)
	}
}

func freePort(t *testing.T) int {
	t.Helper()
	l, err := listen(0)
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port
}

func TestForwardAndAdd(t *testing.T) {
	f := startFixture(t)
	fixed := freePort(t)
	f.config.Sites[1].LocalPort = fixed
	s, err := Connect(f.config, f.password, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	proxy, ports := s.ProxyPort(), s.LocalPorts()
	if !s.Alive() || proxy == 0 || len(ports) != 2 || ports[0] == 0 || ports[1] != fixed {
		t.Fatal("missing listeners or wrong port order")
	}
	checkPage(t, 0, loopback(ports[0]), "127.0.0.1:8080")
	checkPage(t, 0, loopback(ports[1]), "portal.test:8443")
	checkPage(t, proxy, "127.0.0.1:8080", "127.0.0.1:8080")
	checkPage(t, proxy, "PORTAL.test:8443", "portal.test:8443")

	before := f.channels.Load()
	next := Site{Host: "[::1]", Port: 9090, LocalPort: fixed}
	if _, err := s.Add(next); err == nil || len(s.LocalPorts()) != 2 {
		t.Fatal("occupied port must not append a mapping")
	}
	checkPage(t, proxy, "[::1]:9090", "")
	checkPage(t, proxy, "portal.test:8080", "")
	checkPage(t, proxy, "localhost:8080", "")
	if f.channels.Load() != before {
		t.Fatal("an unmapped endpoint reached SSH")
	}
	next.LocalPort = 0
	added, err := s.Add(next)
	if err != nil || added == 0 || s.LocalPorts()[2] != added || s.ProxyPort() != proxy {
		t.Fatalf("failed to append forward: %v", err)
	}
	checkPage(t, 0, loopback(added), "[::1]:9090")
	checkPage(t, proxy, "[::1]:9090", "[::1]:9090")
}

func TestBindRollbackAndClose(t *testing.T) {
	f := startFixture(t)
	fixed := freePort(t)
	f.config.Sites[0].LocalPort = fixed
	f.config.Sites[1].LocalPort = f.config.Port
	if _, err := Connect(f.config, f.password, nil); err == nil {
		t.Fatal("accepted occupied port")
	}
	f.config.Sites[1].LocalPort = 0
	s, err := Connect(f.config, f.password, nil)
	if err != nil {
		t.Fatalf("first port not released: %v", err)
	}
	defer s.Close()
	conn, err := net.DialTimeout("tcp", loopback(s.ProxyPort()), time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(3 * time.Second))
	conn.Write([]byte{5, 1, 0})
	var reply [2]byte
	if _, err := io.ReadFull(conn, reply[:]); err != nil || reply != [2]byte{5, 0} {
		t.Fatal("SOCKS handshake failed")
	}
	var group sync.WaitGroup
	for range 8 {
		group.Go(func() {
			s.Add(Site{Host: "127.0.0.1", Port: 8080})
			s.LocalPorts()
			s.Close()
		})
	}
	group.Wait()
	if _, err := conn.Read(reply[:]); err == nil || errors.Is(err, os.ErrDeadlineExceeded) {
		t.Fatal("in-flight handshake remained open")
	}
	if _, err := s.Add(f.config.Sites[0]); err == nil || s.Alive() || s.ProxyPort() != 0 {
		t.Fatal("session still alive after close")
	}
}
