package libcore

import (
	"errors"
	"libcore/stun"
	"strings"
	"testing"
)

type testStunHost struct {
	family uint16
	ip     string
	port   uint16
}

func (h testStunHost) Family() uint16 { return h.family }
func (h testStunHost) IP() string     { return h.ip }
func (h testStunHost) Port() uint16   { return h.port }

func defaultTestStunHost() stunHost {
	return testStunHost{family: 1, ip: "203.0.113.10", port: 54321}
}

func TestStunTestInvalidAndEmptyServer(t *testing.T) {
	for _, server := range []string{"", "   ", "invalid:host:port"} {
		res := StunTest(server)
		if res.Success || res.DiscoverSuccess || res.BehaviorSuccess {
			t.Fatalf("expected failure for %q, got %+v", server, res)
		}
		if strings.TrimSpace(res.Text) == "" {
			t.Fatalf("expected error text for %q", server)
		}
	}
}

func TestStunTestUnreachableServer(t *testing.T) {
	blocked := runStunTest(
		func() (stun.NATType, stunHost, error, bool) {
			return stun.NATBlocked, nil, nil, false
		},
		func() (*stun.NATBehavior, error) {
			return nil, errors.New("NAT blocked.")
		},
	)
	if blocked.Success || blocked.DiscoverSuccess || blocked.BehaviorSuccess {
		t.Fatalf("expected failure when UDP blocked, got %+v", blocked)
	}
	if !strings.Contains(blocked.Text, "UDP is blocked") || !strings.Contains(blocked.Text, "BehaviorTest Error: NAT blocked.") {
		t.Fatalf("unexpected blocked text: %q", blocked.Text)
	}

	bothErr := runStunTest(
		func() (stun.NATType, stunHost, error, bool) {
			return stun.NATError, nil, errors.New("dial timeout"), false
		},
		func() (*stun.NATBehavior, error) {
			return nil, errors.New("behavior timeout")
		},
	)
	if bothErr.Success || bothErr.DiscoverSuccess || bothErr.BehaviorSuccess {
		t.Fatalf("expected failure when both stages error, got %+v", bothErr)
	}
	if !strings.Contains(bothErr.Text, "Discover Error: dial timeout") || !strings.Contains(bothErr.Text, "BehaviorTest Error: behavior timeout") {
		t.Fatalf("unexpected error text: %q", bothErr.Text)
	}
}

func TestStunTestPartialSuccess(t *testing.T) {
	host := defaultTestStunHost()
	res := runStunTest(
		func() (stun.NATType, stunHost, error, bool) {
			return stun.NATFull, host, nil, false
		},
		func() (*stun.NATBehavior, error) {
			return nil, errors.New("Server error: no other address")
		},
	)
	if !res.DiscoverSuccess || res.BehaviorSuccess || res.Success {
		t.Fatalf("expected partial status (Discover=true, Behavior=false, Success=false), got %+v", res)
	}
	if !strings.Contains(res.Text, "NAT Type: Full cone NAT") ||
		!strings.Contains(res.Text, "External IP: 203.0.113.10") ||
		!strings.Contains(res.Text, "BehaviorTest Error: Server error: no other address") {
		t.Fatalf("unexpected partial text: %q", res.Text)
	}
}

func TestStunTestFullSuccess(t *testing.T) {
	host := defaultTestStunHost()
	res := runStunTest(
		func() (stun.NATType, stunHost, error, bool) {
			return stun.NATFull, host, nil, false
		},
		func() (*stun.NATBehavior, error) {
			return &stun.NATBehavior{
				MappingType:   stun.BehaviorTypeEndpoint,
				FilteringType: stun.BehaviorTypeEndpoint,
			}, nil
		},
	)
	if !res.DiscoverSuccess || !res.BehaviorSuccess || !res.Success {
		t.Fatalf("expected full success, got %+v", res)
	}
	if !strings.Contains(res.Text, "NAT Type: Full cone NAT") ||
		!strings.Contains(res.Text, "Mapping Behavior: EndpointIndependent") ||
		!strings.Contains(res.Text, "Filtering Behavior: EndpointIndependent") {
		t.Fatalf("unexpected full success text: %q", res.Text)
	}
}

func TestStunTestPanicRecovery(t *testing.T) {
	res := runStunTest(
		func() (stun.NATType, stunHost, error, bool) {
			panic("boom")
		},
		func() (*stun.NATBehavior, error) {
			return nil, nil
		},
	)
	if res.Success || res.DiscoverSuccess || res.BehaviorSuccess {
		t.Fatalf("expected failure after panic, got %+v", res)
	}
	if !strings.Contains(res.Text, "Error:") || !strings.Contains(res.Text, "boom") {
		t.Fatalf("unexpected panic text: %q", res.Text)
	}
}
