package documents

import (
	"context"

	"github.com/egoist/mygo"
)

func SaveWorkbook(ctx context.Context, path string, downloads bool) (string, error) {
	var result struct {
		URI string `json:"uri"`
	}
	args := struct {
		Path      string `json:"path"`
		Downloads bool   `json:"downloads"`
	}{Path: path, Downloads: downloads}
	err := mygo.Native("wanchun_documents").Call(ctx, "saveWorkbook", args, &result)
	return result.URI, err
}
