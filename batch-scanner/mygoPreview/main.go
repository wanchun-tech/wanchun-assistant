package main

import (
	"context"
	_ "embed"
	"errors"
	"fmt"
	"io"
	"log"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"time"

	"github.com/egoist/mygo"
	s "github.com/egoist/mygo/style"
	"github.com/egoist/mygo/ui"

	"wanchun.local/mygo-preview/internal/devices"
	"wanchun.local/mygo-preview/internal/documents"
	"wanchun.local/mygo-preview/internal/scanner"
)

//go:embed demo.xlsx
var demoWorkbook []byte

func main() {
	if runtime.GOOS != "android" {
		log.Fatal("万椿设备调试助手需要 Android")
	}
	mygo.App.WhenReady(func() {
		mygo.NewWindow(mygo.WindowOptions{
			Title:   "万椿设备调试助手",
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
	tables := ui.NewSignalFunc([]savedTable(nil), nil)
	selected := ui.NewSignal(-1)
	ready := ui.NewSignal(false)
	code := ui.NewSignal("")
	status := ui.NewSignal("请选择一份 XLSX 表格")
	busy := ui.NewSignal(false)
	showDevices := ui.NewSignal(false)
	showCreate := ui.NewSignal(false)
	deleteID := ui.NewSignal("")
	var store tableStore
	var scanned string
	view := ui.Current()
	buildUpdateBar := updateBar(view)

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

	selectTable := func(index int, w *workbook) {
		current.Set(w)
		selected.Set(index)
		scanned = ""
		code.Set("")
	}
	addTable := func(pending string, load func() (*workbook, error)) {
		var imported *workbook
		var updated []savedTable
		existing := tables.Get()
		run(pending, func() (string, error) {
			var err error
			imported, err = load()
			if err != nil || imported == nil {
				return "", err
			}
			updated, err = store.add(existing, imported)
			return "", err
		}, func(string) {
			if imported == nil {
				status.Set("已取消导入")
				return
			}
			tables.Set(updated)
			selectTable(len(updated)-1, imported)
			showCreate.Set(false)
			status.Set("表格已保存")
		})
	}
	openTable := func(index int) {
		table := tables.Get()[index]
		var w *workbook
		run("正在读取表格", func() (string, error) {
			var err error
			w, err = store.open(table)
			return "", err
		}, func(string) {
			selectTable(index, w)
			status.Set("已切换表格")
		})
	}
	initialize := func() {
		var loaded []savedTable
		run("正在读取登记进度", func() (string, error) {
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			defer cancel()
			dir, err := devices.FilesDirectory(ctx)
			if err != nil {
				return "", err
			}
			if !filepath.IsAbs(dir) {
				return "", errors.New("应用存储目录无效")
			}
			store = tableStore(filepath.Join(dir, "offline_tables"))
			loaded, err = store.load()
			return "", err
		}, func(string) {
			tables.Set(loaded)
			ready.Set(true)
			status.Set("请选择一份 XLSX 表格")
			if len(loaded) > 0 {
				openTable(0)
			}
		})
	}
	doScan := func(fromImage bool) {
		pending := "正在打开相机"
		if fromImage {
			pending = "请选择二维码图片"
		}
		run(pending, func() (string, error) {
			raw, err := scanner.Read(context.Background(), fromImage)
			if err != nil {
				return "", fmt.Errorf("扫码失败：%w", err)
			}
			return raw, nil
		}, func(raw string) {
			if raw == "" {
				status.Set("已取消扫码")
				return
			}
			value := deviceCode(raw)
			if value == "" {
				status.Set("未取得设备编码")
				return
			}
			scanned = raw
			code.Set(value)
			status.Set("已识别二维码，请确认填入")
		})
	}
	changeRegistration := func(index int, value, raw, message string, timestamp int64) {
		tableIndex := selected.Get()
		updated := updateSlot(tables.Get(), tableIndex, index, value, raw, timestamp)
		next := *current.Get()
		next.slots = slices.Clone(next.slots)
		slot := &next.slots[index]
		slot.code, slot.changed = value, value != slot.originalCode
		run("正在保存登记进度", func() (string, error) {
			return "", store.save(updated)
		}, func(string) {
			tables.Set(updated)
			selectTable(tableIndex, &next)
			status.Set(message)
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
		raw := value
		if scanned != "" && deviceCode(scanned) == value {
			raw = scanned
		}
		changeRegistration(index, value, raw, fmt.Sprintf("已填入第 %d 行：%s", w.slots[index].row, value), time.Now().UnixMilli())
	}
	undo := func() {
		index := selected.Get()
		if busy.Get() || index < 0 {
			return
		}
		last := lastRegistration(tables.Get()[index])
		if last < 0 {
			status.Set("没有可撤销的登记")
			return
		}
		changeRegistration(last, "", "", "已撤销上一条登记", 0)
	}
	deleteTable := func() {
		index := selected.Get()
		existing := tables.Get()
		if busy.Get() || index < 0 || deleteID.Get() != existing[index].ID {
			return
		}
		id := existing[index].ID
		updated := slices.Delete(slices.Clone(existing), index, index+1)
		run("正在删除表格", func() (string, error) {
			if err := store.save(updated); err != nil {
				return "", err
			}
			_ = os.Remove(filepath.Join(string(store), "sources", id+".xlsx"))
			return "", nil
		}, func(string) {
			deleteID.Set("")
			selectTable(-1, nil)
			tables.Set(updated)
			status.Set("已删除表格")
			if len(updated) > 0 {
				openTable(min(index, len(updated)-1))
			}
		})
	}
	doExport := func(share, downloads bool) {
		w := current.Get()
		if w == nil {
			return
		}
		run("正在生成并重读导出文件", func() (string, error) {
			saved, err := saveWorkbook(w, share, downloads)
			if err != nil {
				return "", fmt.Errorf("导出失败：%w", err)
			}
			return saved, nil
		}, func(saved string) {
			if saved == "" {
				status.Set("已取消保存")
				return
			}
			if share {
				status.Set("已打开系统分享界面")
				return
			}
			if downloads {
				status.Set("已保存到下载，导出副本重读一致")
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
				ui.Button("批量配网").Disabled(busy).OnClick(func() { showDevices.Set(true) })
				ui.Text("批量入库").Style(s.FontSize(24), s.FontWeight(s.Bold))
				buildUpdateBar()
				ui.Text(func() string { return fmt.Sprintf("%d 张表", len(tables.Get())) })
				ui.Show(func() bool { return !ready.Get() && !busy.Get() }, func() {
					ui.Button("重试读取表格").OnClick(initialize)
				})
				storageUnavailable := func() bool { return busy.Get() || !ready.Get() }
				ui.Button("导入 Excel").Disabled(storageUnavailable).OnClick(func() {
					addTable("正在选择表格", pickWorkbook)
				})
				ui.Button("导入本应用保存的表格").Disabled(storageUnavailable).OnClick(func() {
					addTable("正在读取下载目录中的导出表格", pickSavedWorkbook)
				})
				ui.Button("导入内置示例（调试）").Disabled(storageUnavailable).OnClick(func() {
					addTable("正在导入示例", func() (*workbook, error) { return readWorkbook("demo.xlsx", demoWorkbook) })
				})
				ui.Button("建表").Disabled(storageUnavailable).OnClick(func() { showCreate.Set(!showCreate.Get()) })
				ui.Show(showCreate, func() { createTableForm(addTable, busy) })
				ui.For(tables, func(table savedTable) string { return table.ID }, func(table savedTable) {
					ui.Button(table.Name).Disabled(func() bool {
						index := selected.Get()
						return busy.Get() || (index >= 0 && tables.Get()[index].ID == table.ID)
					}).OnClick(func() {
						index := slices.IndexFunc(tables.Get(), func(item savedTable) bool { return item.ID == table.ID })
						if index >= 0 {
							openTable(index)
						}
					})
				})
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
				ui.Button("扫描二维码").Style(s.MinHeight(48)).Disabled(unavailable).OnClick(func() { doScan(false) })
				ui.Button("从图片识别二维码").Disabled(unavailable).OnClick(func() { doScan(true) })
				ui.TextInput(code).Placeholder("设备编码").Label("设备编码").Disabled(unavailable).Style(s.MinHeight(48))
				ui.PrimaryButton("确认填入").Style(s.MinHeight(48)).Disabled(func() bool {
					return unavailable() || strings.TrimSpace(code.Get()) == ""
				}).OnClick(confirm)
				ui.Button("撤销上一条").Disabled(func() bool {
					return busy.Get() || selected.Get() < 0 || lastRegistration(tables.Get()[selected.Get()]) < 0
				}).OnClick(undo)
				ui.Button("保存到下载").Style(s.MinHeight(48)).Disabled(func() bool {
					return busy.Get() || current.Get() == nil
				}).OnClick(func() { doExport(false, true) })
				ui.Button("导出 XLSX 到其他位置").Disabled(func() bool {
					return busy.Get() || current.Get() == nil
				}).OnClick(func() { doExport(false, false) })
				ui.Button("分享 XLSX").Disabled(func() bool {
					return busy.Get() || current.Get() == nil
				}).OnClick(func() { doExport(true, false) })
				ui.Button("删除当前表格").Disabled(func() bool {
					return busy.Get() || selected.Get() < 0
				}).OnClick(func() { deleteID.Set(tables.Get()[selected.Get()].ID) })
				ui.Show(func() bool {
					index := selected.Get()
					return index >= 0 && deleteID.Get() == tables.Get()[index].ID
				}, func() {
					ui.Text("删除此表及其登记进度？")
					ui.Button("确认删除").Disabled(busy).OnClick(deleteTable)
					ui.Button("取消删除").Disabled(busy).OnClick(func() { deleteID.Set("") })
				})
				ui.Text(status)
			})
		})
	})
	initialize()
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
	return readPickedWorkbook(paths[0], filepath.Base(paths[0]))
}

func pickSavedWorkbook() (*workbook, error) {
	cache, err := mygo.App.Path(mygo.PathCache)
	if err != nil {
		return nil, err
	}
	dir, err := os.MkdirTemp(cache, "xlsx-read-")
	if err != nil {
		return nil, err
	}
	defer os.RemoveAll(dir)
	path := filepath.Join(dir, "download.xlsx")
	name, err := documents.PickSavedWorkbook(context.Background(), path, fileLimit)
	if err != nil || name == "" {
		return nil, err
	}
	return readPickedWorkbook(path, name)
}

func readPickedWorkbook(path, name string) (*workbook, error) {
	file, err := os.Open(path)
	if err != nil {
		return nil, fmt.Errorf("读取文件失败：%w", err)
	}
	defer file.Close()
	data, err := io.ReadAll(io.LimitReader(file, fileLimit+1))
	if err != nil {
		return nil, fmt.Errorf("读取文件失败：%w", err)
	}
	if !strings.EqualFold(filepath.Ext(name), ".xlsx") {
		return nil, errors.New("请选择扩展名为 .xlsx 的文件")
	}
	w, err := readWorkbook(name, data)
	if err != nil {
		return nil, fmt.Errorf("导入失败：%w", err)
	}
	return w, nil
}

func saveWorkbook(w *workbook, share, downloads bool) (string, error) {
	cache, err := mygo.App.Path(mygo.PathCache)
	if err != nil {
		return "", err
	}
	if share {
		cache = filepath.Join(cache, "wanchun-share")
		entries, _ := os.ReadDir(cache)
		for _, entry := range entries {
			if info, err := entry.Info(); err == nil && strings.HasPrefix(entry.Name(), "xlsx-") && time.Since(info.ModTime()) > 24*time.Hour {
				_ = os.RemoveAll(filepath.Join(cache, entry.Name()))
			}
		}
	}
	if err := os.MkdirAll(cache, 0o700); err != nil {
		return "", err
	}
	dir, err := os.MkdirTemp(cache, "xlsx-")
	if err != nil {
		return "", err
	}
	keep := false
	defer func() {
		if !keep {
			_ = os.RemoveAll(dir)
		}
	}()
	name := exportName(w.name)
	path := filepath.Join(dir, name)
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
	if share {
		if err := mygo.Share(mygo.ShareOptions{Files: []string{path}}); err != nil {
			return "", err
		}
		keep = true
		return name, nil
	}
	return documents.SaveWorkbook(context.Background(), path, downloads)
}
