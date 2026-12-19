package main

import (
	"bufio"
	"bytes"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strconv"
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
	h := newAPI(store, newTunnel(conn, &bytes.Buffer{}, store), newMonitor(&logRing{})).handler()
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
	if code, out := call("POST", "/api/admin/user", boss, `{"username":"sara","quotaMB":250}`); code != 200 {
		t.Fatal(code, out)
	}
	if _, me := call("GET", "/api/me", user, ""); me["quota"].(float64) != float64(250<<20) {
		t.Fatal("quota not 250 MB:", me["quota"])
	}
	if code, _ := call("POST", "/api/admin/user", boss, `{"username":"sara","quotaMB":50}`); code != 400 {
		t.Fatal("quota below 100 MB was accepted", code)
	}
	if code, _ := call("POST", "/api/admin/user", boss, `{"username":"sara","quotaMB":0}`); code != 200 {
		t.Fatal(code)
	}
	if _, me := call("GET", "/api/me", user, ""); me["quota"].(float64) != 0 {
		t.Fatal("quota not unlimited:", me["quota"])
	}
	call("POST", "/api/admin/user", boss, `{"username":"sara","disabled":true}`)
	if code, _ := call("POST", "/api/session", user, "{}"); code != 401 {
		t.Fatal("disabled user still works", code)
	}
}

func TestMonitorParsing(t *testing.T) {
	idle, total := cpuTimes("cpu  100 0 50 800 50 0 0 0 0 0\ncpu0 1 2 3")
	if idle != 850 || total != 1000 {
		t.Fatal(idle, total)
	}
	rx, tx, tr, tt2 := netTotals(`Inter-|   Receive
 face |bytes packets errs drop fifo frame compressed multicast|bytes packets
    lo: 999 1 0 0 0 0 0 0 999 1 0 0 0 0 0 0
  eth0: 1000 2 0 0 0 0 0 0 500 1 0 0 0 0 0 0
   nf0: 70 1 0 0 0 0 0 0 80 1 0 0 0 0 0 0
`)
	if rx != 1000 || tx != 500 || tr != 70 || tt2 != 80 {
		t.Fatal(rx, tx, tr, tt2)
	}
	total2, avail := memInfo("MemTotal:  2048 kB\nMemAvailable:  1024 kB\n")
	if total2 != 2048<<10 || avail != 1024<<10 {
		t.Fatal(total2, avail)
	}
	ring := &logRing{}
	for i := 0; i < 400; i++ {
		_, _ = ring.Write([]byte("line\n"))
	}
	if len(strings.Split(ring.text(80), "\n")) != 80 {
		t.Fatal("log ring")
	}
}

func TestAdminMonitorEndpoints(t *testing.T) {
	store, _ := openStore(filepath.Join(t.TempDir(), "d.json"))
	_, _ = store.create("boss", "boss-password", "admin")
	_, _ = store.create("sara", "sara-password", "user")
	conn, _ := net.ListenUDP("udp", &net.UDPAddr{})
	defer conn.Close()
	mon := newMonitor(&logRing{})
	mon.sample(0)
	h := newAPI(store, newTunnel(conn, &bytes.Buffer{}, store), mon).handler()
	call := func(method, path, token, body string) (int, map[string]any) {
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		r.Header.Set("Authorization", "Bearer "+token)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		out := map[string]any{}
		_ = json.Unmarshal(w.Body.Bytes(), &out)
		return w.Code, out
	}
	_, l := call("POST", "/api/login", "", `{"username":"boss","password":"boss-password"}`)
	_, s := call("POST", "/api/login", "", `{"username":"sara","password":"sara-password"}`)
	boss, sara := l["token"].(string), s["token"].(string)
	for _, p := range []string{"/api/admin/status", "/api/admin/logs", "/api/admin/overview"} {
		if code, _ := call("GET", p, sara, ""); code != 403 {
			t.Fatal("user reached", p, code)
		}
		if code, _ := call("GET", p, "", ""); code != 403 {
			t.Fatal("anonymous reached", p, code)
		}
	}
	if code, _ := call("POST", "/api/admin/restart", sara, "{}"); code != 403 {
		t.Fatal("user can restart", code)
	}
	code, st := call("GET", "/api/admin/status", boss, "")
	if code != 200 || st["version"] != version || st["history"] == nil || st["users"].(float64) != 2 {
		t.Fatal(code, st)
	}
	if code, _ := call("POST", "/api/admin/kick", boss, `{"username":"sara"}`); code != 200 {
		t.Fatal(code)
	}
}

func TestTCPTransport(t *testing.T) {
	store, _ := openStore(filepath.Join(t.TempDir(), "d.json"))
	_, _ = store.create("boss", "boss-password", "admin")
	conn, _ := net.ListenUDP("udp", &net.UDPAddr{})
	defer conn.Close()
	srv := httptest.NewServer(newAPI(store, newTunnel(conn, &bytes.Buffer{}, store), newMonitor(&logRing{})).handler())
	defer srv.Close()
	call := func(path, token, body string) map[string]any {
		r, _ := http.NewRequest("POST", srv.URL+path, strings.NewReader(body))
		r.Header.Set("Authorization", "Bearer "+token)
		resp, err := http.DefaultClient.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		out := map[string]any{}
		_ = json.NewDecoder(resp.Body).Decode(&out)
		return out
	}
	boss := call("/api/login", "", `{"username":"boss","password":"boss-password"}`)["token"].(string)
	call("/api/admin/user", boss, `{"username":"sara","password":"sara-password","plan":"pro","days":30}`)
	sara := call("/api/login", "", `{"username":"sara","password":"sara-password"}`)["token"].(string)
	info := call("/api/session", sara, "{}")
	key, _ := base64.StdEncoding.DecodeString(info["key"].(string))
	id, _ := strconv.ParseUint(info["session"].(string), 16, 64)
	aead, _ := newAEAD(key)

	dial := func() net.Conn {
		c, err := net.Dial("tcp", srv.Listener.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		_ = c.SetDeadline(time.Now().Add(5 * time.Second))
		_, _ = c.Write([]byte("POST /tunnel HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\n\r\n"))
		return c
	}
	c := dial()
	defer c.Close()
	br := bufio.NewReader(c)
	if line, _ := br.ReadString('\n'); !strings.HasPrefix(line, "HTTP/1.1 200") {
		t.Fatal("handshake:", line)
	}
	for {
		if line, _ := br.ReadString('\n'); line == "\r\n" || line == "" {
			break
		}
	}
	ping := make([]byte, 21)
	ping[0] = 1 // path id
	binary.BigEndian.PutUint64(ping[5:], 12345)
	pkt := seal(aead, dirClient, typePing, id, 1, ping)
	frame := append([]byte{byte(len(pkt) >> 8), byte(len(pkt))}, pkt...)
	if _, err := c.Write(frame); err != nil {
		t.Fatal(err)
	}
	var head [2]byte
	if _, err := io.ReadFull(br, head[:]); err != nil {
		t.Fatal("no pong over TCP:", err)
	}
	reply := make([]byte, int(binary.BigEndian.Uint16(head[:])))
	if _, err := io.ReadFull(br, reply); err != nil {
		t.Fatal(err)
	}
	typ, _, plain, err := open(aead, dirServer, reply)
	if err != nil || typ != typePong || plain[0] != 1 || binary.BigEndian.Uint64(plain[1:]) != 12345 {
		t.Fatal(typ, plain, err)
	}

	// A connection whose first frame is not from a live session is closed.
	bad := dial()
	defer bad.Close()
	junk := make([]byte, 40)
	_, _ = bad.Write(append([]byte{0, 40}, junk...))
	_ = bad.SetReadDeadline(time.Now().Add(3 * time.Second))
	rd := bufio.NewReader(bad)
	for {
		if _, err := rd.ReadByte(); err != nil {
			if ne, ok := err.(net.Error); ok && ne.Timeout() {
				t.Fatal("unauthenticated TCP connection was kept open")
			}
			break
		}
	}
}
