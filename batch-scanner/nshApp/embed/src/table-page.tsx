import { nativeComponent, safeArea, Scroll, signal, Storage, Text, View } from "nsh";
import { Button } from "nsh/base";
import { call, callRaw } from "./bridge";
import * as M from "./model";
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

/** 宿主注册的实时取景框（QrCameraComponent）。 */
const QrCamera = nativeComponent<
  { paused: boolean },
  { code: { raw: string }; error: { message: string }; ready: { ok: boolean } }
>("wanchun.qr", { props: ["paused"], events: ["code", "error", "ready"] });

export const tables = signal<M.Table[]>([]);
export const currentId = signal("");
const busy = signal(false);
const cameraOn = signal(false);
const scannedId = signal("");
const scannedRaw = signal("");
const messageText = signal("");
const messageIsError = signal(false);
const createOpen = signal(false);
const pickerOpen = signal(false);
const deleteOpen = signal(false);
const loaded = signal(false);

function setMessage(text: string, error = false) {
  messageText.set(text);
  messageIsError.set(error);
}

export function currentTable(): M.Table | null {
  const id = currentId();
  return tables().find((table) => table.id === id) ?? null;
}

export function nextOf(table: M.Table | null): M.Slot | null {
  return table ? M.nextSlot(table) : null;
}

function filledOf(table: M.Table | null): number {
  return table ? M.filledCount(table) : 0;
}

function recentOf(table: M.Table | null): M.Slot[] {
  if (!table) return [];
  return table.slots
    .filter((slot) => slot.deviceId !== "")
    .sort((a, b) => b.createdAt - a.createdAt)
    .slice(0, 12);
}

export async function initTablePage() {
  if (loaded()) return;
  loaded.set(true);
  try {
    const list = await call<M.Table[]>("tables.load");
    tables.set(list);
    const saved = await Storage.getItem("current_id");
    const chosen = list.find((table) => table.id === saved) ?? list[0];
    currentId.set(chosen ? chosen.id : "");
  } catch (error) {
    setMessage(String(error), true);
  }
}

async function saveTables(next: M.Table[]) {
  tables.set(next);
  await callRaw("tables.save", { tables: JSON.stringify(next) });
}

async function adoptTable(table: M.Table, note: string) {
  const next = [...tables(), table];
  await saveTables(next);
  currentId.set(table.id);
  void Storage.setItem("current_id", table.id);
  cameraOn.set(false);
  scannedId.set("");
  scannedRaw.set("");
  setMessage(`${note}${table.name}，共 ${table.slots.length} 个位置`);
}

async function importTable() {
  if (busy()) return;
  busy.set(true);
  setMessage("");
  try {
    const table = await call<M.Table>("tables.import", null, 0);
    await adoptTable(table, "已导入 ");
  } catch (error) {
    const text = String(error);
    if (!text.includes("已取消")) setMessage(text, true);
  } finally {
    busy.set(false);
  }
}

async function createTable(draft: M.TableDraft) {
  if (busy()) return;
  createOpen.set(false);
  busy.set(true);
  try {
    const table = await call<M.Table>("tables.create", { draft: JSON.stringify(draft) });
    await adoptTable(table, "已创建 ");
  } catch (error) {
    setMessage(String(error), true);
  } finally {
    busy.set(false);
  }
}

function selectTable(id: string) {
  if (busy() || id === currentId()) return;
  pickerOpen.set(false);
  currentId.set(id);
  void Storage.setItem("current_id", id);
  cameraOn.set(false);
  scannedId.set("");
  scannedRaw.set("");
  setMessage("已切换表格");
}

function clearScan() {
  scannedId.set("");
  scannedRaw.set("");
  setMessage("");
}

async function handleBarcode(raw: string) {
  const table = currentTable();
  if (!table || busy() || scannedId() !== "") return;
  const id = (await callRaw<string>("device.extract", { raw })).trim();
  if (id === "") return;
  const existing = table.slots.find((slot) => slot.deviceId === id);
  if (existing) {
    setMessage(`该设备已在当前表登记：${M.slotLabel(existing)}`, true);
    scannedId.set("");
    scannedRaw.set("");
    return;
  }
  scannedId.set(id);
  scannedRaw.set(raw);
  setMessage("已识别，请核对后确认");
}

async function confirmAssignment() {
  const table = currentTable();
  const slot = nextOf(table);
  const id = scannedId().trim();
  if (!table || !slot || busy() || id === "") return;
  if (id.length > 2048 || /[\u0000-\u0008\u000b\u000c\u000e-\u001f]/.test(id)) {
    setMessage("设备 ID 最多 2048 字且不能含无效控制字符", true);
    return;
  }
  if (table.slots.some((item) => item.deviceId === id)) {
    setMessage("该设备已经在当前表中", true);
    return;
  }
  const raw = scannedRaw() === "" ? id : scannedRaw();
  const updated: M.Table = {
    ...table,
    slots: table.slots.map((item) =>
      item.row === slot.row ? { ...item, deviceId: id, raw, createdAt: Date.now() } : item,
    ),
  };
  busy.set(true);
  try {
    await saveTables(tables().map((item) => (item.id === updated.id ? updated : item)));
    scannedId.set("");
    scannedRaw.set("");
    setMessage(`已填入 ${M.slotLabel(slot)}`);
  } catch (error) {
    setMessage(String(error), true);
  } finally {
    busy.set(false);
  }
}

async function undoLast() {
  const table = currentTable();
  if (!table || busy()) return;
  const changed = table.slots.filter((slot) => slot.deviceId !== "" && slot.createdAt > 0);
  if (changed.length === 0) return;
  const last = changed.reduce((a, b) => (a.createdAt >= b.createdAt ? a : b));
  const updated: M.Table = {
    ...table,
    slots: table.slots.map((slot) =>
      slot.row === last.row ? { ...slot, deviceId: "", raw: "", createdAt: 0 } : slot,
    ),
  };
  busy.set(true);
  try {
    await saveTables(tables().map((item) => (item.id === updated.id ? updated : item)));
    setMessage(`已撤销 ${M.slotLabel(last)} 的登记`);
  } catch (error) {
    setMessage(String(error), true);
  } finally {
    busy.set(false);
  }
}

async function exportTable() {
  const table = currentTable();
  if (!table || busy()) return;
  busy.set(true);
  try {
    const result = await callRaw<{ fileName: string }>("tables.export", { id: table.id }, 0);
    setMessage(`已导出 ${result.fileName}`);
  } catch (error) {
    const text = String(error);
    if (!text.includes("已取消")) setMessage(text, true);
  } finally {
    busy.set(false);
  }
}

async function shareTable() {
  const table = currentTable();
  if (!table || busy()) return;
  busy.set(true);
  setMessage("");
  try {
    const result = await callRaw<{ fileName: string }>("tables.share", { id: table.id });
    setMessage(`已生成 ${result.fileName}，选择分享方式`);
  } catch (error) {
    setMessage(String(error), true);
  } finally {
    busy.set(false);
  }
}

async function deleteCurrent() {
  const table = currentTable();
  deleteOpen.set(false);
  if (!table || busy()) return;
  busy.set(true);
  try {
    await callRaw("tables.delete", { id: table.id });
    const remaining = tables().filter((item) => item.id !== table.id);
    tables.set(remaining);
    const next = remaining[0];
    currentId.set(next ? next.id : "");
    void Storage.setItem("current_id", next ? next.id : "");
    cameraOn.set(false);
    scannedId.set("");
    scannedRaw.set("");
    setMessage(`已从手机删除 ${table.name}`);
  } catch {
    setMessage("删除失败，请重试", true);
  } finally {
    busy.set(false);
  }
}

async function scanPhoto() {
  const table = currentTable();
  if (!table || busy() || nextOf(table) === null) return;
  busy.set(true);
  scannedId.set("");
  scannedRaw.set("");
  try {
    const values = JSON.parse(await callRaw<string>("camera.photo", null, 0)) as string[];
    if (values.length === 1) {
      await handleBarcode(values[0]);
    } else if (values.length === 0) {
      setMessage("未识别到二维码，请靠近重拍", true);
    } else {
      setMessage("照片中有多个二维码，请对准一台设备重拍", true);
    }
  } catch (error) {
    const text = String(error);
    if (!text.includes("已取消")) setMessage(text, true);
  } finally {
    busy.set(false);
  }
}

async function openCamera() {
  try {
    await callRaw("perm.request", { kinds: ["camera"] });
    cameraOn.set(true);
  } catch (error) {
    setMessage(String(error), true);
  }
}

export function BatchInventoryPage() {
  const c = usePalette();

  return (
    <View style={{ flex: 1, backgroundColor: c.bg }}>
      <Header
        c={c}
        title="批量入库"
        subtitle={`万椿设备调试助手 · ${currentTable() ? currentTable()!.name : "离线模式"}`}
        topInset={safeArea().top}
        actions={
          <Row style={{ gap: 2 }}>
            <TextButton c={c} label="创建表格" onPress={() => createOpen.set(true)} disabled={busy()} />
            <TextButton c={c} label="导入" onPress={() => void importTable()} disabled={busy()} />
          </Row>
        }
      />
      <Scroll style={{ flex: 1 }} contentStyle={{ padding: 16, gap: 12, paddingBottom: 40 }}>
        <Card c={c}>
          <Row>
            <View style={{ width: 10, height: 10, borderRadius: 999, backgroundColor: "#35A276" }} />
            <Title c={c}>离线模式</Title>
            <Spacer />
            <Hint c={c}>{`${tables().length} 张表`}</Hint>
          </Row>
          <Hint c={c}>表格与扫码进度保存在手机内，不依赖电脑。需要时分享或导出填好的 Excel。</Hint>
          <If when={busy()}>
            <Hint c={c} style={{ color: c.brand }}>
              处理中…
            </Hint>
          </If>
        </Card>

        <If when={currentTable()}>
          {(table) => (
            <View style={{ gap: 12 }}>
              <Card c={c}>
                <Title c={c}>当前表格</Title>
                <OutlineButton
                  c={c}
                  label={table().name}
                  disabled={busy() || tables().length === 0}
                  onPress={() => pickerOpen.set(true)}
                  style={{ justifyContent: "flex-start" }}
                />
                <Row style={{ gap: 8 }}>
                  <OutlineButton
                    c={c}
                    label="导入"
                    style={{ flex: 1 }}
                    disabled={busy()}
                    onPress={() => void importTable()}
                  />
                  <OutlineButton
                    c={c}
                    label="导出"
                    style={{ flex: 1 }}
                    disabled={busy()}
                    onPress={() => void exportTable()}
                  />
                  <PrimaryButton
                    c={c}
                    label="分享"
                    style={{ flex: 1 }}
                    disabled={busy()}
                    onPress={() => void shareTable()}
                  />
                </Row>
                <Hint c={c}>分享直接发送到微信、邮件或文件管理器；导出可自选保存位置。</Hint>
                <Row>
                  <Hint c={c} style={{ flex: 1 }}>{`已填写 ${filledOf(table())} / ${table().slots.length}`}</Hint>
                  <TextButton
                    c={c}
                    label="从手机删除"
                    color={c.error}
                    disabled={busy()}
                    onPress={() => deleteOpen.set(true)}
                  />
                </Row>
              </Card>

              <View
                style={{
                  backgroundColor: nextOf(table()) ? c.tintBg : c.card,
                  borderRadius: 14,
                  borderWidth: 1,
                  borderColor: c.border,
                  padding: 16,
                  gap: 2,
                }}
              >
                <Each of={recentOf(table()).slice(0, 1).filter((slot) => slot.createdAt > 0)} key={(slot) => String(slot.row)}>
                  {(slot) => (
                    <Row>
                      <Text style={{ flex: 1, color: c.text }}>上一条：{M.slotLabel(slot())} · 设备尾号 {slot().deviceId.slice(-4)}</Text>
                      <TextButton c={c} label="撤销上一条" disabled={busy()} onPress={() => void undoLast()} />
                    </Row>
                  )}
                </Each>
                <Text style={{ fontSize: 13, fontWeight: "600", color: nextOf(table()) ? c.tintText : c.sub }}>
                  下一录入位置
                </Text>
                <Text
                  style={{ fontSize: 24, fontWeight: "bold", color: nextOf(table()) ? c.ok : c.text, numberOfLines: 2 }}
                >
                  {nextOf(table()) ? M.slotLabel(nextOf(table())!) : "所有位置已填满"}
                </Text>
                <Hint c={c} style={{ color: nextOf(table()) ? c.tintText : c.sub }}>
                  {`剩余 ${table().slots.length - filledOf(table())} 个位置`}
                </Hint>
              </View>

              <View style={{ backgroundColor: c.cameraBg, borderRadius: 14, padding: 12, gap: 10 }}>
                <Row>
                  <Text style={{ fontSize: 15, fontWeight: "bold", color: "#FFFFFF", flex: 1 }}>
                    扫描设备二维码
                  </Text>
                  <Text style={{ fontSize: 11, color: c.cameraSub }}>ML Kit 本地识别</Text>
                </Row>
                <If when={nextOf(table()) === null}>
                  <Text
                    style={{
                      fontSize: 14,
                      color: "rgba(255,255,255,0.72)",
                      paddingVertical: 16,
                      textAlign: "center",
                    }}
                  >
                    当前表格已填满
                  </Text>
                  <Row style={{ justifyContent: "center" }}>
                    <TextButton c={c} label="关闭摄像头" color={c.cameraSub} onPress={() => cameraOn.set(false)} />
                  </Row>
                </If>
                <If when={nextOf(table()) !== null && !cameraOn()}>
                  <PrimaryButton c={c} label="打开摄像头" onPress={() => void openCamera()} />
                </If>
                <If when={nextOf(table()) !== null && cameraOn()}>
                  <View style={{ height: 260, borderRadius: 12, overflow: "hidden", backgroundColor: "#000000" }}>
                    <QrCamera
                      paused={busy() || scannedId() !== ""}
                      onCode={(event) => void handleBarcode(event.raw)}
                      onError={(event) => {
                        setMessage(event.message, true);
                        cameraOn.set(false);
                      }}
                      style={{ flex: 1 }}
                    />
                    <View
                      style={{
                        position: "absolute",
                        left: "14%",
                        right: "14%",
                        top: "12%",
                        bottom: "12%",
                        borderWidth: 2,
                        borderColor: "rgba(255,255,255,0.78)",
                        borderRadius: 18,
                      }}
                    />
                    <Text
                      style={{
                        position: "absolute",
                        left: 24,
                        right: 24,
                        bottom: 10,
                        textAlign: "center",
                        fontSize: 11,
                        color: "#FFFFFF",
                        backgroundColor: "rgba(0,0,0,0.62)",
                        paddingVertical: 6,
                        borderRadius: 8,
                      }}
                    >
                      {scannedId() !== "" ? "已识别，确认后继续扫描" : "将二维码放入框内，自动识别"}
                    </Text>
                  </View>
                  <Row style={{ justifyContent: "flex-end" }}>
                    <TextButton c={c} label="关闭摄像头" color={c.cameraSub} onPress={() => cameraOn.set(false)} />
                  </Row>
                </If>
                <If when={nextOf(table()) !== null && !cameraOn()}>
                  <Row style={{ justifyContent: "center" }}>
                    <TextButton
                      c={c}
                      label="拍照识别"
                      color={c.cameraSub}
                      disabled={busy()}
                      onPress={() => void scanPhoto()}
                    />
                  </Row>
                </If>
              </View>

              <Card c={c}>
                <Title c={c}>设备 ID · 核对后确认</Title>
                <Field
                  c={c}
                  value={scannedId()}
                  onChange={(value) => scannedId.set(value)}
                  placeholder="扫码或手动输入"
                  autoCapitalize="none"
                  trailing={
                    scannedId() !== "" ? <TextButton c={c} label="清除" onPress={clearScan} /> : null
                  }
                />
                <PrimaryButton
                  c={c}
                  label={nextOf(table()) ? `确认填入 ${M.slotLabel(nextOf(table())!)}` : "确认录入"}
                  disabled={busy() || scannedId() === "" || nextOf(table()) === null}
                  onPress={() => void confirmAssignment()}
                />
                
              </Card>

              <MessageBar c={c} text={messageText()} error={messageIsError()} />

              <If when={recentOf(table()).length > 0}>
                <Text style={{ fontSize: 15, fontWeight: "bold", color: c.text, marginTop: 4 }}>已登记记录</Text>
              </If>
              <Each of={recentOf(table())} key={(slot) => String(slot.row)}>
                {(slot) => (
                  <Card c={c} style={{ padding: 12 }}>
                    <Row style={{ alignItems: "flex-start" }}>
                      <View style={{ flex: 1, gap: 2 }}>
                        <Text style={{ fontSize: 14, fontWeight: "600", color: c.text }}>{slot().deviceId}</Text>
                        <Hint c={c}>{M.slotLabel(slot())}</Hint>
                      </View>
                      <Hint c={c}>{slot().createdAt > 0 ? M.formatTime(slot().createdAt) : ""}</Hint>
                    </Row>
                  </Card>
                )}
              </Each>
            </View>
          )}
        </If>

        <If when={currentTable() === null}>
          <Card c={c} style={{ alignItems: "center", padding: 22 }}>
            <Text style={{ fontSize: 16, fontWeight: "bold", color: c.text }}>还没有导入表格</Text>
            <Hint c={c} style={{ textAlign: "center", paddingVertical: 10 }}>
              在手机上创建表格，或导入已有的 .xlsx。扫码后可分享或导出带设备编码的 Excel。
            </Hint>
            <PrimaryButton c={c} label="选择 Excel 表格" onPress={() => void importTable()} />
            <TextButton c={c} label="创建表格" onPress={() => createOpen.set(true)} />
          </Card>
          <MessageBar c={c} text={messageText()} error={messageIsError()} />
        </If>
      </Scroll>

      <If when={createOpen()}>
        <CreateTableDialog c={c} onClose={() => createOpen.set(false)} onCreate={(draft) => void createTable(draft)} />
      </If>

      <If when={pickerOpen()}>
        <Modal c={c} width={460} onClose={() => pickerOpen.set(false)}>
            <Title c={c}>选择表格</Title>
            <Scroll style={{ flex: 1 }}>
              <View style={{ gap: 6 }}>
                <Each of={tables()} key={(item) => item.id}>
                  {(item) => (
                    <Button
                      onPress={() => selectTable(item().id)}
                      style={{
                        backgroundColor: item().id === currentId() ? c.tintBg : c.card,
                        borderWidth: 1,
                        borderColor: item().id === currentId() ? c.brand : c.border,
                        borderRadius: 10,
                        padding: 12,
                        gap: 2,
                      }}
                    >
                      <Text style={{ numberOfLines: 1,  fontSize: 14, color: c.text }}>
                        {item().name}
                      </Text>
                      <Hint c={c}>{`${M.filledCount(item())}/${item().slots.length}`}</Hint>
                    </Button>
                  )}
                </Each>
              </View>
            </Scroll>
            <Row style={{ justifyContent: "flex-end" }}>
              <TextButton c={c} label="关闭" onPress={() => pickerOpen.set(false)} />
            </Row>
        </Modal>
      </If>

      <If when={deleteOpen()}>
        <ConfirmDialog
          c={c}
          title="删除手机上的表格？"
          body={`将删除 ${currentTable() ? currentTable()!.name : ""} 及手机内保存的扫码进度，电脑原文件不受影响。`}
          confirmLabel="删除"
          onCancel={() => deleteOpen.set(false)}
          onConfirm={() => void deleteCurrent()}
        />
      </If>
    </View>
  );
}

/** 两个按钮的确认框（旧版 AlertDialog）。 */
export function ConfirmDialog(props: {
  c: Palette;
  title: string;
  body: string;
  confirmLabel: string;
  danger?: boolean;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  return (
    <Modal c={props.c} width={420} onClose={props.onCancel}>
        <Text style={{ fontSize: 17, fontWeight: "bold", color: props.c.text }}>{props.title}</Text>
        <Text style={{ fontSize: 13, color: props.c.sub, lineHeight: 19 }}>{props.body}</Text>
        <Row style={{ justifyContent: "flex-end", gap: 4 }}>
          <TextButton c={props.c} label="取消" onPress={props.onCancel} />
          <TextButton
            c={props.c}
            label={props.confirmLabel}
            color={props.danger === false ? props.c.brand : props.c.error}
            onPress={props.onConfirm}
          />
        </Row>
    </Modal>
  );
}

function draftPreview(draft: M.TableDraft): { preview: M.DraftPreview | null; error: string } {
  try {
    return { preview: M.prepareDraft(draft), error: "" };
  } catch (caught) {
    return { preview: null, error: caught instanceof Error ? caught.message : String(caught) };
  }
}

/** 创建表格：规则、预览、创建（口径与 Kotlin TableDraft.prepare 一致）。 */
function CreateTableDialog(props: { c: Palette; onClose: () => void; onCreate: (draft: M.TableDraft) => void }) {
  const c = props.c;
  const draft = signal<M.TableDraft>(M.defaultDraft());
  const update = (patch: Partial<M.TableDraft>) => draft.set({ ...draft(), ...patch });
  const preview = () => draftPreview(draft());

  return (
    <Modal c={c} width={520} tall={true} onClose={props.onClose}>
        <Text style={{ fontSize: 17, fontWeight: "bold", color: c.text }}>创建表格</Text>
        <Scroll style={{ flex: 1 }}>
          <View style={{ gap: 10 }}>
            <Field
              c={c}
              label="表名"
              value={draft().name}
              onChange={(value) => update({ name: value })}
              placeholder="例如 3A楼设备登记"
            />
            <Row style={{ gap: 6 }}>
              <Chip c={c} label="按房间" selected={!draft().hasBeds} onPress={() => update({ hasBeds: false })} />
              <Chip c={c} label="按床位" selected={draft().hasBeds} onPress={() => update({ hasBeds: true })} />
            </Row>
            <Field
              c={c}
              label="房间数"
              value={draft().roomCount}
              onChange={(value) => update({ roomCount: value })}
              keyboardType="number-pad"
            />
            {numberingFields(c, "房号", draft().roomRule, false, (rule) => update({ roomRule: rule }))}
            <If when={draft().hasBeds}>
              <Field
                c={c}
                label="每房床数"
                value={draft().bedCount}
                onChange={(value) => update({ bedCount: value })}
                keyboardType="number-pad"
              />
              {numberingFields(c, "床号", draft().bedRule, true, (rule) => update({ bedRule: rule }))}
            </If>
            <Divider c={c} />
            <Text style={{ fontSize: 13, fontWeight: "bold", color: c.text }}>预览</Text>
            <Hint c={c} style={{ color: preview().preview ? c.sub : c.error }}>
              {preview().preview
                ? `${preview().preview!.rooms.length} 间房 · ${preview().preview!.rows} 个登记位置`
                : preview().error}
            </Hint>
            <If when={preview().preview}>
              {(value) => <Hint c={c}>{previewLabels(value().rooms)}</Hint>}
            </If>
            <If when={preview().preview && preview().preview!.beds.length > 0 ? preview().preview!.beds : null}>
              {(beds) => <Hint c={c}>{`每房床号：${previewLabels(beds())}`}</Hint>}
            </If>
          </View>
        </Scroll>
        <Row style={{ justifyContent: "flex-end", gap: 4 }}>
          <TextButton c={c} label="取消" onPress={props.onClose} />
          <TextButton
            c={c}
            label="创建"
            disabled={preview().preview === null}
            onPress={() => props.onCreate(draft())}
          />
        </Row>
    </Modal>
  );
}

function previewLabels(values: string[]): string {
  return values.slice(0, 5).join("、") + (values.length > 5 ? "…" : "");
}

function numberingFields(
  c: Palette,
  label: string,
  rule: M.NumberingRule,
  showSuffix: boolean,
  onRule: (rule: M.NumberingRule) => void,
) {
  // 说明：这里直接返回视图而不做成组件，字段值随 draft 的变化即时重算。
  return (
    <View style={{ gap: 10 }}>
      <Field
        c={c}
        label={`${label}前缀`}
        value={rule.prefix}
        onChange={(value) => onRule({ ...rule, prefix: value })}
      />
      <If when={showSuffix}>
        <Field
          c={c}
          label={`${label}后缀`}
          value={rule.suffix}
          onChange={(value) => onRule({ ...rule, suffix: value })}
        />
      </If>
      <Row style={{ gap: 8 }}>
        <Field
          c={c}
          label={`${label}起始序号`}
          value={rule.start}
          onChange={(value) => onRule({ ...rule, start: value })}
          keyboardType="number-pad"
          style={{ flex: 1 }}
        />
        <Field
          c={c}
          label={`${label}补零位数`}
          value={rule.width}
          onChange={(value) => onRule({ ...rule, width: value })}
          keyboardType="number-pad"
          style={{ flex: 1 }}
        />
      </Row>
      <Row>
        <Text style={{ fontSize: 13, color: c.text, flex: 1 }}>{`${label}跳过含 4 的序号`}</Text>
        <Toggle c={c} value={rule.skipFour} onChange={(value) => onRule({ ...rule, skipFour: value })} />
      </Row>
    </View>
  );
}
