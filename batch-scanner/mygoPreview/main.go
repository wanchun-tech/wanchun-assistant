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
		var win *mygo.Window
		win = mygo.NewWindow(mygo.WindowOptions{
			Title:   "万椿设备调试助手",
			Content: ui.View(func() { appView(func() *mygo.Window { return win }) }),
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

func duplicateRegistration(w *workbook, value string) string {
	if w == nil || value == "" {
		return ""
	}
	index := slices.IndexFunc(w.slots, func(s slot) bool { return s.code == value })
	if index < 0 {
		return ""
	}
	registered := w.slots[index]
	return fmt.Sprintf("该编码已在第 %d 行 · %s", registered.row, registered.locationLabel())
}

func registrationRaw(value, scanned string) string {
	if scanned != "" && deviceCode(scanned) == value {
		return scanned
	}
	return value
}

func registrationEditor(candidate scanCandidate, table func() *workbook, unavailable func() bool,
	retry func(), confirm func(string, string),
) {
	value := func() string { return strings.TrimSpace(candidate.code.Get()) }
	problem := ui.NewMemo(func() string { return duplicateRegistration(table(), value()) })
	ui.TextInput(candidate.code).Placeholder("设备编码").Label("设备编码").Disabled(unavailable).Style(s.MinHeight(48))
	ui.Show(func() bool { return problem.Get() != "" }, func() {
		ui.Text(problem).Style(s.FontSize(14), s.TextColor(s.Palette.Danger))
	})
	blocked := func() bool { return unavailable() || value() == "" || problem.Get() != "" }
	bindConfirm := func(button ui.Element) ui.Element {
		return button.Disabled(blocked).OnClick(func() {
			if !blocked() {
				code := value()
				confirm(code, registrationRaw(code, candidate.raw.Get()))
			}
		})
	}
	if retry == nil {
		bindConfirm(action("确认填入"))
		return
	}
	actionPair(func() ui.Element {
		return quietAction("重新识别").Disabled(unavailable).OnClick(func() {
			if !unavailable() {
				retry()
			}
		})
	}, func() ui.Element { return bindConfirm(primaryAction("确认填入")) })
}

func inventoryView(window func() *mygo.Window, current *ui.Signal[*workbook], visible func() bool, f *field, startCamera *func()) {
	tables := f.tables
	selected := ui.NewSignal(-1)
	ready := ui.NewSignal(false)
	status := ui.NewSignal("请选择一份 XLSX 表格")
	busy := f.busy
	showCreate := ui.NewSignal(false)
	deleteID := ui.NewSignal("")
	store := f.store
	imageCandidate := scanCandidate{raw: ui.NewSignal(""), code: ui.NewSignal(""), feedback: func() {
		if !f.site.MuteVibration {
			mygo.Haptics.Light()
		}
	}}
	cameraOpen := ui.NewSignal(false)
	position := ui.NewMemo(func() *scanPosition {
		w := current.Get()
		if index := nextSlot(w); index >= 0 {
			return &scanPosition{table: w, index: index}
		}
		return nil
	})
	imageChoices := ui.NewSignalFunc([]scanner.Choice(nil), nil)
	var imageGeneration uint64
	closeCamera := func() {
		if cameraOpen.Get() {
			cameraOpen.Set(false)
			status.Set("已关闭相机")
		}
	}
	ui.Watch(visible, func(isVisible, _ bool) {
		if !isVisible {
			imageGeneration++
			closeCamera()
		}
	})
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

	selectTable := func(index int, w *workbook) {
		closeCamera()
		current.Set(w)
		selected.Set(index)
		imageCandidate.clear()
		imageChoices.Set(nil)
	}
	addTable := func(pending string, load func() (*workbook, error)) {
		closeCamera()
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
		closeCamera()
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
	f.reopen = openTable
	initialize := func() {
		var loaded []savedTable
		run("正在读取登记进度", func() (string, error) {
			var err error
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
	applyScan := func(raw string) {
		if strings.TrimSpace(raw) == "" {
			status.Set("已取消扫码")
			return
		}
		if !imageCandidate.show(raw) {
			status.Set("未取得设备编码")
			return
		}
		status.Set("已识别二维码或条形码，请核对位置与编码")
	}
	doScanImage := func() {
		generation := imageGeneration
		imageChoices.Set(nil)
		imageCandidate.clear()
		var group []scanner.Choice
		var scanErr error
		run("请选择二维码或条形码图片", func() (string, error) {
			raw, g, err := scanner.ReadImage(context.Background())
			group = g
			scanErr = err
			return raw, nil
		}, func(raw string) {
			if !visible() || imageGeneration != generation {
				status.Set("已取消扫码")
				return
			}
			if scanErr != nil {
				status.Set(fmt.Sprintf("扫码失败：%v", scanErr))
				return
			}
			if len(group) > 1 {
				imageChoices.Set(group)
				status.Set("图片中有多个码，请点选")
				return
			}
			applyScan(raw)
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
			current.Set(&next)
			imageCandidate.clear()
			if value != "" && position.Get() != nil {
				feedback(f.site, position.Get().label())
			}
			if cameraOpen.Get() {
				if position.Get() == nil {
					cameraOpen.Set(false)
				} else {
					message += "。请对准下一设备的二维码或条形码。"
				}
			}
			status.Set(message)
		})
	}
	confirmRegistration := func(target *scanPosition, value, raw string) {
		if !visible() || busy.Get() || !target.matches(current.Get()) || value == "" {
			return
		}
		if problem := duplicateRegistration(target.table, value); problem != "" {
			status.Set(problem)
			return
		}
		row := target.table.slots[target.index].row
		changeRegistration(target.index, value, raw, fmt.Sprintf("已填入第 %d 行：%s", row, value), time.Now().UnixMilli())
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
		closeCamera()
		changeRegistration(last, "", "", "已撤销上一条登记", 0)
	}
	deleteTable := func() {
		index := selected.Get()
		existing := tables.Get()
		if busy.Get() || index < 0 || deleteID.Get() != existing[index].ID {
			return
		}
		closeCamera()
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
		closeCamera()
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
	unavailable := func() bool { return busy.Get() || position.Get() == nil }

	var scannerCard ui.Element
	*startCamera = func() {
		scannerCard.ScrollIntoView(ui.ScrollIntoViewOptions{Align: s.Start})
		if !unavailable() && visible() && !cameraOpen.Get() {
			status.Set("正在准备相机…")
			cameraOpen.Set(true)
		}
	}
	pageTitle("设备入库")
	f.scanSettings()
	f.importPanel(addTable)
	caption(func() string { return fmt.Sprintf("%d 张表", len(tables.Get())) })
	ui.Show(func() bool { return !cameraOpen.Get() }, func() {
		sectionCard("当前表格", func() {
			cardTitle(func() string {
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
			ui.Show(func() bool { return current.Get() != nil && position.Get() == nil }, func() {
				caption("所有位置已填满")
			})
		})
	})
	showAudit := ui.NewSignal(false)
	quietAction("检查当前表格").OnClick(func() { showAudit.Set(!showAudit.Get()) })
	ui.Show(showAudit, func() {
		caption(func() string {
			w := current.Get()
			if w == nil {
				return "请先选择表格"
			}
			var lines []string
			seen := map[string]int{}
			all := f.spots()
			for _, s := range w.slots {
				k := normalizedCode(s.code)
				var issue string
				switch {
				case k == "":
					issue = "未登记"
				case all[k].kind == "位置冲突":
					issue = "位置冲突"
				case seen[k] != 0:
					issue = fmt.Sprintf("与第 %d 行重复", seen[k])
				case s.room == "":
					issue = "位置待补"
				case model(k) == "仅登记":
					issue = "仅登记，请核对型号或编码格式"
				}
				seen[k] = s.row
				if issue != "" {
					lines = append(lines, fmt.Sprintf("第 %d 行 %s %s %s", s.row, s.room, k, issue))
				}
			}
			if len(lines) == 0 {
				return "未发现空缺、重复或位置冲突"
			}
			return strings.Join(lines, "\n")
		})
	})
	scannerCard = sectionCard("扫码登记", func() {
		ui.Show(func() bool { return position.Get() != nil }, func() {
			cardTitle(func() string { return position.Get().label() })
		})
		caption(status)
		ui.Show(func() bool { return !cameraOpen.Get() }, func() {
			primaryAction("扫描二维码或条形码").Disabled(unavailable).OnClick(*startCamera)
			action("从图片识别二维码或条形码").Disabled(unavailable).OnClick(doScanImage)
			choicePanel(imageChoices, applyScan, func() { status.Set("已取消选择") })
			ui.Show(func() bool { return len(imageChoices.Get()) == 0 }, func() {
				registrationEditor(imageCandidate, current.Get, unavailable, nil, func(value, raw string) {
					confirmRegistration(position.Get(), value, raw)
				})
			})
		})
		active := func() bool { return visible() && cameraOpen.Get() && position.Get() != nil }
		ui.Show(active, func() {
			cameraScanPanel(window, position, active, busy, status, closeCamera, confirmRegistration, f.site)
		})
		quietAction("撤销上一条").Disabled(func() bool {
			return busy.Get() || selected.Get() < 0 || lastRegistration(tables.Get()[selected.Get()]) < 0
		}).OnClick(undo)
	})
	sectionCard("表格管理", func() {
		ui.Show(func() bool { return !ready.Get() && !busy.Get() }, func() {
			action("重试读取表格").OnClick(initialize)
		})
		storageUnavailable := func() bool { return busy.Get() || !ready.Get() }
		actionPair(func() ui.Element {
			return action("导入内置示例（调试）").Disabled(storageUnavailable).OnClick(func() {
				addTable("正在导入示例", func() (*workbook, error) { return readWorkbook("demo.xlsx", demoWorkbook) })
			})
		}, func() ui.Element {
			return action("建表").Disabled(storageUnavailable).OnClick(func() { showCreate.Set(!showCreate.Get()) })
		})
		ui.Show(showCreate, func() { createTableForm(addTable, busy) })
		ui.Show(func() bool { return len(tables.Get()) > 0 }, func() { cardTitle("切换表格") })
		ui.For(tables, func(table savedTable) string { return table.ID }, func(table savedTable) {
			actionRow(table.Name).Disabled(func() bool {
				index := selected.Get()
				return busy.Get() || (index >= 0 && tables.Get()[index].ID == table.ID)
			}).OnClick(func() {
				index := slices.IndexFunc(tables.Get(), func(item savedTable) bool { return item.ID == table.ID })
				if index >= 0 {
					openTable(index)
				}
			})
		})
		dangerAction("删除当前表格").Disabled(func() bool {
			return busy.Get() || selected.Get() < 0
		}).OnClick(func() { deleteID.Set(tables.Get()[selected.Get()].ID) })
		ui.Show(func() bool {
			index := selected.Get()
			return index >= 0 && deleteID.Get() == tables.Get()[index].ID
		}, func() {
			ui.Text("删除此表及其登记进度？")
			dangerAction("确认删除").Disabled(busy).OnClick(deleteTable)
			action("取消删除").Disabled(busy).OnClick(func() { deleteID.Set("") })
		})
	})
	sectionCard("导出", func() {
		actionRow("保存到下载").Disabled(func() bool {
			return busy.Get() || current.Get() == nil
		}).OnClick(func() { doExport(false, true) })
		actionRow("导出 XLSX 到其他位置").Disabled(func() bool {
			return busy.Get() || current.Get() == nil
		}).OnClick(func() { doExport(false, false) })
		actionRow("分享 XLSX").Disabled(func() bool {
			return busy.Get() || current.Get() == nil
		}).OnClick(func() { doExport(true, false) })
	})
	initialize()
}

func pickMapped(saved bool, m mapping) (*workbook, error) {
	cache, err := mygo.App.Path(mygo.PathCache)
	if err != nil {
		return nil, err
	}
	dir, err := os.MkdirTemp(cache, "xlsx-read-")
	if err != nil {
		return nil, err
	}
	defer os.RemoveAll(dir)
	path := filepath.Join(dir, "import.xlsx")
	name, err := documents.PickWorkbook(context.Background(), path, fileLimit, saved)
	if err != nil || name == "" {
		return nil, err
	}
	return readMapped(path, name, m)
}

func readPickedWorkbook(path, name string) (*workbook, error) {
	return readMapped(path, name, mapping{})
}
func readMapped(path, name string, m mapping) (*workbook, error) {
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
	w, err := mappedWorkbook(name, data, m)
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
