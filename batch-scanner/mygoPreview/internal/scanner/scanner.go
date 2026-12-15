package scanner

import (
	"context"
	"encoding/json"

	"github.com/egoist/mygo"
)

type Choice struct{ Text, Kind, Position string }
type scanReply struct {
	Choices []Choice
	Text    string `json:"text"`
}

var native = mygo.Native("wanchun_preview_qr")

func RequestCameraAccess(ctx context.Context) error {
	return native.Call(ctx, "requestCameraAccess", nil, nil)
}

func ReadImage(ctx context.Context) (string, []Choice, error) {
	var result scanReply
	err := native.Call(ctx, "scanImage", nil, &result)
	return result.Text, result.Choices, err
}

// ReadCameraPhoto decodes and removes a JPEG returned by CameraX.
func ReadCameraPhoto(ctx context.Context, path string) (string, []Choice, error) {
	var result scanReply
	err := native.Call(ctx, "scanCameraPhoto", map[string]string{"path": path}, &result)
	return result.Text, result.Choices, err
}

type Camera struct {
	*mygo.PluginView
	off func()
}
type Code struct {
	ID         int
	Text, Hint string
	Choices    []Choice
}

func NewCamera(w *mygo.Window, fn func(Code)) (*Camera, error) {
	v, e := mygo.NewPluginView(w, "field-labels", map[string]any{})
	if e != nil {
		return nil, e
	}
	c := &Camera{PluginView: v}
	c.off = native.On("label", func(raw []byte) {
		var x Code
		if json.Unmarshal(raw, &x) == nil && x.ID == v.ID {
			fn(x)
		}
	})
	return c, nil
}
func (c *Camera) Destroy() {
	c.off()
	go native.Call(context.Background(), "dispose", map[string]int{"id": c.ID}, nil)
	c.PluginView.Destroy()
}
func (c *Camera) TakePhoto(ctx context.Context) (string, error) {
	var r struct{ Path string }
	e := native.Call(ctx, "takePhoto", map[string]int{"id": c.ID}, &r)
	return r.Path, e
}
func (c *Camera) Control(ctx context.Context, key string, value int) (string, error) {
	var r struct{ Message string }
	e := native.Call(ctx, key, map[string]int{"id": c.ID, "value": value}, &r)
	return r.Message, e
}
