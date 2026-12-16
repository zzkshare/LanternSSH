package engine

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"
)

// Session owns one authenticated transport and every listener and connection
// attached to it. A WebKit request can only select a registered destination.
type Session struct {
	client *ssh.Client
	done   chan struct{}
	mu     sync.Mutex
	closed bool
	proxy  *net.TCPListener
	locals []*net.TCPListener
	routes map[string]*dialAttempt // approved destination → last attempt, nil before first use
	active map[*net.TCPConn]struct{}
}

func newSession(client *ssh.Client) *Session {
	return &Session{
		client: client,
		done:   make(chan struct{}),
		routes: make(map[string]*dialAttempt),
		active: make(map[*net.TCPConn]struct{}),
	}
}

func listen(port int) (*net.TCPListener, error) {
	addr := &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1), Port: port}
	l, err := net.ListenTCP("tcp4", addr)
	if err != nil {
		if port != 0 {
			return nil, fmt.Errorf("无法监听本地端口 %d，请检查端口占用或改为自动分配", port)
		}
		return nil, errors.New("无法分配本地端口，请断开其他连接后重试")
	}
	return l, nil
}

// If WebKit treats a loopback URL as local, this preserves the original
// origin. A conflict leaves the automatic mapping eligible for a random port.
func preferLoopbackPort(site Site) *net.TCPListener {
	if site.LocalPort != 0 || site.Host != "127.0.0.1" || site.Port < 1024 {
		return nil
	}
	l, _ := listen(site.Port)
	return l
}

func (s *Session) start(sites []Site, targets []string) error {
	s.locals = make([]*net.TCPListener, len(sites))
	// Fixed ports take precedence over same-port hints, which in turn take
	// precedence over all ephemeral allocations, including WebKit.
	for i, site := range sites {
		if site.LocalPort == 0 {
			continue
		}
		l, err := listen(site.LocalPort)
		if err != nil {
			return err
		}
		s.locals[i] = l
	}
	for i, site := range sites {
		if s.locals[i] == nil {
			s.locals[i] = preferLoopbackPort(site)
		}
	}
	for i, dest := range targets {
		if s.locals[i] == nil {
			l, err := listen(0)
			if err != nil {
				return err
			}
			s.locals[i] = l
		}
		s.routes[dest] = nil
	}
	proxy, err := listen(0)
	if err != nil {
		return err
	}
	s.proxy = proxy
	for i, l := range s.locals {
		go s.accept(l, targets[i])
	}
	go s.accept(proxy, "")
	go s.keepAlive()
	go func() {
		s.client.Wait()
		s.Close()
	}()
	return nil
}

// Add installs a single UI-confirmed mapping. A failed bind leaves the
// previous routes and SSH transport unchanged.
func (s *Session) Add(site Site) (int, error) {
	dest, err := site.destination()
	if err != nil {
		return 0, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closed || s.client == nil {
		return 0, errors.New("SSH 已断开，请重新连接")
	}
	l := preferLoopbackPort(site)
	if l == nil {
		l, err = listen(site.LocalPort)
		if err != nil {
			return 0, err
		}
	}
	s.locals = append(s.locals, l)
	if _, exists := s.routes[dest]; !exists {
		s.routes[dest] = nil
	}
	go s.accept(l, dest)
	return l.Addr().(*net.TCPAddr).Port, nil
}

func (s *Session) ProxyPort() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closed || s.proxy == nil {
		return 0
	}
	return s.proxy.Addr().(*net.TCPAddr).Port
}

func (s *Session) LocalPorts() []int {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closed {
		return nil
	}
	ports := make([]int, len(s.locals))
	for i, l := range s.locals {
		ports[i] = l.Addr().(*net.TCPAddr).Port
	}
	return ports
}

func (s *Session) Alive() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return !s.closed && s.client != nil
}

func (s *Session) Close() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closed || s.client == nil {
		return
	}
	s.closed = true
	close(s.done)
	if s.proxy != nil {
		s.proxy.Close()
	}
	for _, l := range s.locals {
		if l != nil {
			l.Close()
		}
	}
	for local := range s.active {
		local.Close()
	}
	s.client.Close()
}

func (s *Session) keepAlive() {
	ticker := time.NewTicker(20 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-s.done:
			return
		case <-ticker.C:
			// Even a negative SSH reply proves the server is responsive.
			timeout := time.AfterFunc(20*time.Second, s.Close)
			_, _, err := s.client.SendRequest("keepalive@openssh.com", true, nil)
			timeout.Stop()
			if err != nil {
				s.Close()
				return
			}
		}
	}
}

func (s *Session) accept(l *net.TCPListener, dest string) {
	for {
		conn, err := l.AcceptTCP()
		if err != nil {
			s.Close()
			return
		}
		s.mu.Lock()
		if s.closed || len(s.active) >= 96 {
			s.mu.Unlock()
			conn.Close()
			continue
		}
		s.active[conn] = struct{}{}
		s.mu.Unlock()
		go s.serve(conn, dest)
	}
}

func (s *Session) serve(local *net.TCPConn, dest string) {
	defer func() {
		local.Close()
		s.mu.Lock()
		delete(s.active, local)
		s.mu.Unlock()
	}()
	browser := dest == ""
	if browser {
		dest = s.browserDestination(local)
		if dest == "" {
			return
		}
	}
	// Both entry points open exactly one direct-tcpip channel. Never fall
	// back to a device-side DNS lookup or direct connection.
	remote, err := s.dial(dest, browser)
	if err != nil {
		if browser {
			socksReply(local, 5)
		}
		return
	}
	defer remote.Close()
	if browser && !socksReply(local, 0) {
		return
	}
	done := make(chan struct{})
	go func() {
		copyStream(remote, local)
		close(done)
	}()
	copyStream(local, remote)
	<-done
}

type dialAttempt struct {
	path   string
	status string
}

// Diagnostic describes the last TCP dial for a configured destination.
// Opening a channel doesn't imply HTTP success. Never retain server messages.
func (s *Session) Diagnostic(site Site) string {
	dest := endpoint(site.Host, site.Port)
	s.mu.Lock()
	defer s.mu.Unlock()
	if last := s.routes[dest]; last != nil {
		return last.path + " · " + last.status
	}
	return ""
}

func (s *Session) dial(dest string, browser bool) (net.Conn, error) {
	attempt := &dialAttempt{path: "本地映射", status: "正在建立 SSH 通道"}
	if browser {
		attempt.path = "SOCKS 代理"
	}
	s.mu.Lock()
	if _, approved := s.routes[dest]; !approved || s.closed {
		s.mu.Unlock()
		return nil, net.ErrClosed
	}
	// Replacing the pointer means an older, slower request can finish
	// without overwriting a newer attempt for the same endpoint.
	s.routes[dest] = attempt
	s.mu.Unlock()

	ctx, cancel := context.WithTimeout(context.Background(), connectTimeout)
	remote, err := s.client.DialContext(ctx, "tcp", dest)
	cancel()
	status := dialStatus(err)
	s.mu.Lock()
	attempt.status = status
	s.mu.Unlock()
	return remote, err
}

func dialStatus(err error) string {
	if err == nil {
		return "SSH 通道已建立"
	}
	var rejected *ssh.OpenChannelError
	if errors.As(err, &rejected) {
		switch rejected.Reason {
		case ssh.Prohibited:
			return "SSH 服务器禁止此端口转发"
		case ssh.ConnectionFailed:
			return "SSH 服务器无法连接目标服务"
		}
	}
	var timeout net.Error
	if errors.Is(err, context.DeadlineExceeded) || errors.As(err, &timeout) && timeout.Timeout() {
		return "SSH 通道连接超时"
	}
	return "SSH 通道建立失败"
}

// Preserve TCP half-closes, e.g. a caller may finish writing before it
// starts reading the response.
func copyStream(dst, src net.Conn) {
	if _, err := io.Copy(dst, src); err == nil {
		if writer, ok := dst.(interface{ CloseWrite() error }); ok && writer.CloseWrite() == nil {
			return
		}
	}
	dst.Close()
}
