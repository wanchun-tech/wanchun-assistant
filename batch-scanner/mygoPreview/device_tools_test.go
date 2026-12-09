package main

import (
	"slices"
	"testing"

	"wanchun.local/mygo-preview/internal/devices"
)

func TestMatchBatch(t *testing.T) {
	found := []devices.Device{
		{Address: "A", Name: "X1_S01B06N772"},
		{Address: "B", Name: "L4P_S02B03N466"},
		{Address: "C", Name: "l4p_s02b03n466"},
		{Address: "D", Name: "X2_S03B01N777"},
	}
	got, skipped := matchBatch([]string{
		" x2_s03b01n777 ", "X1_S01B06N772", "x1_s01b06n772",
		"missing", "", "L4P_S02B03N466",
	}, found)
	if !slices.Equal(got, []string{"D", "A"}) || skipped != 2 {
		t.Fatalf("匹配地址 = %v，未匹配数量 = %d", got, skipped)
	}
}
