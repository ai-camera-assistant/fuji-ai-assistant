#!/usr/bin/env python3
"""Fuji X-T5 live-view web server (WSL side, port 8091).

/api/connect  - BLE trigger (04 00 remote) -> join camera AP -> PTP/IP ->
                remote mode setup (DF00=6, DF01=22, DF2A, 902B, 101C) ->
                connect 55741/55742 -> background frame reader
/stream       - MJPEG stream (multipart/x-mixed-replace)
/api/shot     - 0x100E InitiateCapture [0,0]
/api/status   - JSON state
/last.jpg     - latest frame
"""
import json
import os
import socket
import struct
import subprocess
import threading
import time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

import fuji_wifi2 as FW

HOST = '192.168.0.1'
PTP_PORT = 55740
EV_PORT = 55741
VID_PORT = 55742
PORT = 8091
OUT = os.path.expanduser('~/fuji_live')
SSID = os.environ.get('FUJI_SSID', '')

LOCK = threading.Lock()
COND = threading.Condition()
ST = {
    'p': None, 's': None, 'ev': None, 'vid': None,
    'thread': None, 'running': False,
    'frame': None, 'seq': 0, 'size': 0, 't': 0.0,
    'ts': [], 'fps': 0, 'gen': 0,
    'events': [], 'ev_running': False, 'ev_thread': None,
    'connected': False, 'msg': 'idle',
}


def ps(cmd, timeout=300):
    try:
        r = subprocess.run(['powershell.exe', '-NoProfile', '-Command', cmd],
                           capture_output=True, timeout=timeout)
        return (r.stdout + r.stderr).decode('utf-8', 'ignore')
    except Exception as e:
        return 'ERR %r' % e


def rd_exact(sock, n):
    buf = b''
    while len(buf) < n:
        d = sock.recv(n - len(buf))
        if not d:
            raise EOFError('closed at %d/%d' % (len(buf), n))
        buf += d
    return buf


def reader(vid, gen):
    vid.settimeout(10)
    while ST['running'] and ST['gen'] == gen:
        try:
            hdr = rd_exact(vid, 18)
            n = struct.unpack_from('<I', hdr, 0)[0]
            if n < 18 or n > 5_000_000:
                if ST['gen'] == gen:
                    ST['msg'] = 'bad frame len %d' % n
                break
            body = rd_exact(vid, n - 18)
            with COND:
                ST['frame'] = body
                ST['seq'] += 1
                ST['size'] = len(body)
                ST['t'] = time.time()
                ST['ts'].append(ST['t'])
                cut = ST['t'] - 1.0
                while ST['ts'] and ST['ts'][0] < cut:
                    ST['ts'].pop(0)
                ST['fps'] = len(ST['ts'])
                COND.notify_all()
        except socket.timeout:
            continue
        except Exception as e:
            if ST['running'] and ST['gen'] == gen:
                ST['msg'] = 'stream ended: %r' % e
            break
    if ST['gen'] == gen:
        ST['running'] = False


def start_reader():
    ST['gen'] += 1
    ST['running'] = True
    th = threading.Thread(target=reader, args=(ST['vid'], ST['gen']), daemon=True)
    th.start()
    ST['thread'] = th


def ev_reader(sock):
    """Read Fuji notifications on 55741: [u32 len][u16 dp=4][u16 code][u32 amount][u32 txn][u32 p1][u32 p2][u32 p3]."""
    sock.settimeout(2)
    while ST['ev_running']:
        try:
            hdr = rd_exact(sock, 4)
        except socket.timeout:
            continue
        except Exception:
            break
        n = struct.unpack('<I', hdr)[0]
        if n < 8 or n > 100000:
            break
        try:
            body = rd_exact(sock, n - 4)
        except Exception:
            break
        rec = {'t': round(time.time(), 3), 'raw': body[:60].hex()}
        if len(body) >= 4:
            dp = struct.unpack_from('<H', body, 0)[0]
            rec['dp'] = dp
            if dp == 4 and len(body) >= 24:
                code = struct.unpack_from('<H', body, 2)[0]
                amount, txn, p1, p2, p3 = struct.unpack_from('<IIIII', body, 4)
                rec.update(code='%04x' % code, txn=txn, p1=p1, p2=p2, p3=p3)
        with COND:
            ST['events'].append(rec)
            if len(ST['events']) > 80:
                ST['events'] = ST['events'][-80:]
            COND.notify_all()


def start_ev_reader():
    ST['ev_running'] = True
    th = threading.Thread(target=ev_reader, args=(ST['ev'],), daemon=True)
    th.start()
    ST['ev_thread'] = th


def get_event(code_hex, timeout):
    end = time.time() + timeout
    while time.time() < end:
        with COND:
            for ev in ST['events']:
                if ev.get('code') == code_hex and not ev.get('used'):
                    ev['used'] = True
                    return ev
            COND.wait(timeout=0.2)
    return None


def connect_init_fast(total=15.0, per_try=4.0):
    """PTP/IP init with a short total budget (fresh socket per attempt)."""
    end = time.time() + total
    while time.time() < end:
        try:
            s = socket.create_connection((HOST, PTP_PORT), timeout=2)
        except Exception:
            time.sleep(0.4)
            continue
        s.settimeout(per_try)
        lip = s.getsockname()[0]
        a, b, c, d = [int(x) for x in lip.split('.')]
        ipn = (a << 24) | (b << 16) | (c << 8) | d
        try:
            s.sendall(FW.build_init(ipn))
            r = s.recv(400)
        except Exception:
            s.close()
            continue
        typ = struct.unpack_from('<I', r, 4)[0] if len(r) >= 8 else None
        if typ == 2:
            time.sleep(0.05)
            return s
        if typ == 5:
            time.sleep(0.5)
        s.close()
    return None


def _ptp_once():
    """One PTP/IP attempt: init -> OpenSession -> remote setup -> ev/vid sockets.
    On failure the socket is closed (cancel)."""
    ST['msg'] = 'ptp connect'
    s = connect_init_fast()
    if s is None:
        ST['msg'] = 'no init ack'
        return False, 'no init ack'
    good = False
    try:
        p = FW.Ptp(s)
        try:
            p.s.sendall(struct.pack('<IHHI', 16, 1, 0x1002, 1) + struct.pack('<I', 1))
            typ, cd, tx, d = p.r.frame()
        except Exception as e:
            ST['msg'] = 'opensession failed %r' % e
            return False, ST['msg']
        if cd == 0x2001:
            pass
        elif cd == 0x201e:
            ST['msg'] = 'opensession: already open, reuse continues'
        else:
            ST['msg'] = 'opensession failed 0x%04x' % cd
            return False, ST['msg']

        ST['msg'] = 'remote setup'
        p.transact(0x1015, [0xd212])
        p.transact(0x1015, [0xdf24])
        rc, _ = p.transact(0x1016, [0xdf00], data=struct.pack('<H', 6))
        if rc != 0x2001:
            ST['msg'] = 'set DF00=6 failed 0x%04x' % rc
            return False, ST['msg']
        rc, _ = p.transact(0x1016, [0xdf01], data=struct.pack('<H', 22))
        if rc != 0x2001:
            ST['msg'] = 'set DF01=22 failed 0x%04x' % rc
            return False, ST['msg']
        rc, ds = p.transact(0x1015, [0xdf2a])
        if ds:
            p.transact(0x1016, [0xdf2a], data=ds[0])
        p.transact(0x902b)
        rc = 0
        try:
            rc, _ = p.transact(0x101c, [0, 0])
        except Exception:
            time.sleep(1)
            try:
                rc, _ = p.transact(0x101c, [0, 0])
            except Exception as e:
                ST['msg'] = '101C failed %r' % e
                return False, ST['msg']
        if rc != 0x2001:
            ST['msg'] = '101C failed 0x%04x' % rc
            return False, ST['msg']
        p.transact(0x1015, [0xd212])
        time.sleep(0.05)

        ev = None
        try:
            ev = socket.create_connection((HOST, EV_PORT), timeout=3)
        except Exception:
            pass
        try:
            vid = socket.create_connection((HOST, VID_PORT), timeout=3)
        except Exception as e:
            ST['msg'] = 'video connect failed %r' % e
            if ev:
                ev.close()
            return False, ST['msg']

        ST['p'], ST['s'], ST['ev'], ST['vid'] = p, s, ev, vid
        start_reader()
        if ev is not None:
            start_ev_reader()
        ST['connected'] = True
        ST['msg'] = 'connected'
        good = True
        return True, 'connected'
    except Exception as e:
        ST['msg'] = 'ptp error %r' % e
        return False, ST['msg']
    finally:
        if not good:
            try:
                s.close()
            except Exception:
                pass


def _ptp_connect(tries=2, assoc_hint=False):
    ST['msg'] = 'wifi join'
    assoc = assoc_hint or ('FUJIFILM' in ps('netsh wlan show interfaces', 30))
    for i in range(40):
        if assoc:
            break
        out = ps('netsh wlan show networks', 30)
        if 'FUJIFILM' not in out:
            time.sleep(2)
            continue
        time.sleep(2)
        ps("netsh wlan connect name='%s' ssid='%s'" % (SSID, SSID), 30)
        for j in range(5):
            time.sleep(3)
            if 'FUJIFILM' in ps('netsh wlan show interfaces', 30):
                assoc = True
                break
        if assoc:
            break
    if not assoc:
        ST['msg'] = 'wifi failed'
        return False, 'wifi failed'

    last = ''
    for attempt in range(tries):
        ok, msg = _ptp_once()
        if ok:
            return True, 'connected'
        last = msg
        # cancel the half-open session, then try again on the same AP window
        do_disconnect()
        if msg == 'no init ack':
            break  # camera not answering init (wait window expired) - retrying won't help
        ST['msg'] = 'retry after cancel (%s)' % msg
        time.sleep(1.0)
    return False, last


def do_connect(skip_trigger=False):
    assoc_hint = False
    if not skip_trigger:
        ST['msg'] = 'trigger (BLE remote, wait AP)'
        ok = False
        last = ''
        for k in range(2):
            out = ps(r'py -3 C:\Users\Administrator\fuji_trigger_ap.py remote 25', 300)
            try:
                open('/tmp/fuji_last_trigger.log', 'w').write(out)
            except Exception:
                pass
            lines = out.strip().splitlines()
            last = lines[-1] if lines else ''
            if 'AP_READY' in out:
                ok = True
                assoc_hint = 'WLAN_ASSOCIATED' in out
                break
            time.sleep(3)
        if not ok:
            ST['msg'] = 'trigger failed (%s)' % last
            return False, ('trigger failed (%s) — 若相机在「请检查应用程序…」界面，请按「重试」或「取消」后再点连接' % last)
    return _ptp_connect(tries=2, assoc_hint=assoc_hint)


def do_disconnect():
    ST['running'] = False
    ST['ev_running'] = False
    ST['connected'] = False
    for k in ('vid', 'ev', 's'):
        try:
            if ST[k]:
                ST[k].close()
        except Exception:
            pass
        ST[k] = None
    ST['p'] = None
    ST['msg'] = 'disconnected'


def ev_digest(p):
    rc, ds = p.transact(0x1015, [0xd212])
    if not ds:
        return {'rc': '%04x' % rc, 'n': 0}
    ev = FW.parse_d212(ds[0])
    return {'rc': '%04x' % rc, 'n': len(ev),
            'df00': ev.get(0xdf00), 'df01': ev.get(0xdf01),
            'ev': {'%04x' % k: v for k, v in ev.items() if k not in (0xdf00, 0xdf01)}}


def wait_new_frames(seconds, seq0):
    end = time.time() + seconds
    with COND:
        while ST['seq'] == seq0 and time.time() < end:
            COND.wait(timeout=0.5)
        return ST['seq'] - seq0


def do_shot():
    """0x100E InitiateCapture + legacy preview handshake:
    event C004 ObjectAdded -> C001 PreviewAvailable(p2=preview bytes) ->
    0x9022 GetCapturePreview -> data -> event 400D CaptureComplete."""
    p = ST['p']
    if not p or not ST['connected']:
        return False, 'not connected'
    with COND:
        ST['events'] = []
    seq0 = ST['seq']
    d = {}
    try:
        rc, _ = p.transact(0x100e, [0, 0])
        d['100e'] = '%04x' % rc
        e_obj = get_event('c004', 5)
        d['c004'] = e_obj
        e_pv = get_event('c001', 5)
        d['c001'] = e_pv
        if e_pv:
            d['pv_size'] = e_pv.get('p2')
        rc2, ds = 0, []
        try:
            rc2, ds = p.transact(0x9022, [0])
        except Exception as e:
            d['9022_err'] = repr(e)
        data = b''.join(ds) if ds else b''
        d['9022'] = '%04x' % rc2
        d['preview_len'] = len(data)
        if data[:2] == b'\xff\xd8':
            fn = os.path.join(OUT, 'capture_%d.jpg' % int(time.time()))
            open(fn, 'wb').write(data)
            d['preview_file'] = fn
        e_cc = get_event('400d', 6)
        d['400d'] = e_cc
        d['events_seen'] = [(ev.get('code') or ev.get('raw', '')[:16]) for ev in ST['events']]
    except Exception as e:
        d['err'] = repr(e)
        ST['diag'] = d
        return False, d
    n = wait_new_frames(2.0, seq0)
    d['new_frames'] = n
    ST['diag'] = d
    ok = rc == 0x2001
    msg = '100e=%s c001=%s 9022=%s len=%s 400d=%s frames_after=%d' % (
        d.get('100e'), bool(d.get('c001')), d.get('9022'), d.get('preview_len'),
        bool(d.get('400d')), n)
    return ok, msg


def _read_prop(p, prop):
    rc, ds = p.transact(0x1015, [prop])
    return {'rc': '%04x' % rc, 'hex': ds[0].hex() if ds else None}


def do_recapture(mode='state'):
    p = ST['p']
    if not p or not ST['connected']:
        return False, {'err': 'not connected'}
    d = {'mode': mode, 'seq_before': ST['seq']}
    seq0 = ST['seq']
    old_to = p.s.gettimeout()
    p.s.settimeout(3)
    try:
        d['ev_before'] = ev_digest(p)
        if mode == 'probe':
            for nm, prop in (('df00', 0xdf00), ('df01', 0xdf01), ('df24', 0xdf24), ('df2a', 0xdf2a)):
                d[nm] = _read_prop(p, prop)
            ST['diag'] = d
            p.s.settimeout(old_to)
            return True, d
        if mode in ('state', 'full'):
            for name, prop, val in (('df00', 0xdf00, 6), ('df01', 0xdf01, 5)):
                rc, _ = p.transact(0x1016, [prop], data=struct.pack('<H', val))
                d[name] = '%04x' % rc
        if mode == 'full':
            rc, ds = p.transact(0x1015, [0xdf24])
            d['df24'] = ds[0].hex() if ds else None
            if ds:
                rc, _ = p.transact(0x1016, [0xdf24], data=ds[0][:4])
                d['set_df24'] = '%04x' % rc
        if mode in ('state', 'full'):
            rc, ds = p.transact(0x902b)
            d['902b'] = '%04x' % rc
        if mode == 'term':
            rc, _ = p.transact(0x1017, [0, 0])
            d['1017'] = '%04x' % rc
            p.transact(0x1015, [0xd212])
        d['ev_after_setup'] = ev_digest(p)
        rc, _ = p.transact(0x101c, [0, 0])
        d['101c'] = '%04x' % rc
        d['ev_after_101c'] = ev_digest(p)
    except Exception as e:
        d['err'] = repr(e)
        p.s.settimeout(old_to)
        ST['diag'] = d
        return False, d
    p.s.settimeout(old_to)
    n = wait_new_frames(2.5, seq0)
    d['new_frames_same_socket'] = n
    if n == 0:
        try:
            ST['running'] = False
            try:
                ST['vid'].close()
            except Exception:
                pass
            time.sleep(0.3)
            ST['vid'] = socket.create_connection((HOST, VID_PORT), timeout=3)
            start_reader()
            n2 = wait_new_frames(3, ST['seq'])
            d['new_frames_reconnect'] = n2
        except Exception as e:
            d['reconnect_err'] = repr(e)
    ST['diag'] = d
    ok = d.get('new_frames_same_socket', 0) > 0 or d.get('new_frames_reconnect', 0) > 0
    return ok, d


HTML = r'''<!doctype html>
<html><head><meta charset="utf-8"><title>富士 X-T5 实时取景</title>
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
:root{--bg:#0b0d10;--panel:#151a20;--panel2:#1c232c;--line:rgba(255,255,255,.09);--txt:#e8ecf1;--mut:#8b96a3;--acc:#00b894;--blue:#3b82f6;--red:#e5484d;--r:14px}
html{background:var(--bg)}
body{margin:0;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;color:var(--txt);background:radial-gradient(1100px 520px at 50% -180px,#17222d 0%,rgba(11,13,16,0) 70%),var(--bg);min-height:100vh;-webkit-font-smoothing:antialiased}
header{position:sticky;top:0;z-index:20;display:flex;gap:8px;align-items:center;flex-wrap:wrap;padding:10px 14px;background:rgba(11,13,16,.86);backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);border-bottom:1px solid var(--line)}
h1{font-size:15px;font-weight:600;margin:0 6px 0 0;letter-spacing:.2px;white-space:nowrap}
h1::before{content:"";display:inline-block;width:8px;height:8px;border-radius:50%;background:#5b6773;margin-right:7px;vertical-align:1px}
h1.on::before{background:var(--acc);box-shadow:0 0 10px var(--acc)}
button{appearance:none;border:0;background:var(--blue);color:#fff;padding:8px 14px;border-radius:999px;font-size:13px;font-weight:500;cursor:pointer;transition:transform .12s ease,filter .15s ease,opacity .15s;line-height:1.25}
button:hover{filter:brightness(1.12)}
button:active{transform:scale(.96)}
button:disabled{opacity:.45;pointer-events:none}
button.rec{background:var(--red)}
header button{padding:6px 12px;font-size:12.5px}
header a{color:#8ec5ff;font-size:12.5px;text-decoration:none;padding:6px 4px}
#status{font-size:12px;color:#9aa5b1}
#meta{font-size:11.5px;color:var(--mut);margin-left:auto}
#wrap{width:100%;max-width:960px;margin:0 auto;padding:14px 14px 4px;display:flex;flex-direction:column;align-items:center}
#view{width:100%;aspect-ratio:4/3;max-height:62vh;background:#000;border-radius:var(--r);overflow:hidden;display:flex;align-items:center;justify-content:center;box-shadow:0 18px 50px rgba(0,0,0,.55),0 0 0 1px var(--line)}
#view img{max-width:100%;max-height:100%;display:block}
#hint{font-size:11px;color:#65707c;margin:8px 0 0;letter-spacing:.2px}
#panel{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:10px;padding:2px 14px 0;width:100%;max-width:960px;margin:0 auto}
.ctl{display:flex;align-items:center;gap:7px;background:var(--panel);border:1px solid var(--line);border-radius:12px;padding:8px 11px;font-size:13px;color:#c6cfd9}
.ctl span{color:var(--mut);font-size:11.5px;white-space:nowrap}
.ctl button{background:var(--panel2);border:1px solid var(--line);color:var(--txt);padding:2px 11px;border-radius:9px;font-size:16px;line-height:1.35}
.ctl b{min-width:56px;text-align:center;color:#fff;font-weight:600;font-size:15px;font-variant-numeric:tabular-nums}
.ctl select{background:var(--panel2);color:var(--txt);border:1px solid var(--line);border-radius:9px;padding:5px 7px;font-size:12.5px;max-width:150px}
#aiwrap{padding:14px 14px 28px;max-width:960px;margin:0 auto;width:100%;font-size:13px;color:#c9d3dd}
#aiwrap details{background:var(--panel);border:1px solid var(--line);border-radius:var(--r);padding:10px 14px 12px;margin-bottom:10px}
#aiwrap summary{cursor:pointer;color:#8ec5ff;font-weight:500;list-style:none;padding:2px 0}
#aiwrap summary::-webkit-details-marker{display:none}
#aiwrap summary::before{content:"▸ ";color:#55707f}
#aiwrap details[open] summary::before{content:"▾ "}
.airow{margin:8px 0;display:flex;gap:8px;align-items:center;flex-wrap:wrap}
#aiwrap input,#aiwrap textarea,#aiwrap select{background:var(--panel2);color:var(--txt);border:1px solid var(--line);border-radius:9px;padding:5px 8px;font-size:13px}
#aiwrap textarea{width:100%;resize:vertical}
.aihint{font-size:11px;color:#66717d;line-height:1.55}
#ai_out{white-space:pre-wrap;font-size:12px;line-height:1.6;color:#9fd6ff;background:var(--panel);border:1px solid var(--line);border-radius:var(--r);padding:10px 13px;margin:8px 0;font-family:ui-monospace,SFMono-Regular,Menlo,monospace}
#ai_out:empty{display:none}
#aiwrap .chip{background:rgba(59,130,246,.14)!important;color:#9fc6ff!important;border:1px solid rgba(59,130,246,.32);border-radius:999px!important;padding:4px 11px!important;font-size:12px!important}
#aiwrap .chip.sc{background:rgba(0,184,148,.12)!important;color:#7fe3bf!important;border-color:rgba(0,184,148,.3)}
</style></head><body>
<header>
<h1>富士 X-T5 实时取景</h1>
<a href="/album" style="color:#7ac0ff;font-size:13px;margin-right:6px">相册 →</a>
<button id="btnConnect" onclick="connectCam()">连接相机（遥控）</button>
<button id="btnShot" class="rec" onclick="shot()" disabled>拍照</button>
<button id="btnRecap" onclick="recap()" disabled>恢复取景</button>
<button onclick="location.href='/last.jpg'" >当前帧</button>
<span id="status">未连接</span>
<span id="meta"></span>
</header>
<div id="wrap">
<div id="view"><div id="ph" style="color:#93a0ad;font-size:13px;line-height:1.8;text-align:center;padding:0 16px">点「连接相机」：蓝牙触发(04 00 遥控) → 连相机热点 → 握手 → 实时取景<br>（约 1-2 分钟）</div><img id="img" style="display:none"></div>
<div id="hint">实时取景画面约 640×480 JPEG，约 3-8 fps</div>
</div>
<div id="panel">
<div class="ctl"><span>快门</span><button onclick="step('902c',0)">−</button><b id="v_shutter">—</b><button onclick="step('902c',1)">+</button></div>
<div class="ctl"><span>光圈</span><button onclick="step('902d',0)">−</button><b id="v_ap">—</b><button onclick="step('902d',1)">+</button></div>
<div class="ctl"><span>曝光补偿</span><button onclick="step('902e',0)">−</button><b id="v_ec">—</b><button onclick="step('902e',1)">+</button></div>
<div class="ctl"><span>胶片模拟</span><select id="sel_fs" onchange="setFs(this.value)"></select></div>
</div>
<div id="aiwrap">
<details id="aiconf">
<summary>AI 设置（绑定大模型 API）</summary>
<div class="airow">Base URL <input id="ai_base" size="46" placeholder="https://api.deepseek.com"></div>
<div class="airow">API Key <input id="ai_key" type="password" size="46" placeholder="（已保存则留空）"></div>
<div class="airow">Model <input id="ai_model" size="28" placeholder="deepseek-chat"></div>
<div class="airow">AI 判图来源 <select id="ai_src"><option value="live">取景器实时帧（快，约 10–30 秒）</option><option value="photo">现拍一张原图（慢，约 2.5 分钟，最准）</option></select></div>
<div class="airow"><label><input type="checkbox" id="ab_on"> 启用基准参数</label>：快门 <input id="ab_sh" size="7" placeholder="1/125"> 光圈 <input id="ab_ap" size="4" placeholder="4"> ISO <input id="ab_iso" size="5" placeholder="125"> 白平衡 <select id="ab_wb"></select> 胶片模拟 <select id="ab_fs"></select> <button onclick="blFromCam()">用当前相机值</button></div>
<div class="aihint">基准参数：每次 AI 分析前先自动把相机设回这些值再拍/取帧 → AI 每次看到的画面都在同一基准下，更好判断。AI 返回的是最终绝对设定值（会直接应用）。</div>
<div class="airow">风格提示词 <textarea id="ai_style" rows="2" cols="60" placeholder="例如：日系清新低饱和；或：赛博朋克夜景、高对比"></textarea></div>
<div class="airow" id="styles"></div>
<div class="airow">拍摄场景（可选）<input id="ai_scene" size="46" placeholder="如：星空银河；不选则由 AI 按风格判断"></div>
<div class="airow">镜头（可选，EXIF 读不到时手填）<input id="ai_lens" size="34" placeholder="如 XF35mmF1.4 R"></div>
<div class="airow" id="scenes"></div>
<div class="airow"><button onclick="getEnv()">📍 定位并获取环境（天气/日落/太阳方位/月相）</button><span id="env_stat"></span></div>
<div class="airow"><button onclick="saveAi()">保存 AI 设置</button><span id="ai_cfgmsg"></span></div>
<div class="aihint">常用：DeepSeek → https://api.deepseek.com ｜ 通义千问 → https://dashscope.aliyuncs.com/compatible-mode/v1 ｜ 智谱 → https://open.bigmodel.cn/api/paas/v4 ｜ Moonshot → https://api.moonshot.cn/v1 ｜ OpenAI → https://api.openai.com/v1</div>
</details>
<div class="airow"><button id="btnAi" onclick="aiRun()" disabled>🤖 AI 一键调参（现拍一张 → 分析 → 调好）</button><span id="ai_stat"></span></div>
<div id="dialhint" class="aihint"></div>
<pre id="ai_out"></pre>
</div>

<script>
async function j(u,opt){let r=await fetch(u,opt);return await r.json()}
let IMG=document.getElementById('img');
function attach(){
  let h=document.querySelector('h1');if(h)h.classList.add('on');
  IMG.src='/stream?t='+Date.now();IMG.style.display='block';
  document.getElementById('ph').style.display='none';
  document.getElementById('btnShot').disabled=false;
  document.getElementById('btnRecap').disabled=false;
  let ba=document.getElementById('btnAi');if(ba)ba.disabled=false;
}
async function connectCam(){
  let b=document.getElementById('btnConnect');b.disabled=true;
  document.getElementById('status').textContent='连接中…（触发蓝牙→连热点→握手→遥控设置）';
  let r=await j('/api/connect?mode=live');
  if(r.ok){
    document.getElementById('status').textContent='已连接，等待画面…';
    document.getElementById('status').style.color='#79e0c0';
    attach();
  } else {
    document.getElementById('status').textContent='连接失败: '+r.msg;
    document.getElementById('status').style.color='#ffb4a2';
  }
  b.disabled=false;
}
(async()=>{try{let s=await j('/api/status');if(s.connected){document.getElementById('status').textContent='已连接';document.getElementById('status').style.color='#79e0c0';attach();}}catch(e){}})();
async function shot(){
  let r=await j('/api/shot');
  document.getElementById('status').textContent=r.ok?'已拍照 ('+r.msg+')':'拍照失败: '+r.msg;
}
async function recap(){
  document.getElementById('status').textContent='恢复取景…';
  let r=await j('/api/recapture');
  document.getElementById('status').textContent=(r.ok?'已恢复取景':'恢复失败')+' '+JSON.stringify(r.diag||{});
}
const FS={1:'Provia',2:'Velvia',3:'Astia',4:'黑白',5:'棕褐',6:'Pro Neg Hi',7:'Pro Neg Std',8:'黑白+Y',9:'黑白+R',10:'黑白+G',11:'Classic Chrome',12:'ACROS',13:'ACROS Ye',14:'ACROS R',15:'ACROS G',16:'Eterna',17:'Classic Neg',18:'Eterna BB',19:'Nostalgic Neg',20:'Reala Ace'};
const WBS=[[2,'自动'],[4,'日光'],[6,'白炽灯'],[32769,'荧光灯1'],[32770,'荧光灯2'],[32771,'荧光灯3'],[32774,'阴影'],[32778,'水下'],[32779,'色温K'],[32780,'自定义1'],[32781,'自定义2'],[32782,'自定义3']];
(function(){let wb=document.getElementById('ab_wb');if(wb){WBS.forEach(function(x){let o=document.createElement('option');o.value=x[0];o.textContent=x[1];wb.appendChild(o);});}
 let fs=document.getElementById('ab_fs');if(fs){for(let i=1;i<=20;i++){let o=document.createElement('option');o.value=i;o.textContent=i+'. '+(FS[i]||i);fs.appendChild(o);}}})();
async function blFromCam(){
  try{let r=await j('/api/state');let ev=r.ev||{};
   if(ev['d240']!=null)document.getElementById('ab_sh').value=fmtSh(ev['d240']);
   if(ev['5007']!=null)document.getElementById('ab_ap').value=(ev['5007']/100);
   if(ev['d02a']!=null)document.getElementById('ab_iso').value=(ev['d02a']<0x80000000?String(ev['d02a']):'auto');
   if(ev['5005']!=null)document.getElementById('ab_wb').value=String(ev['5005']);
   if(ev['d001']!=null)document.getElementById('ab_fs').value=String(ev['d001']);
   document.getElementById('ab_on').checked=true;
   saveAi();
  }catch(e){}
}
(function(){let s=document.getElementById('sel_fs');for(let i=1;i<=20;i++){let o=document.createElement('option');o.value=i;o.textContent=i+'. '+(FS[i]||('模式'+i));s.appendChild(o);}})();
function fmtAp(v){return v?('f/'+(v/100).toFixed(1)):'—'}
function fmtEc(v){if(v==null)return '—';let x=v/1000;return (x>0?'+':'')+x.toFixed(2)+' EV'}
function fmtSh(v){if(v==null)return '—';if(v>=0x80000000){let n=(v-0x80000000)/1000;if(n>=1){return n==Math.round(n)?('1/'+n):('1/'+n)}return (1/n).toFixed(1)+'s'}let s=v/1000;return (s==Math.round(s)?s:s.toFixed(1))+'s'}
function applyState(ev){
  if(!ev)return;
  if(ev['d240']!=null)document.getElementById('v_shutter').textContent=fmtSh(ev['d240']);
  if(ev['5007']!=null)document.getElementById('v_ap').textContent=fmtAp(ev['5007']);
  if(ev['5010']!=null)document.getElementById('v_ec').textContent=fmtEc(ev['5010']);
  if(ev['d001']!=null){let s=document.getElementById('sel_fs');if(document.activeElement!==s)s.value=ev['d001'];}
  updateHints(ev);
}
function updateHints(ev){
  let h=[];
  if(ev['d240']==null)h.push('⚠ 快门：相机没上报快门值 —— 快门拨盘多半在 A（自动）档，此时网页/AI 都改不了快门；把快门拨盘拨到具体速度（如 125）即可。');
  if(ev['5010']==null)h.push('⚠ 曝光补偿：当前模式下相机不上报（d212 无 5010），网页调不了；可试着把曝光补偿拨盘或快门拨盘换一个档位。');
  h.push('🔧 只能手动：焦距/变焦（镜头变焦环）、对焦（对焦环 / AF 对焦点）、构图取景；镜头光圈环在 A 档时，光圈由相机决定。');
  let d=document.getElementById('dialhint');if(d)d.innerHTML=h.map(x=>'<div>'+x+'</div>').join('');
}
const STYLES=[
 ['自然通透','自然、通透、色彩真实，符合大众审美'],
 ['日系清新','日系清新：低饱和、高亮度、青蓝阴影，通透干净'],
 ['胶片复古','胶片复古：暖调、轻微褪色、细腻颗粒，Classic Chrome 氛围'],
 ['黑白纪实','黑白纪实：高对比、强光影、突出质感'],
 ['街头抓拍','街头快照：高反差、冷调、硬光，决定性瞬间'],
 ['夜景霓虹','夜景霓虹：高饱和、蓝紫品红、强反差，赛博朋克感'],
 ['人像柔美','人像：柔和自然光、肤色暖通透、浅景深背景虚化'],
 ['美食暖调','美食：暖调、高饱和、明亮干净，突出食物质感'],
 ['秋日暖色','秋日：金黄橙红、温暖逆光'],
 ['蓝调时刻','蓝调时刻：暮色蓝紫、暖色灯点缀、氛围感'],
 ['极简冷调','极简冷调：低饱和、留白、冷蓝灰']];
(function(){let d=document.getElementById('styles');if(!d)return;
 STYLES.forEach(function(it){let b=document.createElement('button');b.textContent=it[0];
  b.className='chip';
  b.onclick=function(){document.getElementById('ai_style').value=it[1];};
  d.appendChild(b);});})();
const SCENES=[
 ['星空/银河','星空银河：大光圈 f/2.8、长曝光 15–25s、ISO 3200、手动对焦无穷远、避开光污染'],
 ['日落/日出','日出日落：逆光暖调、剪影/半剪影、小光圈 f/8–11、低 ISO 100–200'],
 ['夜景城市','城市夜景：f/5.6–8、2–8s、ISO 200–800、低噪点、霓虹层次'],
 ['蓝调时刻','蓝调时刻：天空蓝紫与暖灯对比、f/8、1–4s、ISO 200'],
 ['车轨','车轨光绘：f/11–16、4–15s、ISO 100'],
 ['流水/瀑布','流水瀑布：慢门 0.5–2s 丝滑水流、小光圈 f/16、ISO 100'],
 ['烟花','烟花：f/8–11、1–4s、ISO 100–200、手动对焦'],
 ['人像','人像：f/1.8–2.8 浅景深、眼部对焦、柔和光线'],
 ['街头','街头纪实：f/4–5.6、1/250 以上、随手抓拍'],
 ['风光','风光：f/8–11、低 ISO、广角构图'],
 ['美食/静物','美食静物：f/2.8–4、侧逆光、暖调'],
 ['微距','微距：f/5.6–8、近距离手动对焦'],
 ['森林/薄雾','森林薄雾：冷绿调、f/8、长焦压缩、薄雾逆光'],
 ['雪景','雪景：加 0.7–1 EV 曝光补偿、冷调、高光别过曝'],
 ['海边','海边：f/8–16、1/500 凝固浪花 或 1s 丝滑'],
 ['宠物/动物','宠物：连拍、1/500 以上、f/2.8–4'],
 ['月亮','月亮：长焦、ISO 64–100、f/8–11、1/125（月亮很亮）'],
 ['极简/建筑','极简建筑：几何线条、f/8、低饱和']];
(function(){let d=document.getElementById('scenes');if(!d)return;
 SCENES.forEach(function(it){let b=document.createElement('button');b.textContent=it[0];
  b.className='chip sc';
  b.onclick=function(){document.getElementById('ai_scene').value=it[1];};
  d.appendChild(b);});})();
function envShow(e){
  let sun=e.sun||{},mo=e.moon||{},q=e.weather_code;
  document.getElementById('env_stat').textContent=
    (e.temp!=null?e.temp+'°C ':'')+'云量'+(e.cloud!=null?e.cloud+'%':'?')+
    ' · 日出'+String(e.sunrise||'').slice(11,16)+' 日落'+String(e.sunset||'').slice(11,16)+
    ' · 太阳高度'+sun.elevation+'° 方位'+sun.azimuth+'° · 月相'+mo.name+' 照亮'+mo.illum+'% （AI 提示已带上）';
}
function getEnv(){
  let st=document.getElementById('env_stat');
  if(!navigator.geolocation){st.textContent='此浏览器不支持定位';return;}
  st.textContent='定位中…（请在浏览器弹窗里允许位置权限）';
  navigator.geolocation.getCurrentPosition(async function(pos){
    let lat=pos.coords.latitude.toFixed(4),lon=pos.coords.longitude.toFixed(4);
    st.textContent='已定位 '+lat+','+lon+'，查询天气…';
    try{let r=await j('/api/env?lat='+lat+'&lon='+lon);
      if(!r.ok){st.textContent='失败 '+r.msg;return;}
      envShow(r.env);
    }catch(err){st.textContent='请求失败 '+err;}
  },function(err){st.textContent='定位失败/被拒绝: '+err.message;},
  {enableHighAccuracy:false,timeout:15000,maximumAge:600000});
}
async function loadState(){try{let r=await j('/api/state');if(r.ev)applyState(r.ev);}catch(e){}}
async function step(op,val){
  try{let r=await j('/api/step?op='+op+'&val='+val);if(r.ev)applyState(r.ev);
    document.getElementById('status').textContent=op+' '+r.rc;}
  catch(e){document.getElementById('status').textContent='step err';}
}
async function setFs(v){
  let r=await j('/api/setprop?prop=0xd001&val='+v+'&size=2');if(r.ev)applyState(r.ev);
  document.getElementById('status').textContent='胶片模拟 → '+(FS[v]||v)+' ('+r.rc+')';
}
setInterval(loadState,2500);
let AI_T=null;
async function loadAiCfg(){
  try{let c=await j('/api/ai/config');
    document.getElementById('ai_base').value=c.base_url||'';
    document.getElementById('ai_model').value=c.model||'';
    document.getElementById('ai_style').value=c.style||'';
    document.getElementById('ai_scene').value=c.scene||'';
    document.getElementById('ai_lens').value=c.lens||'';
    document.getElementById('ai_src').value=c.src||'photo';
    let bl=c.baseline||{};
    document.getElementById('ab_on').checked=!!(bl&&Object.keys(bl).length);
    document.getElementById('ab_sh').value=(bl.shutter!=null?bl.shutter:'');
    document.getElementById('ab_ap').value=(bl.aperture!=null?bl.aperture:'');
    document.getElementById('ab_iso').value=(bl.iso!=null?bl.iso:'');
    if(bl.white_balance!=null)document.getElementById('ab_wb').value=String(bl.white_balance);
    if(bl.film_sim!=null)document.getElementById('ab_fs').value=String(bl.film_sim);
    document.getElementById('ai_cfgmsg').textContent=c.has_key?'（已保存 Key）':'';
    if(c.env&&c.env.temp!=null)envShow(c.env);
  }catch(e){}
}
async function saveAi(){
  let body={base_url:document.getElementById('ai_base').value.trim(),
            model:document.getElementById('ai_model').value.trim(),
            style:document.getElementById('ai_style').value,
            scene:document.getElementById('ai_scene').value,
            lens:document.getElementById('ai_lens').value,
            src:document.getElementById('ai_src').value};
  if(document.getElementById('ab_on').checked){
    let bl={};
    let sh=document.getElementById('ab_sh').value.trim(); if(sh)bl.shutter=sh;
    let ap=parseFloat(document.getElementById('ab_ap').value); if(ap)bl.aperture=ap;
    let iso=parseInt(document.getElementById('ab_iso').value); if(iso)bl.iso=iso;
    bl.white_balance=parseInt(document.getElementById('ab_wb').value)||2;
    bl.film_sim=parseInt(document.getElementById('ab_fs').value)||1;
    body.baseline=bl;
  } else body.baseline={};
  let k=document.getElementById('ai_key').value.trim(); if(k) body.api_key=k;
  let r=await fetch('/api/ai/config',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}).then(r=>r.json());
  document.getElementById('ai_cfgmsg').textContent=r.ok?'已保存 ✓':'保存失败';
  document.getElementById('ai_key').value='';
  loadAiCfg();
}
async function aiRun(){
  let b=document.getElementById('btnAi');b.disabled=true;
  document.getElementById('ai_out').textContent='';
  document.getElementById('ai_stat').textContent='AI 工作中…（取景器帧约 10–30 秒；现拍原图约 1–2 分钟）';
  clearInterval(AI_T);
  AI_T=setInterval(async()=>{try{let s=await j('/api/status');if(s.ai)document.getElementById('ai_stat').textContent=s.ai;}catch(e){}},1500);
  try{
    let r=await fetch('/api/ai/analyze',{method:'POST'}).then(r=>r.json());
    clearInterval(AI_T);
    if(!r.ok){document.getElementById('ai_stat').textContent='失败: '+r.msg;}
    else{
      document.getElementById('ai_stat').textContent='完成 ✓ 照片 '+r.photo;
      let lines=['AI 建议: '+((r.plan||{}).reason||'')];
      if(r.qset) lines.unshift('📷 机身画质设置(EXIF): '+r.qset);
      for(const a of (r.applied||[]))lines.push('· '+a);
      for(const h of ((r.plan||{}).manual_hints||[]))lines.push('📌 '+h);
      document.getElementById('ai_out').textContent=lines.join('\n');
      attach();loadState();
    }
  }catch(e){clearInterval(AI_T);document.getElementById('ai_stat').textContent='请求失败 '+e;}
  b.disabled=false;
}
loadAiCfg();
async function poll(){
  try{
    let s=await j('/api/status');
    if(s.connected){
      document.getElementById('meta').textContent='帧 '+s.seq+'  '+s.size+' B  '+(s.fps?s.fps.toFixed(1):'0')+' fps';
    } else if(s.msg!=='idle'){
      document.getElementById('meta').textContent=s.msg;
    }
  }catch(e){}
}
setInterval(poll,1000);
</script></body></html>'''


class H(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, *a):
        pass

    def _send(self, code, body, ctype='application/json'):
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except Exception:
            pass

    def do_GET(self):
        u = urlparse(self.path)
        path = u.path
        q = parse_qs(u.query)
        try:
            if path == '/':
                self._send(200, HTML.encode(), 'text/html; charset=utf-8')
            elif path == '/api/status':
                with COND:
                    fps = 0.0
                    seq = ST['seq']
                    t = ST['t']
                self._send(200, json.dumps({
                    'connected': ST['connected'], 'msg': ST['msg'], 'seq': seq,
                    'size': ST['size'], 'fps': ST['fps']}).encode())
            elif path == '/api/connect':
                skip = bool(q.get('skip_trigger'))
                with LOCK:
                    ok, msg = do_connect(skip_trigger=skip)
                self._send(200, json.dumps({'ok': ok, 'msg': msg}).encode())
            elif path == '/api/shot':
                with LOCK:
                    ok, msg = do_shot()
                self._send(200, json.dumps({'ok': ok, 'msg': msg, 'diag': ST.get('diag')}).encode())
            elif path == '/api/recapture':
                with LOCK:
                    ok, diag = do_recapture()
                self._send(200, json.dumps({'ok': ok, 'diag': diag}).encode())
            elif path == '/api/diag':
                self._send(200, json.dumps(ST.get('diag') or {}).encode())
            elif path == '/api/events':
                with COND:
                    evs = list(ST['events'])
                self._send(200, json.dumps(evs).encode())
            elif path == '/api/state':
                with LOCK:
                    p = ST['p']
                    if not p:
                        out = {'err': 'not connected'}
                    else:
                        rc, ds = p.transact(0x1015, [0xd212])
                        ev = FW.parse_d212(ds[0]) if ds else {}
                        out = {'rc': '%04x' % rc,
                               'ev': {'%04x' % k: v for k, v in ev.items()},
                               'raw': ds[0].hex() if ds else ''}
                self._send(200, json.dumps(out).encode())
            elif path == '/api/desc':
                with LOCK:
                    p = ST['p']
                    if not p:
                        out = {'err': 'not connected'}
                    else:
                        rc, ds = p.transact(0x902b)
                        data = b''.join(ds) if ds else b''
                        out = {'rc': '%04x' % rc, 'len': len(data), 'hex': data.hex()}
                self._send(200, json.dumps(out).encode())
            elif path == '/api/getprop':
                prop = int(q.get('prop', ['0'])[0], 16)
                with LOCK:
                    p = ST['p']
                    if not p:
                        out = {'err': 'not connected'}
                    else:
                        rc, ds = p.transact(0x1015, [prop])
                        out = {'rc': '%04x' % rc, 'hex': ds[0].hex() if ds else ''}
                self._send(200, json.dumps(out).encode())
            elif path == '/api/step':
                op = int(q.get('op', ['902c'])[0], 16)
                val = int(q.get('val', ['1'])[0])
                with LOCK:
                    p = ST['p']
                    if not p:
                        out = {'err': 'not connected'}
                    else:
                        rc, _ = p.transact(op, [val])
                        rc2, ds = p.transact(0x1015, [0xd212])
                        ev = FW.parse_d212(ds[0]) if ds else {}
                        out = {'rc': '%04x' % rc,
                               'ev': {'%04x' % k: v for k, v in ev.items()}}
                self._send(200, json.dumps(out).encode())
            elif path == '/api/setprop':
                prop = int(q.get('prop', ['0'])[0], 16)
                val = int(q.get('val', ['0'])[0], 0)
                size = int(q.get('size', ['2'])[0])
                with LOCK:
                    p = ST['p']
                    if not p:
                        out = {'err': 'not connected'}
                    else:
                        data = struct.pack('<H', val) if size == 2 else struct.pack('<I', val)
                        rc, _ = p.transact(0x1016, [prop], data=data)
                        rc2, ds = p.transact(0x1015, [0xd212])
                        ev = FW.parse_d212(ds[0]) if ds else {}
                        out = {'rc': '%04x' % rc,
                               'ev': {'%04x' % k: v for k, v in ev.items()}}
                self._send(200, json.dumps(out).encode())
            elif path == '/api/disconnect':
                with LOCK:
                    do_disconnect()
                self._send(200, json.dumps({'ok': True}).encode())
            elif path == '/stream':
                self.send_response(200)
                self.send_header('Content-Type', 'multipart/x-mixed-replace; boundary=frame')
                self.send_header('Cache-Control', 'no-cache')
                self.end_headers()
                last = -1
                while ST['connected']:
                    with COND:
                        if ST['seq'] == last:
                            COND.wait(timeout=3)
                        seq = ST['seq']
                        frame = ST['frame']
                    if frame is None or seq == last:
                        if not ST['connected']:
                            break
                        continue
                    last = seq
                    try:
                        self.wfile.write(b'--frame\r\nContent-Type: image/jpeg\r\nContent-Length: '
                                         + str(len(frame)).encode() + b'\r\n\r\n')
                        self.wfile.write(frame)
                        self.wfile.write(b'\r\n')
                        self.wfile.flush()
                    except Exception:
                        break
            elif path == '/last.jpg':
                with COND:
                    frame = ST['frame']
                if frame:
                    self._send(200, frame, 'image/jpeg')
                else:
                    self._send(404, b'no frame', 'text/plain')
            else:
                self._send(404, b'nf', 'text/plain')
        except Exception:
            import traceback
            traceback.print_exc()
            try:
                self._send(500, b'server error', 'text/plain')
            except Exception:
                pass


if __name__ == '__main__':
    os.makedirs(OUT, exist_ok=True)
    srv = ThreadingHTTPServer(('0.0.0.0', PORT), H)
    print('live server on', PORT, flush=True)
    srv.serve_forever()
