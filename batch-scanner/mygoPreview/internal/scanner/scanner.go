package scanner

import (
	"context"

	"github.com/egoist/mygo"
)

type scanReply struct {
	Text string `json:"text"`
}

func Read(ctx context.Context, fromImage bool) (string, error) {
	var result scanReply
	method := "scan"
	if fromImage {
		method = "scanImage"
	}
	err := mygo.Native("wanchun_preview_qr").Call(ctx, method, nil, &result)
	return result.Text, err
}
