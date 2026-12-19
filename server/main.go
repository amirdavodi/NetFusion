package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/pem"
	"flag"
	"fmt"
	"log"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"time"
)

// certificate loads the server certificate, creating a self-signed one on first run.
// The app pins its SHA-256 fingerprint, so no domain or certificate authority is needed.
func certificate(dir string) (tls.Certificate, string, error) {
	crt, key := filepath.Join(dir, "server.crt"), filepath.Join(dir, "server.key")
	if _, err := os.Stat(crt); err != nil {
		k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return tls.Certificate{}, "", err
		}
		tpl := &x509.Certificate{
			SerialNumber: big.NewInt(time.Now().UnixNano()), Subject: pkix.Name{CommonName: "NetFusion"},
			NotBefore: time.Now().Add(-24 * time.Hour), NotAfter: time.Now().AddDate(10, 0, 0),
			ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		}
		der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
		if err != nil {
			return tls.Certificate{}, "", err
		}
		kb, err := x509.MarshalECPrivateKey(k)
		if err != nil {
			return tls.Certificate{}, "", err
		}
		if err := os.WriteFile(key, pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: kb}), 0o600); err != nil {
			return tls.Certificate{}, "", err
		}
		if err := os.WriteFile(crt, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0o644); err != nil {
			return tls.Certificate{}, "", err
		}
	}
	pair, err := tls.LoadX509KeyPair(crt, key)
	if err != nil {
		return tls.Certificate{}, "", err
	}
	sum := sha256.Sum256(pair.Certificate[0])
	return pair, hex.EncodeToString(sum[:]), nil
}

func main() {
	data := flag.String("data", "/var/lib/netfusion", "data directory")
	port := flag.Int("port", 8443, "TCP (API) and UDP (tunnel) port")
	tunName := flag.String("tun", "nf0", "TUN interface name")
	public := flag.String("public", "", "public IP or host name, used to print the server code")
	code := flag.Bool("code", false, "print the server code and exit (needs -public)")
	admin := flag.String("create-admin", "", "create or reset an administrator (password from NETFUSION_PASSWORD), then exit")
	flag.Parse()
	ring := &logRing{}
	log.SetOutput(teeLogs(ring))

	if err := os.MkdirAll(*data, 0o700); err != nil {
		log.Fatal(err)
	}
	store, err := openStore(filepath.Join(*data, "data.json"))
	if err != nil {
		log.Fatal(err)
	}
	cert, fingerprint, err := certificate(*data)
	if err != nil {
		log.Fatal(err)
	}
	if *public != "" {
		fmt.Printf("SERVER CODE: %s:%d#%s\n", *public, *port, fingerprint)
	}
	if *code {
		return
	}
	if *admin != "" {
		password := os.Getenv("NETFUSION_PASSWORD")
		if u := store.db.Users[*admin]; u != nil {
			u.Role, u.Disabled = "admin", false
			if err := u.setPassword(password); err != nil {
				log.Fatal(err)
			}
			err = store.save()
		} else {
			_, err = store.create(*admin, password, "admin")
		}
		if err != nil {
			log.Fatal(err)
		}
		fmt.Println("administrator ready:", *admin)
		return
	}

	conn, err := net.ListenUDP("udp", &net.UDPAddr{Port: *port})
	if err != nil {
		log.Fatal(err)
	}
	_ = conn.SetReadBuffer(4 << 20)
	_ = conn.SetWriteBuffer(4 << 20)
	tun, err := openTUN(*tunName)
	if err != nil {
		log.Fatal("cannot open TUN (run as root): ", err)
	}
	tunnel := newTunnel(conn, tun, store)
	go tunnel.run()
	monitor := newMonitor(ring)
	go monitor.run(func() int { tunnel.mu.Lock(); defer tunnel.mu.Unlock(); return len(tunnel.byID) })

	server := &http.Server{
		Addr: fmt.Sprintf(":%d", *port), Handler: newAPI(store, tunnel, monitor).handler(),
		TLSConfig:    &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
		ReadTimeout:  15 * time.Second,
		WriteTimeout: 30 * time.Second,
	}
	log.Println("NetFusion server listening on port", *port)
	log.Fatal(server.ListenAndServeTLS("", ""))
}
