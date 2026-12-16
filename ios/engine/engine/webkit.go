package engine

import (
	"bytes"
	"encoding/binary"
	"io"
	"net"
	"net/netip"
	"time"
)

// WebKit keeps the original URL, Host header and TLS identity. Support only
// SOCKS5 CONNECT to an existing mapping; no BIND, UDP or arbitrary targets.
func (s *Session) browserDestination(conn net.Conn) string {
	conn.SetDeadline(time.Now().Add(8 * time.Second))
	defer conn.SetDeadline(time.Time{})
	var buf [255]byte
	read := func(n int) bool {
		_, err := io.ReadFull(conn, buf[:n])
		return err == nil
	}
	if !read(2) || buf[0] != 5 {
		return ""
	}
	n := int(buf[1])
	if !read(n) || !bytes.Contains(buf[:n], []byte{0}) {
		conn.Write([]byte{5, 255})
		return ""
	}
	if _, err := conn.Write([]byte{5, 0}); err != nil || !read(4) {
		return ""
	}
	if buf[0] != 5 || buf[1] != 1 || buf[2] != 0 {
		socksReply(conn, 7)
		return ""
	}
	var host string
	switch buf[3] {
	case 1, 4:
		size := 4
		if buf[3] == 4 {
			size = 16
		}
		if !read(size) {
			return ""
		}
		ip, _ := netip.AddrFromSlice(buf[:size])
		host = ip.String()
	case 3:
		if !read(1) {
			return ""
		}
		size := int(buf[0])
		if !read(size) {
			return ""
		}
		host = string(buf[:size])
	default:
		socksReply(conn, 8)
		return ""
	}
	if !read(2) {
		return ""
	}
	dest := endpoint(host, int(binary.BigEndian.Uint16(buf[:2])))
	s.mu.Lock()
	_, approved := s.routes[dest]
	closed := s.closed
	s.mu.Unlock()
	if !approved || closed {
		socksReply(conn, 2)
		return ""
	}
	return dest
}

func socksReply(conn net.Conn, status byte) bool {
	conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
	defer conn.SetWriteDeadline(time.Time{})
	_, err := conn.Write([]byte{5, status, 0, 1, 0, 0, 0, 0, 0, 0})
	return err == nil
}
