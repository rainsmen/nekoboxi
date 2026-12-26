package libcore

import (
	"fmt"
	"libcore/device"
	"libcore/stun"
	"strings"
)

type StunResult struct {
	Text            string
	Success         bool
	DiscoverSuccess bool
	BehaviorSuccess bool
}

type stunHost interface {
	Family() uint16
	IP() string
	Port() uint16
}

func StunTest(server string) *StunResult {
	//note: this library doesn't support stun1.l.google.com:19302
	server = strings.TrimSpace(server)
	if server == "" {
		return &StunResult{
			Text:            "STUN server address is empty",
			Success:         false,
			DiscoverSuccess: false,
			BehaviorSuccess: false,
		}
	}

	client := stun.NewClient()
	client.SetServerAddr(server)
	return runStunTest(func() (stun.NATType, stunHost, error, bool) {
		nat, host, err, fake := client.Discover()
		if host == nil {
			return nat, nil, err, fake
		}
		return nat, host, err, fake
	}, client.BehaviorTest)
}

func runStunTest(
	discover func() (stun.NATType, stunHost, error, bool),
	behavior func() (*stun.NATBehavior, error),
) (ret *StunResult) {
	ret = &StunResult{}
	var text string
	defer device.DeferPanicToError("StunTest", func(err error) {
		ret.Success = false
		ret.DiscoverSuccess = false
		ret.BehaviorSuccess = false
		ret.Text = strings.TrimSpace(text + "\nError: " + err.Error())
	})

	// Old NAT Type Test
	nat, host, err, fakeFullCone := discover()
	discoverSuccess := false
	if err != nil {
		text += fmt.Sprintln("Discover Error:", err.Error())
	}

	if fakeFullCone {
		text += fmt.Sprintln("Fake fullcone (no endpoint IP change) detected!!")
	}

	if host != nil {
		text += fmt.Sprintln("NAT Type:", nat)
		text += fmt.Sprintln("External IP Family:", host.Family())
		text += fmt.Sprintln("External IP:", host.IP())
		text += fmt.Sprintln("External Port:", host.Port())
		discoverSuccess = err == nil && nat != stun.NATError && nat != stun.NATBlocked
	} else if err == nil {
		text += fmt.Sprintln("NAT Type:", nat)
	}

	// New NAT Test

	natBehavior, err := behavior()
	behaviorSuccess := false
	if err != nil {
		text += fmt.Sprintln("BehaviorTest Error:", err.Error())
	}

	if natBehavior != nil {
		text += fmt.Sprintln("Mapping Behavior:", natBehavior.MappingType)
		text += fmt.Sprintln("Filtering Behavior:", natBehavior.FilteringType)
		text += fmt.Sprintln("Normal NAT Type:", natBehavior.NormalType())
		behaviorSuccess = err == nil
	}

	ret.DiscoverSuccess = discoverSuccess
	ret.BehaviorSuccess = behaviorSuccess
	ret.Success = discoverSuccess && behaviorSuccess
	ret.Text = strings.TrimRight(text, "\n")
	return ret
}
