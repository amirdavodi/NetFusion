package main

import (
	"io"
	"os"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

const version = "0.4.3"

// Sample is one point of the history shown in the admin app. T is unix milliseconds.
type Sample struct {
	T     int64   `json:"t"`
	CPU   float64 `json:"cpu"`   // percent
	Rx    float64 `json:"rx"`    // bytes per second, all real network cards
	Tx    float64 `json:"tx"`    //
	Users int     `json:"users"` // online sessions
}

// logRing keeps the most recent log lines in memory.
type logRing struct {
	mu    sync.Mutex
	lines []string
	part  string
}

func (r *logRing) Write(p []byte) (int, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.part += string(p)
	for {
		i := strings.IndexByte(r.part, '\n')
		if i < 0 {
			break
		}
		r.lines = append(r.lines, r.part[:i])
		r.part = r.part[i+1:]
	}
	if len(r.lines) > 300 {
		r.lines = append([]string(nil), r.lines[len(r.lines)-300:]...)
	}
	return len(p), nil
}

func (r *logRing) text(n int) string {
	r.mu.Lock()
	defer r.mu.Unlock()
	l := r.lines
	if len(l) > n {
		l = l[len(l)-n:]
	}
	return strings.Join(l, "\n")
}

type Monitor struct {
	mu      sync.Mutex
	hist    []Sample
	started time.Time
	logs    *logRing

	lastIdle, lastTotal uint64
	lastRx, lastTx      uint64
	lastAt              time.Time
}

func newMonitor(logs *logRing) *Monitor { return &Monitor{started: time.Now(), logs: logs} }

// cpuTimes reads the first line of /proc/stat: idle and total jiffies.
func cpuTimes(stat string) (idle, total uint64) {
	line, _, _ := strings.Cut(stat, "\n")
	f := strings.Fields(line)
	if len(f) < 6 || f[0] != "cpu" {
		return 0, 0
	}
	for i, v := range f[1:] {
		n, _ := strconv.ParseUint(v, 10, 64)
		if i < 8 { // user nice system idle iowait irq softirq steal
			total += n
		}
		if i == 3 || i == 4 {
			idle += n
		}
	}
	return idle, total
}

// netTotals sums /proc/net/dev. "real" excludes loopback, the tunnel and container bridges.
func netTotals(dev string) (rx, tx, tunRx, tunTx uint64) {
	for _, line := range strings.Split(dev, "\n") {
		name, rest, ok := strings.Cut(line, ":")
		if !ok {
			continue
		}
		name = strings.TrimSpace(name)
		f := strings.Fields(rest)
		if len(f) < 9 {
			continue
		}
		r, _ := strconv.ParseUint(f[0], 10, 64)
		t, _ := strconv.ParseUint(f[8], 10, 64)
		switch {
		case name == "nf0":
			tunRx, tunTx = r, t
		case name == "lo", strings.HasPrefix(name, "docker"), strings.HasPrefix(name, "veth"), strings.HasPrefix(name, "br-"):
		default:
			rx += r
			tx += t
		}
	}
	return
}

func memInfo(text string) (total, avail uint64) {
	for _, line := range strings.Split(text, "\n") {
		f := strings.Fields(line)
		if len(f) < 2 {
			continue
		}
		n, _ := strconv.ParseUint(f[1], 10, 64)
		switch f[0] {
		case "MemTotal:":
			total = n << 10
		case "MemAvailable:":
			avail = n << 10
		}
	}
	return
}

func readFile(path string) string {
	b, _ := os.ReadFile(path)
	return string(b)
}

// sample records one history point. online is the current number of sessions.
func (m *Monitor) sample(online int) {
	idle, total := cpuTimes(readFile("/proc/stat"))
	rx, tx, _, _ := netTotals(readFile("/proc/net/dev"))
	now := time.Now()
	m.mu.Lock()
	defer m.mu.Unlock()
	s := Sample{T: now.UnixMilli(), Users: online}
	if !m.lastAt.IsZero() {
		if dt := total - m.lastTotal; dt > 0 && total >= m.lastTotal {
			s.CPU = 100 * (1 - float64(idle-m.lastIdle)/float64(dt))
		}
		secs := now.Sub(m.lastAt).Seconds()
		if secs > 0 && rx >= m.lastRx && tx >= m.lastTx {
			s.Rx, s.Tx = float64(rx-m.lastRx)/secs, float64(tx-m.lastTx)/secs
		}
	}
	m.lastIdle, m.lastTotal, m.lastRx, m.lastTx, m.lastAt = idle, total, rx, tx, now
	m.hist = append(m.hist, s)
	if len(m.hist) > 720 { // one hour at 5 s
		m.hist = append([]Sample(nil), m.hist[len(m.hist)-720:]...)
	}
}

func (m *Monitor) run(online func() int) {
	for {
		m.sample(online())
		time.Sleep(5 * time.Second)
	}
}

// status builds the JSON object for the admin app.
func (m *Monitor) status(t *Tunnel, users int) map[string]any {
	memTotal, memAvail := memInfo(readFile("/proc/meminfo"))
	var fs syscall.Statfs_t
	_ = syscall.Statfs("/", &fs)
	rx, tx, tunRx, tunTx := netTotals(readFile("/proc/net/dev"))
	up, _, _ := strings.Cut(readFile("/proc/uptime"), " ")
	uptime, _ := strconv.ParseFloat(up, 64)
	load := strings.Fields(readFile("/proc/loadavg"))

	m.mu.Lock()
	hist := append([]Sample(nil), m.hist...)
	m.mu.Unlock()
	var cur Sample
	if len(hist) > 0 {
		cur = hist[len(hist)-1]
	}
	t.mu.Lock()
	udp := map[string]uint64{"received": t.rx, "unknownSession": t.unknown, "badAuth": t.badAuth, "pings": t.pings}
	online := len(t.byID)
	t.mu.Unlock()
	return map[string]any{
		"version": version, "cpus": runtime.NumCPU(), "uptime": uptime, "process": time.Since(m.started).Seconds(),
		"load": load[:min(3, len(load))], "cpu": cur.CPU,
		"memTotal": memTotal, "memFree": memAvail,
		"diskTotal": fs.Blocks * uint64(fs.Bsize), "diskFree": fs.Bavail * uint64(fs.Bsize),
		"rxTotal": rx, "txTotal": tx, "rxRate": cur.Rx, "txRate": cur.Tx,
		"tunnelRx": tunRx, "tunnelTx": tunTx, "udp": udp,
		"users": users, "online": online, "history": hist,
	}
}

// teeLogs sends the standard logger to stderr and to the ring.
func teeLogs(ring *logRing) io.Writer { return io.MultiWriter(os.Stderr, ring) }
