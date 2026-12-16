// Package engine provides SSH local forwarding for the iOS browser.
package engine

import (
	"errors"
	"fmt"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"time"

	"golang.org/x/crypto/ssh"
)

type Config struct {
	Host     string `json:"host"`
	Port     int    `json:"port"`
	Username string `json:"username"`
	Sites    []Site `json:"sites"`
	Pin      string `json:"pin"`
}

type Site struct {
	Host      string `json:"host"`
	Port      int    `json:"port"`
	LocalPort int    `json:"localPort"`
}

// TrustRequired ends the first handshake before user authentication. Call
// Connect again with the verified fingerprint only after user confirmation.
type TrustRequired struct {
	Fingerprint string
}

func (*TrustRequired) Error() string { return "请先核对 SSH 主机指纹" }

var (
	errHostKey = errors.New("SSH 主机指纹已更改，已停止连接。请向管理员核实主机密钥")
	errKey     = errors.New("无法读取 SSH 私钥，请检查文件格式和私钥口令")
	errSecret  = errors.New("请输入 SSH 密码或选择私钥")
)

const connectTimeout = 15 * time.Second

// No DNS lookup here: intranet names must be resolved at the SSH server.
func endpoint(host string, port int) string {
	if port < 1 || port > 65535 || host == "" || len(host) > 254 {
		return ""
	}
	if strings.HasPrefix(host, "[") && strings.HasSuffix(host, "]") && strings.Contains(host, ":") {
		host = host[1 : len(host)-1]
	}
	if ip, err := netip.ParseAddr(host); err == nil && ip.Zone() == "" {
		host = ip.String()
	} else {
		name := strings.TrimSuffix(host, ".")
		if len(name) > 253 || strings.Trim(name, "0123456789.") == "" {
			return ""
		}
		for _, label := range strings.Split(name, ".") {
			if len(label) == 0 || len(label) > 63 || label[0] == '-' || label[len(label)-1] == '-' {
				return ""
			}
			for _, c := range label {
				if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-') {
					return ""
				}
			}
		}
		host = strings.ToLower(host)
	}
	return net.JoinHostPort(host, strconv.Itoa(port))
}

func (s Site) destination() (string, error) {
	dest := endpoint(s.Host, s.Port)
	if dest == "" {
		return "", errors.New("请检查站点主机和端口，主机名不含协议和路径")
	}
	if s.LocalPort != 0 && (s.LocalPort < 1024 || s.LocalPort > 65535) {
		return "", errors.New("本地端口请填 1024 至 65535，或填 0 自动分配")
	}
	return dest, nil
}

func handshake(addr, user, pin, secret string, key []byte) (*ssh.Client, error) {
	config := &ssh.ClientConfig{
		User: user,
		HostKeyCallback: func(_ string, _ net.Addr, k ssh.PublicKey) error {
			actual := ssh.FingerprintSHA256(k)
			if pin == "" {
				return &TrustRequired{Fingerprint: actual}
			}
			if pin != actual {
				return errHostKey
			}
			return nil
		},
	}
	// With no pin the client has no authentication methods at all. Otherwise
	// defer secret access and key parsing until after the host key check.
	if pin != "" {
		defer func() { secret, key = "", nil }()
		if len(key) == 0 {
			config.Auth = []ssh.AuthMethod{ssh.PasswordCallback(func() (string, error) {
				if secret == "" {
					return "", errSecret
				}
				return secret, nil
			})}
		} else {
			config.Auth = []ssh.AuthMethod{ssh.PublicKeysCallback(func() ([]ssh.Signer, error) {
				signer, err := ssh.ParsePrivateKey(key)
				var missing *ssh.PassphraseMissingError
				if errors.As(err, &missing) && secret != "" {
					passphrase := []byte(secret)
					signer, err = ssh.ParsePrivateKeyWithPassphrase(key, passphrase)
					clear(passphrase)
				}
				if err != nil {
					return nil, errKey
				}
				return []ssh.Signer{signer}, nil
			})}
		}
	}

	socket, err := net.DialTimeout("tcp", addr, connectTimeout)
	if err != nil {
		return nil, errors.New("无法连接 SSH 服务器，请检查网络、地址和端口")
	}
	socket.SetDeadline(time.Now().Add(connectTimeout))
	conn, channels, requests, err := ssh.NewClientConn(socket, addr, config)
	if err != nil {
		socket.Close()
		var trust *TrustRequired
		if errors.As(err, &trust) {
			return nil, trust
		}
		for _, reason := range []error{errHostKey, errKey, errSecret} {
			if errors.Is(err, reason) {
				return nil, reason
			}
		}
		var timeout net.Error
		if errors.As(err, &timeout) && timeout.Timeout() {
			return nil, errors.New("SSH 握手超时，请检查网络和服务器状态")
		}
		return nil, errors.New("SSH 握手或认证失败，请核对用户名、登录凭据及服务器支持的认证方式")
	}
	socket.SetDeadline(time.Time{})
	return ssh.NewClient(conn, channels, requests), nil
}

// Connect starts all requested listeners as a unit. The caller owns the key
// buffer and may clear it as soon as Connect returns.
func Connect(c Config, secret string, privateKey []byte) (*Session, error) {
	addr := endpoint(c.Host, c.Port)
	if addr == "" || strings.TrimSpace(c.Username) == "" || strings.ContainsAny(c.Username, "\r\n\x00") {
		return nil, errors.New("请检查 SSH 主机、端口和用户名")
	}
	targets := make([]string, len(c.Sites))
	for i, site := range c.Sites {
		target, err := site.destination()
		if err != nil {
			return nil, fmt.Errorf("站点 %d：%w", i+1, err)
		}
		targets[i] = target
	}
	client, err := handshake(addr, c.Username, c.Pin, secret, privateKey)
	if err != nil {
		return nil, err
	}
	s := newSession(client)
	if err := s.start(c.Sites, targets); err != nil {
		s.Close()
		return nil, err
	}
	return s, nil
}
