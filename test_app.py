"""使用临时目录验证扫码、落盘和 Excel 占用恢复，不改动真实台账。"""
import io
import json
from concurrent.futures import ThreadPoolExecutor

import cv2
import numpy as np
import pytest
from openpyxl import Workbook, load_workbook

import app as scanner


@pytest.fixture
def client(tmp_path, monkeypatch):
    monkeypatch.setitem(scanner.app.config, "DATA_DIR", tmp_path / "data")
    monkeypatch.setitem(scanner.app.config, "TARGET", tmp_path / "台账.xlsx")
    monkeypatch.setitem(scanner.app.config, "TOKEN", "test-local-key")
    monkeypatch.setitem(scanner.app.config, "LAN_URL", "http://192.168.1.2:8765/?key=test-local-key")
    monkeypatch.setitem(scanner.app.config, "TESTING", True)
    monkeypatch.setitem(scanner.app.config, "CONFIG_PATH", tmp_path / 'config.json')
    workbook = Workbook()
    workbook.save(scanner.app.config["TARGET"])
    workbook.close()
    result = scanner.app.test_client()
    assert result.get("/?key=test-local-key").status_code == 200
    return result


def save(client, device_id="001234567890123456", raw=None, note=""):
    return client.post("/api/records", json={"device_id": device_id, "raw": raw or device_id, "note": note, "target_file": scanner.app.config['TARGET'].name}, headers={"X-Scanner-Request": "1"})


def test_auth_and_validation(client):
    assert scanner.app.test_client().get('/api/status').status_code == 403
    assert client.post('/api/records', json={"device_id": "test"}).status_code == 403
    assert save(client, "").status_code == 400
    assert save(client, "abc\x01").status_code == 400
    assert client.post('/api/records', json=[1], headers={"X-Scanner-Request": "1"}).status_code == 400


def test_save_excel_duplicate_and_restart(client):
    assert save(client, note="一楼 101").status_code == 201
    assert save(client).status_code == 409
    assert len(scanner.records()) == 1
    workbook = load_workbook(scanner.app.config["TARGET"])
    assert workbook.active['B2'].value == "001234567890123456"
    assert workbook.active['B2'].data_type == "s"
    assert workbook.active['E2'].value == "一楼 101"
    workbook.close()
    assert (scanner.app.config["DATA_DIR"] / 'backups' / scanner.app.config['TARGET'].name).exists()
    # 新连接仍可读到已提交记录；重复刷新不重写文件。
    before = scanner.app.config["TARGET"].stat().st_mtime_ns
    assert scanner.sync_excel()['ok']
    assert scanner.app.config["TARGET"].stat().st_mtime_ns == before


def test_locked_excel_recovery_and_export(client):
    target = scanner.app.config["TARGET"]
    locked = target.with_name('~$' + target.name)
    locked.touch()
    response = save(client, "=1+2")
    assert response.status_code == 201
    assert response.json['sync']['ok'] is False
    assert len(scanner.records()) == 1
    download = client.get('/export.xlsx')
    workbook = load_workbook(io.BytesIO(download.data))
    assert workbook.active['B2'].value == '=1+2'
    assert workbook.active['B2'].data_type == 's'
    workbook.close()
    locked.unlink()
    assert scanner.sync_excel()['ok']
    assert save(client, '00002').status_code == 201
    assert save(client, '00003').status_code == 201
    workbook = load_workbook(target)
    assert workbook.active.max_row == 4
    assert workbook.active['E2'].value is None
    workbook.close()


def test_manual_edits_preserved(client):
    save(client, '001')
    target = scanner.app.config['TARGET']
    workbook = load_workbook(target)
    workbook.active['E2'] = '人工备注'
    workbook.save(target)
    workbook.close()
    response = save(client, '002')
    assert not response.json['sync']['ok']
    workbook = load_workbook(target)
    assert workbook.active['E2'].value == '人工备注'
    assert workbook.active.max_row == 2
    workbook.close()
    assert len(scanner.records()) == 2


def test_real_qr_photo_and_extraction(client):
    raw = 'https://example.com/device?deviceId=00001234'
    matrix = cv2.QRCodeEncoder_create().encode(raw)
    matrix = cv2.copyMakeBorder(matrix, 4, 4, 4, 4, cv2.BORDER_CONSTANT, value=255)
    matrix = cv2.resize(matrix, (700, 700), interpolation=cv2.INTER_NEAREST)
    _, picture = cv2.imencode('.jpg', matrix)
    response = client.post('/api/decode', data={'photo': (io.BytesIO(picture.tobytes()), '设备.jpg')}, headers={'X-Scanner-Request': '1'})
    assert response.status_code == 200
    assert response.json['results'] == [{'raw': raw, 'device_id': '00001234'}]
    assert scanner.extract_id('{"device_id":"00042"}') == '00042'
    assert scanner.extract_id('ABC-123') == 'ABC-123'
    assert client.get('/entry-qr.png').status_code == 200
    response = client.post('/api/decode', data={'photo': (io.BytesIO(b'bad image'), 'bad.jpg')}, headers={'X-Scanner-Request': '1'})
    assert response.status_code == 400


def test_concurrent_duplicate(client):
    def submit(_index):
        connection = scanner.app.test_client()
        connection.set_cookie('scanner_access', 'test-local-key')
        return save(connection, '同一设备').status_code
    with ThreadPoolExecutor(max_workers=4) as pool:
        results = list(pool.map(submit, range(4)))
    assert results.count(201) == 1
    assert results.count(409) == 3
    assert len(scanner.records()) == 1


def prepare_beds():
    workbook = Workbook()
    sheet = workbook.active
    sheet.title = '床位表'
    sheet.append(['房间号', '床位号', '设备编码'])
    for values in [(601, 1, None), (None, 2, '已装设备'), (None, 3, None), (None, 5, None), (602, 1, None)]:
        sheet.append(values)
    sheet['C2'].font = scanner.Font(bold=True)
    sheet.column_dimensions['C'].width = 35
    workbook.create_sheet('其他数据')['A1'] = '保留内容'
    workbook.save(scanner.app.config['TARGET'])
    workbook.close()


def test_bed_order_preserves_layout_and_skips_filled(client):
    prepare_beds()
    state = client.get('/api/status').json['placement']
    assert state['next']['room'] == '601'
    assert state['next']['bed'] == '1'
    assert state['remaining'] == 4
    result = save(client, '00001')
    assert result.status_code == 201
    assert result.json['assigned']['row'] == 2
    assert save(client, '00002').json['assigned']['row'] == 4
    assert save(client, '00003').json['assigned']['bed'] == '5'
    assert save(client, '00004').json['assigned']['room'] == '602'
    assert save(client, '00005').status_code == 409
    workbook = load_workbook(scanner.app.config['TARGET'])
    sheet = workbook['床位表']
    assert list(sheet.values) == [('房间号', '床位号', '设备编码'), (601, 1, '00001'),
                                 (None, 2, '已装设备'), (None, 3, '00002'), (None, 5, '00003'), (602, 1, '00004')]
    assert sheet['C2'].data_type == 's'
    assert sheet['C2'].font.bold
    assert sheet.column_dimensions['C'].width == 35
    assert workbook['其他数据']['A1'].value == '保留内容'
    workbook.close()
    assert (scanner.app.config['DATA_DIR'] / 'backups' / scanner.app.config['TARGET'].name).exists()


def test_bed_queue_survives_lock_and_export(client):
    prepare_beds()
    target = scanner.app.config['TARGET']
    lock = target.with_name('~$' + target.name)
    lock.touch()
    first = save(client, '0001')
    second = save(client, '0002')
    assert not first.json['sync']['ok']
    assert first.json['assigned']['row'] == 2
    assert second.json['assigned']['row'] == 4
    assert scanner.bed_state()[0]['next']['bed'] == '5'
    workbook = load_workbook(io.BytesIO(client.get('/export.xlsx').data))
    assert workbook['床位表']['C2'].value == '0001'
    assert workbook['床位表']['C4'].value == '0002'
    workbook.close()
    lock.unlink()
    assert scanner.sync_excel()['ok']
    workbook = load_workbook(target)
    assert workbook['床位表']['C2'].value == '0001'
    assert workbook['床位表']['C4'].value == '0002'
    workbook.close()


def test_bed_duplicate_and_stale_confirmation(client):
    prepare_beds()
    assert save(client, '已装设备').status_code == 409
    key = client.get('/api/status').json['placement']['next']['key']
    assert save(client, '0001').status_code == 201
    response = client.post('/api/records', json={'device_id': '0002', 'slot_key': key, 'target_file': scanner.app.config['TARGET'].name}, headers={'X-Scanner-Request': '1'})
    assert response.status_code == 409
    assert len(scanner.records()) == 1


def test_bed_queue_conflict_never_overwrites(client):
    prepare_beds()
    target = scanner.app.config['TARGET']
    lock = target.with_name('~$' + target.name)
    lock.touch()
    assert save(client, '0001').status_code == 201
    lock.unlink()
    workbook = load_workbook(target)
    workbook['床位表']['C2'] = '手工填写的编码'
    workbook.save(target)
    workbook.close()
    assert not scanner.sync_excel()['ok']
    assert client.get('/export.xlsx').status_code == 409
    workbook = load_workbook(target)
    assert workbook['床位表']['C2'].value == '手工填写的编码'
    workbook.close()


def test_bed_concurrent_assignment(client):
    prepare_beds()
    def submit(index):
        connection = scanner.app.test_client()
        connection.set_cookie('scanner_access', 'test-local-key')
        return save(connection, f'设备{index}').json['assigned']['row']
    with ThreadPoolExecutor(max_workers=4) as pool:
        rows = list(pool.map(submit, range(4)))
    assert sorted(rows) == [2, 4, 5, 6]


def test_moved_device_is_not_written_twice(client):
    prepare_beds()
    assert save(client, '0001').status_code == 201
    target = scanner.app.config['TARGET']
    workbook = load_workbook(target)
    workbook['床位表']['C2'] = None
    workbook['床位表']['C4'] = '0001'
    workbook.save(target)
    workbook.close()
    assert not scanner.sync_excel()['ok']
    workbook = load_workbook(target)
    assert workbook['床位表']['C2'].value is None
    assert workbook['床位表']['C4'].value == '0001'
    workbook.close()


def select(client, path):
    return client.post('/api/tables/select', json={'name': path.name, 'current_file': scanner.app.config['TARGET'].name}, headers={'X-Scanner-Request': '1'})


def prepare_rooms(directory):
    target = directory / 'L4P.xlsx'
    workbook = Workbook()
    sheet = workbook.active
    sheet.append(['房间号', '设备编码'])
    sheet.append([601, None])
    sheet.append([602, '已有编码'])
    sheet.append([603, None])
    workbook.save(target)
    workbook.close()
    return target


def test_switch_rooms_progress_and_history_are_separate(client):
    prepare_beds()
    old = scanner.app.config['TARGET']
    assert save(client, 'X1-001').status_code == 201
    new = prepare_rooms(old.parent)
    config = scanner.app.config['CONFIG_PATH']
    config.write_text(json.dumps({'port': 8765, 'lan_ip': '192.168.1.2'}), encoding='utf-8')
    assert select(client, new).status_code == 200
    assert json.loads(config.read_text(encoding='utf-8')) == {'port': 8765, 'lan_ip': '192.168.1.2', 'excel_file': 'L4P.xlsx'}
    state = client.get('/api/status').json
    assert state['current_file'] == 'L4P.xlsx'
    assert state['count'] == 0
    assert state['placement']['has_beds'] is False
    assert state['placement']['next']['room'] == '601'
    assert state['placement']['next']['bed'] == ''
    response = save(client, 'L4P-001')
    assert response.status_code == 201
    assert '号床' not in response.json['message']
    assert client.get('/api/status').json['placement']['next']['room'] == '603'
    assert client.get('/api/status').json['count'] == 1
    workbook = load_workbook(io.BytesIO(client.get('/export.xlsx').data))
    assert list(workbook.active.values) == [('房间号', '设备编码'), (601, 'L4P-001'), (602, '已有编码'), (603, None)]
    workbook.close()
    assert select(client, old).status_code == 200
    state = client.get('/api/status').json
    assert state['count'] == 1
    assert state['records'][0]['device_id'] == 'X1-001'
    assert state['placement']['next']['bed'] == '3'
    assert save(client, 'L4P-001').status_code == 409
    assert (scanner.app.config['DATA_DIR'] / 'backups' / old.name).exists()
    assert (scanner.app.config['DATA_DIR'] / 'backups' / new.name).exists()


def test_switch_rejects_old_page_and_bad_targets(client):
    prepare_beds()
    old = scanner.app.config['TARGET']
    old_slot = client.get('/api/status').json['placement']['next']['key']
    new = prepare_rooms(old.parent)
    assert select(client, new).status_code == 200
    stale = client.post('/api/records', json={'device_id': '不要串表', 'target_file': old.name, 'slot_key': old_slot}, headers={'X-Scanner-Request': '1'})
    assert stale.status_code == 409
    assert scanner.records() == []
    assert select(client, old.parent / '../其他目录.xlsx').status_code == 400
    assert scanner.app.config['TARGET'] == new
    invalid = old.parent / '无表头.xlsx'
    workbook = Workbook()
    workbook.save(invalid)
    workbook.close()
    assert select(client, invalid).status_code == 400
    assert scanner.app.config['TARGET'] == new


def test_switch_keeps_old_pending_rows_on_old_table(client):
    prepare_beds()
    old = scanner.app.config['TARGET']
    locked = old.with_name('~$' + old.name)
    locked.touch()
    assert not save(client, 'X1待同步').json['sync']['ok']
    new = prepare_rooms(old.parent)
    assert select(client, new).status_code == 200
    assert save(client, 'L4P新记录').status_code == 201
    locked.unlink()
    assert scanner.sync_excel(old)['ok']
    assert scanner.app.config['TARGET'] == new
    workbook = load_workbook(old)
    assert workbook['床位表']['C2'].value == 'X1待同步'
    workbook.close()
    workbook = load_workbook(new)
    assert workbook.active['B2'].value == 'L4P新记录'
    workbook.close()


def test_unchanged_status_reuses_excel_reads_and_detects_edits(client, monkeypatch):
    prepare_beds()
    assert save(client, '0001').status_code == 201
    client.get('/api/status')
    original = scanner.load_workbook
    opened = []
    def counted(*args, **kwargs):
        opened.append(args[0])
        return original(*args, **kwargs)
    monkeypatch.setattr(scanner, 'load_workbook', counted)
    for _ in range(3):
        assert client.get('/api/status').json['sync']['ok']
    assert opened == [], '未变化的表格不应在每次轮询中重复打开'
    target = scanner.app.config['TARGET']
    workbook = original(target)
    workbook['床位表']['C4'] = '外部新增编码'
    workbook.save(target)
    workbook.close()
    state = client.get('/api/status').json
    assert opened
    assert state['placement']['next']['bed'] == '5'
    lock = target.with_name('~$' + target.name)
    lock.touch()
    assert not client.get('/api/status').json['sync']['ok']
    lock.unlink()
    assert client.get('/api/status').json['sync']['ok']


def test_database_connection_is_closed(client):
    import sqlite3
    with scanner.database() as connection:
        connection.execute('SELECT 1')
    with pytest.raises(sqlite3.ProgrammingError):
        connection.execute('SELECT 1')


def test_removed_device_from_old_table_is_released(client):
    prepare_beds()
    device_id = 'L4P_RELEASE_001'
    old = scanner.app.config['TARGET'].parent / '旧表.xlsx'
    workbook = Workbook()
    workbook.active.append(['房间号', '设备编码'])
    workbook.active.append([101, device_id])
    workbook.save(old)
    workbook.close()
    with scanner.database() as db:
        db.execute(
            'INSERT INTO records(device_id,raw,created_at,note,target_file,target_sheet,target_row,room,bed) '
            'VALUES(?,?,?,?,?,?,?,?,?)',
            (device_id, device_id, '2026-11-03T10:46:33+08:00', '', scanner.file_key(old), 'Sheet', 2, '101', ''),
        )
    assert save(client, device_id).status_code == 409

    workbook = load_workbook(old)
    workbook.active['B2'] = None
    workbook.save(old)
    workbook.close()

    response = save(client, device_id)
    assert response.status_code == 201
    assert response.json['assigned']['room'] == '601'
    with scanner.database() as db:
        rows = db.execute('SELECT target_file,room FROM records WHERE device_id=?', (device_id,)).fetchall()
    assert len(rows) == 1
    assert rows[0]['room'] == '601'


@pytest.mark.skipif(scanner.zxingcpp is None, reason='zxing-cpp not installed')
def test_zxing_reads_tilted_corner_multi_qr():
    def code(value, size=190, angle=0):
        matrix = cv2.QRCodeEncoder_create().encode(value)
        matrix = cv2.copyMakeBorder(matrix, 4, 4, 4, 4, cv2.BORDER_CONSTANT, value=0)
        matrix = cv2.resize(matrix, (size, size), interpolation=cv2.INTER_NEAREST)
        if angle:
            h, w = matrix.shape
            transform = cv2.getRotationMatrix2D((w / 2, h / 2), angle, 1)
            matrix = cv2.warpAffine(matrix, transform, (w, h), borderValue=255)
        return cv2.cvtColor(matrix, cv2.COLOR_GRAY2BGR)

    frame = np.full((720, 1280, 3), 230, np.uint8)
    frame[20:210, 20:210] = code('CORNER-A', angle=20)
    frame[400:590, 1000:1190] = code('CORNER-B', angle=-15)
    _, picture = cv2.imencode('.jpg', frame, [cv2.IMWRITE_JPEG_QUALITY, 80])

    assert set(scanner.decode_image(picture.tobytes(), live=True)) == {'CORNER-A', 'CORNER-B'}


def write_table(directory, name, rows):
    path = directory / name
    workbook = Workbook()
    sheet = workbook.active
    for values in rows:
        sheet.append(list(values))
    workbook.save(path)
    workbook.close()
    return path


def test_summary_collects_tables_pending_and_empty_slots(client):
    directory = scanner.app.config['TARGET'].parent
    flood = write_table(directory, '测试机构盛通水浸-2楼.xlsx', [
        ('房间号', '设备编码'), (201, 'A001'), (None, 'A002'), (203, None), (None, None)])
    fall = write_table(directory, '测试机构希卡立跌倒-10楼.xlsx', [
        ('房间号', '床位号', '设备编码'), (1001, 1, 'B001'), (None, 2, None), (1002, 1, 'B002')])
    record = write_table(directory, '测试机构X1-3楼.xlsx', [
        ('序号', '设备ID', '扫码原文', '录入时间', '备注'), (1, 'X100', 'X100', '', '')])
    with scanner.database() as db:
        db.execute('INSERT INTO records(device_id,raw,created_at,note,target_file,target_sheet,target_row,room,bed) '
                   'VALUES(?,?,?,?,?,?,?,?,?)',
                   ('C001', 'C001', '2026-11-18T10:00:00+08:00', '', scanner.file_key(fall), 'Sheet', 3, '1001', '2'))
    originals = {path.name: path.read_bytes() for path in (flood, fall, record)}
    database_file = scanner.app.config['DATA_DIR'] / 'records.sqlite3'
    database_before = database_file.read_bytes()

    summary = scanner.summary_rows()
    assert summary['tables'] == 3
    assert summary['pending'] == 1
    assert summary['empty'] == 1
    assert summary['conflicts'] == 0
    rows = {(row['device_id'] or f"{row['room']}:{row['bed']}"): row for row in summary['rows']}
    assert rows['A001']['room'] == '201'
    assert rows['A002']['room'] == '201'  # 合并且非首行的房间沿用上一行
    assert rows['203:']['status'] == '空位'
    assert rows['C001']['room'] == '1001' and rows['C001']['bed'] == '2' and rows['C001']['status'] == '待同步'
    assert rows['X100']['room'] == '' and rows['X100']['floor'] == '3楼'

    download = client.get('/summary.xlsx')
    assert download.status_code == 200
    assert 'attachment' in download.headers['Content-Disposition']
    workbook = load_workbook(io.BytesIO(download.data))
    sheet = workbook['设备汇总']
    assert [cell.value for cell in sheet[1]] == scanner.SUMMARY_HEADERS
    values = list(sheet.values)
    assert [row[6] for row in values[1:]].count('A001') == 1
    assert 'C001' in [row[6] for row in values[1:]] and 'X100' in [row[6] for row in values[1:]]
    pending_row = next(row for row in values[1:] if row[6] == 'C001')
    assert pending_row[7] == '待同步' and pending_row[4] == '1001' and pending_row[5] == '2'
    empty_row = next(row for row in values[1:] if row[4] == '203')
    assert empty_row[6] in (None, '') and empty_row[7] == '空位'
    workbook.close()

    assert {path.name: path.read_bytes() for path in (flood, fall, record)} == originals
    assert database_file.read_bytes() == database_before
    assert summary == scanner.summary_rows()  # 未变化时复用汇总缓存


def test_summary_dedupes_devices_and_reports_conflicts(client):
    from summary import parse_name
    assert parse_name('寿比泰山岱岳区颐养服务中心sos-盛通-3A楼.xlsx') == {
        'facility': '寿比泰山岱岳区颐养服务中心', 'device_type': 'sos-盛通', 'floor': '3A楼'}
    assert parse_name('寿比泰山岱庙店希卡立生命体征-4楼.xlsx') == {
        'facility': '寿比泰山岱庙店', 'device_type': '希卡立生命体征', 'floor': '4楼'}
    assert parse_name('寿比泰山岱岳区颐养服务中心X1-2楼.xlsx') == {
        'facility': '寿比泰山岱岳区颐养服务中心', 'device_type': 'X1', 'floor': '2楼'}

    directory = scanner.app.config['TARGET'].parent
    first = write_table(directory, '测试机构盛通门磁-2楼.xlsx', [('房间号', '设备编码'), (201, 'D001')])
    write_table(directory, '测试机构盛通门磁-3楼.xlsx', [('房间号', '设备编码'), (301, 'D001'), (302, 'D002')])
    with scanner.database() as db:
        db.execute('INSERT INTO records(device_id,raw,created_at,note,target_file,target_sheet,target_row,room,bed) '
                   'VALUES(?,?,?,?,?,?,?,?,?)',
                   ('D001', 'D001', '2026-11-18T10:00:00+08:00', '', scanner.file_key(first), 'Sheet', 2, '201', ''))
        db.execute('INSERT INTO records(device_id,raw,created_at,note,target_file,target_sheet,target_row,room,bed) '
                   'VALUES(?,?,?,?,?,?,?,?,?)',
                   ('OTHER', 'OTHER', '2026-11-18T10:01:00+08:00', '', scanner.file_key(first), 'Sheet', 2, '201', ''))

    summary = scanner.summary_rows()
    devices = [row['device_id'] for row in summary['rows'] if row['device_id']]
    assert devices.count('D001') == 1
    assert set(devices) == {'D001', 'D002'}
    assert summary['pending'] == 0
    assert summary['conflicts'] == 1
