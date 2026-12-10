package scanner

import (
	"context"

	"github.com/egoist/mygo"
)

type scanReply struct {
	Text string `json:"text"`
}

var native = mygo.Native("wanchun_preview_qr")

func RequestCameraAccess(ctx context.Context) error {
	return native.Call(ctx, "requestCameraAccess", nil, nil)
}

func ReadImage(ctx context.Context) (string, error) {
	var result scanReply
	err := native.Call(ctx, "scanImage", nil, &result)
	return result.Text, err
}
