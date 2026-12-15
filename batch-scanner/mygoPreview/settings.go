package main

import (
	_ "embed"
	"encoding/json"
	"fmt"
	"strconv"
	"strings"

	"github.com/egoist/mygo/ui"
)

//go:embed mygo.json
var manifestJSON []byte

// appVersion reads the release version from mygo.json, the same file the
// packaging script stamps into the APK, so the settings page cannot show a
// number that a release has moved past.
func appVersion() string {
	var manifest struct {
		Version string `json:"version"`
	}
	if err := json.Unmarshal(manifestJSON, &manifest); err != nil {
		return ""
	}
	return manifest.Version
}

// appBuildNumber mirrors the version code package.ps1 derives from the
// version: major * 10000 + minor * 100 + patch.
func appBuildNumber(version string) (int, bool) {
	parts := strings.Split(version, ".")
	if len(parts) != 3 {
		return 0, false
	}
	numbers := make([]int, len(parts))
	for i, part := range parts {
		number, err := strconv.Atoi(part)
		if err != nil || number < 0 {
			return 0, false
		}
		numbers[i] = number
	}
	return numbers[0]*10000 + numbers[1]*100 + numbers[2], true
}

func settingsView() {
	pageTitle("设置")
	// The update bar checks the channel once when it is created, so building it
	// here keeps the check on startup now that it no longer lives on the
	// inventory page.
	if strings.Contains(string(manifestJSON), "com.piliang.batch.acceptance") {
		sectionCard("本地验收版", func() { caption("独立安装，数据与正式版分开保存。请通过本地安装包更新。") })
	} else {
		sectionCard("应用更新", updateBar(ui.Current()))
	}
	sectionCard("关于", func() {
		version := appVersion()
		switch build, ok := appBuildNumber(version); {
		case version == "":
			caption("版本信息不可用")
		case !ok:
			cardTitle("当前版本 " + version)
		default:
			cardTitle(fmt.Sprintf("当前版本 %s（构建号 %d）", version, build))
		}
	})
}
