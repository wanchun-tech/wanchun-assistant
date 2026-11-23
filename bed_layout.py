"""沿原表床位顺序分配设备，保留原有内容与格式。"""
from pathlib import Path


def text(value):
    return "" if value is None else str(value).strip()


def inspect_beds(workbook):
    for sheet in workbook.worksheets:
        for row in sheet.iter_rows(max_row=min(sheet.max_row, 20)):
            headings = {text(cell.value): cell.column for cell in row if cell.value is not None}
            code_column = headings.get("设备编码") or headings.get("设备编号")
            if "房间号" not in headings or not code_column:
                continue
            has_beds = "床位号" in headings
            slots = []
            room = ""
            for row_number in range(row[0].row + 1, sheet.max_row + 1):
                room_value = sheet.cell(row_number, headings["房间号"]).value
                if text(room_value):
                    room = text(room_value)
                bed = text(sheet.cell(row_number, headings["床位号"]).value) if has_beds else ''
                if not room or (has_beds and not bed) or (not has_beds and not text(room_value)):
                    continue
                slots.append({"sheet": sheet.title, "row": row_number, "room": room,
                              "bed": bed, "device_id": text(sheet.cell(row_number, code_column).value),
                              "column": code_column})
            return {"sheet": sheet.title, "slots": slots, "has_beds": has_beds}
    return None


def file_key(path):
    return str(Path(path).resolve()).casefold()


def slot_key(slot):
    return f"{slot['sheet']}:{slot['row']}:{slot['room']}:{slot['bed']}"


def plan_beds(layout, entries, target):
    key = file_key(target)
    selected = [entry for entry in entries if entry.get("target_file") == key]
    reserved = {(entry["target_sheet"], entry["target_row"]) for entry in selected}
    available = [slot for slot in layout['slots']
                 if not slot['device_id'] and (slot['sheet'], slot['row']) not in reserved]
    next_slot = dict(available[0]) if available else None
    if next_slot:
        next_slot['key'] = slot_key(next_slot)
    assigned = sum(bool(slot['device_id']) or (slot['sheet'], slot['row']) in reserved for slot in layout['slots'])
    return {"mode": "beds", "has_beds": layout.get('has_beds', True), "total": len(layout['slots']), "filled": assigned,
            "remaining": len(available), "next": next_slot}


def apply_beds(workbook, layout, entries, target):
    """写入前先验证所有目标，任一冲突均不修改工作簿。"""
    slots = {(slot['sheet'], slot['row']): slot for slot in layout['slots']}
    key = file_key(target)
    changes = []
    for entry in entries:
        if entry.get('target_file') != key:
            continue
        slot = slots.get((entry['target_sheet'], entry['target_row']))
        if not slot or slot['room'] != entry['room'] or slot['bed'] != entry['bed']:
            raise ValueError("原表房间或床位顺序已变化，已暂停写入，请恢复床位顺序后再同步。")
        if any(other['device_id'] == entry['device_id'] and
               (other['sheet'], other['row']) != (slot['sheet'], slot['row'])
               for other in layout['slots']):
            raise ValueError(f"设备 {entry['device_id']} 已出现在其他床位，已暂停写入，请核对原表。")
        if slot['device_id'] and slot['device_id'] != entry['device_id']:
            raise ValueError(f"{slot['room']} 房间 {slot['bed']} 号床已有其他编码，已暂停写入，避免覆盖。")
        if not slot['device_id']:
            changes.append((slot, entry['device_id']))
    for slot, device_id in changes:
        cell = workbook[slot['sheet']].cell(slot['row'], slot['column'])
        cell.value = device_id
        cell.data_type = 's'
        cell.number_format = '@'
    return len(changes)
