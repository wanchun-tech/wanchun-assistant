package scanner

import (
	"encoding/json"
	"testing"
)

func TestScanReply(t *testing.T) {
	for _, test := range []struct {
		name    string
		payload string
		want    string
	}{
		{"扫码保留前导零", `{"text":"000042"}`, "000042"},
		{"取消", `null`, ""},
		{"结果缺失", `{}`, ""},
		{"空结果", `{"text":""}`, ""},
	} {
		t.Run(test.name, func(t *testing.T) {
			var got scanReply
			if err := json.Unmarshal([]byte(test.payload), &got); err != nil {
				t.Fatal(err)
			}
			if got.Text != test.want {
				t.Fatalf("解析值 %q，期望 %q", got.Text, test.want)
			}
		})
	}
}
