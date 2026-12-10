package update

import (
	"context"

	"github.com/egoist/mygo"
)

const plugin = "wanchun_update"

type Result struct {
	Status  string `json:"status"`
	Version string `json:"version"`
	Notes   string `json:"notes"`
	Message string `json:"message"`
}

func Run(ctx context.Context, install bool) (Result, error) {
	var result Result
	err := mygo.Native(plugin).Call(ctx, "update", map[string]bool{"install": install}, &result)
	return result, err
}

type ProgressResult struct {
	Percent int    `json:"percent"`
	Source  string `json:"source"`
}

func Progress(ctx context.Context, cancel bool) (ProgressResult, error) {
	var result ProgressResult
	err := mygo.Native(plugin).Call(ctx, "progress", map[string]bool{"cancel": cancel}, &result)
	return result, err
}
