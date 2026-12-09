package devices

import (
	"context"

	"github.com/egoist/mygo"
)

const plugin = "wanchun_preview_devices"

func FilesDirectory(ctx context.Context) (string, error) {
	var response struct {
		Path string `json:"path"`
	}
	err := mygo.Native(plugin).Call(ctx, "filesDirectory", nil, &response)
	return response.Path, err
}

type Device struct {
	Address string `json:"address"`
	Name    string `json:"name"`
	RSSI    int    `json:"rssi"`
}

type ProvisionRequest struct {
	ID          string   `json:"id"`
	Addresses   []string `json:"addresses"`
	RetryOnce   bool     `json:"retryOnce"`
	Concurrency int      `json:"concurrency"`
}

type Result struct {
	Address  string `json:"address"`
	OK       bool   `json:"ok"`
	Attempts int    `json:"attempts"`
	Message  string `json:"message"`
}

type Record struct {
	Time    int64  `json:"t"`
	Code    string `json:"code"`
	OK      bool   `json:"ok"`
	Message string `json:"message"`
}

type ProvisionData struct {
	Concurrency int      `json:"concurrency"`
	RetryOnce   bool     `json:"retryOnce"`
	History     []Record `json:"history"`
}

func ReadProvisionData(ctx context.Context) (ProvisionData, error) {
	var response ProvisionData
	err := mygo.Native(plugin).Call(ctx, "provisionData", nil, &response)
	return response, err
}

func Scan(ctx context.Context, id string) ([]Device, error) {
	var response struct {
		Devices []Device `json:"devices"`
	}
	err := mygo.Native(plugin).Call(ctx, "scan", map[string]string{"id": id}, &response)
	return response.Devices, err
}

func Provision(ctx context.Context, request ProvisionRequest) ([]Result, error) {
	var response struct {
		Results []Result `json:"results"`
	}
	err := mygo.Native(plugin).Call(ctx, "provision", request, &response)
	return response.Results, err
}

func Cancel(ctx context.Context, id string) error {
	return mygo.Native(plugin).Call(ctx, "cancel", map[string]string{"id": id}, nil)
}
