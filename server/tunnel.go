package main

import (
	"bufio"
	"crypto/cipher"
	"encoding/binary"
	"errors"
	"io"
	"log"
	"net"
	"net/netip"
	"sort"
	"sync"
	"time"
)

// tcpLink carries tunnel packets over one TCP stream instead of UDP datagrams.
// Frames are a 2-byte big-endian length followed by the same sealed packet UDP uses.
type tcpLink struct {
	conn net.Conn
	out  chan []byte
	dead chan struct{}
}

type session struct {
	tcp   map[byte]*tcpLink
	id    uint64
	user  string
	key   []byte
	aead  cipher.AEAD
	ip    netip.Addr
	mode  byte
	paths map[byte]*pathState
	addrs map[byte]netip.AddrPort
	recv  map[byte]uint64
	in    window // datagram counters
	data  window // data sequence numbers
	order reorder
	out   uint64
	seq   uint32
	last  time.Time
	since time.Time
	bytes int64 // not yet charged to the user
}

type Tunnel struct {
	rx, unknown, badAuth, pings uint64
	mu                          sync.Mutex
	conn                        *net.UDPConn
	tun                         io.ReadWriter
	port                        int
	store                       *Store
	byID                        map[uint64]*session
	byIP                        map[netip.Addr]*session
}

func newTunnel(conn *net.UDPConn, tun io.ReadWriter, store *Store) *Tunnel {
	return &Tunnel{
		conn: conn, tun: tun, store: store, port: conn.LocalAddr().(*net.UDPAddr).Port,
		byID: map[uint64]*session{}, byIP: map[netip.Addr]*session{},
	}
}

// newSession allows one live session per account.
func (t *Tunnel) newSession(user string) (*session, error) {
	t.drop(user)
	t.mu.Lock()
	defer t.mu.Unlock()
	var ip netip.Addr
	for i := 2; i < 65000; i++ {
		a := netip.AddrFrom4([4]byte{10, 66, byte(i >> 8), byte(i)})
		if t.byIP[a] == nil {
			ip = a
			break
		}
	}
	if !ip.IsValid() {
		return nil, errors.New("server is full")
	}
	s := &session{
		id: binary.BigEndian.Uint64(randomBytes(8)), user: user, key: randomBytes(32), ip: ip,
		paths: map[byte]*pathState{}, addrs: map[byte]netip.AddrPort{}, recv: map[byte]uint64{}, last: time.Now(), since: time.Now(),
		tcp: map[byte]*tcpLink{},
	}
	aead, err := newAEAD(s.key)
	if err != nil {
		return nil, err
	}
	s.aead = aead
	s.order.deliver = func(p []byte) { _, _ = t.tun.Write(p) }
	t.byID[s.id], t.byIP[ip] = s, s
	return s, nil
}

func (t *Tunnel) remove(s *session) {
	t.charge(s)
	delete(t.byID, s.id)
	delete(t.byIP, s.ip)
}

func (t *Tunnel) drop(user string) {
	// Must not be called while holding the store lock.
	t.mu.Lock()
	defer t.mu.Unlock()
	for _, s := range t.byID {
		if s.user == user {
			delete(t.byID, s.id)
			delete(t.byIP, s.ip)
		}
	}
}

func (t *Tunnel) charge(s *session) {
	n, user := s.bytes, s.user
	s.bytes = 0
	go func() {
		t.store.mu.Lock()
		defer t.store.mu.Unlock()
		if u := t.store.db.Users[user]; u != nil {
			u.Used += n
		}
	}()
}

func (t *Tunnel) send(s *session, p *pathState, typ byte, plain []byte) {
	s.out++
	pkt := seal(s.aead, dirServer, typ, s.id, s.out, plain)
	p.sent += uint64(len(pkt))
	if l := s.tcp[p.id]; l != nil {
		select {
		case l.out <- pkt:
		default: // the stream is congested: drop, as a congested network would
		}
		return
	}
	_, _ = t.conn.WriteToUDPAddrPort(pkt, s.addrs[p.id])
}

// receive handles one packet from a client, from UDP (link == nil) or from a TCP stream.
// It reports whether the packet belonged to a live session and authenticated.
func (t *Tunnel) receive(pkt []byte, from netip.AddrPort, link *tcpLink) bool {
	if len(pkt) < headerLen {
		return false
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	t.rx++
	s := t.byID[binary.BigEndian.Uint64(pkt[1:])]
	if s == nil {
		t.unknown++
		return false
	}
	typ, counter, plain, err := open(s.aead, dirClient, pkt)
	if err != nil || !s.in.accept(counter) || len(plain) < 1 {
		t.badAuth++
		return false
	}
	now := time.Now()
	s.last = now
	id := plain[0]
	p := s.paths[id]
	if p == nil {
		if len(s.paths) >= 8 {
			return true
		}
		p = &pathState{id: id, weight: 1, active: true}
		s.paths[id] = p
	}
	p.lastSeen = now
	if link == nil {
		s.addrs[id] = from
		delete(s.tcp, id)
	} else {
		s.tcp[id] = link
	}
	s.recv[id] += uint64(len(pkt))

	switch typ {
	case typePing:
		t.pings++
		if len(plain) < 21 {
			return true
		}
		s.mode = plain[1]
		p.active = plain[2] == 1
		p.adapt(float64(binary.BigEndian.Uint16(plain[3:])), binary.BigEndian.Uint64(plain[13:]))
		pong := make([]byte, 17)
		pong[0] = id
		copy(pong[1:9], plain[5:13])
		binary.BigEndian.PutUint64(pong[9:], s.recv[id])
		t.send(s, p, typePong, pong)
	case typeData:
		if len(plain) < 25 {
			return true
		}
		seq := binary.BigEndian.Uint32(plain[1:])
		ip := plain[5:]
		// IPv4 only, from the assigned address, never to another client.
		if ip[0]>>4 != 4 || netip.AddrFrom4([4]byte(ip[12:16])) != s.ip || (ip[16] == 10 && ip[17] == 66) {
			return true
		}
		if !s.data.accept(uint64(seq)) {
			return true
		}
		s.bytes += int64(len(ip))
		s.order.push(seq, ip, now)
	}
	return true
}

// forward sends a packet read from the TUN device to its client.
func (t *Tunnel) forward(ip []byte) {
	if len(ip) < 20 || ip[0]>>4 != 4 {
		return
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	s := t.byIP[netip.AddrFrom4([4]byte(ip[16:20]))]
	if s == nil {
		return
	}
	var list []*pathState
	for _, p := range s.paths {
		list = append(list, p)
	}
	chosen := choose(list, s.mode, len(ip), time.Now())
	if len(chosen) == 0 {
		return
	}
	plain := make([]byte, 5+len(ip))
	binary.BigEndian.PutUint32(plain[1:], s.seq)
	s.seq++
	copy(plain[5:], ip)
	for _, p := range chosen {
		plain[0] = p.id
		t.send(s, p, typeData, plain)
	}
	s.bytes += int64(len(ip))
}

func (t *Tunnel) stats() []map[string]any {
	t.mu.Lock()
	defer t.mu.Unlock()
	now := time.Now()
	modes := map[byte]string{modeSmart: "smart", modeGaming: "gaming", modeSpeed: "download", modeStability: "stability"}
	out := []map[string]any{}
	for _, s := range t.byID {
		paths := []map[string]any{}
		for id, p := range s.paths {
			paths = append(paths, map[string]any{
				"id": id, "rtt": p.rtt, "up": s.recv[id], "down": p.sent,
				"weight": p.weight, "alive": now.Sub(p.lastSeen) < 4*time.Second,
			})
		}
		sort.Slice(paths, func(i, j int) bool { return paths[i]["id"].(byte) < paths[j]["id"].(byte) })
		out = append(out, map[string]any{
			"username": s.user, "ip": s.ip.String(), "since": s.since.Unix(), "mode": modes[s.mode], "paths": paths,
		})
	}
	sort.Slice(out, func(i, j int) bool { return out[i]["username"].(string) < out[j]["username"].(string) })
	return out
}

func (t *Tunnel) sweep() {
	for i := 1; ; i++ {
		time.Sleep(20 * time.Millisecond)
		now := time.Now()
		t.mu.Lock()
		for _, s := range t.byID {
			s.order.drain(now)
		}
		if i%250 == 0 && t.rx > 0 {
			log.Printf("udp: received=%d unknown-session=%d bad-auth=%d pings=%d", t.rx, t.unknown, t.badAuth, t.pings)
		}
		if i%250 == 0 { // every 5 seconds: quota, expiry, idle sessions
			for _, s := range t.byID {
				u, ok := t.store.get(s.user)
				u.Used += s.bytes
				if !ok || !u.active(now) || now.Sub(s.last) > 3*time.Minute {
					t.remove(s)
				} else {
					t.charge(s)
				}
			}
		}
		t.mu.Unlock()
		if i%1500 == 0 {
			t.store.mu.Lock()
			if err := t.store.save(); err != nil {
				log.Println("save:", err)
			}
			t.store.mu.Unlock()
		}
	}
}

func (t *Tunnel) run() {
	go t.sweep()
	go func() {
		buf := make([]byte, 2048)
		for {
			n, err := t.tun.Read(buf)
			if err != nil {
				log.Fatal("tun: ", err)
			}
			t.forward(buf[:n])
		}
	}()
	buf := make([]byte, 2048)
	for {
		n, from, err := t.conn.ReadFromUDPAddrPort(buf)
		if err != nil {
			log.Fatal("udp: ", err)
		}
		t.receive(append([]byte(nil), buf[:n]...), from, nil)
	}
}

// serveStream runs one TCP tunnel connection until it closes. The first frame must
// authenticate within five seconds, so unauthenticated connections cannot pile up.
func (t *Tunnel) serveStream(conn net.Conn, in *bufio.Reader) {
	link := &tcpLink{conn: conn, out: make(chan []byte, 512), dead: make(chan struct{})}
	defer func() {
		close(link.dead)
		_ = conn.Close()
		t.mu.Lock()
		for _, s := range t.byID {
			for id, l := range s.tcp {
				if l == link {
					delete(s.tcp, id)
				}
			}
		}
		t.mu.Unlock()
	}()
	go func() {
		for {
			select {
			case p := <-link.out:
				frame := make([]byte, 2+len(p))
				binary.BigEndian.PutUint16(frame, uint16(len(p)))
				copy(frame[2:], p)
				_ = conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
				if _, err := conn.Write(frame); err != nil {
					_ = conn.Close()
					return
				}
			case <-link.dead:
				return
			}
		}
	}()
	var head [2]byte
	buf := make([]byte, 2048)
	for first := true; ; first = false {
		wait := 90 * time.Second
		if first {
			wait = 5 * time.Second
		}
		_ = conn.SetReadDeadline(time.Now().Add(wait))
		if _, err := io.ReadFull(in, head[:]); err != nil {
			return
		}
		n := int(binary.BigEndian.Uint16(head[:]))
		if n < headerLen || n > len(buf) {
			return
		}
		if _, err := io.ReadFull(in, buf[:n]); err != nil {
			return
		}
		ok := t.receive(append([]byte(nil), buf[:n]...), netip.AddrPort{}, link)
		if first {
			if !ok {
				return
			}
			log.Printf("tcp link authenticated from %s", conn.RemoteAddr())
		}
	}
}
