package libcore

import (
	"context"
	"testing"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/option"
	singjson "github.com/sagernet/sing/common/json"
)

func TestSupportsNativeNaiveAndDecodeSchema(t *testing.T) {
	if !SupportsNativeNaive() {
		t.Fatal("expected SupportsNativeNaive() to be true when built with with_naive_outbound")
	}

	raw := `{
		"outbounds": [
			{
				"type": "naive",
				"tag": "naive-https",
				"server": "edge.example",
				"server_port": 443,
				"username": "u",
				"password": "p",
				"insecure_concurrency": 2,
				"extra_headers": {
					"X-One": ["v1", "v2"]
				},
				"tls": {
					"enabled": true,
					"server_name": "edge.example"
				}
			},
			{
				"type": "naive",
				"tag": "naive-quic",
				"server": "edge.example",
				"server_port": 8443,
				"quic": true,
				"udp_over_tcp": {
					"enabled": true
				},
				"tls": {
					"enabled": true,
					"server_name": "sni.example"
				}
			}
		]
	}`

	ctx := box.Context(context.Background(),
		nekoboxAndroidInboundRegistry(), nekoboxAndroidOutboundRegistry(), nekoboxAndroidEndpointRegistry(),
		nekoboxAndroidDNSTransportRegistry(nil), nekoboxAndroidServiceRegistry(),
		nekoboxAndroidCertificateProviderRegistry(),
	)
	opts, err := singjson.UnmarshalExtendedContext[option.Options](ctx, []byte(raw))
	if err != nil {
		t.Fatalf("failed to decode naive outbound options: %v", err)
	}
	if len(opts.Outbounds) != 2 {
		t.Fatalf("expected 2 outbounds, got %d", len(opts.Outbounds))
	}
	for i, ob := range opts.Outbounds {
		naiveOpts, ok := ob.Options.(*option.NaiveOutboundOptions)
		if !ok {
			t.Fatalf("outbound[%d] type = %T, want *option.NaiveOutboundOptions", i, ob.Options)
		}
		if naiveOpts.TLS == nil || !naiveOpts.TLS.Enabled {
			t.Fatalf("outbound[%d] expected TLS enabled", i)
		}
	}
	quicOpts := opts.Outbounds[1].Options.(*option.NaiveOutboundOptions)
	if !quicOpts.QUIC {
		t.Fatal("expected QUIC=true on naive-quic")
	}
	if quicOpts.UDPOverTCP == nil || !quicOpts.UDPOverTCP.Enabled {
		t.Fatal("expected udp_over_tcp.enabled=true on naive-quic")
	}
}

func TestNaiveOutboundStreamReceiveWindowUnmarshal(t *testing.T) {
	raw := `{
		"outbounds": [
			{
				"type": "naive",
				"tag": "naive-https",
				"server": "edge.example",
				"server_port": 443,
				"stream_receive_window": "16m",
				"tls": {
					"enabled": true,
					"server_name": "edge.example"
				}
			}
		]
	}`
	ctx := box.Context(context.Background(),
		nekoboxAndroidInboundRegistry(), nekoboxAndroidOutboundRegistry(), nekoboxAndroidEndpointRegistry(),
		nekoboxAndroidDNSTransportRegistry(nil), nekoboxAndroidServiceRegistry(),
		nekoboxAndroidCertificateProviderRegistry(),
	)
	opts, err := singjson.UnmarshalExtendedContext[option.Options](ctx, []byte(raw))
	if err != nil {
		t.Fatalf("failed to decode naive outbound with stream_receive_window: %v", err)
	}
	if len(opts.Outbounds) != 1 {
		t.Fatalf("expected 1 outbound, got %d", len(opts.Outbounds))
	}
	naiveOpts, ok := opts.Outbounds[0].Options.(*option.NaiveOutboundOptions)
	if !ok {
		t.Fatalf("outbound[0] type = %T, want *option.NaiveOutboundOptions", opts.Outbounds[0].Options)
	}
	const want = 16 * 1024 * 1024
	if got := naiveOpts.ReceiveWindow.Value(); got != want {
		t.Fatalf("ReceiveWindow.Value() = %d, want %d", got, want)
	}
}
