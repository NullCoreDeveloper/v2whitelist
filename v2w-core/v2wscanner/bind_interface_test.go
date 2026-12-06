package v2wscanner

import (
	"testing"

	"github.com/kiktor/v2w-core/transport/internet"
)

func TestParseConfigsWithOptionsBindInterface(t *testing.T) {
	input := `#v2w-opts:{"tcp_concurrency":50,"verify_concurrency":20,"timeout_sec":5,"bind_interface":"Ethernet"}
vless://11111111-1111-1111-1111-111111111111@198.51.100.10:443?security=tls&type=tcp#Node1`

	opts, links, hasHeader := ParseConfigsWithOptions(input, 35)
	if !hasHeader {
		t.Fatalf("expected hasHeader=true")
	}
	if opts.BindInterface != "Ethernet" {
		t.Fatalf("expected BindInterface='Ethernet', got %q", opts.BindInterface)
	}
	if len(links) != 1 {
		t.Fatalf("expected 1 link, got %d", len(links))
	}
}

func TestApplyBindInterface(t *testing.T) {
	// 1. Existing SocketSettings keeps DomainStrategy and gets Interface
	streamWithSocket := &internet.MemoryStreamConfig{
		SocketSettings: &internet.SocketConfig{
			DomainStrategy: internet.DomainStrategy_USE_IP4,
		},
	}
	applyBindInterface(streamWithSocket, "  Wi-Fi  ")
	if streamWithSocket.SocketSettings.Interface != "Wi-Fi" {
		t.Fatalf("expected Interface='Wi-Fi', got %q", streamWithSocket.SocketSettings.Interface)
	}
	if streamWithSocket.SocketSettings.DomainStrategy != internet.DomainStrategy_USE_IP4 {
		t.Fatalf("expected DomainStrategy_USE_IP4 to be preserved, got %v", streamWithSocket.SocketSettings.DomainStrategy)
	}

	// 2. Nil SocketSettings gets initialized cleanly
	streamWithoutSocket := &internet.MemoryStreamConfig{}
	applyBindInterface(streamWithoutSocket, "wlan0")
	if streamWithoutSocket.SocketSettings == nil {
		t.Fatalf("expected SocketSettings to be initialized")
	}
	if streamWithoutSocket.SocketSettings.Interface != "wlan0" {
		t.Fatalf("expected Interface='wlan0', got %q", streamWithoutSocket.SocketSettings.Interface)
	}
}
