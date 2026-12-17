package main

// Wire format (one UDP datagram):
//   header  = type(1) | sessionID(8) | counter(8)          authenticated, clear
//   body    = AES-256-GCM(nonce = direction(1) | 0,0,0 | counter(8))
//   DATA    = path(1) | dataSeq(4) | IP packet
//   PING    = path(1) | mode(1) | active(1) | rttMs(2) | stamp(8) | received(8)
//   PONG    = path(1) | stamp(8) | received(8)

import (
	"crypto/aes"
	"crypto/cipher"
	"encoding/binary"
	"errors"
)

const (
	typeData = 1
	typePing = 2
	typePong = 3

	dirClient = 1
	dirServer = 2

	headerLen = 17

	modeSmart     = 0
	modeGaming    = 1
	modeSpeed     = 2
	modeStability = 3
)

var errPacket = errors.New("bad packet")

func newAEAD(key []byte) (cipher.AEAD, error) {
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(block)
}

func nonce(dir byte, counter uint64) []byte {
	n := make([]byte, 12)
	n[0] = dir
	binary.BigEndian.PutUint64(n[4:], counter)
	return n
}

func seal(a cipher.AEAD, dir, typ byte, session, counter uint64, plain []byte) []byte {
	out := make([]byte, headerLen, headerLen+len(plain)+a.Overhead())
	out[0] = typ
	binary.BigEndian.PutUint64(out[1:], session)
	binary.BigEndian.PutUint64(out[9:], counter)
	return a.Seal(out, nonce(dir, counter), plain, out[:headerLen])
}

func open(a cipher.AEAD, dir byte, pkt []byte) (typ byte, counter uint64, plain []byte, err error) {
	if len(pkt) < headerLen+a.Overhead() {
		return 0, 0, nil, errPacket
	}
	counter = binary.BigEndian.Uint64(pkt[9:])
	plain, err = a.Open(nil, nonce(dir, counter), pkt[headerLen:], pkt[:headerLen])
	return pkt[0], counter, plain, err
}

// window rejects repeated sequence numbers.
type window struct {
	max  uint64
	seen [4096]uint64 // stores seq+1
}

func (w *window) accept(seq uint64) bool {
	if w.max > 4096 && seq < w.max-4096 {
		return false
	}
	slot := &w.seen[seq%4096]
	if *slot == seq+1 {
		return false
	}
	*slot = seq + 1
	if seq > w.max {
		w.max = seq
	}
	return true
}
