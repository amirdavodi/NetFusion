package main

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"os"
	"regexp"
	"sync"
	"time"
)

type Plan struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Price   string `json:"price"` // free text, e.g. "150,000 Toman"
	Days    int    `json:"days"`
	QuotaGB int    `json:"quotaGB"` // 0 = unlimited
}

type User struct {
	Username string `json:"username"`
	Role     string `json:"role"` // "admin" or "user"
	Salt     []byte `json:"salt"`
	Hash     []byte `json:"hash"`
	Plan     string `json:"plan"`
	Expires  int64  `json:"expires"` // unix seconds
	Quota    int64  `json:"quota"`   // bytes, 0 = unlimited
	Used     int64  `json:"used"`
	Disabled bool   `json:"disabled"`
	Created  int64  `json:"created"`
}

func (u *User) active(now time.Time) bool {
	if u.Disabled {
		return false
	}
	if u.Role == "admin" {
		return true
	}
	return u.Expires > now.Unix() && (u.Quota == 0 || u.Used < u.Quota)
}

type database struct {
	Users   map[string]*User `json:"users"`
	Plans   []Plan           `json:"plans"`
	Payment string           `json:"payment"` // how a customer pays; shown in the app
}

type Store struct {
	mu   sync.Mutex
	path string
	db   database
}

var nameRule = regexp.MustCompile(`^[a-z0-9_.-]{3,32}$`)

func openStore(path string) (*Store, error) {
	s := &Store{path: path, db: database{
		Users: map[string]*User{},
		Plans: []Plan{
			{ID: "pro", Name: "Pro", Days: 30, QuotaGB: 100},
			{ID: "gaming", Name: "Gaming", Days: 30, QuotaGB: 50},
			{ID: "unlimited", Name: "Unlimited", Days: 30},
		},
	}}
	raw, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	return s, json.Unmarshal(raw, &s.db)
}

// save must be called with mu held.
func (s *Store) save() error {
	raw, err := json.MarshalIndent(s.db, "", " ")
	if err != nil {
		return err
	}
	if err := os.WriteFile(s.path+".tmp", raw, 0o600); err != nil {
		return err
	}
	return os.Rename(s.path+".tmp", s.path)
}

// pbkdf2 is PBKDF2-HMAC-SHA256 with a single 32 byte block.
func pbkdf2(password string, salt []byte) []byte {
	mac := hmac.New(sha256.New, []byte(password))
	mac.Write(salt)
	mac.Write(binary.BigEndian.AppendUint32(nil, 1))
	u := mac.Sum(nil)
	out := append([]byte(nil), u...)
	for i := 1; i < 210_000; i++ {
		mac.Reset()
		mac.Write(u)
		u = mac.Sum(u[:0])
		subtle.XORBytes(out, out, u)
	}
	return out
}

func randomBytes(n int) []byte {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return b
}

func randomToken() string { return base64.RawURLEncoding.EncodeToString(randomBytes(32)) }

func (u *User) setPassword(p string) error {
	if len(p) < 8 || len(p) > 128 {
		return errors.New("password must be at least 8 characters")
	}
	u.Salt = randomBytes(16)
	u.Hash = pbkdf2(p, u.Salt)
	return nil
}

func (s *Store) create(name, password, role string) (*User, error) {
	if !nameRule.MatchString(name) {
		return nil, errors.New("username: 3-32 characters a-z 0-9 _ . -")
	}
	u := &User{Username: name, Role: role, Created: time.Now().Unix()}
	if err := u.setPassword(password); err != nil {
		return nil, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db.Users[name] != nil {
		return nil, errors.New("username already exists")
	}
	if len(s.db.Users) >= 10000 {
		return nil, errors.New("user limit reached")
	}
	s.db.Users[name] = u
	return u, s.save()
}

func (s *Store) authenticate(name, password string) bool {
	s.mu.Lock()
	u := s.db.Users[name]
	var salt, hash []byte
	if u != nil {
		salt, hash = u.Salt, u.Hash
	}
	s.mu.Unlock()
	if u == nil {
		pbkdf2(password, []byte("equal-timing"))
		return false
	}
	return subtle.ConstantTimeCompare(pbkdf2(password, salt), hash) == 1
}

// get returns a copy of the user.
func (s *Store) get(name string) (User, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	u := s.db.Users[name]
	if u == nil {
		return User{}, false
	}
	return *u, true
}
