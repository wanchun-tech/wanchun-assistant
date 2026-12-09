package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strings"

	"github.com/egoist/mygo"
	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"

	"wanchun.local/mygo-preview/internal/scanner"
)

func main() {
	if runtime.GOOS != "android" {
		log.Fatal("万椿入库预览需要 Android")
	}
	mygo.App.WhenReady(func() {
		mygo.NewWindow(mygo.WindowOptions{
			Title:   "万椿入库预览",
			Content: ui.View(inventoryView),
		})
	})
	if err := mygo.App.Run(); err != nil {
		log.Fatal(err)
	}
}

func nextSlot(w *workbook) int {
	if w == nil {
		return -1
	}
	return slices.IndexFunc(w.slots, func(s slot) bool { return s.code == "" })
}

func inventoryView() {
	current := ui.NewSignal[*workbook](nil)
	code := ui.NewSignal("")
	status := ui.NewSignal("请选择一份 XLSX 表格")
	busy := ui.NewSignal(false)
	showDevices := ui.NewSignal(false)
	view := ui.Current()

	run := func(pending string, operation func() (string, error), apply func(string)) {
		if busy.Get() {
			return
		}
		busy.Set(true)
		status.Set(pending)
		go func() {
			value, err := operation()
			view.Post(func() {
				busy.Set(false)
				if err != nil {
					status.Set(err.Error())
					return
				}
				apply(value)
			})
		}()
	}

	doImport := func() {
		var imported *workbook
		run("正在选择表格", func() (string, error) {
			w, err := pickWorkbook()
			imported = w
			return "", err
		}, func(string) {
			if imported == nil {
				status.Set("已取消导入")
				return
			}
			current.Set(imported)
			code.Set("")
			status.Set("已导入表格")
		})
	}
	doScan := func() {
		run("正在打开相机", func() (string, error) {
			raw, err := scanner.Read(context.Background())
			if err != nil {
				return "", fmt.Errorf("扫码失败：%w", err)
			}
			return deviceCode(raw), nil
		}, func(value string) {
			if value == "" {
				status.Set("未取得设备编码")
				return
			}
			code.Set(value)
			status.Set("已识别二维码，请确认填入")
		})
	}
	confirm := func() {
		w := current.Get()
		index := nextSlot(w)
		value := strings.TrimSpace(code.Get())
		if busy.Get() || index < 0 || value == "" {
			return
		}
		if slices.ContainsFunc(w.slots, func(s slot) bool { return s.code == value }) {
			status.Set("该设备编码已在当前表格中")
			return
		}
		updated := *w
		updated.slots = slices.Clone(w.slots)
		updated.slots[index].code = value
		updated.slots[index].changed = true
		current.Set(&updated)
		code.Set("")
		status.Set(fmt.Sprintf("已填入第 %d 行：%s", updated.slots[index].row, value))
	}
	doExport := func() {
		w := current.Get()
		if w == nil {
			return
		}
		run("正在生成并重读导出文件", func() (string, error) {
			saved, err := saveWorkbook(w)
			if err != nil {
				return "", fmt.Errorf("导出失败：%w", err)
			}
			return saved, nil
		}, func(saved string) {
			if saved == "" {
				status.Set("已取消保存")
				return
			}
			status.Set("已导出，导出副本重读一致")
		})
	}
	unavailable := func() bool { return busy.Get() || nextSlot(current.Get()) < 0 }

	ui.ScrollView().Style(s.Width(s.Fill), s.Height(s.Fill)).Children(func() {
		ui.Column().Style(s.Width(s.Fill), s.Padding(20), s.Gap(14)).Children(func() {
			ui.Show(showDevices, func() {
				deviceTools(func() []string {
					var codes []string
					if w := current.Get(); w != nil {
						for _, slot := range w.slots {
							codes = append(codes, slot.code)
						}
					}
					return codes
				}, func() { showDevices.Set(false) })
			}, func() {
				ui.Button("设备发现与配网").Disabled(busy).OnClick(func() { showDevices.Set(true) })
				ui.Text("万椿入库预览").Style(s.FontSize(24), s.FontWeight(s.Bold))
				ui.Button("导入 XLSX").Style(s.MinHeight(48)).Disabled(busy).OnClick(doImport)
				ui.Text(func() string {
					if w := current.Get(); w != nil {
						filled := 0
						for _, slot := range w.slots {
							if slot.code != "" {
								filled++
							}
						}
						return fmt.Sprintf("%s\n%s · 已登记 %d / %d", w.name, w.sheet, filled, len(w.slots))
					}
					return "尚未导入表格"
				})
				ui.Text(func() string {
					w := current.Get()
					if index := nextSlot(w); index >= 0 {
						slot := w.slots[index]
						return fmt.Sprintf("下一位置 · 第 %d 行 · %s", slot.row, strings.TrimSpace(slot.room+" "+slot.bed))
					}
					if w != nil {
						return "所有位置已填满"
					}
					return ""
				})
				ui.Button("扫描二维码").Style(s.MinHeight(48)).Disabled(unavailable).OnClick(doScan)
				ui.TextInput(code).Placeholder("设备编码").Label("设备编码").Disabled(unavailable).Style(s.MinHeight(48))
				ui.PrimaryButton("确认填入").Style(s.MinHeight(48)).Disabled(func() bool {
					return unavailable() || strings.TrimSpace(code.Get()) == ""
				}).OnClick(confirm)
				ui.Button("导出 XLSX").Style(s.MinHeight(48)).Disabled(func() bool {
					return busy.Get() || current.Get() == nil
				}).OnClick(doExport)
				ui.Text(status)
			})
		})
	})
}

func pickWorkbook() (*workbook, error) {
	paths, err := mygo.Dialog.Open(mygo.OpenDialogOptions{
		Filters: []mygo.FileFilter{{Name: "Excel 工作簿", Extensions: []string{"xlsx"}}},
	})
	if err != nil {
		return nil, fmt.Errorf("选择文件失败：%w", err)
	}
	if len(paths) == 0 {
		return nil, nil
	}
	for _, path := range paths {
		defer os.Remove(filepath.Dir(path))
		defer os.Remove(path)
	}
	file, err := os.Open(paths[0])
	if err != nil {
		return nil, fmt.Errorf("读取文件失败：%w", err)
	}
	defer file.Close()
	data, err := io.ReadAll(io.LimitReader(file, fileLimit+1))
	if err != nil {
		return nil, fmt.Errorf("读取文件失败：%w", err)
	}
	name := filepath.Base(paths[0])
	if !strings.EqualFold(filepath.Ext(name), ".xlsx") {
		return nil, errors.New("请选择扩展名为 .xlsx 的文件")
	}
	w, err := readWorkbook(name, data)
	if err != nil {
		return nil, fmt.Errorf("导入失败：%w", err)
	}
	return w, nil
}

func saveWorkbook(w *workbook) (string, error) {
	cache, err := mygo.App.Path(mygo.PathCache)
	if err != nil {
		return "", err
	}
	if err := os.MkdirAll(cache, 0o700); err != nil {
		return "", err
	}
	dir, err := os.MkdirTemp(cache, "xlsx-")
	if err != nil {
		return "", err
	}
	defer os.Remove(dir)
	name := strings.TrimSuffix(w.name, filepath.Ext(w.name)) + "-已填写.xlsx"
	path := filepath.Join(dir, name)
	defer os.Remove(path)
	data, err := w.export()
	if err != nil {
		return "", err
	}
	if err := os.WriteFile(path, data, 0o600); err != nil {
		return "", err
	}
	reread, err := os.ReadFile(path)
	if err != nil {
		return "", err
	}
	if err := w.verifyExport(name, reread); err != nil {
		return "", fmt.Errorf("重读失败：%w", err)
	}
	return mygo.Dialog.SaveCopy(path, name)
}
