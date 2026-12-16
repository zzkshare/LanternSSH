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
	routes map[string]struct{}
	active map[*net.TCPConn]struct{}
}

func newSession(client *ssh.Client) *Session {
	return &Session{
		client: client,
		done:   make(chan struct{}),
		routes: make(map[string]struct{}),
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

func (s *Session) start(sites []Site, targets []string) error {
	s.locals = make([]*net.TCPListener, len(sites))
	// Reserve fixed ports before any automatic assignment, including WebKit.
	for _, automatic := range []bool{false, true} {
		for i, site := range sites {
			if (site.LocalPort == 0) != automatic {
				continue
			}
			l, err := listen(site.LocalPort)
			if err != nil {
				return err
			}
			s.locals[i] = l
			s.routes[targets[i]] = struct{}{}
		}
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
	l, err := listen(site.LocalPort)
	if err != nil {
		return 0, err
	}
	s.locals = append(s.locals, l)
	s.routes[dest] = struct{}{}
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
	ctx, cancel := context.WithTimeout(context.Background(), connectTimeout)
	remote, err := s.client.DialContext(ctx, "tcp", dest)
	cancel()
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
