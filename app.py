"""手机拍照扫码，记录先落盘，再同步到指定 Excel。"""
from __future__ import annotations

import io
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import sqlite3
import threading
import time
from contextlib import contextmanager
from datetime import datetime
from urllib.parse import parse_qs, urlparse

import cv2
import numpy as np
try:
    import zxingcpp
except ImportError:
    zxingcpp = None
from flask import Flask, jsonify, make_response, render_template, request, send_file
from openpyxl import Workbook, load_workbook
from openpyxl.styles import Alignment, Font, PatternFill
from bed_layout import inspect_beds, plan_beds, apply_beds, file_key
from summary import natural, parse_name, scan_rows, text

ROOT = Path(__file__).resolve().parent
HEADERS = ["序号", "设备ID", "扫码原文", "录入时间", "备注"]
SUMMARY_HEADERS = ["序号", "机构", "设备类型", "楼层", "房间号", "床位号", "设备编码", "状态", "来源文件", "表内行号"]
LOCK = threading.RLock()
SYNC_CACHE = {}
LAYOUT_CACHE = {}
SUMMARY_CACHE = {}
app = Flask(__name__)
app.config["MAX_CONTENT_LENGTH"] = 20 * 1024 * 1024
app.config["DATA_DIR"] = ROOT / "data"
app.config["TARGET"] = ROOT / "寿比泰山岱岳区颐养服务中心X1.xlsx"
app.config["TOKEN"] = ""
app.config["LAN_URL"] = ""
app.config["CONFIG_PATH"] = ROOT / "config.json"


@contextmanager
def database():
    directory = Path(app.config["DATA_DIR"])
    directory.mkdir(parents=True, exist_ok=True)
    db = sqlite3.connect(directory / "records.sqlite3", timeout=15)
    try:
        db.row_factory = sqlite3.Row
        db.execute("""CREATE TABLE IF NOT EXISTS records (
            number INTEGER PRIMARY KEY AUTOINCREMENT,
            device_id TEXT NOT NULL UNIQUE, raw TEXT NOT NULL,
            created_at TEXT NOT NULL, note TEXT NOT NULL)""")
        columns = {row[1] for row in db.execute('PRAGMA table_info(records)')}
        for name, kind in [('target_file', 'TEXT'), ('target_sheet', 'TEXT'), ('target_row', 'INTEGER'), ('room', 'TEXT'), ('bed', 'TEXT')]:
            if name not in columns:
                db.execute(f'ALTER TABLE records ADD COLUMN {name} {kind}')
        db.commit()
        with db:
            yield db
    finally:
        db.close()


def records():
    with database() as db:
        return [dict(row) for row in db.execute("SELECT * FROM records ORDER BY number")]


def entries_for(target, entries=None):
    key = file_key(target)
    is_current = key == file_key(app.config['TARGET'])
    return [entry for entry in (entries if entries is not None else records())
            if entry.get('target_file') == key or (not entry.get('target_file') and is_current)]


def table_files():
    directory = Path(app.config['TARGET']).parent.resolve()
    return sorted([path for path in directory.glob('*.xlsx')
                   if not path.name.startswith(('~$', '.')) and path.resolve().parent == directory], key=lambda p: p.name)


def saved_records():
    """汇总只读打开记录库，不建表、不改数据。"""
    path = Path(app.config['DATA_DIR']) / 'records.sqlite3'
    if not path.exists():
        return []
    connection = sqlite3.connect(path.resolve().as_uri() + '?mode=ro', uri=True, timeout=15)
    try:
        connection.row_factory = sqlite3.Row
        columns = {row[1] for row in connection.execute('PRAGMA table_info(records)')}
        if not columns:
            return []
        return [dict(row) for row in connection.execute("SELECT * FROM records ORDER BY number")]
    finally:
        connection.close()


def summary_rows():
    """汇总所有设备表与待同步记录；文件、记录均未变化时复用上次结果。"""
    with LOCK:
        tables = table_files()
        entries = saved_records()
        signature = (tuple((path.name, file_stamp(path)) for path in tables),
                     tuple(tuple(sorted(entry.items())) for entry in entries))
        cached = SUMMARY_CACHE.get('signature')
        if cached == signature:
            return SUMMARY_CACHE['result']
        result = _summary_rows(tables, entries)
        SUMMARY_CACHE.clear()
        SUMMARY_CACHE.update(signature=signature, result=result)
        return result


def _summary_rows(tables, entries):
    rows = []
    slots = {}
    seen = {}
    sources = []
    skipped = []
    conflicts = 0
    for path in tables:
        try:
            scanned = scan_rows(path)
        except Exception:
            app.logger.exception('汇总读取表格失败：%s', path.name)
            skipped.append(path.name)
            continue
        if not scanned:
            skipped.append(path.name)
            continue
        sources.append(path.name)
        info = parse_name(path)
        for slot in scanned:
            device_id = slot['device_id']
            row = {'facility': info['facility'], 'device_type': info['device_type'], 'floor': info['floor'],
                   'room': slot['room'], 'bed': slot['bed'], 'device_id': device_id,
                   'status': '已写入' if device_id else '空位', 'file': path.name, 'line': slot['row']}
            if device_id:
                previous = seen.get(device_id)
                if previous is not None:
                    # 同一编码出现在多张表时只保留一次，优先保留带房间号的信息。
                    if not previous['room'] and row['room']:
                        previous.update({key: row[key] for key in
                                         ('facility', 'device_type', 'floor', 'room', 'bed', 'file', 'line', 'status')})
                    continue
                seen[device_id] = row
            rows.append(row)
            slots[(file_key(path), slot['sheet'], slot['row'])] = row

    for entry in entries:
        device_id = text(entry.get('device_id'))
        if not device_id:
            continue
        key = entry.get('target_file') or file_key(app.config['TARGET'])
        slot = slots.get((key, entry.get('target_sheet'), entry.get('target_row')))
        if slot is not None:
            if slot['device_id']:
                if slot['device_id'] != device_id:
                    conflicts += 1
                continue
            if device_id in seen:
                continue
            slot.update(device_id=device_id, status='待同步')
            seen[device_id] = slot
            continue
        if device_id in seen:
            continue
        path = next((item for item in tables if file_key(item) == key), None)
        if path is None:
            continue
        info = parse_name(path)
        row = {'facility': info['facility'], 'device_type': info['device_type'], 'floor': info['floor'],
               'room': text(entry.get('room')), 'bed': text(entry.get('bed')), 'device_id': device_id,
               'status': '待同步', 'file': path.name, 'line': entry.get('target_row') or ''}
        rows.append(row)
        seen[device_id] = row

    rows.sort(key=lambda row: (row['facility'], row['device_type'], natural(row['floor']),
                               natural(row['room']), natural(row['bed']), natural(row['device_id'])))
    return {
        'rows': rows,
        'tables': len(sources),
        'sources': sources,
        'skipped': skipped,
        'pending': sum(row['status'] == '待同步' for row in rows),
        'empty': sum(not row['device_id'] for row in rows),
        'conflicts': conflicts,
    }


def table_contains_device(target, device_id):
    """Check the manually maintained workbook as the source of truth."""
    target = Path(target)
    if not target.exists():
        return False
    workbook = load_workbook(target, read_only=True, data_only=True)
    try:
        for sheet in workbook.worksheets:
            for row in sheet.iter_rows(values_only=True):
                if any(value is not None and str(value).strip() == device_id for value in row):
                    return True
        return False
    finally:
        workbook.close()


def backup_table(target):
    directory = Path(app.config['DATA_DIR']) / 'backups'
    directory.mkdir(parents=True, exist_ok=True)
    backup = directory / target.name
    if not backup.exists():
        shutil.copy2(target, backup)


def file_stamp(target):
    try:
        stat = target.stat()
        return stat.st_mtime_ns, stat.st_size
    except FileNotFoundError:
        return None


def bed_state(entries=None):
    target = Path(app.config['TARGET'])
    if not target.exists():
        return {"mode": "list"}, None
    key, stamp = file_key(target), file_stamp(target)
    cached = LAYOUT_CACHE.get(key)
    if cached and cached[0] == stamp:
        layout = cached[1]
    else:
        workbook = load_workbook(target)
        try:
            layout = inspect_beds(workbook)
        finally:
            workbook.close()
        if file_stamp(target) == stamp:
            LAYOUT_CACHE[key] = (stamp, layout)
    if layout is None:
        return {"mode": "list"}, None
    return plan_beds(layout, entries if entries is not None else records(), target), layout


def fill_sheet(sheet, rows):
    for column, header in enumerate(HEADERS, 1):
        cell = sheet.cell(1, column, header)
        cell.font = Font(bold=True, color="FFFFFF")
        cell.fill = PatternFill("solid", fgColor="24634B")
    for index, record in enumerate(rows, 2):
        values = [index - 1, record["device_id"], record["raw"], record["created_at"], record["note"]]
        for column, value in enumerate(values, 1):
            cell = sheet.cell(index, column, value)
            # ID 和二维码内容始终作为文本，保留前导零并避免公式执行。
            if column != 1:
                cell.data_type = "s"
                cell.number_format = "@"
            cell.alignment = Alignment(vertical="top", wrap_text=True)
    for name, width in {"A": 9, "B": 30, "C": 55, "D": 23, "E": 32}.items():
        sheet.column_dimensions[name].width = width
    sheet.freeze_panes = "A2"
    sheet.auto_filter.ref = f"A1:E{max(1, len(rows) + 1)}"


def fill_summary(sheet, rows):
    for column, header in enumerate(SUMMARY_HEADERS, 1):
        cell = sheet.cell(1, column, header)
        cell.font = Font(bold=True, color="FFFFFF")
        cell.fill = PatternFill("solid", fgColor="24634B")
    for index, record in enumerate(rows, 2):
        values = [index - 1, record["facility"], record["device_type"], record["floor"], record["room"],
                  record["bed"], record["device_id"], record["status"], record["file"], record["line"]]
        for column, value in enumerate(values, 1):
            cell = sheet.cell(index, column, value)
            # 楼层、房间号、床位号和设备编码按文本保存，保留前导零并避免公式执行。
            if 2 <= column <= 9:
                cell.data_type = "s"
                cell.number_format = "@"
            cell.alignment = Alignment(vertical="top", wrap_text=True)
    for name, width in {"A": 8, "B": 26, "C": 20, "D": 10, "E": 11, "F": 9,
                        "G": 26, "H": 11, "I": 44, "J": 10}.items():
        sheet.column_dimensions[name].width = width
    sheet.freeze_panes = "A2"
    sheet.auto_filter.ref = f"A1:J{max(1, len(rows) + 1)}"


def sync_excel(target=None):
    """文件与记录均未变化时复用成功结果；占用和失败仍按原周期重试。"""
    with LOCK:
        target = Path(target or app.config['TARGET'])
        rows = entries_for(target)
        key = (file_key(target), file_key(Path(app.config['DATA_DIR'])))
        signature = (file_stamp(target), target.with_name('~$' + target.name).exists(),
                     tuple(tuple(sorted(row.items())) for row in rows))
        cached = SYNC_CACHE.get(key)
        if cached and cached[0] == signature:
            return cached[1]
        result = _sync_excel(target, rows)
        if result['ok']:
            signature = (file_stamp(target), target.with_name('~$' + target.name).exists(), signature[2])
            SYNC_CACHE[key] = (signature, result)
        return result


def _sync_excel(target, rows):
    """仅操作空白表或本工具建立的记录表；占用时保留待同步记录。"""
    with LOCK:
        if not rows:
            return {"ok": True, "message": "尚无记录，原表保持不变"}
        temporary = target.with_name(f".{target.stem}.sync.xlsx")
        workbook = None
        try:
            if target.exists():
                # Excel 打开文件时即使允许替换，也可能在关闭时覆盖更新，因此主动等待。
                if target.with_name("~$" + target.name).exists():
                    return {"ok": False, "message": "记录已保存在电脑。请关闭 Excel/WPS 中的原表，系统每 5 秒自动重试同步。"}
                workbook = load_workbook(target)
                layout = inspect_beds(workbook)
                if layout is not None:
                    try:
                        changed = apply_beds(workbook, layout, rows, target)
                    except ValueError as exc:
                        return {"ok": False, "message": str(exc)}
                    if changed:
                        backup_table(target)
                        workbook.save(temporary)
                        workbook.close()
                        workbook = None
                        os.replace(temporary, target)
                    return {"ok": True, "message": "设备编码已按房间、床位顺序写入原表"}
                sheet = workbook.active
                existing = [sheet.cell(1, c).value for c in range(1, 6)]
                blank = not any(cell.value is not None for row in sheet for cell in row)
                if not blank and existing != HEADERS:
                    return {"ok": False, "message": "原表已有其他格式的数据，已保留原表。请下载扫码记录 Excel，避免覆盖。"}
                # 核对已同步部分，避免覆盖用户在 Excel 里手动编辑的行。
                if not blank:
                    for row_index, cells in enumerate(sheet.iter_rows(min_row=2, max_col=5, values_only=True), 0):
                        if not any(value is not None for value in cells):
                            continue
                        if row_index >= len(rows):
                            return {"ok": False, "message": "原表有额外记录，已暂停同步。可下载完整扫码记录。"}
                        entry = rows[row_index]
                        expected = [row_index + 1, entry['device_id'], entry['raw'], entry['created_at'], entry['note']]
                        if list(cells) != [value if value != '' else None for value in expected]:
                            return {"ok": False, "message": "检测到原表被手动修改，已暂停同步以保留修改。可下载扫码记录。"}
                    if sheet.max_row == len(rows) + 1:
                        return {"ok": True, "message": f"已同步到电脑 Excel，共 {len(rows)} 台设备"}
                backup_table(target)
            else:
                workbook = Workbook()
                sheet = workbook.active
            fill_sheet(sheet, rows)
            workbook.save(temporary)
            workbook.close()
            workbook = None
            os.replace(temporary, target)
            return {"ok": True, "message": f"已同步到电脑 Excel，共 {len(rows)} 台设备"}
        except PermissionError:
            return {"ok": False, "message": "记录已保存在电脑，表格被占用。请关闭 Excel/WPS，稍后自动同步。"}
        except Exception as exc:
            app.logger.exception("同步 Excel 失败")
            return {"ok": False, "message": f"记录已保存在电脑，Excel 暂未同步（{type(exc).__name__}）。可下载记录表。"}
        finally:
            if workbook is not None:
                workbook.close()
            temporary.unlink(missing_ok=True)


def extract_id(raw):
    # 已知结构才提取；始终在页面展示结果，交由扫码人核对。
    try:
        payload = json.loads(raw)
        if isinstance(payload, dict):
            for key in ["deviceId", "device_id", "deviceid", "id", "sn", "SN"]:
                if key in payload and isinstance(payload[key], (str, int)):
                    return str(payload[key])
    except (ValueError, TypeError):
        pass
    parsed = urlparse(raw)
    if parsed.scheme in ("http", "https"):
        query = parse_qs(parsed.query)
        for key in ["deviceId", "device_id", "deviceid", "id", "sn", "SN"]:
            if query.get(key):
                return query[key][0]
    return raw


def decode_image(content, live=False):
    if not content:
        return []
    picture = cv2.imdecode(np.frombuffer(content, np.uint8), cv2.IMREAD_COLOR)
    if picture is None:
        raise ValueError("无法读取照片，请选择 JPG、PNG 或 WebP；iPhone 可改用兼容格式拍摄。")

    if zxingcpp is not None:
        results = zxingcpp.read_barcodes(
            picture,
            formats=zxingcpp.BarcodeFormat.QRCode,
            try_rotate=True,
            try_downscale=True,
            try_invert=True,
        )
        found = []
        for result in results:
            value = result.text
            if value and value not in found:
                found.append(value)
        if found or live:
            return found

    # Keep OpenCV as a fallback for uploaded photos if zxing-cpp cannot decode them.
    detector = cv2.QRCodeDetector()
    height, width = picture.shape[:2]
    found = []
    attempted_sizes = set()
    for edge in [1800, 1000, 2600]:
        ratio = min(1, edge / max(height, width))
        size = (round(width * ratio), round(height * ratio))
        if size in attempted_sizes:
            continue
        attempted_sizes.add(size)
        candidate = cv2.resize(picture, None, fx=ratio, fy=ratio) if ratio < 1 else picture
        success, decoded, _, _ = detector.detectAndDecodeMulti(candidate)
        if success:
            found.extend(value for value in decoded if value and value not in found)
        if found:
            break
        value, _, _ = detector.detectAndDecode(candidate)
        if value:
            found.append(value)
            break
    return found


@app.before_request
def authorize():
    if request.path == "/" and secrets.compare_digest(request.args.get("key", ""), app.config["TOKEN"]) and app.config["TOKEN"]:
        return None
    token = request.cookies.get("scanner_access", "")
    if not app.config["TOKEN"] or not secrets.compare_digest(token, app.config["TOKEN"]):
        return jsonify(error="请使用电脑页面上的二维码或完整链接打开扫码工具。"), 403
    if request.method == "POST" and request.headers.get("X-Scanner-Request") != "1":
        return jsonify(error="请求来源无效，请在扫码页面操作。"), 403


@app.after_request
def no_cache(response):
    response.headers["Cache-Control"] = "no-store"
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["Referrer-Policy"] = "no-referrer"
    response.headers["X-Frame-Options"] = "DENY"
    return response


@app.errorhandler(413)
def too_large(_error):
    return jsonify(error="照片超过 20 MB，请降低分辨率后重新上传。"), 413


@app.get("/")
def home():
    response = make_response(render_template("index.html", target=Path(app.config["TARGET"]).name, lan_url=app.config["LAN_URL"]))
    response.set_cookie("scanner_access", app.config["TOKEN"], httponly=True, samesite="Strict")
    return response


@app.get("/api/status")
def status():
    with LOCK:
        entries = entries_for(app.config['TARGET'])
        synced = sync_excel()
        try:
            placement, _ = bed_state(entries)
        except Exception:
            placement = {"mode": "error", "message": "暂时无法读取床位表，请保存并关闭原表后刷新。"}
        return jsonify(records=list(reversed(entries)), count=len(entries), sync=synced, placement=placement,
                       current_file=Path(app.config['TARGET']).name, tables=[path.name for path in table_files()])


@app.post('/api/tables/select')
def select_table():
    payload = request.get_json(silent=True)
    if not isinstance(payload, dict) or not isinstance(payload.get('name'), str):
        return jsonify(error='请选择要登记的表格。'), 400
    with LOCK:
        available = {path.name: path for path in table_files()}
        target = available.get(payload['name'])
        if target is None:
            return jsonify(error='该表格不在当前目录中，请将 Excel 放到扫码程序所在目录后刷新。'), 400
        if payload.get('current_file') != Path(app.config['TARGET']).name:
            return jsonify(error='当前表格已变化，请刷新后重新选择。'), 409
        try:
            workbook = load_workbook(target)
            try:
                layout = inspect_beds(workbook)
                if not layout or not layout['slots']:
                    return jsonify(error='该表格未找到可登记的房间，请检查“房间号”和“设备编码”表头。'), 400
            finally:
                workbook.close()
            config = Path(app.config['CONFIG_PATH'])
            settings = json.loads(config.read_text(encoding='utf-8-sig')) if config.exists() else {}
            settings['excel_file'] = target.name
            temporary = config.with_name(config.name + '.tmp')
            temporary.write_text(json.dumps(settings, ensure_ascii=False, indent=2), encoding='utf-8')
            os.replace(temporary, config)
        except Exception:
            app.logger.exception('切换表格失败')
            return jsonify(error='表格读取或切换设置保存失败，请保存原表后重试。'), 400
        sync_excel()
        app.config['TARGET'] = target
        return jsonify(message=f'已切换到 {target.name}', current_file=target.name)


@app.post("/api/decode")
def decode():
    photo = request.files.get("photo")
    if photo is None:
        return jsonify(error="请先拍摄或选择二维码照片。"), 400
    try:
        values = decode_image(photo.read(), live=request.form.get('live') == '1')
    except (ValueError, cv2.error):
        return jsonify(error="无法识别照片格式，请使用清晰的 JPG/PNG 照片，保持二维码完整入镜。"), 400
    if not values:
        return jsonify(error="没有识别到二维码。请靠近、对焦，保持四角完整，避免反光后重拍；也可手动输入设备 ID。"), 422
    return jsonify(results=[{"raw": value, "device_id": extract_id(value)} for value in values])


@app.post("/api/records")
def add_record():
    payload = request.get_json(silent=True) or {}
    if not isinstance(payload, dict):
        return jsonify(error="提交格式不正确。"), 400
    for key in ("device_id", "raw", "note"):
        if not isinstance(payload.get(key, ""), str):
            return jsonify(error="设备 ID、扫码原文和备注必须是文字。"), 400
    device_id = payload.get("device_id", "").strip()
    raw = payload.get("raw", "").strip() or device_id
    note = payload.get("note", "").strip()
    if not device_id or len(device_id) > 2048 or len(raw) > 16000 or len(note) > 2000:
        return jsonify(error="请填写设备 ID（最多 2048 字），二维码原文最多 16000 字，备注最多 2000 字。"), 400
    if any(ord(char) < 32 and char not in '\t\n\r' for char in device_id + raw + note):
        return jsonify(error="内容含有不可写入 Excel 的控制字符，请检查设备 ID。"), 400
    with LOCK:
        if payload.get('target_file') != Path(app.config['TARGET']).name:
            return jsonify(error='登记表格已变化，尚未保存。请刷新后核对当前表格，再重新扫码。'), 409
        entries = records()
        try:
            placement, layout = bed_state(entries)
        except Exception:
            return jsonify(error="无法读取原表，尚未登记。请保存并关闭原表后重试。"), 409
        assigned = None
        if layout is not None:
            assigned = placement['next']
            if any(slot['device_id'] == device_id for slot in layout['slots']):
                return jsonify(error="该设备编码已在原表中，不能重复登记。", duplicate=True), 409
            if assigned is None:
                return jsonify(error="所有床位的设备编码均已填写或已排队，没有空白床位。"), 409
            if payload.get('slot_key') and payload['slot_key'] != assigned['key']:
                return jsonify(error="下一床位已变化，尚未登记。请刷新后核对房间和床位，再确认。"), 409
        with database() as db:
            existing = db.execute("SELECT * FROM records WHERE device_id=?", (device_id,)).fetchone()
            if existing:
                origin = Path(existing['target_file']).name if existing['target_file'] else '设备记录表'
                still_present = True
                if existing['target_file']:
                    try:
                        still_present = table_contains_device(existing['target_file'], device_id)
                    except Exception:
                        app.logger.exception('检查旧表设备失败，保留重复记录')
                if still_present:
                    return jsonify(error=f"该设备已在 {origin} 登记，首次录入时间：{existing['created_at']}", duplicate=True), 409
                db.execute("DELETE FROM records WHERE number=?", (existing['number'],))
            created_at = datetime.now().astimezone().isoformat(timespec="seconds")
            db.execute("""INSERT INTO records(device_id,raw,created_at,note,target_file,target_sheet,target_row,room,bed)
                       VALUES(?,?,?,?,?,?,?,?,?)""", (device_id, raw, created_at, note,
                       file_key(app.config['TARGET']),
                       assigned['sheet'] if assigned else None, assigned['row'] if assigned else None,
                       assigned['room'] if assigned else None, assigned['bed'] if assigned else None))
        synced = sync_excel()
    message = (f"已登记到 {assigned['room']} 房间" + (f" · {assigned['bed']} 号床" if assigned['bed'] else '')) if assigned else "设备已登记"
    return jsonify(message=message, sync=synced, assigned=assigned), 201


@app.get("/export.xlsx")
def export():
    with LOCK:
        target = Path(app.config['TARGET'])
        entries = entries_for(target)
        workbook = load_workbook(target) if target.exists() else Workbook()
        layout = inspect_beds(workbook)
        if layout is not None:
            try:
                apply_beds(workbook, layout, entries, target)
            except ValueError as exc:
                workbook.close()
                return jsonify(error=str(exc)), 409
        else:
            workbook.close()
            workbook = Workbook()
            fill_sheet(workbook.active, entries)
        content = io.BytesIO()
        workbook.save(content)
        workbook.close()
    content.seek(0)
    return send_file(content, as_attachment=True, download_name=target.stem + '-扫码记录.xlsx', mimetype="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")


@app.get("/summary.xlsx")
def summary_export():
    with LOCK:
        summary = summary_rows()
        workbook = Workbook()
        sheet = workbook.active
        sheet.title = "设备汇总"
        fill_summary(sheet, summary['rows'])
        content = io.BytesIO()
        workbook.save(content)
        workbook.close()
    content.seek(0)
    return send_file(content, as_attachment=True, download_name=f"设备汇总表-{datetime.now():%Y%m%d}.xlsx",
                     mimetype="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")


@app.get("/entry-qr.png")
def entry_qr():
    matrix = cv2.QRCodeEncoder_create().encode(app.config["LAN_URL"])
    matrix = cv2.copyMakeBorder(matrix, 4, 4, 4, 4, cv2.BORDER_CONSTANT, value=255)
    matrix = cv2.resize(matrix, (420, 420), interpolation=cv2.INTER_NEAREST)
    _, data = cv2.imencode(".png", matrix)
    return send_file(io.BytesIO(data.tobytes()), mimetype="image/png")


def lan_ip():
    connection = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        connection.connect(("192.0.2.1", 80))
        return connection.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        connection.close()


def sync_loop():
    with app.app_context():
        while True:
            time.sleep(5)
            with LOCK:
                known = {entry['target_file'] for entry in records() if entry.get('target_file')}
                targets = [target for target in table_files() if file_key(target) in known]
            for target in targets:
                sync_excel(target)


def main():
    directory = Path(app.config["DATA_DIR"])
    directory.mkdir(parents=True, exist_ok=True)
    key_file = directory / "access-key.txt"
    if not key_file.exists():
        key_file.write_text(secrets.token_urlsafe(24), encoding="utf-8")
    app.config["TOKEN"] = key_file.read_text(encoding="utf-8").strip()
    config = Path(app.config['CONFIG_PATH'])
    settings = json.loads(config.read_text(encoding="utf-8-sig")) if config.exists() else {}
    if settings.get("excel_file"):
        app.config["TARGET"] = ROOT / settings["excel_file"]
    port = int(settings.get("port", 8765))
    host_ip = settings.get("lan_ip") or lan_ip()
    local_url = f"http://127.0.0.1:{port}/?key={app.config['TOKEN']}"
    app.config["LAN_URL"] = f"http://{host_ip}:{port}/?key={app.config['TOKEN']}"
    (directory / "打开页面.txt").write_text(f"电脑打开：{local_url}\n手机打开：{app.config['LAN_URL']}\n手机与电脑需连接同一 Wi-Fi。\n", encoding="utf-8")
    print(f"电脑打开：{local_url}", flush=True)
    print(f"手机打开：{app.config['LAN_URL']}", flush=True)
    threading.Thread(target=sync_loop, daemon=True).start()
    app.run(host="0.0.0.0", port=port, debug=False, threaded=True)


if __name__ == "__main__":
    main()
