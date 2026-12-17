package main

import (
	"sort"
	"time"
)

type pathState struct {
	id       byte
	rtt      float64 // ms, reported by the client
	minRTT   float64
	weight   float64
	credit   float64
	active   bool
	lastSeen time.Time
	sent     uint64 // bytes we sent on this path
	peerRecv uint64 // bytes the peer says it got on this path
	mark     uint64 // sent at the previous report
	markRecv uint64
}

// adapt changes the share of a path from measured loss and delay growth.
func (p *pathState) adapt(rtt float64, peerRecv uint64) {
	if rtt > 0 {
		p.rtt = rtt
		if p.minRTT == 0 || rtt < p.minRTT {
			p.minRTT = rtt
		}
	}
	sent := p.sent - p.mark
	if sent > 20000 && peerRecv >= p.markRecv {
		lost := 1 - float64(peerRecv-p.markRecv)/float64(sent)
		if lost > 0.08 || p.rtt > 3*p.minRTT+100 {
			p.weight *= 0.75
		} else {
			p.weight *= 1.15
		}
		p.weight = min(max(p.weight, 0.05), 20)
		p.mark, p.markRecv = p.sent, peerRecv
	}
}

// choose returns the paths that should carry a packet of the given size.
func choose(paths []*pathState, mode byte, size int, now time.Time) []*pathState {
	var live []*pathState
	for _, p := range paths {
		if p.active && now.Sub(p.lastSeen) < 4*time.Second {
			live = append(live, p)
		}
	}
	if len(live) == 0 {
		// Nothing looks healthy: fall back to the most recently heard path.
		var last *pathState
		for _, p := range paths {
			if last == nil || p.lastSeen.After(last.lastSeen) {
				last = p
			}
		}
		if last == nil {
			return nil
		}
		return []*pathState{last}
	}
	sort.Slice(live, func(i, j int) bool { return live[i].rtt < live[j].rtt })
	switch {
	case len(live) == 1 || mode == modeGaming:
		return live[:1]
	case mode == modeStability, mode == modeSmart && size < 300:
		return live
	}
	total := 0.0
	best := live[0]
	for _, p := range live {
		p.credit += p.weight
		total += p.weight
		if p.credit > best.credit {
			best = p
		}
	}
	best.credit -= total
	return []*pathState{best}
}

// reorder releases packets in sequence, waiting briefly for gaps.
type reorder struct {
	next    uint32
	held    map[uint32][]byte
	since   time.Time
	deliver func([]byte)
}

func (r *reorder) push(seq uint32, pkt []byte, now time.Time) {
	if r.held == nil {
		r.held = map[uint32][]byte{}
	}
	if seq < r.next { // late, but still useful to the inner TCP
		r.deliver(pkt)
		return
	}
	r.held[seq] = pkt
	r.drain(now)
}

func (r *reorder) drain(now time.Time) {
	for {
		if p, ok := r.held[r.next]; ok {
			delete(r.held, r.next)
			r.next++
			r.since = time.Time{}
			r.deliver(p)
			continue
		}
		if len(r.held) == 0 {
			r.since = time.Time{}
			return
		}
		if r.since.IsZero() {
			r.since = now
		}
		if now.Sub(r.since) < 60*time.Millisecond && len(r.held) < 512 {
			return
		}
		low := ^uint32(0)
		for s := range r.held {
			low = min(low, s)
		}
		r.next = low
		r.since = time.Time{}
	}
}
