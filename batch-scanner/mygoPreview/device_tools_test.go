package main

import (
	"os"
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

func TestCatalogParsingAndLocationFilter(t *testing.T) {
	b, err := os.ReadFile("catalog.txt")
	if err != nil {
		t.Fatal(err)
	}
	builtInCatalog := string(b)
	locations := catalog(builtInCatalog)
	locationLabel := func(k string) string { return locations[normalizedCode(k)].label(k) }
	matchesLocation := func(k, kind, floor, room string) bool {
		return locations[normalizedCode(k)].matches(kind, floor, room, "")
	}
	if len(parseCodes(builtInCatalog, "")) != 266 || len(locations) != 266 {
		t.Fatal("incorrect built-in catalog size")
	}
	input := "201 X1_S01B06N818， X1_S01B06N818;L4P_S02B03N662\r\nother"
	want := []string{"X1_S01B06N818", "L4P_S02B03N662", "other"}
	if got := parseCodes(input, ""); !slices.Equal(got, want) {
		t.Fatalf("parsed %v", got)
	}
	if got := parseCodes(input, "l4p"); !slices.Equal(got, want[1:2]) {
		t.Fatalf("filtered %v", got)
	}
	if got := locationLabel(" x1-s01b06n818 "); got != "2楼 201 · 1床 · 生命体征 X1" {
		t.Fatal(got)
	}
	if got := locationLabel(want[1]); got != "2楼 201 · 跌倒 L4P" {
		t.Fatal(got)
	}
	if !matchesLocation(want[0], "X1", "2楼", "201") ||
		matchesLocation(want[0], "L4P", "2楼", "201") ||
		matchesLocation(want[0], "X1", "3楼", "201") ||
		matchesLocation(want[0], "X1", "2楼", "202") ||
		matchesLocation("other", "", "", "201") ||
		!matchesLocation("other", "", "", "") {
		t.Fatal("location filters differ from baseline")
	}
}

func TestBatchSummary(t *testing.T) {
	results := []devices.Result{{OK: true, Attempts: 2}, {OK: false, Attempts: 2}}
	if got := batchSummary(results, 3); got != "成功 1 台，失败 1 台，未匹配 3 台" {
		t.Fatal(got)
	}
}
