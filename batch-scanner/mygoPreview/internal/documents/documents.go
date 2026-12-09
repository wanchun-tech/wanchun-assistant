package documents

import (
	"context"

	"github.com/egoist/mygo"
)

func SaveWorkbook(ctx context.Context, path string) (string, error) {
	var result struct {
		URI string `json:"uri"`
	}
	err := mygo.Native("wanchun_documents").Call(ctx, "saveWorkbook", map[string]string{"path": path}, &result)
	return result.URI, err
}
