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
	Network     string `json:"network,omitempty"`
	Site        string
	TableCodes  map[string]string `json:"tableCodes,omitempty"`
	Labels      map[string]string `json:"labels,omitempty"`
	Batch       bool              `json:"batch,omitempty"`
	ID          string            `json:"id"`
	Addresses   []string          `json:"addresses"`
	RetryOnce   bool              `json:"retryOnce"`
	Concurrency int               `json:"concurrency"`
}

type Result struct {
	Address  string `json:"address"`
	OK       bool   `json:"ok"`
	Attempts int    `json:"attempts"`
	Message  string `json:"message"`
}

type Record struct {
	SSID     string
	Attempts int
	Label    string `json:"label"`
	Time     int64  `json:"t"`
	Code     string `json:"code"`
	OK       bool   `json:"ok"`
	Message  string `json:"message"`
}

type ProvisionData struct {
	Networks    []string `json:"networks"`
	SSID        string   `json:"ssid"`
	Concurrency int      `json:"concurrency"`
	RetryOnce   bool     `json:"retryOnce"`
	Latest      []Record `json:"latest"`
	History     []Record `json:"history"`
}

func ReadProvisionData(ctx context.Context, site string) (ProvisionData, error) {
	var response ProvisionData
	err := mygo.Native(plugin).Call(ctx, "provisionData", map[string]string{"Site": site}, &response)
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

type Progress struct {
	Address string `json:"address"`
	Message string `json:"message"`
}

func ReadProgress(ctx context.Context, id string) ([]Progress, error) {
	var response struct {
		Progress []Progress `json:"progress"`
	}
	err := mygo.Native(plugin).Call(ctx, "progress", map[string]string{"id": id}, &response)
	return response.Progress, err
}

func ClearHistory(ctx context.Context, site string) error {
	return mygo.Native(plugin).Call(ctx, "clearHistory", map[string]string{"Site": site}, nil)
}

func SaveSettings(ctx context.Context, request ProvisionRequest) error {
	return mygo.Native(plugin).Call(ctx, "saveSettings", request, nil)
}
