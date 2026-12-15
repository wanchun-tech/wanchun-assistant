package devices

import (
	"encoding/json"
	"testing"
)

func TestProvisionDataCompatibility(t *testing.T) {
	const legacy = `{"concurrency":2,"retryOnce":false,"history":[{"t":123,"code":"000007","label":"201 · 1床","ssid":"fixture","attempts":2,"ok":true,"message":"已联网"}]}`
	var data ProvisionData
	if err := json.Unmarshal([]byte(legacy), &data); err != nil {
		t.Fatal(err)
	}
	want := Record{SSID: "fixture", Attempts: 2, Time: 123, Code: "000007", Label: "201 · 1床", OK: true, Message: "已联网"}
	if data.Concurrency != 2 || data.RetryOnce || len(data.History) != 1 || data.History[0] != want {
		t.Fatalf("unexpected provision data: %+v", data)
	}
}
