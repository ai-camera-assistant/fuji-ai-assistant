#!/usr/bin/env python3
"""Fuji X-T5 unified web server (port 8090): live view + album browser.

Pages:  /        live view (remote shooting)   -> /api/connect?mode=live
        /album   album browser (gallery)       -> /api/connect?mode=gallery
Only one mode can be connected at a time; connecting one mode drops the other.
"""
import json
import os
import struct
import threading
import base64
import io
import math
import subprocess
import time
import urllib.request
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

from PIL import Image

import fuji_live_server as LV
import fuji_album_server as AL
import fuji_wifi2 as FW

PORT = 8090
GLOCK = threading.RLock()
AI = {'running': False, 'msg': ''}
AI_CFG = os.path.expanduser('~/fuji_ai.json')
ENV = {}
WMO = {0: '晴', 1: '少云', 2: '多云', 3: '阴', 45: '雾', 48: '冻雾', 51: '小毛毛雨', 53: '毛毛雨',
       55: '大毛毛雨', 61: '小雨', 63: '中雨', 65: '大雨', 66: '冻雨', 67: '冻雨', 71: '小雪',
       73: '中雪', 75: '大雪', 77: '雪粒', 80: '阵雨', 81: '阵雨', 82: '强阵雨', 85: '阵雪',
       86: '强阵雪', 95: '雷暴', 96: '雷暴伴冰雹', 99: '强雷暴伴冰雹'}


def _sun_pos(lat, lon, t):
    try:
        dd = (t / 86400.0) + 2440587.5 - 2451545.0
        g = math.radians(357.529 + 0.98560028 * dd)
        q = dd + 0.0334 * math.sin(g) + 0.00015 * math.sin(2 * g)
        L = (280.459 + 0.98564736 * q) % 360
        lam = math.radians(L + 1.915 * math.sin(g) + 0.020 * math.sin(2 * g))
        e = math.radians(23.439 - 0.00000036 * dd)
        ra = math.atan2(math.cos(e) * math.sin(lam), math.cos(lam))
        dec = math.asin(math.sin(e) * math.sin(lam))
        gmst = (18.697374558 + 24.06570982441908 * dd) % 24
        lst = math.radians((gmst * 15 + lon) % 360)
        ha = lst - ra
        latr = math.radians(lat)
        el = math.asin(math.sin(latr) * math.sin(dec) + math.cos(latr) * math.cos(dec) * math.cos(ha))
        az = math.atan2(-math.sin(ha), math.tan(dec) * math.cos(latr) - math.sin(latr) * math.cos(ha))
        return {'elevation': round(math.degrees(el), 1), 'azimuth': round((math.degrees(az) + 360) % 360, 1)}
    except Exception:
        return {}


def _moon_phase(t):
    try:
        dd = t / 86400.0 + 2440587.5 - 2451550.1
        ph = (dd % 29.530588853) / 29.530588853
        if ph < 0.03 or ph > 0.97:
            nm = '新月'
        elif ph < 0.22:
            nm = '蛾眉月'
        elif ph < 0.28:
            nm = '上弦月'
        elif ph < 0.47:
            nm = '盈凸月'
        elif ph < 0.53:
            nm = '满月'
        elif ph < 0.72:
            nm = '亏凸月'
        elif ph < 0.78:
            nm = '下弦月'
        else:
            nm = '残月'
        return {'phase': round(ph, 3), 'name': nm, 'illum': round((1 - math.cos(2 * math.pi * ph)) / 2 * 100)}
    except Exception:
        return {}


def fetch_env(lat, lon):
    url = ('https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f'
           '&current=temperature_2m,relative_humidity_2m,weather_code,cloud_cover,wind_speed_10m'
           '&daily=sunrise,sunset&timezone=auto&forecast_days=1' % (lat, lon))
    with urllib.request.urlopen(url, timeout=15) as r:
        d = json.loads(r.read().decode('utf-8', 'ignore'))
    cur = d.get('current', {})
    dl = d.get('daily', {})
    now = time.time()
    return {'lat': round(lat, 4), 'lon': round(lon, 4),
            'temp': cur.get('temperature_2m'), 'humidity': cur.get('relative_humidity_2m'),
            'weather_code': cur.get('weather_code'), 'cloud': cur.get('cloud_cover'),
            'wind': cur.get('wind_speed_10m'),
            'sunrise': (dl.get('sunrise') or [''])[0], 'sunset': (dl.get('sunset') or [''])[0],
            'sun': _sun_pos(lat, lon, now), 'moon': _moon_phase(now)}


def _env_str():
    if not ENV:
        return ''
    try:
        w = WMO.get(ENV.get('weather_code'), '')
        sr = (ENV.get('sunrise') or '')[11:16]
        ss = (ENV.get('sunset') or '')[11:16]
        s = '气温 %s°C，%s，云量 %s%%，湿度 %s%%，风速 %s km/h，日出 %s，日落 %s' % (
            ENV.get('temp'), w, ENV.get('cloud'), ENV.get('humidity'), ENV.get('wind'), sr, ss)
        sun = ENV.get('sun') or {}
        if sun:
            s += '；太阳高度 %.1f°、方位角 %.0f°' % (sun.get('elevation', 0), sun.get('azimuth', 0))
        moon = ENV.get('moon') or {}
        if moon:
            s += '；月相 %s（照亮 %s%%）' % (moon.get('name'), moon.get('illum'))
        return s
    except Exception:
        return ''


EXIFTOOL = os.path.expanduser('~/exiftool/exiftool')


def _exif(path):
    """用 exiftool 读刚拍照片的 EXIF：返回 (拍摄信息, 机身画质设置)。"""
    try:
        out = subprocess.run(['perl', EXIFTOOL, '-j', '-a', '-s', path],
                             capture_output=True, text=True, timeout=40).stdout
        d = json.loads(out)[0]
    except Exception:
        return '', ''
    g = lambda k: d.get(k)

    def has(k):
        return d.get(k) not in (None, '')

    info = []
    if has('Model'):
        info.append('机型 %s' % g('Model'))
    if has('LensModel'):
        info.append('镜头 %s' % g('LensModel'))
    if has('FocalLength'):
        info.append('焦距 %s' % g('FocalLength'))
    if has('FNumber'):
        info.append('光圈 f/%s' % g('FNumber'))
    if has('ExposureTime'):
        info.append('快门 %s' % g('ExposureTime'))
    if has('ISO'):
        info.append('ISO %s' % g('ISO'))
    if has('ExposureCompensation'):
        info.append('曝光补偿 %s EV' % g('ExposureCompensation'))
    if has('MeteringMode'):
        info.append('测光 %s' % g('MeteringMode'))

    q = []
    if has('FilmMode'):
        q.append('胶片模拟 %s' % g('FilmMode'))
    if has('DynamicRangeSetting'):
        q.append('动态范围 %s %s' % (g('DynamicRangeSetting'), g('AutoDynamicRange') or ''))
    if has('GrainEffectRoughness'):
        q.append('颗粒效果 %s / 大小 %s' % (g('GrainEffectRoughness'), g('GrainEffectSize') or ''))
    if has('ColorChromeEffect'):
        q.append('色彩效果 %s' % g('ColorChromeEffect'))
    if has('ColorChromeFXBlue'):
        q.append('色彩FX蓝 %s' % g('ColorChromeFXBlue'))
    if has('SmoothSkinEffect'):
        q.append('光滑皮肤 %s' % g('SmoothSkinEffect'))
    if has('HighlightTone'):
        q.append('高光色调 %s' % g('HighlightTone'))
    if has('ShadowTone'):
        q.append('阴影色调 %s' % g('ShadowTone'))
    if has('Saturation'):
        q.append('色彩(饱和度) %s' % g('Saturation'))
    if has('Sharpness'):
        q.append('锐度 %s' % g('Sharpness'))
    if has('NoiseReduction'):
        q.append('高ISO降噪 %s' % g('NoiseReduction'))
    if has('Clarity'):
        q.append('清晰度 %s' % g('Clarity'))
    if has('LensModulationOptimizer'):
        q.append('镜头优化器 %s' % g('LensModulationOptimizer'))
    if has('ColorSpace'):
        q.append('色彩空间 %s' % g('ColorSpace'))
    if has('WhiteBalance'):
        q.append('白平衡 %s %s' % (g('WhiteBalance'), g('WhiteBalanceFineTune') or ''))
    if has('ShutterType'):
        q.append('快门类型 %s' % g('ShutterType'))
    if has('ImageStabilization'):
        q.append('防抖 %s' % g('ImageStabilization'))
    if has('FocusMode2'):
        q.append('对焦模式 %s / %s' % (g('FocusMode2'), g('AFMode') or ''))
    return '，'.join(info), '；'.join(q)

FS_NAMES = {1: 'Provia', 2: 'Velvia', 3: 'Astia', 4: 'Monochrome', 5: 'Sepia', 6: 'Pro Neg Hi',
            7: 'Pro Neg Std', 8: 'Monochrome Ye', 9: 'Monochrome R', 10: 'Monochrome G',
            11: 'Classic Chrome', 12: 'ACROS', 13: 'ACROS Ye', 14: 'ACROS R', 15: 'ACROS G',
            16: 'Eterna', 17: 'Classic Neg', 18: 'Eterna Bleach Bypass', 19: 'Nostalgic Neg',
            20: 'Reala Ace'}
WB_ALLOWED = [2, 4, 6, 0x8001, 0x8002, 0x8003, 0x8006, 0x800a, 0x800b, 0x800c, 0x800d, 0x800e]
WB_NAMES = {2: 'Auto', 4: 'Daylight', 6: 'Incandescent', 0x8001: 'Fluorescent1', 0x8002: 'Fluorescent2',
            0x8003: 'Fluorescent3', 0x8006: 'Shade', 0x800a: 'Underwater', 0x800b: 'Temperature(K)',
            0x800c: 'Custom', 0x800d: 'Custom2', 0x800e: 'Custom3'}


def ai_load():
    try:
        return json.load(open(AI_CFG))
    except Exception:
        return {'base_url': '', 'api_key': '', 'model': '', 'style': ''}


def ai_save(d):
    json.dump(d, open(AI_CFG, 'w'), ensure_ascii=False)


def close_album():
    try:
        if AL.STATE.get('s'):
            AL.STATE['s'].close()
    except Exception:
        pass
    AL.STATE['p'] = None
    AL.STATE['s'] = None
    AL.STATE['connected'] = False
    AL.STATE['msg'] = 'disconnected'


def connect(mode, skip_trigger=False):
    if mode == 'gallery':
        if LV.ST['connected'] or LV.ST['p']:
            LV.do_disconnect()
        return AL.do_connect()
    if AL.STATE['connected'] or AL.STATE['p']:
        close_album()
    return LV.do_connect(skip_trigger=skip_trigger)


def status():
    live = LV.ST['connected']
    gal = AL.STATE['connected']
    with LV.COND:
        seq = LV.ST['seq']
        size = LV.ST['size']
        fps = LV.ST['fps']
    if live:
        mode, msg = 'live', LV.ST['msg']
    elif gal:
        mode, msg = 'gallery', AL.STATE['msg']
    else:
        mode = ''
        msg = LV.ST['msg'] if LV.ST['msg'] not in ('', 'idle', 'disconnected') else AL.STATE['msg']
    return {'connected': live, 'live': live, 'gallery': gal, 'mode': mode,
            'msg': msg, 'lmsg': LV.ST['msg'], 'gmsg': AL.STATE['msg'],
            'ai': AI['msg'] if AI['running'] else '',
            'seq': seq, 'size': size, 'fps': fps}


SYSTEM_PROMPT = (
    '你是一名精通富士(Fujifilm)相机的摄影指导。'
    '用户会发一张刚拍的照片（缩小版）和相机当前参数，请给出下一张照片最合适的参数建议。'
    '只输出一个 JSON 对象，不要输出其他文字。字段：'
    '{"aperture": f值数字或null, "shutter": "1/250"这类字符串或null, "iso": 数字或null, '
    '"exposure_comp": EV数值或null, "film_sim": "胶片模拟英文名"或null, "white_balance": 数值或null, '
    '"reason": "一句话中文理由", "manual_hints": ["给用户的中文提示"] }'
)


def _ev_get(ev, code):
    return ev.get(code)


def _fmt_shutter(v):
    if not v:
        return '?'
    if v >= 0x80000000:
        n = (v - 0x80000000) / 1000.0
        if n >= 1:
            return '1/%g' % n
        return '%.1fs' % (1.0 / n) if n else '?'
    return '%gs' % (v / 1000.0)


def _shutter_secs(v):
    if not v:
        return None
    if v >= 0x80000000:
        n = (v - 0x80000000) / 1000.0
        return 1.0 / n if n else None
    return v / 1000.0


def _parse_shutter(s):
    try:
        s = str(s).strip().lower().replace('"', '').replace('″', '').rstrip('s').strip()
        if '/' in s:
            a, b = s.split('/', 1)
            return float(a) / float(b)
        return float(s)
    except Exception:
        return None


def _state_ev(p):
    rc, ds = p.transact(0x1015, [0xd212])
    return FW.parse_d212(ds[0]) if ds else {}


def _ai_prompt(ev, style, scene='', photo='', qset=''):
    cur = '当前参数：快门 %s，光圈 f/%.1f，ISO %s，曝光补偿 %s，胶片模拟 %s，白平衡 %s' % (
        _fmt_shutter(ev.get(0xd240)),
        (ev.get(0x5007) or 0) / 100.0,
        ('自动' if (ev.get(0xd02a) or 0) >= 0x80000000 else str(ev.get(0xd02a))),
        ('%+.2f EV' % (ev.get(0x5010) / 1000.0)) if ev.get(0x5010) is not None else '不可用(当前模式)',
        FS_NAMES.get(ev.get(0xd001), str(ev.get(0xd001))),
        WB_NAMES.get(ev.get(0x5005), str(ev.get(0x5005))))
    rng = ('可调整范围：光圈 f/2.8–f/22（1/3 档）、快门 1/4000–30s（1/3 档）、ISO 125–12800、'
           '曝光补偿 -3..+3 EV（1/3 档，仅部分模式可用）、'
           '胶片模拟：%s；白平衡：%s' % (
               ', '.join('%d=%s' % (k, v) for k, v in FS_NAMES.items()),
               ', '.join('%d=%s' % (k, v) for k, v in WB_NAMES.items())))
    hint = ('不能程序调整（请在 manual_hints 里提示用户）：焦距/变焦（镜头机械环，需手拧）、'
            '对焦点位置、构图取景；以及这些画质设置——它们在本机 WiFi 遥控模式下相机不接受程序写入：'
            '颗粒效果、色彩效果、色彩FX蓝、光滑皮肤、清晰度、锐度、高光/阴影色调、色彩(饱和度)、'
            '高ISO降噪、动态范围、D范围优先级、镜头优化器、色彩空间、长曝光降噪。'
            '若你认为其中某项该改，请写入 manual_hints，格式 "<设置名>：<当前值> → <建议值>（相机 IQ 菜单手动改）"。')
    head = '用户的拍摄风格要求：' + (style or '默认：自然、通透、符合大众审美')
    if scene:
        head += '\n拍摄场景：' + scene
    lines = [head, cur, rng]
    if photo:
        lines.append('这张照片的拍摄信息（来自 EXIF）：' + photo)
    if qset:
        lines.append('这张照片的机身画质设置（EXIF 实测）：' + qset)
    e = _env_str()
    if e:
        lines.append('拍摄地实时环境（用户授权定位后自动获取）：' + e)
    lines.append(hint)
    return '\n'.join(lines)


def _llm_chat(cfg, b64, prompt):
    url = cfg['base_url'].strip().rstrip('/')
    if not url.endswith('/chat/completions'):
        url += '/chat/completions'
    body = {
        'model': cfg['model'].strip(),
        'messages': [
            {'role': 'system', 'content': SYSTEM_PROMPT},
            {'role': 'user', 'content': [
                {'type': 'text', 'text': prompt},
                {'type': 'image_url', 'image_url': {'url': 'data:image/jpeg;base64,' + b64}},
            ]},
        ],
        'temperature': 0.3,
        'max_tokens': 600,
    }
    req = urllib.request.Request(url, data=json.dumps(body).encode(),
                                 headers={'Content-Type': 'application/json',
                                          'Authorization': 'Bearer ' + cfg['api_key'].strip()})
    with urllib.request.urlopen(req, timeout=180) as r:
        resp = json.loads(r.read().decode('utf-8', 'ignore'))
    ch = resp['choices'][0]['message']['content']
    if isinstance(ch, list):
        ch = ''.join((x.get('text', '') if isinstance(x, dict) else str(x)) for x in ch)
    return ch


def _parse_json(text):
    s = str(text or '')
    i, j = s.find('{'), s.rfind('}')
    if i < 0 or j <= i:
        return None
    try:
        return json.loads(s[i:j + 1])
    except Exception:
        return None


def _ai_apply(p, plan, ev):
    out = []
    fs = plan.get('film_sim')
    if fs not in (None, ''):
        idx = fs if isinstance(fs, int) else None
        if idx is None:
            for k, v in FS_NAMES.items():
                if v.lower() == str(fs).strip().lower():
                    idx = k
        if idx and ev.get(0xd001) != idx:
            rc, _ = p.transact(0x1016, [0xd001], data=struct.pack('<H', idx))
            out.append('胶片模拟 → %s (rc %04x)' % (FS_NAMES.get(idx, idx), rc))
            ev[0xd001] = idx
    iso = plan.get('iso')
    if iso not in (None, ''):
        try:
            is_auto = str(iso).strip().lower() in ('auto', 'a', '自动')
            val = 0x80000c80 if is_auto else int(iso)
            if ev.get(0xd02a) != val:
                cur = ev.get(0xd02a) or 0
                rc, _ = p.transact(0x1016, [0xd02a], data=struct.pack('<I', val))
                out.append('ISO %s → %s (rc %04x)' % (
                    ('自动' if cur >= 0x80000000 else cur), ('自动' if is_auto else val), rc))
                ev[0xd02a] = val
        except Exception as e:
            out.append('ISO 失败 %r' % e)
    wb = plan.get('white_balance')
    if wb not in (None, ''):
        try:
            val = int(wb)
            if val in WB_ALLOWED:
                rc, _ = p.transact(0x1016, [0x5005], data=struct.pack('<H', val))
                out.append('白平衡 → %s (rc %04x)' % (WB_NAMES.get(val, val), rc))
        except Exception:
            pass
    ap = plan.get('aperture')
    if ap not in (None, ''):
        try:
            target = int(round(float(ap) * 100))
            for _ in range(15):
                if ev.get(0x5007) == target:
                    break
                d = 1 if target > (ev.get(0x5007) or 0) else 0
                p.transact(0x902d, [d])
                e2 = _state_ev(p)
                if e2.get(0x5007) == ev.get(0x5007):
                    break
                ev[0x5007] = e2.get(0x5007)
            out.append('光圈 → f/%.1f (当前 %s)' % (target / 100.0,
                                                    ('f/%.1f' % (ev[0x5007] / 100.0)) if ev.get(0x5007) else '?'))
        except Exception as e:
            out.append('光圈 失败 %r' % e)
    sh = plan.get('shutter')
    if sh not in (None, ''):
        try:
            tgt_t = _parse_shutter(sh)
            if tgt_t:
                for _ in range(45):
                    cur_t = _shutter_secs(ev.get(0xd240))
                    if cur_t is None:
                        break
                    if abs(cur_t - tgt_t) / tgt_t < 0.03:
                        break
                    d = 1 if tgt_t < cur_t else 0
                    p.transact(0x902c, [d])
                    e2 = _state_ev(p)
                    if e2.get(0xd240) == ev.get(0xd240):
                        break
                    ev[0xd240] = e2.get(0xd240)
                out.append('快门 → %s (当前 %s)' % (sh, _fmt_shutter(ev.get(0xd240))))
            else:
                out.append('快门：无法解析 %r' % (sh,))
        except Exception as e:
            out.append('快门 失败 %r' % e)
    ec = plan.get('exposure_comp')
    if ec not in (None, '') and ev.get(0x5010) is not None:
        try:
            target = int(round(float(ec) * 1000))
            for _ in range(15):
                if (ev.get(0x5010) or 0) == target:
                    break
                d = 1 if target > (ev.get(0x5010) or 0) else 0
                p.transact(0x902e, [d])
                e2 = _state_ev(p)
                if e2.get(0x5010) == ev.get(0x5010):
                    break
                ev[0x5010] = e2.get(0x5010)
            out.append('曝光补偿 → %+.2f EV (当前 %+.2f)' % (target / 1000.0, (ev.get(0x5010) or 0) / 1000.0))
        except Exception as e:
            out.append('曝光补偿 失败 %r' % e)
    elif ec not in (None, ''):
        out.append('曝光补偿：当前模式下不可调（d212 无 5010）')
    return out


def _llm_chat_unlocked(cfg, b64, prompt):
    """调用方持有 GLOCK；先把锁放掉再网络请求（可能几十秒），完事再拿回来。"""
    try:
        GLOCK.release()
    except RuntimeError:
        return _llm_chat(cfg, b64, prompt)
    try:
        return _llm_chat(cfg, b64, prompt)
    finally:
        GLOCK.acquire()


def ai_analyze(style_override=None):
    cfg = ai_load()
    if not (cfg.get('base_url') and cfg.get('api_key') and cfg.get('model')):
        return {'ok': False, 'msg': 'AI 未配置：请先填写 Base URL / API Key / Model 并保存'}
    if not (LV.ST['connected'] and LV.ST['p']):
        return {'ok': False, 'msg': '请先连接相机（实时取景模式）'}
    AI['running'] = True
    try:
        bl = cfg.get('baseline') or {}
        if bl:
            AI['msg'] = 'AI: 设为基准参数…'
            _ai_apply(LV.ST['p'], bl, _state_ev(LV.ST['p']))
            time.sleep(0.6)
        if (cfg.get('src') or 'photo') == 'live':
            frame = None
            end = time.time() + 8
            with LV.COND:
                while not LV.ST['frame'] and time.time() < end:
                    LV.COND.wait(0.3)
                frame = LV.ST['frame']
            if not frame:
                return {'ok': False, 'msg': '还没有取景帧'}
            b64 = base64.b64encode(frame).decode()
            p = LV.ST['p']
            ev = _state_ev(p)
            prompt = _ai_prompt(ev, style_override or cfg.get('style') or '', cfg.get('scene') or '', '', '')
            if bl:
                prompt = '（本次画面是在固定基准参数下拍的；上面的“当前参数”就是基准值；你给出的数值是相机最终的绝对设定值）\n' + prompt
            AI['msg'] = 'AI: 模型分析中（取景器帧）…'
            text = _llm_chat_unlocked(cfg, b64, prompt)
            plan = _parse_json(text)
            if not plan:
                return {'ok': False, 'msg': 'AI 返回无法解析: ' + str(text)[:300]}
            AI['msg'] = 'AI: 应用参数…'
            applied = _ai_apply(p, plan, ev)
            return {'ok': True, 'photo': '取景器帧', 'plan': plan, 'applied': applied, 'qset': '', 'photo_info': ''}
        AI['msg'] = 'AI: 拍照…'
        ok, msg = LV.do_shot()
        if not ok:
            return {'ok': False, 'msg': '拍照失败: %s' % (msg,)}
        AI['msg'] = 'AI: 切到相册下载照片…'
        LV.do_disconnect()
        ok, msg = AL.do_connect()
        if not ok:
            LV.do_connect()
            return {'ok': False, 'msg': '切相册失败: %s' % (msg,)}
        AI['msg'] = 'AI: 刷新列表…'
        lst = AL.do_refresh() or []
        if not lst:
            return {'ok': False, 'msg': '相册列表为空'}
        newest = max(lst, key=lambda e: e['h'])
        name = newest['name']
        AI['msg'] = 'AI: 下载 %s…' % name
        ok, msg = AL.fetch_one(name)
        if not ok:
            return {'ok': False, 'msg': '下载失败 %s: %s' % (name, msg)}
        path = os.path.join(AL.BASE, name)
        AI['msg'] = 'AI: 切回实时取景…'
        close_album()
        ok, msg = LV.do_connect()
        if not ok:
            return {'ok': False, 'msg': '切回实时取景失败: %s' % (msg,)}
        AI['msg'] = 'AI: 准备图片…'
        im = Image.open(path)
        im.thumbnail((1024, 1024))
        buf = io.BytesIO()
        im.convert('RGB').save(buf, 'JPEG', quality=85)
        b64 = base64.b64encode(buf.getvalue()).decode()
        photo_info, qset = _exif(path)
        if cfg.get('lens') and '镜头 ' not in photo_info:
            photo_info += ('，' if photo_info else '') + '镜头 ' + cfg['lens']
        p = LV.ST['p']
        ev = _state_ev(p)
        style = style_override or cfg.get('style') or ''
        scene = cfg.get('scene') or ''
        prompt = _ai_prompt(ev, style, scene, photo_info, qset)
        if bl:
            prompt = '（本次画面是在固定基准参数下拍的；上面的“当前参数”就是基准值；你给出的数值是相机最终的绝对设定值）\n' + prompt
        AI['msg'] = 'AI: 模型分析中…'
        text = _llm_chat_unlocked(cfg, b64, prompt)
        plan = _parse_json(text)
        if not plan:
            return {'ok': False, 'msg': 'AI 返回无法解析: ' + str(text)[:300]}
        AI['msg'] = 'AI: 应用参数…'
        applied = _ai_apply(p, plan, ev)
        return {'ok': True, 'photo': name, 'plan': plan, 'applied': applied,
                'qset': qset, 'photo_info': photo_info}
    except Exception as e:
        return {'ok': False, 'msg': 'AI 错误 %r' % e}
    finally:
        AI['running'] = False
        AI['msg'] = ''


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

    def _file(self, fn):
        try:
            data = open(fn, 'rb').read()
        except Exception:
            self._send(404, b'not found', 'text/plain')
            return
        ct = 'image/jpeg' if fn.lower().endswith(('.jpg', '.jpeg')) else 'application/octet-stream'
        self._send(200, data, ct)

    def do_POST(self):
        u = urlparse(self.path)
        path = u.path
        try:
            n = int(self.headers.get('Content-Length', '0') or 0)
            raw = self.rfile.read(n) if n else b''
            if path == '/api/ai/config':
                try:
                    d = json.loads(raw or b'{}')
                except Exception:
                    d = {}
                cfg = ai_load()
                for k in ('base_url', 'model', 'style', 'scene', 'lens', 'src', 'baseline'):
                    if k in d:
                        cfg[k] = d[k]
                if d.get('api_key'):
                    cfg['api_key'] = d['api_key']
                ai_save(cfg)
                self._send(200, json.dumps({'ok': True}).encode())
            elif path == '/api/ai/analyze':
                with GLOCK:
                    res = ai_analyze()
                self._send(200, json.dumps(res).encode())
            elif path == '/api/ai/apply':
                try:
                    plan = json.loads(raw or b'{}')
                except Exception:
                    plan = {}
                with GLOCK:
                    p = LV.ST['p']
                    if not p:
                        res = {'ok': False, 'msg': 'not connected'}
                    else:
                        ev = _state_ev(p)
                        res = {'ok': True, 'applied': _ai_apply(p, plan, ev)}
                self._send(200, json.dumps(res).encode())
            else:
                self._send(404, b'nf', 'text/plain')
        except Exception:
            import traceback
            traceback.print_exc()
            try:
                self._send(500, b'err', 'text/plain')
            except Exception:
                pass

    def do_GET(self):
        u = urlparse(self.path)
        path = u.path
        q = parse_qs(u.query)
        try:
            if path == '/':
                self._send(200, LV.HTML.encode(), 'text/html; charset=utf-8')
            elif path == '/album':
                self._send(200, AL.HTML.encode(), 'text/html; charset=utf-8')
            elif path == '/api/status':
                self._send(200, json.dumps(status()).encode())
            elif path == '/api/connect':
                mode = q.get('mode', ['live'])[0]
                with GLOCK:
                    ok, msg = connect(mode, bool(q.get('skip_trigger')))
                self._send(200, json.dumps({'ok': ok, 'msg': msg}).encode())
            elif path == '/api/disconnect':
                with GLOCK:
                    LV.do_disconnect()
                    close_album()
                self._send(200, json.dumps({'ok': True}).encode())
            elif path == '/api/ai/config':
                cfg = ai_load()
                self._send(200, json.dumps({'base_url': cfg.get('base_url', ''),
                                            'model': cfg.get('model', ''),
                                            'style': cfg.get('style', ''),
                                            'scene': cfg.get('scene', ''),
                                            'lens': cfg.get('lens', ''),
                                            'src': cfg.get('src', 'photo'),
                                            'baseline': cfg.get('baseline', {}),
                                            'env': ENV,
                                            'has_key': bool(cfg.get('api_key'))}).encode())
            elif path == '/api/ai/analyze':
                with GLOCK:
                    res = ai_analyze()
                self._send(200, json.dumps(res).encode())
            elif path == '/api/env':
                try:
                    lat = float(q.get('lat', ['0'])[0])
                    lon = float(q.get('lon', ['0'])[0])
                    e = fetch_env(lat, lon)
                    ENV.clear()
                    ENV.update(e)
                    self._send(200, json.dumps({'ok': True, 'env': e}).encode())
                except Exception as ex:
                    self._send(200, json.dumps({'ok': False, 'msg': 'env 获取失败 %r' % ex}).encode())
            # ---------------- live view ----------------
            elif path == '/api/shot':
                with GLOCK:
                    ok, msg = LV.do_shot()
                self._send(200, json.dumps({'ok': ok, 'msg': msg, 'diag': LV.ST.get('diag')}).encode())
            elif path == '/api/recapture':
                with GLOCK:
                    ok, diag = LV.do_recapture((q.get('mode', ['state'])[0]))
                self._send(200, json.dumps({'ok': ok, 'diag': diag}).encode())
            elif path == '/api/diag':
                self._send(200, json.dumps(LV.ST.get('diag') or {}).encode())
            elif path == '/api/events':
                with LV.COND:
                    evs = list(LV.ST['events'])
                self._send(200, json.dumps(evs).encode())
            elif path == '/api/state':
                with GLOCK:
                    p = LV.ST['p']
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
                with GLOCK:
                    p = LV.ST['p']
                    if not p:
                        out = {'err': 'not connected'}
                    else:
                        rc, ds = p.transact(0x902b)
                        data = b''.join(ds) if ds else b''
                        out = {'rc': '%04x' % rc, 'len': len(data), 'hex': data.hex()}
                self._send(200, json.dumps(out).encode())
            elif path == '/api/getprop':
                prop = int(q.get('prop', ['0'])[0], 16)
                with GLOCK:
                    p = LV.ST['p']
                    if not p:
                        out = {'err': 'not connected'}
                    else:
                        rc, ds = p.transact(0x1015, [prop])
                        out = {'rc': '%04x' % rc, 'hex': ds[0].hex() if ds else ''}
                self._send(200, json.dumps(out).encode())
            elif path == '/api/ptp':
                code = int(q.get('code', ['0'])[0], 16)
                args = [int(a, 0) for a in q.get('args', [''])[0].split(',') if a.strip()]
                hx = q.get('hexdata', [''])[0]
                data = bytes.fromhex(hx) if hx else None
                maxout = int(q.get('max', ['64'])[0])
                with GLOCK:
                    p = LV.ST['p']
                    if not p:
                        out = {'err': 'not connected'}
                    else:
                        rc, ds = p.transact(code, args, data=data)
                        parts = ds or []
                        out = {'rc': '%04x' % rc,
                               'lens': [len(x) for x in parts],
                               'head': b''.join(parts)[:maxout].hex()}
                self._send(200, json.dumps(out).encode())
            elif path == '/api/step':
                op = int(q.get('op', ['902c'])[0], 16)
                val = int(q.get('val', ['1'])[0])
                with GLOCK:
                    p = LV.ST['p']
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
                with GLOCK:
                    p = LV.ST['p']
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
            elif path == '/stream':
                self.send_response(200)
                self.send_header('Content-Type', 'multipart/x-mixed-replace; boundary=frame')
                self.send_header('Cache-Control', 'no-cache')
                self.end_headers()
                last = -1
                while LV.ST['connected']:
                    with LV.COND:
                        if LV.ST['seq'] == last:
                            LV.COND.wait(timeout=3)
                        seq = LV.ST['seq']
                        frame = LV.ST['frame']
                    if frame is None or seq == last:
                        if not LV.ST['connected']:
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
                with LV.COND:
                    frame = LV.ST['frame']
                if frame:
                    self._send(200, frame, 'image/jpeg')
                else:
                    self._send(404, b'no frame', 'text/plain')
            # ---------------- album ----------------
            elif path == '/api/refresh':
                with GLOCK:
                    out = AL.do_refresh()
                self._send(200, json.dumps(out or []).encode())
            elif path == '/api/list':
                out = []
                for e in AL.load_listing():
                    nm = e['name']
                    out.append(dict(e, thumb=os.path.exists(os.path.join(AL.THUMBS, nm)),
                                    full=os.path.exists(os.path.join(AL.BASE, nm))))
                self._send(200, json.dumps(out).encode())
            elif path == '/api/thumbs':
                with GLOCK:
                    n, msg = AL.fetch_thumbs()
                self._send(200, json.dumps({'ok': True, 'n': n, 'msg': msg}).encode())
            elif path == '/api/delete':
                name = os.path.basename(q.get('name', [''])[0])
                with GLOCK:
                    ok, msg = AL.delete_one(name)
                self._send(200, json.dumps({'ok': ok, 'msg': str(msg)}).encode())
            elif path == '/api/get':
                name = os.path.basename(q.get('name', [''])[0])
                with GLOCK:
                    ok, msg = AL.fetch_one(name)
                self._send(200, json.dumps({'ok': ok, 'msg': str(msg)}).encode())
            elif path.startswith('/thumb/'):
                self._file(os.path.join(AL.THUMBS, os.path.basename(path[len('/thumb/'):])))
            elif path.startswith('/full/'):
                nm = os.path.basename(path[len('/full/'):])
                fn = os.path.join(AL.BASE, nm)
                if q.get('dl'):
                    try:
                        data = open(fn, 'rb').read()
                        self.send_response(200)
                        self.send_header('Content-Type', 'image/jpeg')
                        self.send_header('Content-Length', str(len(data)))
                        self.send_header('Content-Disposition', 'attachment; filename="%s"' % nm)
                        self.end_headers()
                        self.wfile.write(data)
                    except Exception:
                        self._send(404, b'not found', 'text/plain')
                else:
                    self._file(fn)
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
    os.makedirs(AL.THUMBS, exist_ok=True)
    os.makedirs(LV.OUT, exist_ok=True)
    srv = ThreadingHTTPServer(('0.0.0.0', PORT), H)
    print('fuji unified server on', PORT, flush=True)
    srv.serve_forever()
