package main

import (
	"bytes"
	"encoding/hex"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestSealOpen(t *testing.T) {
	a, _ := newAEAD(make([]byte, 32))
	pkt := seal(a, dirClient, typeData, 7, 1, []byte("hello"))
	_, counter, plain, err := open(a, dirClient, pkt)
	if err != nil || counter != 1 || string(plain) != "hello" {
		t.Fatal(counter, plain, err)
	}
	if _, _, _, err := open(a, dirServer, pkt); err == nil {
		t.Fatal("wrong direction accepted")
	}
	// Shared with the Android unit test.
	const vector = "0100000000000000070000000000000001"
	if got := hex.EncodeToString(pkt); !strings.HasPrefix(got, vector) {
		t.Fatal(got)
	}
	t.Log("vector", hex.EncodeToString(pkt))
}

func TestReplayAndReorder(t *testing.T) {
	var w window
	if !w.accept(0) || w.accept(0) || !w.accept(5000) || w.accept(1) {
		t.Fatal("replay window")
	}
	var got []byte
	r := reorder{deliver: func(p []byte) { got = append(got, p[0]) }}
	now := time.Now()
	r.push(1, []byte{1}, now)
	r.push(0, []byte{0}, now)
	r.push(3, []byte{3}, now)
	r.drain(now.Add(time.Second))
	r.drain(now.Add(2 * time.Second))
	if !bytes.Equal(got, []byte{0, 1, 3}) {
		t.Fatal(got)
	}
}

func TestScheduler(t *testing.T) {
	now := time.Now()
	a := &pathState{id: 1, rtt: 20, weight: 3, active: true, lastSeen: now}
	b := &pathState{id: 2, rtt: 80, weight: 1, active: true, lastSeen: now}
	list := []*pathState{b, a}
	count := map[byte]int{}
	for range 400 {
		count[choose(list, modeSpeed, 1200, now)[0].id]++
	}
	if count[1] != 300 || count[2] != 100 {
		t.Fatal(count)
	}
	if len(choose(list, modeStability, 1200, now)) != 2 || choose(list, modeGaming, 100, now)[0] != a {
		t.Fatal("modes")
	}
	a.lastSeen = now.Add(-time.Minute)
	if choose(list, modeGaming, 100, now)[0] != b {
		t.Fatal("failover")
	}
}

func TestAccountsAndSubscriptions(t *testing.T) {
	store, _ := openStore(filepath.Join(t.TempDir(), "d.json"))
	if _, err := store.create("boss", "boss-password", "admin"); err != nil {
		t.Fatal(err)
	}
	conn, _ := net.ListenUDP("udp", &net.UDPAddr{})
	defer conn.Close()
	h := newAPI(store, newTunnel(conn, &bytes.Buffer{}, store)).handler()
	call := func(method, path, token, body string) (int, map[string]any) {
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		r.Header.Set("Authorization", "Bearer "+token)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		out := map[string]any{}
		_ = json.Unmarshal(w.Body.Bytes(), &out)
		return w.Code, out
	}
	_, reg := call("POST", "/api/register", "", `{"username":"Sara","password":"sara-password"}`)
	user := reg["token"].(string)
	if code, _ := call("POST", "/api/session", user, "{}"); code != http.StatusPaymentRequired {
		t.Fatal("unsubscribed user got a tunnel", code)
	}
	if code, _ := call("GET", "/api/admin/overview", user, ""); code != 403 {
		t.Fatal("user reached admin", code)
	}
	if code, _ := call("POST", "/api/login", "", `{"username":"boss","password":"wrong-password"}`); code != 401 {
		t.Fatal(code)
	}
	_, l := call("POST", "/api/login", "", `{"username":"boss","password":"boss-password"}`)
	boss := l["token"].(string)
	if code, out := call("POST", "/api/admin/user", boss, `{"username":"sara","plan":"pro","days":30}`); code != 200 {
		t.Fatal(out)
	}
	if code, out := call("POST", "/api/session", user, "{}"); code != 200 || out["ip"] != "10.66.0.2" {
		t.Fatal(code, out)
	}
	call("POST", "/api/admin/user", boss, `{"username":"sara","disabled":true}`)
	if code, _ := call("POST", "/api/session", user, "{}"); code != 401 {
		t.Fatal("disabled user still works", code)
	}
}
