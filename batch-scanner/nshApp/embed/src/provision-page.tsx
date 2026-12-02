import { Clipboard, safeArea, Scroll, signal, Text, View } from "nsh";
import { call, callRaw, listen } from "./bridge";
import * as M from "./model";
import { ConfirmDialog } from "./table-page";
import {
  Card,
  Chip,
  Divider,
  Field,
  Header,
  Hint,
  MessageBar,
  Modal,
  OutlineButton,
  PrimaryButton,
  Row,
  Spacer,
  TextButton,
  Title,
  Toggle,
  usePalette,
  type Palette,
} from "./ui";

const ssid = signal("");
const password = signal("");
const listText = signal("");
const tasks = signal<M.Task[]>([]);
const scanned = signal<M.ScanEntry[]>([]);
const scanning = signal(false);
const resultFilter = signal<"ALL" | "FAILED" | "NOT_FOUND">("ALL");
const running = signal(false);
const concurrency = signal(5);
const retryOnce = signal(true);
const kindFilter = signal<"" | "X1" | "L4P">("");
const floorFilter = signal("");
const roomFilter = signal("");
const logLines = signal<string[]>([]);
const messageText = signal("");
const messageIsError = signal(false);
const provisionedAt = signal<Record<string, number>>({});
const history = signal<M.ProvisionRecord[]>([]);
const pendingSingle = signal<M.ScanEntry | null>(null);
const wifiOptions = signal<string[] | null>(null);
const wifiScanning = signal(false);
const passwordVisible = signal(false);
const builtInOpen = signal(false);
const historyOpen = signal(false);
const logOpen = signal(false);
const historyFilter = signal(0);
const clearHistoryOpen = signal(false);
const catalog = signal<M.Catalog | null>(null);
const lastBatchFromScan = signal(false);
const loaded = signal(false);

let waiters = new Map<string, (result: M.ProvisionResult) => void>();

function setMessage(text: string, error = false) {
  messageText.set(text);
  messageIsError.set(error);
}

function appendLog(line: string) {
  const time = M.formatTime(Date.now(), true).slice(-8);
  logLines.set([...logLines(), `[${time}] ${line}`].slice(-300));
}

function setTask(code: string, patch: (task: M.Task) => M.Task) {
  tasks.set(tasks().map((task) => (task.code === code ? patch(task) : task)));
}

function setEntry(name: string, patch: (entry: M.ScanEntry) => M.ScanEntry) {
  scanned.set(scanned().map((entry) => (entry.name === name ? patch(entry) : entry)));
}

function floorList(): M.CatalogFloor[] {
  const data = catalog();
  return data ? data.floors : [];
}

function locationOf(name: string): M.CatalogLocation | null {
  const data = catalog();
  if (!data) return null;
  const upper = name.trim().toUpperCase();
  const flat = upper.replace(/_/g, "").replace(/-/g, "");
  return (
    data.locations.find((item) => item.code.toUpperCase() === upper) ??
    data.locations.find((item) => item.code.toUpperCase().replace(/_/g, "").replace(/-/g, "") === flat) ??
    null
  );
}

function sortedScanned(): M.ScanEntry[] {
  return [...scanned()].sort((a, b) => {
    const keyA = a.location ? a.location.sortKey : "zzz";
    const keyB = b.location ? b.location.sortKey : "zzz";
    return keyA === keyB ? a.name.localeCompare(b.name) : keyA.localeCompare(keyB);
  });
}

function visibleEntries(): M.ScanEntry[] {
  const kind = kindFilter();
  const floor = floorFilter();
  const room = roomFilter();
  if (kind === "" && floor === "" && room === "") return sortedScanned();
  return sortedScanned().filter((entry) => {
    const location = entry.location;
    if (!location) return false;
    if (kind !== "" && location.kind !== kind) return false;
    if (floor !== "" && location.floor !== floor) return false;
    if (room !== "" && location.room !== room) return false;
    return true;
  });
}

function pendingFromScan(): M.ScanEntry[] {
  const done = provisionedAt();
  return visibleEntries()
    .filter((entry) => entry.status !== "SUCCESS" && entry.status !== "RUNNING")
    .filter((entry) => done[entry.name] === undefined);
}

function roomsOfFloor(): M.CatalogRoom[] {
  const floor = floorList().find((item) => item.name === floorFilter());
  return floor ? floor.rooms : [];
}

function successCount(): number {
  return tasks().filter((task) => task.status === "SUCCESS").length;
}

function failedCount(): number {
  return tasks().filter((task) => task.status === "FAILED").length;
}

function missingCount(): number {
  return tasks().filter((task) => task.status === "NOT_FOUND").length;
}

function batchButtonLabel(): string {
  if (tasks().length === 0 || lastBatchFromScan()) {
    const count = pendingFromScan().slice(0, concurrency()).length;
    if (count > 0) return `开始批量配网（扫描列表前 ${count} 台）`;
  }
  return "开始批量配网";
}

function statusColor(c: Palette, status: M.Status): string {
  switch (status) {
    case "SUCCESS":
      return c.ok;
    case "FAILED":
      return c.error;
    case "NOT_FOUND":
      return c.warn;
    case "RUNNING":
      return c.brand;
    default:
      return c.text;
  }
}

function statusText(task: M.Task): string {
  if (task.status === "WAITING" && task.device !== "") return "待配网";
  return M.STATUS_TEXT[task.status];
}

export async function initProvisionPage() {
  listen<M.ScanHit>("ble.scan", (hit) => {
    const existing = scanned().find((entry) => entry.name === hit.name);
    const entry: M.ScanEntry = existing
      ? { ...existing, rssi: hit.rssi, location: hit.location ?? existing.location }
      : {
          name: hit.name,
          rssi: hit.rssi,
          location: hit.location,
          status: "WAITING",
          message: "",
        };
    scanned.set([...scanned().filter((item) => item.name !== hit.name), entry]);
  });
  listen<{ count: number; error: string | null }>("ble.scan.end", (end) => {
    scanning.set(false);
    const known = scanned().filter((entry) => entry.location !== null).length;
    appendLog(
      `扫描结束：发现 ${scanned().length} 台希卡立设备，其中 ${known} 台在清单里，${scanned().length - known} 台清单外`,
    );
    if (end.error) setMessage(end.error, true);
  });
  listen<{ name: string; line: string }>("ble.progress", (progress) => {
    appendLog(`  ${progress.name}: ${progress.line}`);
  });
  listen<M.ProvisionResult>("ble.result", (result) => {
    const waiter = waiters.get(result.name);
    if (waiter) {
      waiters.delete(result.name);
      waiter(result);
    }
  });

  if (loaded()) return;
  loaded.set(true);
  try {
    const prefs = await call<M.ProvisionPrefs>("prov.prefs.get");
    ssid.set(prefs.ssid);
    password.set(prefs.password);
    concurrency.set(prefs.concurrency);
    retryOnce.set(prefs.retryOnce);
    const records = await call<M.ProvisionRecord[]>("prov.history.load");
    history.set(records);
    const times: Record<string, number> = {};
    records.filter((record) => record.ok).forEach((record) => {
      times[record.c] = record.t;
    });
    provisionedAt.set(times);
    catalog.set(await call<M.Catalog>("catalog.get"));
  } catch (error) {
    setMessage(String(error), true);
  }
}

async function savePrefs(patch: Partial<M.ProvisionPrefs> & { clearWifi?: boolean }) {
  try {
    const prefs = await call<M.ProvisionPrefs>("prov.prefs.set", { prefs: patch });
    ssid.set(prefs.ssid);
    password.set(prefs.password);
    concurrency.set(prefs.concurrency);
    retryOnce.set(prefs.retryOnce);
  } catch (error) {
    setMessage(String(error), true);
  }
}

function setSsid(value: string) {
  ssid.set(value);
  void savePrefs({ ssid: value });
}

function setPassword(value: string) {
  password.set(value);
  void savePrefs({ password: value });
}

function clearWifi() {
  ssid.set("");
  password.set("");
  void savePrefs({ clearWifi: true });
}

function setConcurrency(value: number) {
  const next = Math.min(5, Math.max(1, value));
  concurrency.set(next);
  void savePrefs({ concurrency: next });
}

function setRetryOnce(value: boolean) {
  retryOnce.set(value);
  void savePrefs({ retryOnce: value });
}

async function searchWifi() {
  if (wifiScanning()) return;
  wifiScanning.set(true);
  try {
    const permission = await callRaw<{ granted: boolean }>("perm.request", { kinds: ["wifi"] });
    if (!permission.granted) {
      setMessage("没有读取 WiFi 列表的权限，只能手动输入名称", true);
      return;
    }
    const names = await call<string[]>("wifi.scan", null, 60_000);
    if (names.length > 0) {
      wifiOptions.set(names);
    } else {
      setMessage("没搜到 WiFi：确认系统定位服务已开启、手机 WiFi 已打开；也可以手动输入名称", true);
    }
  } catch (error) {
    setMessage(String(error), true);
  } finally {
    wifiScanning.set(false);
  }
}

function pickWifi(name: string) {
  setSsid(name);
  wifiOptions.set(null);
}

function loadList() {
  resultFilter.set("ALL");
  const codes = M.parseCodes(listText());
  const next = codes.map<M.Task>((code) => ({
    code,
    location: locationOf(code),
    status: "WAITING",
    message: "",
    attempts: 0,
    device: "",
  }));
  tasks.set(next);
  lastBatchFromScan.set(false);
  const known = next.filter((task) => task.location !== null).length;
  appendLog(`清单载入 ${codes.length} 台，其中 ${known} 台能对上楼层/房间/床位号`);
}

function loadCodes(codes: string[], title: string) {
  listText.set(codes.join("\n"));
  loadList();
  appendLog(`已载入内置清单：${title}（${codes.length} 台）`);
}

function scanNow(): Promise<{ count: number; error: string | null }> {
  return new Promise((resolve) => {
    const off = listen<{ count: number; error: string | null }>("ble.scan.end", (end) => {
      off();
      resolve(end);
    });
    callRaw("ble.scan.start", { durationMs: 20_000 })
      .catch((error) => {
        off();
        resolve({ count: scanned().length, error: String(error) });
      });
  });
}

async function startScan() {
  if (scanning() || running()) return;
  try {
    const status = await callRaw<{ enabled: boolean }>("ble.status");
    if (!status.enabled) {
      setMessage("手机蓝牙没开，先打开蓝牙再扫描", true);
      return;
    }
    const permission = await callRaw<{ granted: boolean }>("perm.request", { kinds: ["ble"] });
    if (!permission.granted) {
      setMessage("没有蓝牙权限，扫不到设备。请到系统设置里允许「附近的设备」。", true);
      return;
    }
    scanned.set([]);
    scanning.set(true);
    appendLog("开始扫描（约 20 秒），未配网的设备会自动广播…");
    await callRaw("ble.scan.start", { durationMs: 20_000 });
  } catch (error) {
    scanning.set(false);
    setMessage(String(error), true);
  }
}

function provisionOne(name: string): Promise<M.ProvisionResult> {
  return new Promise((resolve, reject) => {
    waiters.set(name, resolve);
    callRaw("ble.provision", {
      name,
      ssid: ssid().trim(),
      password: password(),
      retry: retryOnce(),
    }).catch((error) => {
      waiters.delete(name);
      reject(error);
    });
  });
}

function finishRun(code: string, label: string, result: M.ProvisionResult) {
  const status: M.Status = result.ok ? "SUCCESS" : "FAILED";
  setTask(code, (task) => ({ ...task, status, message: result.message }));
  setEntry(code, (entry) => ({ ...entry, status, message: result.message }));
  if (result.ok) {
    provisionedAt.set({ ...provisionedAt(), [code]: Date.now() });
  }
}

async function provisionTask(task: M.Task) {
  if (task.device === "") return;
  const index = tasks().findIndex((item) => item.code === task.code);
  if (index >= 0) {
    const current = tasks()[index];
    setTask(task.code, (item) => ({ ...item, attempts: current.attempts + 1 }));
  }
  setTask(task.code, (item) => ({ ...item, status: "RUNNING", message: "" }));
  appendLog(`▶ ${task.location ? task.location.taskLabel : task.code}（${task.code}）开始`);
  try {
    const result = await provisionOne(task.device);
    finishRun(task.code, task.location ? task.location.taskLabel : task.code, result);
    appendLog(`${result.ok ? "✔" : "✘"} ${task.location ? task.location.taskLabel : task.code} ${result.message}`);
  } catch (error) {
    setTask(task.code, (item) => ({ ...item, status: "FAILED", message: String(error) }));
    appendLog(`✘ ${task.code} ${String(error)}`);
  }
}

async function provisionSingle(entry: M.ScanEntry) {
  setEntry(entry.name, (item) => ({ ...item, status: "RUNNING", message: "" }));
  running.set(true);
  appendLog(`▶ 单台配网：${entry.location ? entry.location.shortLabel : entry.name}（${entry.name}）`);
  try {
    const result = await provisionOne(entry.name);
    finishRun(entry.name, entry.location ? entry.location.taskLabel : entry.name, result);
    appendLog(`${result.ok ? "✔" : "✘"} ${entry.location ? entry.location.shortLabel : entry.name} ${result.message}`);
  } catch (error) {
    setEntry(entry.name, (item) => ({ ...item, status: "FAILED", message: String(error) }));
  } finally {
    running.set(false);
  }
}

function requestSingle(entry: M.ScanEntry) {
  if (running()) return;
  if (ssid().trim() === "") {
    appendLog("请先填写 WiFi 名称，再给单台设备配网");
    return;
  }
  const lastOk = provisionedAt()[entry.name];
  if (lastOk !== undefined) {
    pendingSingle.set({ ...entry, message: M.formatTime(lastOk) });
  } else {
    pendingSingle.set(null);
    void provisionSingle(entry);
  }
}

async function runBatch(selected?: string[], rescan = false) {
  if (running() || scanning()) return;
  if (ssid().trim() === "") {
    setMessage("请先填写 WiFi 名称（2.4G 频段）", true);
    return;
  }
  running.set(true);
  try {
    if (rescan) {
      scanned.set([]);
      const end = await scanNow();
      if (end.error) {
        setMessage(end.error, true);
        return;
      }
    }
    if (!selected) resultFilter.set("ALL");
    if (!selected && (tasks().length === 0 || lastBatchFromScan())) {
      const codes = M.parseCodes(listText());
      if (codes.length > 0) {
        tasks.set(
          codes.map((code) => ({
            code,
            location: locationOf(code),
            status: "WAITING",
            message: "",
            attempts: 0,
            device: "",
          })),
        );
        lastBatchFromScan.set(false);
        appendLog(`清单载入 ${codes.length} 台`);
      } else {
        if (scanned().length === 0) {
          await scanNow();
          if (scanned().length === 0) {
            appendLog("没扫到任何希卡立设备，确认设备处于配网模式（未配网会自动广播）");
            running.set(false);
            return;
          }
        }
        const picked = pendingFromScan().slice(0, concurrency());
        if (picked.length === 0) {
          appendLog("扫描列表里没有待配网的设备了（都已配过或本次已成功）");
          running.set(false);
          return;
        }
        tasks.set(
          picked.map((entry) => ({
            code: entry.name,
            location: entry.location,
            status: "WAITING",
            message: "",
            attempts: 0,
            device: entry.name,
          })),
        );
        lastBatchFromScan.set(true);
        appendLog(
          `从扫描列表取前 ${picked.length} 台（并发 ${concurrency()}）：` +
            picked.map((entry) => (entry.location ? entry.location.taskLabel : entry.name)).join("、"),
        );
      }
    }

    // 按清单匹配已扫到的设备。
    const found = scanned();
    tasks.set(
      tasks().map((task) => {
        if (selected && !selected.includes(task.code)) return task;
        const upper = task.code.trim().toUpperCase();
        const flat = upper.replace(/_/g, "").replace(/-/g, "");
        const entry = found.find((item) => item.name.toUpperCase() === upper) ??
          found.find((item) => item.name.toUpperCase().replace(/_/g, "").replace(/-/g, "") === flat);
        if (!entry) {
          if (selected || task.status === "WAITING" || task.status === "NOT_FOUND") {
            return { ...task, status: "NOT_FOUND", message: "蓝牙没扫到，确认通电且在配网模式", device: "" };
          }
          return { ...task, device: "" };
        }
        return {
          ...task,
          device: entry.name,
          status: task.status === "WAITING" || task.status === "NOT_FOUND" ? "WAITING" : task.status,
          message: task.status === "NOT_FOUND" ? "" : task.message,
        };
      }),
    );

    const queue = tasks().filter((task) =>
      task.device !== "" && task.status !== "SUCCESS" && (!selected || selected.includes(task.code)),
    );
    if (queue.length === 0) {
      appendLog("没有可配网的待处理设备");
      return;
    }

    const workers = Math.min(concurrency(), queue.length);
    appendLog(`开始批量配网：${queue.length} 台，并发 ${workers}`);
    let cursor = 0;
    const runWorker = async () => {
      while (true) {
        const index = cursor++;
        const task = queue[index];
        if (!task) break;
        await provisionTask(task);
      }
    };
    await Promise.all(Array.from({ length: workers }, runWorker));
    appendLog(`批量配网结束：成功 ${successCount()}，失败 ${failedCount()}，未扫到 ${missingCount()}`);
  } catch (error) {
    setMessage(String(error), true);
  } finally {
    running.set(false);
  }
}

async function copyResults() {
  const header = `希卡立批量配网结果  ${M.formatTime(Date.now())}\nWiFi：${ssid().trim()}\n`;
  const rows = tasks()
    .map(
      (task) =>
        `${task.code}\t${task.location ? task.location.taskLabel : ""}\t${statusText(task)}\t${task.message}`,
    )
    .join("\n");
  await Clipboard.writeText(`${header}${rows}\n`);
  setMessage("结果已复制：编码 / 位置 / 状态 / 说明 四列");
}

async function openHistory() {
  try {
    history.set(await call<M.ProvisionRecord[]>("prov.history.load"));
  } catch (error) {
    setMessage(String(error), true);
  }
  historyOpen.set(true);
}

async function copyHistory() {
  const rows = history()
    .map(
      (record) =>
        `${M.formatTime(record.t)}\t${record.l}\t${record.c}\t${record.ok ? "成功" : "失败"}\t${record.m}\t${record.s}`,
    )
    .join("\n");
  await Clipboard.writeText(rows);
  setMessage("配网记录已复制：时间 / 位置 / 编码 / 结果 / 说明 / WiFi 六列");
}

async function clearHistory() {
  clearHistoryOpen.set(false);
  try {
    await callRaw("prov.history.clear");
    history.set([]);
    provisionedAt.set({});
  } catch (error) {
    setMessage(String(error), true);
  }
}

export function ProvisionPage() {
  const c = usePalette();
  const floors = floorList;

  return (
    <View style={{ flex: 1, backgroundColor: c.bg }}>
      <Header
        c={c}
        title="批量配网"
        subtitle="万椿设备调试助手 · 希卡立 X1 / L4P 蓝牙配网"
        topInset={safeArea().top}
        actions={<TextButton c={c} label="记录" onPress={() => void openHistory()} />}
      />
      <Scroll style={{ flex: 1 }} contentStyle={{ padding: 16, gap: 12, paddingBottom: 40 }}>
        <MessageBar c={c} text={messageText()} error={messageIsError()} />
        <Card c={c}>
          <Row>
            <Title c={c} style={{ flex: 1 }}>
              WiFi
            </Title>
            <TextButton c={c} label="清除" onPress={clearWifi} />
          </Row>
          <Field
            c={c}
            label="WiFi 名称（必须是 2.4G 频段）"
            value={ssid()}
            onChange={setSsid}
            autoCapitalize="none"
            trailing={
              <TextButton
                c={c}
                label={wifiScanning() ? "搜索中…" : "搜索"}
                disabled={wifiScanning()}
                onPress={() => void searchWifi()}
              />
            }
          />
          <Field
            c={c}
            label="WiFi 密码（至少 8 位）"
            value={password()}
            onChange={setPassword}
            masked={!passwordVisible()}
            autoCapitalize="none"
            trailing={
              <TextButton
                c={c}
                label={passwordVisible() ? "隐藏" : "显示"}
                onPress={() => passwordVisible.set(!passwordVisible())}
              />
            }
          />
          <Hint c={c}>填一次就保存在本机，下次自动带出。希卡立模组不支持 5G WiFi。</Hint>
        </Card>

        <Card c={c}>
          <Row>
            <Title c={c} style={{ flex: 1 }}>
              设备清单
            </Title>
            <Hint c={c}>{`${tasks().length} 台`}</Hint>
          </Row>
          <Field
            c={c}
            value={listText()}
            onChange={(value) => listText.set(value)}
            placeholder={"每行一个设备编码，也可粘贴「房间号 + 编码」两列\nX1_S01B06N772\nL4P_S02B03N466"}
            autoCapitalize="none"
            multiline={true}
            minHeight={110}
          />
          <Row style={{ gap: 8 }}>
            <OutlineButton
              c={c}
              label="内置清单"
              style={{ flex: 1 }}
              disabled={running()}
              onPress={() => builtInOpen.set(true)}
            />
            <PrimaryButton c={c} label="载入清单" style={{ flex: 1 }} disabled={running()} onPress={loadList} />
          </Row>
          <Hint c={c}>4G 机型（X1LTE / L4PLTE）不需要 WiFi，会自动跳过。</Hint>
        </Card>

        <Card c={c}>
          <Title c={c}>扫描</Title>
          <PrimaryButton
            c={c}
            label={scanning() ? "扫描中…" : "扫描设备（约 20 秒）"}
            busy={false}
            disabled={scanning() || running()}
            onPress={() => void startScan()}
          />
          <Hint c={c}>
            {scanned().length === 0
              ? "未配网的设备会自动广播；扫到后点某一台可以单独配网。"
              : `扫到 ${scanned().length} 台，点某一台单独配网，或在下面批量配网。`}
          </Hint>
        </Card>

        <If when={scanned().length > 0}>
          <Card c={c} style={{ padding: 12, gap: 8 }}>
            <Text style={{ fontSize: 13, fontWeight: "600", color: c.text }}>
              {kindFilter() !== "" || floorFilter() !== "" || roomFilter() !== ""
                ? `筛选（${visibleEntries().length}/${scanned().length}）`
                : `扫到的设备（${scanned().length}）`}
            </Text>
            <Row style={{ gap: 6 }}>
              <Chip c={c} label="全部" selected={kindFilter() === ""} onPress={() => kindFilter.set("")} />
              <Chip c={c} label="生命体征" selected={kindFilter() === "X1"} onPress={() => kindFilter.set("X1")} />
              <Chip c={c} label="跌倒监测" selected={kindFilter() === "L4P"} onPress={() => kindFilter.set("L4P")} />
            </Row>
            <Row style={{ gap: 6 }}>
              <Chip c={c} label="全部楼层" selected={floorFilter() === ""} onPress={() => {
                floorFilter.set("");
                roomFilter.set("");
              }} />
              <Each of={floors()} key={(floor) => floor.name}>
                {(floor) => (
                  <Chip
                    c={c}
                    label={floor().name}
                    selected={floorFilter() === floor().name}
                    onPress={() => {
                      floorFilter.set(floorFilter() === floor().name ? "" : floor().name);
                      roomFilter.set("");
                    }}
                  />
                )}
              </Each>
            </Row>
            <If when={floorFilter() !== ""}>
              <Row style={{ gap: 6 }}>
                <Chip c={c} label="全部房间" selected={roomFilter() === ""} onPress={() => roomFilter.set("")} />
                <Each of={roomsOfFloor()} key={(room) => room.room}>
                  {(room) => (
                    <Chip
                      c={c}
                      label={room().room}
                      selected={roomFilter() === room().room}
                      onPress={() => roomFilter.set(room().room)}
                    />
                  )}
                </Each>
              </Row>
            </If>
            <Row style={{ justifyContent: "flex-end" }}>
              <TextButton
                c={c}
                label="清除筛选"
                onPress={() => {
                  kindFilter.set("");
                  floorFilter.set("");
                  roomFilter.set("");
                }}
              />
            </Row>
            <Each of={visibleEntries()} key={(entry) => entry.name}>
              {(entry) => (
                <View
                  onPress={() => requestSingle(entry())}
                  style={{
                    backgroundColor:
                      entry().status === "SUCCESS"
                        ? c.rowOkBg
                        : entry().status === "FAILED"
                          ? c.rowBadBg
                          : c.card,
                    borderWidth: 1,
                    borderColor: c.border,
                    borderRadius: 12,
                    paddingHorizontal: 14,
                    paddingVertical: 10,
                    flexDirection: "row",
                    alignItems: "center",
                    gap: 8,
                  }}
                >
                  <View style={{ flex: 1, gap: 2 }}>
                    <Text style={{ numberOfLines: 1,  fontSize: 14, fontWeight: "600", color: c.text }}>
                      {entry().location ? entry().location!.shortLabel : entry().name}
                    </Text>
                    <Hint c={c} lines={1}>
                      {`${entry().name} · ${entry().rssi} dBm`}
                    </Hint>
                    <If when={entry().message !== ""}>
                      <Hint c={c}>{entry().message}</Hint>
                    </If>
                  </View>
                  <Text style={{ fontSize: 12, fontWeight: "600", color: statusColor(c, entry().status) }}>
                    {entry().status === "WAITING"
                      ? "待配网"
                      : entry().status === "NOT_FOUND"
                        ? "未找到"
                        : M.STATUS_TEXT[entry().status]}
                  </Text>
                </View>
              )}
            </Each>
          </Card>
        </If>

        <Card c={c}>
          <Title c={c}>批量配网</Title>
          <Row style={{ gap: 6 }}>
            <Hint c={c}>并发</Hint>
            <Chip c={c} label="1" selected={concurrency() === 1} onPress={() => setConcurrency(1)} />
            <Chip c={c} label="2" selected={concurrency() === 2} onPress={() => setConcurrency(2)} />
            <Chip c={c} label="3" selected={concurrency() === 3} onPress={() => setConcurrency(3)} />
            <Chip c={c} label="4" selected={concurrency() === 4} onPress={() => setConcurrency(4)} />
            <Chip c={c} label="5" selected={concurrency() === 5} onPress={() => setConcurrency(5)} />
          </Row>
          <Row>
            <Hint c={c} style={{ flex: 1 }}>
              失败自动重试一次
            </Hint>
            <Toggle c={c} value={retryOnce()} onChange={setRetryOnce} disabled={running()} />
          </Row>
          <PrimaryButton
            c={c}
            label={running() ? "配网中…" : batchButtonLabel()}
            disabled={running() || scanning()}
            onPress={() => void runBatch()}
          />
          <If when={tasks().length > 0}>
            <Row>
              <Hint c={c} style={{ flex: 1 }}>
                {`共 ${tasks().length} 台 · 成功 ${successCount()} · 失败 ${failedCount()} · 未扫到 ${missingCount()}`}
              </Hint>
              <TextButton c={c} label="复制结果" onPress={() => void copyResults()} />
            </Row>
            <Row>
              <Chip c={c} label="全部" selected={resultFilter() === "ALL"} onPress={() => resultFilter.set("ALL")} />
              <Chip c={c} label={"失败 " + failedCount()} selected={resultFilter() === "FAILED"} onPress={() => resultFilter.set("FAILED")} />
              <Chip c={c} label={"未扫到 " + missingCount()} selected={resultFilter() === "NOT_FOUND"} onPress={() => resultFilter.set("NOT_FOUND")} />
            </Row>
            <If when={resultFilter() === "NOT_FOUND" && missingCount() > 0}>
              <OutlineButton c={c} label="重新扫描并配网" disabled={running() || scanning()}
                onPress={() => void runBatch(tasks().filter((task) => task.status === "NOT_FOUND").map((task) => task.code), true)} />
            </If>
            <Each of={tasks().filter((task) => resultFilter() === "ALL" || task.status === resultFilter())} key={(task) => task.code}>
              {(task) => (
                <Row style={{ paddingVertical: 3, alignItems: "flex-start" }}>
                  <View style={{ flex: 1 }}>
                    <Text style={{ numberOfLines: 1,  fontSize: 13, color: c.text }}>
                      {task().location ? task().location!.taskLabel : task().code}
                    </Text>
                    <Hint c={c} lines={1}>
                      {task().code}
                    </Hint>
                  </View>
                  <View style={{ alignItems: "flex-end", maxWidth: "52%" }}>
                    <Text style={{ fontSize: 12, fontWeight: "600", color: statusColor(c, task().status) }}>
                      {statusText(task())}
                    </Text>
                    <If when={task().status === "FAILED"}>
                      <TextButton c={c} label="重试这台" disabled={running() || scanning()} onPress={() => void runBatch([task().code])} />
                    </If>
                    <If when={task().message !== ""}>
                      <Hint c={c} lines={2}>
                        {task().message}
                      </Hint>
                    </If>
                  </View>
                </Row>
              )}
            </Each>
          </If>
          <If when={logLines().length > 0}>
            <TextButton
              c={c}
              label={logOpen() ? "收起日志" : `查看日志（${logLines().length}）`}
              onPress={() => logOpen.set(!logOpen())}
            />
            <If when={logOpen()}>
              <View
                style={{
                  backgroundColor: c.chipBg,
                  borderRadius: 8,
                  padding: 8,
                  maxHeight: 220,
                  gap: 2,
                }}
              >
                <Scroll style={{ maxHeight: 204 }}>
                  <View style={{ gap: 2 }}>
                    <Each of={logLines().slice(-60)} key="index">
                      {(line) => <Text style={{ fontSize: 11, color: c.sub }}>{line()}</Text>}
                    </Each>
                  </View>
                </Scroll>
              </View>
            </If>
          </If>
        </Card>
      </Scroll>

      <If when={wifiOptions() !== null}>
        <Modal c={c} width={460} tall={true} onClose={() => wifiOptions.set(null)}>
            <Title c={c}>{`选择 WiFi（${wifiOptions() ? wifiOptions()!.length : 0} 个，必须是 2.4G）`}</Title>
            <Scroll style={{ flex: 1 }}>
              <View style={{ gap: 4 }}>
                <Each of={wifiOptions() ?? []} key={(name) => name}>
                  {(name) => (
                    <View
                      onPress={() => pickWifi(name())}
                      style={{ paddingVertical: 12, borderBottomWidth: 1, borderBottomColor: c.border }}
                    >
                      <Text style={{ fontSize: 14, color: c.text }}>{name()}</Text>
                    </View>
                  )}
                </Each>
              </View>
            </Scroll>
            <Row style={{ justifyContent: "flex-end" }}>
              <TextButton c={c} label="手动输入" onPress={() => wifiOptions.set(null)} />
            </Row>
        </Modal>
      </If>

      <If when={pendingSingle() !== null}>
        <Modal c={c} width={420} onClose={() => pendingSingle.set(null)}>
            <Text style={{ fontSize: 17, fontWeight: "bold", color: c.text }}>这台已经配过网</Text>
            <Text style={{ fontSize: 13, color: c.sub, lineHeight: 19 }}>
              {`${pendingSingle()?.location ? pendingSingle()!.location!.taskLabel : pendingSingle()?.name}\n本机配网记录：${
                pendingSingle()?.message
              } 配网成功。\n\n要再配一次吗？已配好的设备通常连不上，真重配请先长按它的配网键 3 秒。`}
            </Text>
            <Row style={{ justifyContent: "flex-end", gap: 4 }}>
              <TextButton c={c} label="取消" onPress={() => pendingSingle.set(null)} />
              <TextButton
                c={c}
                label="仍然配网"
                onPress={() => {
                  const entry = pendingSingle();
                  pendingSingle.set(null);
                  if (entry) void provisionSingle(entry);
                }}
              />
            </Row>
        </Modal>
      </If>

      <If when={builtInOpen()}>
        <BuiltInPicker
          c={c}
          onClose={() => builtInOpen.set(false)}
          onPick={(codes, title) => {
            builtInOpen.set(false);
            loadCodes(codes, title);
          }}
        />
      </If>

      <If when={historyOpen()}>
        <Modal c={c} width={520} tall={true} onClose={() => historyOpen.set(false)}>
            <Row>
              <Text style={{ fontSize: 17, fontWeight: "bold", color: c.text, flex: 1 }}>配网记录</Text>
              <TextButton c={c} label="复制" disabled={history().length === 0} onPress={() => void copyHistory()} />
              <TextButton
                c={c}
                label="清空"
                color={c.error}
                disabled={history().length === 0}
                onPress={() => clearHistoryOpen.set(true)}
              />
            </Row>
            <Row style={{ gap: 6 }}>
              <Chip c={c} label="全部" selected={historyFilter() === 0} onPress={() => historyFilter.set(0)} />
              <Chip c={c} label="成功" selected={historyFilter() === 1} onPress={() => historyFilter.set(1)} />
              <Chip c={c} label="失败" selected={historyFilter() === 2} onPress={() => historyFilter.set(2)} />
            </Row>
            <Hint c={c}>
              {`共 ${history().length} 条　成功 ${history().filter((record) => record.ok).length}　失败 ${
                history().filter((record) => !record.ok).length
              }`}
            </Hint>
            <Divider c={c} />
            <If when={history().length === 0}>
              <Text style={{ fontSize: 13, color: c.sub, paddingVertical: 16 }}>
                还没有记录。每配完一台会自动记一条。
              </Text>
            </If>
            <Scroll style={{ flex: 1 }}>
              <View style={{ gap: 0 }}>
                <Each
                  of={history().filter((record) =>
                    historyFilter() === 0 ? true : historyFilter() === 1 ? record.ok : !record.ok,
                  )}
                  key={(record) => `${record.t}-${record.c}`}
                >
                  {(record) => (
                    <View style={{ paddingVertical: 6, gap: 2 }}>
                      <Row>
                        <Hint c={c} style={{ flex: 1 }}>
                          {M.formatTime(record().t)}
                        </Hint>
                        <Text style={{ fontSize: 12, fontWeight: "600", color: record().ok ? c.ok : c.error }}>
                          {record().ok ? "成功" : "失败"}
                        </Text>
                      </Row>
                      <Text style={{ numberOfLines: 1,  fontSize: 13, color: c.text }}>
                        {record().l === "" ? record().c : record().l}
                      </Text>
                      <Hint c={c}>{record().c}</Hint>
                      <If when={record().m !== ""}>
                        <Hint c={c}>
                          {`${record().m}${record().a > 1 ? ` · 试了 ${record().a} 次` : ""}`}
                        </Hint>
                      </If>
                      <Divider c={c} />
                    </View>
                  )}
                </Each>
              </View>
            </Scroll>
            <Row style={{ justifyContent: "flex-end" }}>
              <TextButton c={c} label="关闭" onPress={() => historyOpen.set(false)} />
            </Row>
        </Modal>
      </If>

      <If when={clearHistoryOpen()}>
        <ConfirmDialog
          c={c}
          title="清空配网记录？"
          body="会删掉本机保存的全部配网记录，不能恢复。设备上的配网状态不受影响。"
          confirmLabel="清空"
          onCancel={() => clearHistoryOpen.set(false)}
          onConfirm={() => void clearHistory()}
        />
      </If>
    </View>
  );
}

/** 内置清单：楼层 → 房间，可按类型过滤（岱岳颐养服务中心 2/3/3A/5 楼）。 */
function BuiltInPicker(props: {
  c: Palette;
  onClose: () => void;
  onPick: (codes: string[], title: string) => void;
}) {
  const c = props.c;
  const kind = signal<"" | "X1" | "L4P">("");
  const expanded = signal<string[]>([]);
  const suffix = () => (kind() === "" ? "" : kind() === "X1" ? "（仅生命体征）" : "（仅跌倒）");

  const codesOfRoom = (room: M.CatalogRoom): string[] => {
    if (kind() === "X1") return room.x1.map((bed) => bed.code);
    if (kind() === "L4P") return room.l4p.map((bed) => bed.code);
    return [...room.x1.map((bed) => bed.code), ...room.l4p.map((bed) => bed.code)];
  };
  const codesOfFloor = (floor: M.CatalogFloor): string[] => {
    if (kind() === "X1") return floor.rooms.flatMap((room) => room.x1.map((bed) => bed.code));
    if (kind() === "L4P") return floor.rooms.flatMap((room) => room.l4p.map((bed) => bed.code));
    return floor.rooms.flatMap((room) => [...room.x1.map((bed) => bed.code), ...room.l4p.map((bed) => bed.code)]);
  };
  const toggle = (name: string) => {
    const open = expanded();
    expanded.set(open.includes(name) ? open.filter((item) => item !== name) : [...open, name]);
  };

  return (
    <Modal c={c} width={560} tall={true} onClose={props.onClose}>
        <Text style={{ fontSize: 17, fontWeight: "bold", color: c.text }}>内置设备清单</Text>
        <Hint c={c}>岱岳颐养服务中心 · 2楼 / 3楼 / 3A楼 / 5楼，只含希卡立 X1 与 L4P</Hint>
        <Row style={{ gap: 6 }}>
          <Chip c={c} label="全部" selected={kind() === ""} onPress={() => kind.set("")} />
          <Chip c={c} label="生命体征" selected={kind() === "X1"} onPress={() => kind.set("X1")} />
          <Chip c={c} label="跌倒监测" selected={kind() === "L4P"} onPress={() => kind.set("L4P")} />
        </Row>
        <Divider c={c} />
        <Scroll style={{ maxHeight: 420 }}>
          <View style={{ gap: 0 }}>
            <Each of={floorList()} key={(floor) => floor.name}>
              {(floor) => (
                <View>
                  <Row style={{ paddingVertical: 8 }}>
                    <View style={{ flex: 1, gap: 2 }}>
                      <Text style={{ fontSize: 14, fontWeight: "600", color: c.text }}>{floor().name}</Text>
                      <Hint c={c} lines={1}>
                        {`${floor().rooms.length} 间房 · ${codesOfFloor(floor()).length} 台（X1 ${floor().x1Count} / L4P ${floor().l4pCount}）`}
                      </Hint>
                    </View>
                    <TextButton c={c} label="打开" onPress={() => toggle(floor().name)} />
                    <TextButton
                      c={c}
                      label={`整层 ${codesOfFloor(floor()).length} 台`}
                      disabled={codesOfFloor(floor()).length === 0}
                      onPress={() => props.onPick(codesOfFloor(floor()), `${floor().name}整层${suffix()}`)}
                    />
                  </Row>
                  <Divider c={c} />
                  <If when={expanded().includes(floor().name)}>
                    <Each of={floor().rooms} key={(room) => `${floor().name}-${room.room}`}>
                      {(room) => (
                        <Row style={{ paddingVertical: 6, paddingLeft: 8 }}>
                          <View style={{ flex: 1, gap: 2 }}>
                            <Text style={{ fontSize: 13, color: c.text }}>{`${floor().name} · ${room().room}`}</Text>
                            <Hint c={c} lines={1}>
                              {roomSummary(room())}
                            </Hint>
                          </View>
                          <TextButton
                            c={c}
                            label={`载入 ${codesOfRoom(room()).length} 台`}
                            disabled={codesOfRoom(room()).length === 0}
                            onPress={() =>
                              props.onPick(codesOfRoom(room()), `${floor().name}-${room().room}${suffix()}`)
                            }
                          />
                        </Row>
                      )}
                    </Each>
                  </If>
                </View>
              )}
            </Each>
          </View>
        </Scroll>
        <Row style={{ justifyContent: "flex-end" }}>
          <TextButton c={c} label="关闭" onPress={props.onClose} />
        </Row>
    </Modal>
  );
}

function roomSummary(room: M.CatalogRoom): string {
  const beds = room.x1
    .map((bed) => bed.bed)
    .filter((bed) => bed !== "")
    .map((bed) => `${bed}床`)
    .join(" ");
  const x1 = room.x1.length === 0 ? "无生命体征" : `生命体征 ${room.x1.length} 台` + (beds === "" ? "" : `（${beds}）`);
  const l4p = room.l4p.length === 0 ? "无跌倒" : `跌倒 ${room.l4p.length} 台`;
  return `${x1} · ${l4p}`;
}
