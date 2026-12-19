package main

import (
	"encoding/base64"
	"encoding/json"
	"log"
	"net"
	"net/http"
	"os"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

type login struct {
	user    string
	expires time.Time
}

type API struct {
	store  *Store
	tunnel *Tunnel
	mon    *Monitor

	mu     sync.Mutex
	tokens map[string]login
	hits   map[string][]time.Time
}

func newAPI(s *Store, t *Tunnel, m *Monitor) *API {
	return &API{store: s, tunnel: t, mon: m, tokens: map[string]login{}, hits: map[string][]time.Time{}}
}

func (a *API) limited(key string, max int, per time.Duration) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	now := time.Now()
	var keep []time.Time
	for _, t := range a.hits[key] {
		if now.Sub(t) < per {
			keep = append(keep, t)
		}
	}
	if len(keep) >= max {
		a.hits[key] = keep
		return true
	}
	a.hits[key] = append(keep, now)
	return false
}

func reply(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, code int, msg string) {
	reply(w, code, map[string]string{"error": msg})
}

func view(u User) map[string]any {
	return map[string]any{
		"username": u.Username, "role": u.Role, "plan": u.Plan, "expires": u.Expires,
		"quota": u.Quota, "used": u.Used, "disabled": u.Disabled, "active": u.active(time.Now()),
	}
}

type request struct {
	Username string  `json:"username"`
	Password string  `json:"password"`
	Plan     string  `json:"plan"`
	Days     int     `json:"days"`
	QuotaGB  *int    `json:"quotaGB"`
	QuotaMB  *int    `json:"quotaMB"` // 0 = unlimited, otherwise at least 100
	Disabled *bool   `json:"disabled"`
	Delete   bool    `json:"delete"`
	Name     string  `json:"name"`
	Price    string  `json:"price"`
	Payment  *string `json:"payment"`
}

func (a *API) user(r *http.Request) (User, bool) {
	token := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
	a.mu.Lock()
	l, ok := a.tokens[token]
	a.mu.Unlock()
	if !ok || time.Now().After(l.expires) {
		return User{}, false
	}
	u, ok := a.store.get(l.user)
	return u, ok && !u.Disabled
}

func (a *API) revoke(name string) {
	a.mu.Lock()
	for t, l := range a.tokens {
		if l.user == name {
			delete(a.tokens, t)
		}
	}
	a.mu.Unlock()
}

func (a *API) issue(w http.ResponseWriter, name string) {
	token := randomToken()
	a.mu.Lock()
	a.tokens[token] = login{name, time.Now().Add(30 * 24 * time.Hour)}
	a.mu.Unlock()
	u, _ := a.store.get(name)
	reply(w, 200, map[string]any{"token": token, "user": view(u)})
}

func (a *API) handler() http.Handler {
	mux := http.NewServeMux()
	post := func(path string, f func(http.ResponseWriter, *http.Request, request)) {
		mux.HandleFunc("POST "+path, func(w http.ResponseWriter, r *http.Request) {
			var body request
			if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(&body); err != nil {
				fail(w, 400, "bad request")
				return
			}
			f(w, r, body)
		})
	}
	// TCP transport for networks that block UDP: after this request the connection
	// carries length-prefixed tunnel packets (see tcpLink). No token is needed;
	// every packet is authenticated with the session key from /api/session.
	mux.HandleFunc("POST /tunnel", func(w http.ResponseWriter, r *http.Request) {
		hj, ok := w.(http.Hijacker)
		if !ok {
			fail(w, 500, "streaming is not supported on this connection")
			return
		}
		conn, rw, err := hj.Hijack()
		if err != nil {
			return
		}
		_ = conn.SetDeadline(time.Time{})
		_, _ = rw.WriteString("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
		if rw.Flush() != nil {
			_ = conn.Close()
			return
		}
		a.tunnel.serveStream(conn, rw.Reader)
	})

	ip := func(r *http.Request) string {
		h, _, _ := net.SplitHostPort(r.RemoteAddr)
		return h
	}

	post("/api/register", func(w http.ResponseWriter, r *http.Request, b request) {
		if a.limited("reg "+ip(r), 5, time.Hour) {
			fail(w, 429, "too many attempts, try later")
			return
		}
		name := strings.ToLower(strings.TrimSpace(b.Username))
		if _, err := a.store.create(name, b.Password, "user"); err != nil {
			fail(w, 400, err.Error())
			return
		}
		a.issue(w, name)
	})

	post("/api/login", func(w http.ResponseWriter, r *http.Request, b request) {
		name := strings.ToLower(strings.TrimSpace(b.Username))
		if a.limited("ip "+ip(r), 20, time.Minute) || a.limited("user "+name, 10, time.Minute) {
			fail(w, 429, "too many attempts, try later")
			return
		}
		if !a.store.authenticate(name, b.Password) {
			fail(w, 401, "wrong username or password")
			return
		}
		if u, _ := a.store.get(name); u.Disabled {
			fail(w, 403, "account is disabled")
			return
		}
		a.issue(w, name)
	})

	mux.HandleFunc("GET /api/plans", func(w http.ResponseWriter, r *http.Request) {
		a.store.mu.Lock()
		defer a.store.mu.Unlock()
		reply(w, 200, map[string]any{"plans": a.store.db.Plans, "payment": a.store.db.Payment})
	})

	mux.HandleFunc("GET /api/me", func(w http.ResponseWriter, r *http.Request) {
		u, ok := a.user(r)
		if !ok {
			fail(w, 401, "please sign in")
			return
		}
		reply(w, 200, view(u))
	})

	post("/api/session", func(w http.ResponseWriter, r *http.Request, _ request) {
		u, ok := a.user(r)
		if !ok {
			fail(w, 401, "please sign in")
			return
		}
		if !u.active(time.Now()) {
			fail(w, 402, "no active subscription")
			return
		}
		s, err := a.tunnel.newSession(u.Username)
		if err != nil {
			fail(w, 503, err.Error())
			return
		}
		reply(w, 200, map[string]any{
			"session": strconv.FormatUint(s.id, 16), "key": base64.StdEncoding.EncodeToString(s.key),
			"ip": s.ip.String(), "port": a.tunnel.port, "dns": "1.1.1.1", "mtu": 1300,
		})
	})

	admin := func(w http.ResponseWriter, r *http.Request) bool {
		u, ok := a.user(r)
		if !ok || u.Role != "admin" {
			fail(w, 403, "administrator only")
			return false
		}
		return true
	}

	mux.HandleFunc("GET /api/admin/overview", func(w http.ResponseWriter, r *http.Request) {
		if !admin(w, r) {
			return
		}
		sessions := a.tunnel.stats()
		online := map[string]bool{}
		for _, s := range sessions {
			online[s["username"].(string)] = true
		}
		a.store.mu.Lock()
		users := []map[string]any{}
		for _, u := range a.store.db.Users {
			v := view(*u)
			v["online"] = online[u.Username]
			users = append(users, v)
		}
		a.store.mu.Unlock()
		sort.Slice(users, func(i, j int) bool { return users[i]["username"].(string) < users[j]["username"].(string) })
		reply(w, 200, map[string]any{"users": users, "sessions": sessions})
	})

	mux.HandleFunc("GET /api/admin/status", func(w http.ResponseWriter, r *http.Request) {
		if !admin(w, r) {
			return
		}
		a.store.mu.Lock()
		n := len(a.store.db.Users)
		a.store.mu.Unlock()
		reply(w, 200, a.mon.status(a.tunnel, n))
	})

	mux.HandleFunc("GET /api/admin/logs", func(w http.ResponseWriter, r *http.Request) {
		if !admin(w, r) {
			return
		}
		reply(w, 200, map[string]string{"text": a.mon.logs.text(80)})
	})

	// Disconnects a user's live session. The user can reconnect unless blocked.
	post("/api/admin/kick", func(w http.ResponseWriter, r *http.Request, b request) {
		if !admin(w, r) {
			return
		}
		a.tunnel.drop(strings.ToLower(strings.TrimSpace(b.Username)))
		reply(w, 200, map[string]bool{"ok": true})
	})

	// Saves data and exits; systemd (Restart=always) starts the server again.
	post("/api/admin/restart", func(w http.ResponseWriter, r *http.Request, _ request) {
		if !admin(w, r) {
			return
		}
		a.store.mu.Lock()
		err := a.store.save()
		a.store.mu.Unlock()
		if err != nil {
			fail(w, 500, "could not save")
			return
		}
		reply(w, 200, map[string]bool{"ok": true})
		log.Println("restart requested by an administrator")
		go func() {
			time.Sleep(500 * time.Millisecond)
			os.Exit(0)
		}()
	})

	// Creates a user, or changes an existing one. Days are added to the remaining time.
	post("/api/admin/user", func(w http.ResponseWriter, r *http.Request, b request) {
		if !admin(w, r) {
			return
		}
		name := strings.ToLower(strings.TrimSpace(b.Username))
		if _, ok := a.store.get(name); !ok {
			if _, err := a.store.create(name, b.Password, "user"); err != nil {
				fail(w, 400, err.Error())
				return
			}
			b.Password = ""
		}
		kick := false
		defer func() { // runs after the store lock is released
			if kick {
				a.tunnel.drop(name)
			}
		}()
		a.store.mu.Lock()
		defer a.store.mu.Unlock()
		u := a.store.db.Users[name]
		if u == nil || u.Role == "admin" {
			fail(w, 400, "administrator accounts are changed on the server")
			return
		}
		if b.QuotaMB != nil && *b.QuotaMB != 0 && (*b.QuotaMB < 100 || *b.QuotaMB > 10_000_000) {
			fail(w, 400, "data in MB must be 0 (unlimited) or between 100 and 10000000")
			return
		}
		if b.Delete {
			delete(a.store.db.Users, name)
			a.revoke(name)
			kick = true
		} else {
			if b.Password != "" {
				if err := u.setPassword(b.Password); err != nil {
					fail(w, 400, err.Error())
					return
				}
				a.revoke(name)
			}
			for _, p := range a.store.db.Plans {
				if p.ID == b.Plan {
					u.Plan, u.Quota, u.Used = p.ID, int64(p.QuotaGB)<<30, 0
				}
			}
			if b.Days > 0 && b.Days <= 3650 {
				u.Expires = max(u.Expires, time.Now().Unix()) + int64(b.Days)*86400
			}
			if b.QuotaGB != nil && *b.QuotaGB >= 0 {
				u.Quota = int64(*b.QuotaGB) << 30
			}
			if b.QuotaMB != nil && *b.QuotaMB >= 0 {
				u.Quota = int64(*b.QuotaMB) << 20
			}
			if b.Disabled != nil {
				u.Disabled = *b.Disabled
				kick = u.Disabled
			}
		}
		if err := a.store.save(); err != nil {
			fail(w, 500, "could not save")
			return
		}
		reply(w, 200, map[string]bool{"ok": true})
	})

	// Sets the price of a plan and the payment instructions.
	post("/api/admin/shop", func(w http.ResponseWriter, r *http.Request, b request) {
		if !admin(w, r) {
			return
		}
		a.store.mu.Lock()
		defer a.store.mu.Unlock()
		for i := range a.store.db.Plans {
			if a.store.db.Plans[i].ID == b.Plan {
				a.store.db.Plans[i].Price = b.Price
			}
		}
		if b.Payment != nil {
			a.store.db.Payment = *b.Payment
		}
		if err := a.store.save(); err != nil {
			fail(w, 500, "could not save")
			return
		}
		reply(w, 200, map[string]bool{"ok": true})
	})
	return mux
}
