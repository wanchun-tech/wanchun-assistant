package scanner

import (
	"context"

	"github.com/egoist/mygo"
)

func Read(ctx context.Context) (string, error) {
	var result struct {
		Text string `json:"text"`
	}
	err := mygo.Native("wanchun_preview_qr").Call(ctx, "scan", nil, &result)
	return result.Text, err
}
