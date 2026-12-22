// Package nfxray runs Xray-core inside the app. Built into an Android library with gomobile
// (see .github/workflows/build-apk.yml). The Kotlin side owns the VpnService: it hands over the TUN file
// descriptor, and keeps Xray's own sockets out of the VPN through the Protector callback.
package nfxray

import (
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"
	"sync"
	"syscall"

	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf/serial"
	"github.com/xtls/xray-core/transport/internet"

	_ "github.com/xtls/xray-core/main/distro/all"
)

// Protector is implemented in Kotlin. Protect is called with the file descriptor of every socket Xray is about to
// connect, before it connects: Kotlin keeps it out of the VPN (VpnService.protect) and binds it to the chosen
// network (Network.bindSocket). Returning false aborts that connection.
type Protector interface {
	Protect(fd int) bool
}

var (
	mu        sync.Mutex
	instance  *core.Instance
	protector Protector
	once      sync.Once
	onceErr   error
)

func control(network, address string, c syscall.RawConn) error {
	mu.Lock()
	p := protector
	mu.Unlock()
	if p == nil {
		return nil
	}
	ok := false
	if err := c.Control(func(fd uintptr) { ok = p.Protect(int(fd)) }); err != nil {
		return err
	}
	if !ok {
		return fmt.Errorf("could not protect the socket to %s", address)
	}
	return nil
}

// Start runs Xray with the given JSON configuration. tunFd is the descriptor of the VpnService TUN interface when
// the configuration has a "tun" inbound (Xray reads it from the XRAY_TUN_FD environment variable), or 0 when
// there is none. p may be nil. Stop must be called before starting a different configuration.
func Start(configJSON string, tunFd int, p Protector) error {
	mu.Lock()
	defer mu.Unlock()
	if instance != nil {
		return errors.New("xray is already running")
	}
	protector = p
	if tunFd > 0 {
		if err := os.Setenv("XRAY_TUN_FD", strconv.Itoa(tunFd)); err != nil {
			return err
		}
	} else {
		_ = os.Unsetenv("XRAY_TUN_FD")
	}
	once.Do(func() { onceErr = internet.RegisterDialerController(control) })
	if onceErr != nil {
		return onceErr
	}
	cfg, err := serial.LoadJSONConfig(strings.NewReader(configJSON))
	if err != nil {
		return fmt.Errorf("bad configuration: %w", err)
	}
	inst, err := core.New(cfg)
	if err != nil {
		return err
	}
	if err := inst.Start(); err != nil {
		_ = inst.Close()
		return err
	}
	instance = inst
	return nil
}

// Stop shuts Xray down. It is fine to call it when nothing runs.
func Stop() error {
	mu.Lock()
	defer mu.Unlock()
	if instance == nil {
		return nil
	}
	err := instance.Close()
	instance = nil
	return err
}

// Version is the Xray-core version built into this library.
func Version() string {
	return core.Version()
}
