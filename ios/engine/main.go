package main

import "C"
import (
	"encoding/json"
	"errors"
	"sync"

	"lanternssh/engine"
)

type request struct {
	Op      string
	Profile engine.Config
	Pin     string
	Login   struct {
		Secret string
		Key    []byte
	}
	Site engine.Site
}

type response struct {
	Error       string `json:"error,omitempty"`
	Diagnostic  string `json:"diagnostic,omitempty"`
	Fingerprint string `json:"fingerprint,omitempty"`
	ProxyPort   int    `json:"proxyPort,omitempty"`
	Ports       []int  `json:"ports,omitempty"`
	Alive       bool   `json:"alive"`
}

var (
	lock    sync.Mutex
	current *engine.Session
)

func dispatch(r *request) response {
	lock.Lock()
	defer lock.Unlock()
	switch r.Op {
	case "connect":
		if current != nil {
			current.Close()
			current = nil
		}
		r.Profile.Pin = r.Pin
		s, err := engine.Connect(r.Profile, r.Login.Secret, r.Login.Key)
		if err != nil {
			var trust *engine.TrustRequired
			if errors.As(err, &trust) {
				return response{Fingerprint: trust.Fingerprint}
			}
			return response{Error: err.Error()}
		}
		current = s
	case "close":
		if current != nil {
			current.Close()
			current = nil
		}
	case "add":
		if current == nil {
			return response{Error: "SSH 已断开，请重新连接"}
		}
		if _, err := current.Add(r.Site); err != nil {
			return response{Error: err.Error()}
		}
	case "diagnose":
		if current == nil || !current.Alive() {
			return response{Diagnostic: "SSH 已断开"}
		}
		return response{Diagnostic: current.Diagnostic(r.Site), Alive: true}
	case "status":
	default:
		return response{Error: "无法识别的隧道请求"}
	}
	if current == nil {
		return response{}
	}
	return response{ProxyPort: current.ProxyPort(), Ports: current.LocalPorts(), Alive: current.Alive()}
}

//export LanternCall
func LanternCall(input *C.char) *C.char {
	var req request
	var result response
	if input == nil || json.Unmarshal([]byte(C.GoString(input)), &req) != nil {
		result.Error = "无法读取隧道配置"
	} else {
		result = dispatch(&req)
	}
	clear(req.Login.Key)
	data, _ := json.Marshal(result)
	return C.CString(string(data))
}

func main() {}
