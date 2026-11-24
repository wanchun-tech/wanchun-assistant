/** 与 shared 模块 Kotlin 数据类一一对应的类型（JSON 字段名保持一致）。 */

export type Slot = {
  sheet: string;
  row: number;
  column: number;
  room: string;
  bed: string;
  deviceId: string;
  raw: string;
  createdAt: number;
};

export type Table = {
  id: string;
  name: string;
  sheetName: string;
  sheetPath: string;
  hasBeds: boolean;
  importedAt: number;
  slots: Slot[];
};

export type ProvisionRecord = {
  t: number;
  c: string;
  l: string;
  ok: boolean;
  m: string;
  s: string;
  a: number;
};

export type ProvisionPrefs = {
  ssid: string;
  password: string;
  concurrency: number;
  retryOnce: boolean;
};

export type CatalogBed = { code: string; bed: string };
export type CatalogRoom = { room: string; x1: CatalogBed[]; l4p: CatalogBed[] };
export type CatalogFloor = {
  name: string;
  rooms: CatalogRoom[];
  x1Count: number;
  l4pCount: number;
  codeCount: number;
};
export type CatalogLocation = {
  code: string;
  floor: string;
  room: string;
  kind: "X1" | "L4P";
  kindLabel: string;
  bed: string;
  floorIndex: number;
  roomIndex: number;
  spotLabel: string;
  fullLabel: string;
  shortLabel: string;
  taskLabel: string;
  sortKey: string;
};
export type Catalog = { floors: CatalogFloor[]; locations: CatalogLocation[] };

export type ScanHit = {
  name: string;
  rssi: number;
  known: boolean;
  location: CatalogLocation | null;
};

export type ProvisionResult = {
  name: string;
  ok: boolean;
  message: string;
  attempts: number;
  requestId: string;
};

export type Status =
  | "WAITING"
  | "NOT_FOUND"
  | "RUNNING"
  | "SUCCESS"
  | "FAILED";

export type Task = {
  code: string;
  location: CatalogLocation | null;
  status: Status;
  message: string;
  attempts: number;
  device: string;
};

export type ScanEntry = {
  name: string;
  rssi: number;
  location: CatalogLocation | null;
  status: Status;
  message: string;
};

export type NumberingRule = {
  prefix: string;
  start: string;
  width: string;
  suffix: string;
  skipFour: boolean;
};

export type TableDraft = {
  name: string;
  roomCount: string;
  roomRule: NumberingRule;
  hasBeds: boolean;
  bedCount: string;
  bedRule: NumberingRule;
};

export const MAX_TABLE_ROWS = 10_000;

export function defaultDraft(): TableDraft {
  return {
    name: "",
    roomCount: "",
    roomRule: { prefix: "", start: "1", width: "2", suffix: "", skipFour: false },
    hasBeds: true,
    bedCount: "2",
    bedRule: { prefix: "", start: "1", width: "2", suffix: "床", skipFour: false },
  };
}

/** 与 Kotlin 的 TableNumbering.labels 同一口径：跳 4 后仍生成 count 个。 */
export function labels(rule: NumberingRule, count: number, field: string): string[] {
  if (rule.prefix.length > 32 || rule.suffix.length > 32 || /[\u0000-\u001f]/.test(rule.prefix + rule.suffix)) {
    throw new Error(`${field}前缀和后缀各限 32 字，不能包含控制字符`);
  }
  const first = Number(rule.start);
  if (!Number.isInteger(first) || first < 0 || first > 999_999_999 || rule.start.trim() === "") {
    throw new Error(`${field}起始序号须在 0 到 999999999 之间`);
  }
  const digits = Number(rule.width);
  if (!Number.isInteger(digits) || digits < 0 || digits > 9 || rule.width.trim() === "") {
    throw new Error(`${field}补零位数须在 0 到 9 之间`);
  }
  let number = first;
  const out: string[] = [];
  for (let i = 0; i < count; i++) {
    if (rule.skipFour) {
      while (String(number).includes("4")) {
        const text = String(number);
        const at = text.indexOf("4");
        number = Number(text.slice(0, at) + "5" + "0".repeat(text.length - at - 1));
      }
    }
    out.push(rule.prefix.trim() + String(number).padStart(digits, "0") + rule.suffix.trim());
    number += 1;
  }
  return out;
}

export type DraftPreview = {
  name: string;
  rooms: string[];
  beds: string[];
  rows: number;
};

/** 与 Kotlin TableDraft.prepare() 同一口径，用于创建前预览与校验。 */
export function prepareDraft(draft: TableDraft): DraftPreview {
  let base = draft.name.trim();
  if (base.toLowerCase().endsWith(".xlsx")) base = base.slice(0, -5).trim();
  if (base.length === 0 || base.length > 80 || /[\\/:*?"<>|\u0000-\u001f]/.test(base)) {
    throw new Error("请输入 1 至 80 字的有效表名");
  }
  const rooms = count(draft.roomCount, "房间数");
  const beds = draft.hasBeds ? count(draft.bedCount, "每房床数") : 1;
  if (rooms * beds > MAX_TABLE_ROWS) throw new Error(`一张表最多生成 ${MAX_TABLE_ROWS} 个登记位置`);
  return {
    name: `${base}.xlsx`,
    rooms: labels(draft.roomRule, rooms, "房号"),
    beds: draft.hasBeds ? labels(draft.bedRule, beds, "床号") : [],
    rows: rooms * beds,
  };
}

function count(value: string, label: string): number {
  const parsed = Number(value);
  if (!Number.isInteger(parsed) || parsed < 1 || parsed > MAX_TABLE_ROWS || value.trim() === "") {
    throw new Error(`${label}须在 1 到 ${MAX_TABLE_ROWS} 之间`);
  }
  return parsed;
}

export function slotLabel(slot: Slot): string {
  if (!slot.room) return "未命名位置";
  if (!slot.bed) return `${slot.room} 房间`;
  const bed = slot.bed.endsWith("床") ? slot.bed : `${slot.bed} 号床`;
  return `${slot.room} 房间 · ${bed}`;
}

export function filledCount(table: Table): number {
  return table.slots.filter((slot) => slot.deviceId !== "").length;
}

export function nextSlot(table: Table): Slot | null {
  return table.slots.find((slot) => slot.deviceId === "") ?? null;
}

/** 与 Kotlin exportFileName 一致：去扩展名、剔非法字符、加「-已填写」。 */
export function exportFileName(table: Table): string {
  const base = table.name.slice(0, Math.max(0, table.name.lastIndexOf("."))).trim();
  const safe = base.replace(/[\\/:*?"<>|\u0000-\u001f]/g, "_").slice(0, 60).trim();
  return `${safe === "" ? "批量入库" : safe}-已填写.xlsx`;
}

/** 与 Kotlin ProvisionViewModel.parseCodes 一致：一行一台，两列取最后的编码。 */
export function parseCodes(text: string): string[] {
  const out: string[] = [];
  const seen = new Set<string>();
  for (const raw of text.split(/[\r\n,，;；]+/)) {
    let value = raw.trim();
    if (value === "") continue;
    const parts = value.split(/\s+/).filter((part) => part !== "");
    if (parts.length > 1) value = parts[parts.length - 1];
    if (value !== "" && !seen.has(value)) {
      seen.add(value);
      out.push(value);
    }
  }
  return out;
}

export function formatTime(millis: number, withSeconds = false): string {
  const date = new Date(millis);
  const pad = (value: number) => String(value).padStart(2, "0");
  const base = `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
  return withSeconds ? `${base}:${pad(date.getSeconds())}` : base;
}

export const STATUS_TEXT: Record<Status, string> = {
  WAITING: "等待",
  NOT_FOUND: "未扫到",
  RUNNING: "配网中",
  SUCCESS: "成功",
  FAILED: "失败",
};
