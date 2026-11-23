"""汇总目录中的设备表：只读取房间号、床位号和设备编码，不修改任何源文件。"""
from __future__ import annotations

import re
from pathlib import Path

from openpyxl import load_workbook

FLOOR = re.compile(r"-(?P<floor>[^-]+?楼)$")
DEVICE_TYPES = ("驰通达AI呼叫对讲", "希卡立生命体征", "希卡立跌倒", "盛通水浸",
                "盛通门磁", "盛通红外", "sos-盛通", "sos-驰通达", "X1")
FACILITY_MARKS = ("服务中心", "岱庙店", "岱庙")
CODE_HEADERS = ("设备编码", "设备编号", "设备ID")


def text(value):
    return "" if value is None else str(value).strip()


def parse_name(path):
    """从文件名解析机构、设备类型和楼层，例如「…盛通水浸-3A楼.xlsx」。"""
    stem = Path(path).stem
    match = FLOOR.search(stem)
    floor = match.group("floor") if match else ""
    rest = stem[:match.start()] if match else stem
    for kind in DEVICE_TYPES:
        position = rest.find(kind)
        if position >= 0:
            return {"facility": rest[:position], "device_type": kind, "floor": floor}
    for mark in FACILITY_MARKS:
        position = rest.find(mark)
        if position >= 0:
            end = position + len(mark)
            return {"facility": rest[:end], "device_type": rest[end:], "floor": floor}
    return {"facility": rest, "device_type": "", "floor": floor}


def natural(value):
    """让 2 楼排在 10 楼之前，3A 楼与 3 楼相邻。"""
    return tuple(int(part) if part.isdigit() else part for part in re.split(r"(\d+)", text(value)))


def scan_rows(path):
    """返回第一个可识别表页中的 [{sheet,row,room,bed,device_id}]；无法识别时返回 None。"""
    workbook = load_workbook(path, data_only=True)
    try:
        for sheet in workbook.worksheets:
            rows = scan_sheet(sheet)
            if rows is not None:
                return rows
        return None
    finally:
        workbook.close()


def scan_sheet(sheet):
    for header_row in range(1, min(sheet.max_row, 20) + 1):
        headings = {text(sheet.cell(header_row, column).value): column
                    for column in range(1, sheet.max_column + 1)
                    if sheet.cell(header_row, column).value is not None}
        code_column = next((headings[name] for name in CODE_HEADERS if name in headings), None)
        if not code_column:
            continue
        return scan_body(sheet, header_row, headings.get("房间号"), headings.get("床位号"), code_column)
    return None


def scan_body(sheet, header_row, room_column, bed_column, code_column):
    rows = []
    room = ""
    for row_number in range(header_row + 1, sheet.max_row + 1):
        room_value = text(sheet.cell(row_number, room_column).value) if room_column else ""
        if room_value:
            room = room_value
        bed = text(sheet.cell(row_number, bed_column).value) if bed_column else ""
        device_id = text(sheet.cell(row_number, code_column).value)
        if not device_id:
            # 无设备编码时只保留真实的空床位/空房间；空行和沿用房间号的空行不计入。
            if bed_column:
                if not bed:
                    continue
            elif not room_value:
                continue
            if not room:
                continue
        rows.append({"sheet": sheet.title, "row": row_number,
                     "room": room, "bed": bed, "device_id": device_id})
    return rows
