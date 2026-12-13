package libcore

import (
	"encoding/json"
	"errors"
	"fmt"
	"libcore/procfs"
	"log"
	"net/netip"
	"strings"
	"syscall"

	"github.com/matsuridayo/libneko/neko_log"
	"github.com/sagernet/sing-box/experimental/libbox"
	sblog "github.com/sagernet/sing-box/log"
)

type stringIterator []string
type networkInterfaceIterator []*libbox.NetworkInterface

type platformNetworkInterface struct {
	Index     int32    `json:"index"`
	MTU       int32    `json:"mtu"`
	Name      string   `json:"name"`
	Addresses []string `json:"addresses"`
	Flags     int32    `json:"flags"`
	Type      int32    `json:"type"`
	DNSServer []string `json:"dns_server"`
	Metered   bool     `json:"metered"`
	Default   bool     `json:"default"`
}

// A core owns its platform snapshot. HTTP dial callbacks may outlive Close and
// must never switch to another core's platform or read mutable initialization state.
type boxPlatformInterfaceWrapper struct {
	platform   BoxPlatformInterface
	background bool
	procFS     bool
}

func snapshotBoxPlatform() *boxPlatformInterfaceWrapper {
	return &boxPlatformInterfaceWrapper{platform: intfBox, background: isBgProcess, procFS: useProcfs}
}

func (w *boxPlatformInterfaceWrapper) LocalDNSTransport() libbox.LocalDNSTransport {
	return nil
}

func (w *boxPlatformInterfaceWrapper) UsePlatformAutoDetectInterfaceControl() bool {
	return true
}

func (w *boxPlatformInterfaceWrapper) AutoDetectInterfaceControl(fd int32) error {
	// call protect_path
	if !w.background {
		_ = sendFdToProtect(int(fd), "protect_path")
		return nil
	}
	// bg process call VPNService
	return w.platform.AutoDetectInterfaceControl(fd)
}

func (w *boxPlatformInterfaceWrapper) OpenTun(options libbox.TunOptions) (int32, error) {
	a, _ := json.Marshal(options)
	tunFd, err := w.platform.OpenTun(string(a), "")
	if err != nil {
		return 0, fmt.Errorf("w.platform.OpenTun: %v", err)
	}
	return int32(tunFd), nil
}

func (w *boxPlatformInterfaceWrapper) FindConnectionOwner(ipProtocol int32, sourceAddress string, sourcePort int32, destinationAddress string, destinationPort int32) (*libbox.ConnectionOwner, error) {
	var uid int32
	if w.procFS {
		var network string
		if ipProtocol == syscall.IPPROTO_TCP {
			network = "tcp"
		} else {
			network = "udp"
		}
		source, err := socketAddress(sourceAddress, sourcePort)
		if err != nil {
			return nil, err
		}
		destination, err := socketAddress(destinationAddress, destinationPort)
		if err != nil {
			return nil, err
		}
		uid = procfs.ResolveSocketByProcSearch(network, source, destination)
		if uid == -1 {
			return nil, errors.New("procfs: not found")
		}
	} else {
		var err error
		uid, err = w.platform.FindConnectionOwner(ipProtocol, sourceAddress, sourcePort, destinationAddress, destinationPort)
		if err != nil {
			return nil, err
		}
	}
	// PackageNameByUid returns every package sharing the uid, newline separated.
	packageNames, err := w.platform.PackageNameByUid(uid)
	if err != nil {
		return nil, err
	}
	owner := &libbox.ConnectionOwner{
		UserId: uid,
	}
	var iter stringIterator = strings.Split(packageNames, "\n")
	owner.SetAndroidPackageNames(&iter)
	return owner, nil
}

func (w *boxPlatformInterfaceWrapper) StartDefaultInterfaceMonitor(listener libbox.InterfaceUpdateListener) error {
	return defaultInterfaceMonitors.startBound(listener, w.platform.StartDefaultInterfaceMonitor, w.platform.CloseDefaultInterfaceMonitor)
}

func (w *boxPlatformInterfaceWrapper) CloseDefaultInterfaceMonitor(listener libbox.InterfaceUpdateListener) error {
	return defaultInterfaceMonitors.close(listener)
}

func (w *boxPlatformInterfaceWrapper) platformInterfaces() ([]platformNetworkInterface, error) {
	rawInterfaces, err := w.platform.NetworkInterfaces()
	if err != nil {
		return nil, fmt.Errorf("w.platform.NetworkInterfaces: %w", err)
	}
	if strings.TrimSpace(rawInterfaces) == "" {
		return nil, nil
	}

	var platformInterfaces []platformNetworkInterface
	if err := json.Unmarshal([]byte(rawInterfaces), &platformInterfaces); err != nil {
		return nil, fmt.Errorf("decode platform network interfaces: %w", err)
	}
	return platformInterfaces, nil
}

func (w *boxPlatformInterfaceWrapper) GetInterfaces() (libbox.NetworkInterfaceIterator, error) {
	platformInterfaces, err := w.platformInterfaces()
	if err != nil {
		return nil, err
	}
	if len(platformInterfaces) == 0 {
		updateTailscaleDefaultRoute("")
		items := make(networkInterfaceIterator, 0)
		return &items, nil
	}
	if defaultInterface := selectDefaultInterface(platformInterfaces); defaultInterface != nil {
		updateTailscaleDefaultRoute(defaultInterface.Name)
	}

	items := make(networkInterfaceIterator, 0, len(platformInterfaces))
	for _, platformInterface := range platformInterfaces {
		if platformInterface.Name == "" {
			continue
		}
		addressStrings := stringIterator(platformInterface.Addresses)
		dnsServers := stringIterator(platformInterface.DNSServer)
		items = append(items, &libbox.NetworkInterface{
			Index:     platformInterface.Index,
			MTU:       platformInterface.MTU,
			Name:      platformInterface.Name,
			Addresses: &addressStrings,
			Flags:     platformInterface.Flags,
			Type:      platformInterface.Type,
			DNSServer: &dnsServers,
			Metered:   platformInterface.Metered,
		})
	}
	return &items, nil
}

func selectDefaultInterface(platformInterfaces []platformNetworkInterface) *platformNetworkInterface {
	for index := range platformInterfaces {
		platformInterface := &platformInterfaces[index]
		if platformInterface.Name != "" && platformInterface.Default {
			return platformInterface
		}
	}
	for index := range platformInterfaces {
		platformInterface := &platformInterfaces[index]
		if platformInterface.Name != "" {
			return platformInterface
		}
	}
	return nil
}

func (w *boxPlatformInterfaceWrapper) UnderNetworkExtension() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) IncludeAllNetworks() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) ReadWIFIState() *libbox.WIFIState {
	var state struct {
		SSID  string `json:"ssid"`
		BSSID string `json:"bssid"`
	}
	raw, err := w.platform.WIFIState()
	if err != nil {
		return libbox.NewWIFIState("", "")
	}
	if json.Unmarshal([]byte(raw), &state) != nil {
		return libbox.NewWIFIState("", "")
	}
	return libbox.NewWIFIState(state.SSID, state.BSSID)
}

func (w *boxPlatformInterfaceWrapper) ClearDNSCache() {
}

func (w *boxPlatformInterfaceWrapper) SendNotification(notification *libbox.Notification) error {
	return nil
}

// Features added to libbox.PlatformInterface in sing-box 1.14 that NekoBox does
// not provide: neighbor resolution, platform shell/SSH, Taildrop hostname, bridge.

func (w *boxPlatformInterfaceWrapper) CancelNotification(identifier string, typeID int32) error {
	return nil
}

func (w *boxPlatformInterfaceWrapper) StartNeighborMonitor(listener libbox.NeighborUpdateListener) error {
	return nil
}

func (w *boxPlatformInterfaceWrapper) CloseNeighborMonitor(listener libbox.NeighborUpdateListener) error {
	return nil
}

func (w *boxPlatformInterfaceWrapper) RegisterMyInterface(name string) {
}

func (w *boxPlatformInterfaceWrapper) UsePlatformShell() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) CheckPlatformShell() error {
	return errors.ErrUnsupported
}

func (w *boxPlatformInterfaceWrapper) OpenShellSession(user *libbox.PlatformUser, command string, environ libbox.StringIterator, term string, rows int32, cols int32) (libbox.ShellSession, error) {
	return nil, errors.ErrUnsupported
}

func (w *boxPlatformInterfaceWrapper) LookupUser(username string) (*libbox.PlatformUser, error) {
	return nil, errors.ErrUnsupported
}

func (w *boxPlatformInterfaceWrapper) LookupSFTPServer() (string, error) {
	return "", errors.ErrUnsupported
}

func (w *boxPlatformInterfaceWrapper) ReadSystemSSHHostKey() (string, error) {
	return "", errors.ErrUnsupported
}

func (w *boxPlatformInterfaceWrapper) TailscaleHostname() string {
	return ""
}

func (w *boxPlatformInterfaceWrapper) UsePlatformBridge() bool {
	return false
}

func (w *boxPlatformInterfaceWrapper) CreateBridge(options *libbox.BridgeOptions) (libbox.BridgeSession, error) {
	return nil, errors.ErrUnsupported
}

func (w *boxPlatformInterfaceWrapper) UnderAppStore() bool {
	return false
}

// io.Writer

var disableSingBoxLog = false

func (w *boxPlatformInterfaceWrapper) Write(p []byte) (n int, err error) {
	// use neko_log
	if !disableSingBoxLog {
		log.Print(string(p))
	}
	return len(p), nil
}

// 日志

type boxPlatformLogWriterWrapper struct {
}

var boxPlatformLogWriter sblog.PlatformWriter = &boxPlatformLogWriterWrapper{}

func (w *boxPlatformLogWriterWrapper) DisableColors() bool { return true }

func (w *boxPlatformLogWriterWrapper) WriteMessage(level uint8, message string) {
	if !strings.HasSuffix(message, "\n") {
		message += "\n"
	}
	if neko_log.LogWriter != nil {
		neko_log.LogWriter.Write([]byte(message))
	}
}

func (i *stringIterator) Len() int32              { return int32(len(*i)) }
func (i *networkInterfaceIterator) HasNext() bool { return len(*i) > 0 }
func (i *networkInterfaceIterator) Next() *libbox.NetworkInterface {
	if len(*i) == 0 {
		return nil
	}
	nextValue := (*i)[0]
	*i = (*i)[1:]
	return nextValue
}
func (i *stringIterator) HasNext() bool { return len(*i) > 0 }
func (i *stringIterator) Next() string {
	if len(*i) == 0 {
		return ""
	}
	nextValue := (*i)[0]
	*i = (*i)[1:]
	return nextValue
}

func socketAddress(address string, port int32) (netip.AddrPort, error) {
	if port < 0 || port > 65535 {
		return netip.AddrPort{}, fmt.Errorf("invalid port: %d", port)
	}
	ip, err := netip.ParseAddr(address)
	if err != nil {
		return netip.AddrPort{}, err
	}
	return netip.AddrPortFrom(ip, uint16(port)), nil
}
