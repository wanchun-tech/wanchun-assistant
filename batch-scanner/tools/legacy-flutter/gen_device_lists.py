#!/usr/bin/env python3
"""从 C:\\code\\piliang 的四层楼表格生成 lib/data/device_lists.dart。

- 生命体征表：房间号 / 床位号 / 设备编码（床位号对 X1 有意义）
- 跌倒表：房间号 / 设备编码（房间级设备，没有床位号）

用法：
    python tool/gen_device_lists.py            # 只打印统计和差异
    python tool/gen_device_lists.py --write    # 覆盖 lib/data/device_lists.dart
"""
import os
import re
import sys

import openpyxl

ROOT = r"C:\code\piliang"
FLOORS = [
    ("2楼", "寿比泰山岱岳区颐养服务中心希卡立生命体征-2楼.xlsx",
     "寿比泰山岱岳区颐养服务中心希卡立跌倒-2楼.xlsx"),
    ("3楼", "寿比泰山岱岳区颐养服务中心希卡立生命体征-3楼.xlsx",
     "寿比泰山岱岳区颐养服务中心希卡立跌倒-3楼.xlsx"),
    ("3A楼", "寿比泰山岱岳区颐养服务中心希卡立生命体征-3A楼.xlsx",
     "寿比泰山岱岳区颐养服务中心希卡立跌倒-3A楼.xlsx"),
    ("5楼", "寿比泰山岱岳区颐养服务中心希卡立生命体征-5楼.xlsx",
     "寿比泰山岱岳区颐养服务中心希卡立跌倒-5楼.xlsx"),
]
DART = os.path.join(os.path.dirname(__file__), "..", "lib", "data", "device_lists.dart")


def norm_room(v):
    if v is None:
        return ""
    s = str(v).strip()
    s = s.replace(" ", "")
    return s


def norm_code(v):
    if v is None:
        return ""
    return str(v).strip().upper().replace("-", "_").replace(" ", "_")


def read_vital(path):
    """返回 [(room, bed, code)]，床位号保留原始数字。"""
    wb = openpyxl.load_workbook(path, data_only=True)
    ws = wb.active
    rows = list(ws.iter_rows(values_only=True))
    header = [str(c).strip() if c is not None else "" for c in rows[0]]
    i_room = header.index("房间号")
    i_bed = header.index("床位号")
    i_code = header.index("设备编码")
    out = []
    room = ""
    for r in rows[1:]:
        if not r or all(c is None or str(c).strip() == "" for c in r):
            continue
        room_cell = norm_room(r[i_room]) if i_room < len(r) else ""
        if room_cell:
            room = room_cell
        code = norm_code(r[i_code]) if i_code < len(r) else ""
        bed = r[i_bed] if i_bed < len(r) else None
        if not code:
            continue
        if bed is None or str(bed).strip() == "":
            bed_txt = ""
        else:
            bed_txt = str(int(bed)) if isinstance(bed, (int, float)) else str(bed).strip()
        out.append((room, bed_txt, code))
    return out


def read_fall(path):
    """返回 [(room, code)]。"""
    wb = openpyxl.load_workbook(path, data_only=True)
    ws = wb.active
    rows = list(ws.iter_rows(values_only=True))
    header = [str(c).strip() if c is not None else "" for c in rows[0]]
    i_room = header.index("房间号")
    i_code = header.index("设备编码")
    out = []
    room = ""
    for r in rows[1:]:
        if not r or all(c is None or str(c).strip() == "" for c in r):
            continue
        room_cell = norm_room(r[i_room]) if i_room < len(r) else ""
        if room_cell:
            room = room_cell
        code = norm_code(r[i_code]) if i_code < len(r) else ""
        if code:
            out.append((room, code))
    return out


def room_sort_key(room):
    m = re.match(r"^(\d+)([A-Z]*)(\d+)$", room)
    if not m:
        return (999, "", room)
    return (int(m.group(1)), m.group(2), int(m.group(3)))


def build():
    floors = []
    for name, vital_file, fall_file in FLOORS:
        vitals = read_vital(os.path.join(ROOT, vital_file))
        falls = read_fall(os.path.join(ROOT, fall_file))
        rooms = {}
        for room, bed, code in vitals:
            rooms.setdefault(room, {"x1": [], "l4p": []})["x1"].append((code, bed))
        for room, code in falls:
            rooms.setdefault(room, {"x1": [], "l4p": []})["l4p"].append((code, ""))
        ordered = sorted(rooms.items(), key=lambda kv: room_sort_key(kv[0]))
        floors.append((name, ordered))
    return floors


def parse_existing():
    """粗读现有 dart 文件，返回 {floor: {room: (x1codes, l4pcodes)}} 用于比对。"""
    if not os.path.exists(DART):
        return {}
    text = open(DART, encoding="utf-8").read()
    out = {}
    floor = None
    for line in text.splitlines():
        m = re.search(r"FloorDevices\(name: '([^']+)'", line)
        if m:
            floor = m.group(1)
            out[floor] = {}
            continue
        m = re.search(r"RoomDevices\(room: '([^']+)', x1: \[([^\]]*)\], l4p: \[([^\]]*)\]", line)
        if m and floor:
            room = m.group(1)
            x1 = re.findall(r"'([^']+)'", m.group(2))
            l4p = re.findall(r"'([^']+)'", m.group(3))
            out[floor][room] = (x1, l4p)
    return out


def dart_str_list(items):
    return "[" + ", ".join("'%s'" % i for i in items) + "]"


def render(floors):
    lines = []
    lines.append("// 本工程随包内置的设备清单（希卡立 X1 生命体征 + L4P 跌倒），")
    lines.append("// 数据来源：C:\\code\\piliang 下四层楼的生命体征 / 跌倒表，2026-11-11 生成。")
    lines.append("// 只收这两类设备：配网只针对它们，其它类型（盛通 SOS、水浸、门磁等）不在此列。")
    lines.append("// 生成脚本：tool/gen_device_lists.py（改动请改表格后重跑，不要手改这里）。")
    lines.append("")
    lines.append("class BedDevice {")
    lines.append("  const BedDevice(this.code, this.bed);")
    lines.append("")
    lines.append("  /// 设备编码，例如 X1_S01B06N772")
    lines.append("  final String code;")
    lines.append("")
    lines.append("  /// 床位号，例如 1；跌倒 L4P 是房间级设备，床位号为空")
    lines.append("  final String bed;")
    lines.append("}")
    lines.append("")
    lines.append("class RoomDevices {")
    lines.append("  const RoomDevices({")
    lines.append("    required this.room,")
    lines.append("    required this.x1,")
    lines.append("    required this.l4p,")
    lines.append("  });")
    lines.append("")
    lines.append("  /// 房间号，例如 3A01 / 513")
    lines.append("  final String room;")
    lines.append("")
    lines.append("  /// 希卡立生命体征 X1：编码 + 床位号")
    lines.append("  final List<BedDevice> x1;")
    lines.append("")
    lines.append("  /// 希卡立跌倒 L4P：编码（房间级，无床位号）")
    lines.append("  final List<BedDevice> l4p;")
    lines.append("")
    lines.append("  List<BedDevice> get all => [...x1, ...l4p];")
    lines.append("  List<String> get x1Codes => [for (final d in x1) d.code];")
    lines.append("  List<String> get l4pCodes => [for (final d in l4p) d.code];")
    lines.append("  List<String> get codes => [for (final d in all) d.code];")
    lines.append("")
    lines.append("  /// 房间标题：3A01（6 台）")
    lines.append("  String get label => '$room（${all.length} 台）';")
    lines.append("}")
    lines.append("")
    lines.append("class FloorDevices {")
    lines.append("  const FloorDevices({required this.name, required this.rooms});")
    lines.append("")
    lines.append("  /// 楼层名，与智养通里的楼层一致：2楼 / 3楼 / 3A楼 / 5楼")
    lines.append("  final String name;")
    lines.append("  final List<RoomDevices> rooms;")
    lines.append("")
    lines.append("  List<String> get all => [for (final r in rooms) ...r.codes];")
    lines.append("  int get x1Count => rooms.fold(0, (s, r) => s + r.x1.length);")
    lines.append("  int get l4pCount => rooms.fold(0, (s, r) => s + r.l4p.length);")
    lines.append("}")
    lines.append("")
    lines.append("/// 内置清单：岱岳颐养服务中心 · 服务中心")
    lines.append("const List<FloorDevices> kFloorDevices = [")
    for name, ordered in floors:
        lines.append("  FloorDevices(name: '%s', rooms: [" % name)
        for room, devs in ordered:
            x1 = ", ".join("BedDevice('%s', '%s')" % (c, b) for c, b in devs["x1"])
            l4p = ", ".join("BedDevice('%s', '')" % c for c, _ in devs["l4p"])
            lines.append("    RoomDevices(room: '%s', x1: [%s], l4p: [%s])," % (room, x1, l4p))
        lines.append("  ]),")
    lines.append("];")
    lines.append("")
    lines.append("/// 设备型号（决定它是床位级还是房间级，这里只用于显示）")
    lines.append("enum HicarayKind { x1, l4p }")
    lines.append("")
    lines.append("extension HicarayKindLabel on HicarayKind {")
    lines.append("  String get label => this == HicarayKind.x1 ? '生命体征 X1' : '跌倒 L4P';")
    lines.append("  String get short => this == HicarayKind.x1 ? 'X1' : 'L4P';")
    lines.append("")
    lines.append("  /// 筛选栏用的短名")
    lines.append("  String get filterLabel => this == HicarayKind.x1 ? '生命体征' : '跌倒监测';")
    lines.append("}")
    lines.append("")
    lines.append("/// 一台设备在机构里的位置")
    lines.append("class DeviceLocation {")
    lines.append("  const DeviceLocation({")
    lines.append("    required this.floor,")
    lines.append("    required this.room,")
    lines.append("    required this.kind,")
    lines.append("    required this.floorIndex,")
    lines.append("    required this.roomIndex,")
    lines.append("    this.bed = '',")
    lines.append("  });")
    lines.append("")
    lines.append("  final String floor;")
    lines.append("  final String room;")
    lines.append("  final HicarayKind kind;")
    lines.append("  final int floorIndex;")
    lines.append("  final int roomIndex;")
    lines.append("")
    lines.append("  /// 床位号；跌倒 L4P 为空")
    lines.append("  final String bed;")
    lines.append("")
    lines.append("  /// 3A01 · 1床；跌倒设备显示 3A01")
    lines.append("  String get spotLabel => bed.isEmpty ? room : '$room · $bed床';")
    lines.append("")
    lines.append("  /// 给界面用的一行位置描述")
    lines.append("  String get fullLabel => '$floor $spotLabel · ${kind.label}';")
    lines.append("")
    lines.append("  /// 扫描列表标题：3A01 · 1床 · 生命体征 X1")
    lines.append("  String get shortLabel => '$spotLabel · ${kind.label}';")
    lines.append("")
    lines.append("  /// 任务清单标题：3A01-1床 X1")
    lines.append("  String get taskLabel =>")
    lines.append("      bed.isEmpty ? '$room · ${kind.short}' : '$room-$bed床 · ${kind.short}';")
    lines.append("")
    lines.append("  /// 排序用：先楼层、再房间、再床位、再型号")
    lines.append("  String get sortKey =>")
    lines.append("      '${floorIndex.toString().padLeft(2, '0')}'")
    lines.append("      '${roomIndex.toString().padLeft(3, '0')}'")
    lines.append("      '${bed.isEmpty ? '00' : bed.padLeft(2, '0')}'")
    lines.append("      '${kind.index}';")
    lines.append("}")
    lines.append("")
    lines.append("/// 广播名 → 位置。扫描到设备后直接反查，界面上就能写「3A楼 3A01 · 1床 · 生命体征 X1」。")
    lines.append("final Map<String, DeviceLocation> kDeviceIndex = _buildDeviceIndex();")
    lines.append("")
    lines.append("Map<String, DeviceLocation> _buildDeviceIndex() {")
    lines.append("  final map = <String, DeviceLocation>{};")
    lines.append("  for (var fi = 0; fi < kFloorDevices.length; fi++) {")
    lines.append("    final floor = kFloorDevices[fi];")
    lines.append("    for (var ri = 0; ri < floor.rooms.length; ri++) {")
    lines.append("      final room = floor.rooms[ri];")
    lines.append("      for (final d in room.x1) {")
    lines.append("        map[d.code] = DeviceLocation(")
    lines.append("          floor: floor.name,")
    lines.append("          room: room.room,")
    lines.append("          kind: HicarayKind.x1,")
    lines.append("          floorIndex: fi,")
    lines.append("          roomIndex: ri,")
    lines.append("          bed: d.bed,")
    lines.append("        );")
    lines.append("      }")
    lines.append("      for (final d in room.l4p) {")
    lines.append("        map[d.code] = DeviceLocation(")
    lines.append("          floor: floor.name,")
    lines.append("          room: room.room,")
    lines.append("          kind: HicarayKind.l4p,")
    lines.append("          floorIndex: fi,")
    lines.append("          roomIndex: ri,")
    lines.append("        );")
    lines.append("      }")
    lines.append("    }")
    lines.append("  }")
    lines.append("  return map;")
    lines.append("}")
    lines.append("")
    lines.append("/// 用广播名反查位置（大小写、分隔符都容错）")
    lines.append("DeviceLocation? lookupDevice(String bleName) {")
    lines.append("  final direct = kDeviceIndex[bleName];")
    lines.append("  if (direct != null) return direct;")
    lines.append("  final norm = bleName.toUpperCase().replaceAll('-', '_').replaceAll(' ', '_').trim();")
    lines.append("  final byNorm = kDeviceIndex[norm];")
    lines.append("  if (byNorm != null) return byNorm;")
    lines.append("  // 广播名可能带前后缀（比如厂家固件加了版本号），退一步按包含匹配")
    lines.append("  for (final entry in kDeviceIndex.entries) {")
    lines.append("    if (norm.contains(entry.key) || entry.key.contains(norm)) return entry.value;")
    lines.append("  }")
    lines.append("  return null;")
    lines.append("}")
    lines.append("")
    return "\n".join(lines)


def main():
    floors = build()
    existing = parse_existing()
    diffs = []
    for name, ordered in floors:
        x1 = sum(len(d["x1"]) for _, d in ordered)
        l4p = sum(len(d["l4p"]) for _, d in ordered)
        no_bed = sum(1 for _, d in ordered for c, b in d["x1"] if not b)
        print("%s: %d 间房, X1 %d, L4P %d, 缺床位号 %d" % (name, len(ordered), x1, l4p, no_bed))
        old = existing.get(name, {})
        for room, devs in ordered:
            new_x1 = [c for c, _ in devs["x1"]]
            new_l4p = [c for c, _ in devs["l4p"]]
            old_x1, old_l4p = old.get(room, ([], []))
            if new_x1 != old_x1:
                diffs.append("%s %s X1: 表=%s 旧=%s" % (name, room, new_x1, old_x1))
            if new_l4p != old_l4p:
                diffs.append("%s %s L4P: 表=%s 旧=%s" % (name, room, new_l4p, old_l4p))
        for room in set(old) - {r for r, _ in ordered}:
            diffs.append("%s %s: 旧文件有、表格里没有" % (name, room))
    print("总设备: %d" % sum(len(f.all) for f in [] ) if False else
          "总设备: %d" % sum(sum(len(d["x1"]) + len(d["l4p"]) for _, d in o) for _, o in floors))
    if diffs:
        print("\n与现有 device_lists.dart 的差异（%d 处）：" % len(diffs))
        for d in diffs:
            print("  " + d)
    else:
        print("\n与现有 device_lists.dart 完全一致（只差床位号）。")
    text = render(floors)
    if "--write" in sys.argv:
        with open(DART, "w", encoding="utf-8", newline="\n") as f:
            f.write(text)
        print("\n已写入 %s（%d 行）" % (DART, text.count("\n")))
    else:
        print("\n预览（前 30 行）：")
        print("\n".join(text.splitlines()[:30]))


if __name__ == "__main__":
    main()
