package scanner

import (
	"context"

	"github.com/egoist/mygo"
)

type scanReply struct {
	Text string `json:"text"`
}

func Read(ctx context.Context) (string, error) {
	var result scanReply
	err := mygo.Native("wanchun_preview_qr").Call(ctx, "scan", nil, &result)
	return result.Text, err
}
