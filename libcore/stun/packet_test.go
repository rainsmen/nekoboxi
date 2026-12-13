package stun

import (
	"encoding/binary"
	"testing"
)

func TestMalformedAttributesDoNotPanic(t *testing.T) {
	transID := make([]byte, 16)

	shortAttr := &attribute{types: attributeMappedAddress, value: []byte{0, attributeFamilyIPv4, 0}}
	if host := shortAttr.rawAddr(); host != nil {
		t.Fatalf("expected nil host for short rawAddr, got %+v", host)
	}
	if host := shortAttr.xorAddr(transID); host != nil {
		t.Fatalf("expected nil host for short xorAddr, got %+v", host)
	}

	shortIPv6 := &attribute{types: attributeMappedAddress, value: make([]byte, 12)}
	shortIPv6.value[1] = attributeFamilyIPV6
	if host := shortIPv6.rawAddr(); host != nil {
		t.Fatalf("expected nil host for short IPv6 rawAddr, got %+v", host)
	}
	if host := shortIPv6.xorAddr(transID); host != nil {
		t.Fatalf("expected nil host for short IPv6 xorAddr, got %+v", host)
	}

	oversized := &attribute{types: attributeXorMappedAddress, value: make([]byte, 32)}
	oversized.value[1] = attributeFamilyIPv4
	if host := oversized.xorAddr(transID); host == nil {
		t.Fatal("expected valid host for oversized IPv4 xorAddr")
	}
}

func TestPacketFromBytesRejectsWraparoundLength(t *testing.T) {
	// 20-byte header + 4-byte attribute header claiming 0xfffc bytes (would wrap uint16 pos).
	pkt := make([]byte, 24)
	binary.BigEndian.PutUint16(pkt[20:22], attributeMappedAddress)
	binary.BigEndian.PutUint16(pkt[22:24], 0xfffc)
	if _, err := newPacketFromBytes(pkt); err == nil {
		t.Fatal("expected error for truncated/wraparound attribute length")
	}
}
