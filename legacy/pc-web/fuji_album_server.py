#!/usr/bin/env python3
"""Fuji X-T5 album web server (WSL side, port 8090)."""
import json
import os
import struct
import subprocess
import threading
import time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

import fuji_wifi2 as FW

BASE = os.path.expanduser('~/fuji_dl')
THUMBS = os.path.join(BASE, 'thumbs')
LISTFILE = os.path.join(BASE, 'listing.json')
PORT = 8090

LOCK = threading.Lock()
STATE = {'p': None, 's': None, 'handles': [], 'msg': 'idle', 'connected': False}


def load_listing():
    try:
        return json.load(open(LISTFILE))
    except Exception:
        return []


def ps(cmd, timeout=300):
    try:
        r = subprocess.run(['powershell.exe', '-NoProfile', '-Command', cmd], capture_output=True, timeout=timeout)
        return (r.stdout + r.stderr).decode('utf-8', 'ignore')
    except Exception as e:
        return 'ERR %r' % e


def do_connect():
    STATE['msg'] = 'trigger'
    ok = False
    for k in range(3):
        out = ps(r'py -3 C:\Users\Administrator\fuji_trigger_ap.py gallery 25', 300)
        if 'AP_READY' in out:
            ok = True
            break
        time.sleep(3)
    if not ok:
        STATE['msg'] = 'trigger failed'
        return False, 'trigger failed'
    STATE['msg'] = 'wifi'
    assoc = False
    for i in range(12):
        out = ps('netsh wlan show networks', 30)
        if 'FUJIFILM' not in out:
            time.sleep(2)
            continue
        ps("netsh wlan connect name='%s' ssid='%s'" % (os.environ.get('FUJI_SSID', ''), os.environ.get('FUJI_SSID', '')), 30)
        for j in range(5):
            time.sleep(3)
            if 'FUJIFILM' in ps('netsh wlan show interfaces', 30):
                assoc = True
                break
        if assoc:
            break
    if not assoc:
        STATE['msg'] = 'wifi failed'
        return False, 'wifi failed'
    STATE['msg'] = 'ptp connect'
    s = FW.connect_init()
    if s is None:
        STATE['msg'] = 'no init ack'
        return False, 'no init ack'
    p = FW.Ptp(s)
    if not FW.open_session(p):
        STATE['msg'] = 'opensession failed'
        return False, 'opensession failed'
    STATE['msg'] = 'gallery setup'
    hs = FW.setup_gallery(p)
    if not hs:
        STATE['msg'] = 'gallery setup failed'
        return False, 'gallery setup failed'
    STATE['p'] = p
    STATE['s'] = s
    STATE['handles'] = hs
    STATE['connected'] = True
    STATE['msg'] = 'connected'
    return True, 'connected'


def do_refresh():
    p = STATE['p']
    if not p:
        return None
    try:
        p.transact(0x1016, [0xd227], data=struct.pack('<H', 1))
    except Exception:
        pass
    out = []
    for h in STATE['handles']:
        rc, ds = p.transact(0x1008, [h])
        nm, size = FW.parse_objinfo(ds[0]) if ds else ('h%d.JPG' % h, 0)
        out.append({'h': h, 'name': nm, 'size': size})
    json.dump(out, open(LISTFILE, 'w'))
    return out


def fetch_thumbs():
    p = STATE['p']
    if not p:
        return 0, 'not connected'
    listing = load_listing()
    byh = {e['h']: e for e in listing}
    os.makedirs(THUMBS, exist_ok=True)
    n = 0
    for h in STATE['handles']:
        e = byh.get(h)
        nm = e['name'] if e else ('h%d.JPG' % h)
        fn = os.path.join(THUMBS, nm)
        if os.path.exists(fn):
            continue
        try:
            p.transact(0x1008, [h])
            rc, ds = p.transact(0x100a, [h])
        except Exception:
            break
        if ds:
            data = b''.join(ds)
            if data[:2] == b'\xff\xd8':
                open(fn, 'wb').write(data)
                n += 1
    return n, 'ok'


def delete_one(name):
    p = STATE['p']
    if not p:
        return False, 'not connected'
    listing = load_listing()
    ent = next((e for e in listing if e['name'] == name), None)
    if not ent:
        return False, 'not in listing'
    rc, ds = p.transact(0x100b, [ent['h']])
    if rc != 0x2001:
        return False, 'rc 0x%04x' % rc
    listing = [e for e in listing if e['name'] != name]
    json.dump(listing, open(LISTFILE, 'w'))
    for path in (os.path.join(BASE, name), os.path.join(THUMBS, name)):
        try:
            os.remove(path)
        except Exception:
            pass
    return True, 'deleted'


def fetch_one(name):
    p = STATE['p']
    if not p:
        return False, 'not connected'
    listing = load_listing()
    ent = next((e for e in listing if e['name'] == name), None)
    if not ent:
        return False, 'not in listing'
    fn = os.path.join(BASE, name)
    if os.path.exists(fn) and os.path.getsize(fn) > 1000:
        return True, 'cached'
    h = ent['h']
    p.transact(0x1008, [h])
    p.transact(0x1016, [0xd226], data=struct.pack('<H', 2))
    off = 0
    out = []
    while True:
        rc, ds = p.transact(0x101b, [h, off, 1024 * 1024])
        chunk = b''.join(ds) if ds else b''
        if not chunk:
            break
        out.append(chunk)
        off += len(chunk)
        if chunk[-2:] == b'\xff\xd9':
            break
        if off > 80_000_000:
            break
    data = b''.join(out)
    if not data.endswith(b'\xff\xd9'):
        i = data.rfind(b'\xff\xd9')
        if i > 0:
            data = data[:i + 2]
    p.transact(0x1016, [0xd226], data=struct.pack('<H', 0))
    if data[:2] != b'\xff\xd8':
        return False, 'bad data'
    open(fn, 'wb').write(data)
    return True, str(len(data))


HTML = r'''<!doctype html>
<html><head><meta charset="utf-8"><title>富士 X-T5 相册</title>
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
:root{--bg:#0b0d10;--panel:#151a20;--panel2:#1c232c;--line:rgba(255,255,255,.09);--txt:#e8ecf1;--mut:#8b96a3;--acc:#00b894;--blue:#3b82f6;--red:#e5484d;--r:14px}
html{background:var(--bg)}
body{margin:0;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;color:var(--txt);background:radial-gradient(1100px 520px at 50% -180px,#17222d 0%,rgba(11,13,16,0) 70%),var(--bg);min-height:100vh;-webkit-font-smoothing:antialiased}
header{position:sticky;top:0;z-index:20;display:flex;gap:8px;align-items:center;flex-wrap:wrap;padding:10px 14px;background:rgba(11,13,16,.86);backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);border-bottom:1px solid var(--line)}
h1{font-size:15px;font-weight:600;margin:0 6px 0 0;letter-spacing:.2px;white-space:nowrap}
h1::before{content:"";display:inline-block;width:8px;height:8px;border-radius:50%;background:var(--acc);margin-right:7px;vertical-align:1px;box-shadow:0 0 10px var(--acc)}
button{appearance:none;border:0;background:var(--blue);color:#fff;padding:7px 13px;border-radius:999px;font-size:12.5px;font-weight:500;cursor:pointer;transition:transform .12s ease,filter .15s ease,opacity .15s;line-height:1.25}
button:hover{filter:brightness(1.12)}
button:active{transform:scale(.96)}
button:disabled{opacity:.32;pointer-events:none}
header a{color:#8ec5ff;font-size:12.5px;text-decoration:none;padding:6px 4px}
#status{font-size:12px;color:#79e0c0}
#grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:10px;padding:12px}
.card{background:var(--panel);border:1px solid var(--line);border-radius:12px;overflow:hidden;cursor:pointer;position:relative;transition:transform .15s ease,border-color .15s}
.card:hover{transform:translateY(-2px);border-color:rgba(255,255,255,.2)}
.thumbwrap{aspect-ratio:3/2;background:#0e1116;display:flex;align-items:center;justify-content:center;color:#4a5563;font-size:11px}
.thumbwrap img{width:100%;height:100%;object-fit:cover;display:block}
.meta{padding:6px 8px;font-size:11px;line-height:1.45;color:#9aa5b1}
.meta b{color:#e8ecf1;font-weight:600}
.badge{position:absolute;right:6px;top:6px;background:var(--acc);color:#04231c;font-size:10px;padding:1px 6px;border-radius:999px;font-weight:600}
.selck{position:absolute;left:6px;top:6px;width:18px;height:18px;z-index:3;cursor:pointer;accent-color:var(--acc)}
#modal{position:fixed;inset:0;background:rgba(4,6,8,.96);display:none;flex-direction:column;z-index:9}
#modal.on{display:flex}
#mbar{padding:8px 12px;display:flex;gap:8px;align-items:center;flex-wrap:wrap;background:#12161b;border-bottom:1px solid var(--line)}
#mimgwrap{flex:1;display:flex;align-items:center;justify-content:center;overflow:auto;padding:10px}
#mimg{max-width:100%;max-height:100%;object-fit:contain;border-radius:6px}
#mname{font-size:13px;color:#dfe6ee;font-weight:500}
#mcount{font-size:12px;color:var(--mut);margin-left:6px}
.arrow{position:absolute;top:50%;transform:translateY(-50%);font-size:26px;line-height:1;color:#fff;background:rgba(255,255,255,.1);border:0;padding:12px 12px;border-radius:999px;cursor:pointer;z-index:11;opacity:.7;backdrop-filter:blur(6px)}
.arrow:hover{opacity:1;background:rgba(255,255,255,.18)}
#prev{left:10px}#next{right:10px}
</style></head><body>
<header>
<h1>富士 X-T5 相册</h1>
<a href="/" style="color:#7ac0ff;font-size:13px;margin-right:6px">实时取景 →</a>
<button id="btnConnect" onclick="connectCam()">连接相机</button>
<button id="btnThumbs" onclick="getThumbs()">拉取缩略图</button>
<button onclick="loadList()">刷新</button>
<button onclick="selAll(true)">全选</button>
<button onclick="selAll(false)">取消全选</button>
<button onclick="dlSel()">下载所选</button>
<button onclick="delSel()">删除所选</button>
<span id="selinfo" style="font-size:12px;color:#9cf"></span>
<span id="status">加载中…</span>
<span style="margin-left:auto;display:flex;align-items:center;gap:6px;font-size:12px;color:#999">缩略图 <input id="sz" type="range" min="90" max="420" value="150" style="width:120px" oninput="setSize(this.value)"><span id="szv">150</span>px</span>
</header>
<div id="grid"></div>
<div id="dlg" style="position:fixed;inset:0;background:rgba(0,0,0,.72);display:none;align-items:center;justify-content:center;z-index:20"><div style="background:#222;border:1px solid #444;padding:18px 20px;border-radius:8px;max-width:460px;color:#eee"><div id="dlgmsg" style="margin-bottom:14px;white-space:pre-wrap;font-size:13px;max-height:260px;overflow:auto"></div><button onclick="dlgOk()" style="background:#c0392b">确认删除</button> <button onclick="dlgCancel()" style="background:#555">取消</button></div></div>
<div id="modal"><div id="mbar"><span id="mname"></span><span id="mcount"></span><button id="btndl" onclick="dl()">下载原图</button><a id="savelink" style="color:#7ac0ff;font-size:13px;padding:0 6px" download>保存到电脑</a><button onclick="closeM()">关闭</button></div><button class="arrow" id="prev" onclick="nav(-1)">‹</button><button class="arrow" id="next" onclick="nav(1)">›</button><div id="mimgwrap"><img id="mimg"></div></div>
<script>
let LIST=[];let CUR=null;
async function j(u,opt){let r=await fetch(u,opt);return await r.json()}
async function loadList(){
  LIST=await j('/api/list');
  let g=document.getElementById('grid');g.innerHTML='';
  for(const e of LIST){
    let d=document.createElement('div');d.className='card';d.onclick=()=>openM(e.name);
    let th=e.thumb?`<img loading="lazy" src="/thumb/${encodeURIComponent(e.name)}">`:`<div class="thumbwrap">${e.name.replace('.JPG','')}</div>`;
    d.innerHTML=`<input class="selck" type="checkbox" ${SEL.has(e.name)?'checked':''} onclick="event.stopPropagation();toggleSel('${e.name}',this.checked)"><div class="thumbwrap">${th}</div><div class="meta"><b>${e.name}</b><br>${(e.size/1048576).toFixed(2)} MB${e.full?'<span class="badge">已下载</span>':''}</div>`;
    g.appendChild(d);
  }
  document.getElementById('status').textContent='共 '+LIST.length+' 张';
}
async function connectCam(){
  let b=document.getElementById('btnConnect');b.disabled=true;
  document.getElementById('status').textContent='连接相机中…（触发蓝牙→连热点→握手，约1-2分钟）';
  let r=await j('/api/connect?mode=gallery');
  document.getElementById('status').textContent=r.ok?'已连接相机':'连接失败: '+r.msg;
  b.disabled=false;
  if(r.ok){await getThumbs();loadList();}
}
async function getThumbs(){
  let b=document.getElementById('btnThumbs');b.disabled=true;
  document.getElementById('status').textContent='拉取缩略图…';
  let r=await j('/api/thumbs');
  document.getElementById('status').textContent='缩略图 +'+r.n+'  ('+r.msg+')';
  b.disabled=false;loadList();
}
function openM(n){
  CUR=n;
  document.getElementById('mname').textContent=n;
  let ii=LIST.findIndex(e=>e.name===n);
  document.getElementById('mcount').textContent=(ii>=0?((ii+1)+' / '+LIST.length):'');
  let img=document.getElementById('mimg');
  img.src='/full/'+encodeURIComponent(n);
  img.onerror=()=>{img.src='/thumb/'+encodeURIComponent(n)};
  document.getElementById('btndl').textContent = (LIST.find(e=>e.name===n)||{}).full?'原图已在本地':'下载原图';
  let sl=document.getElementById('savelink');sl.href='/full/'+encodeURIComponent(n)+'?dl=1';sl.style.display=((LIST.find(e=>e.name===n)||{}).full)?'inline':'none';
  document.getElementById('modal').classList.add('on');
}
function closeM(){document.getElementById('modal').classList.remove('on');document.getElementById('mimg').src=''}
function nav(d){let i=LIST.findIndex(e=>e.name===CUR);if(i<0)return;let j=i+d;if(j<0||j>=LIST.length)return;openM(LIST[j].name);}
document.addEventListener('keydown',function(e){
  if(!document.getElementById('modal').classList.contains('on'))return;
  if(e.key==='ArrowLeft')nav(-1);
  else if(e.key==='ArrowRight')nav(1);
  else if(e.key==='Escape')closeM();
});
async function dl(){
  if(!CUR)return;let b=document.getElementById('btndl');b.disabled=true;b.textContent='下载中…';
  let r=await j('/api/get?name='+encodeURIComponent(CUR));
  b.disabled=false;b.textContent=r.ok?('已下载 '+r.msg):('失败 '+r.msg);
  if(r.ok){document.getElementById('mimg').src='/full/'+encodeURIComponent(CUR)+'?t='+Date.now();loadList();}
}
let SEL=new Set();
function toggleSel(n,on){if(on)SEL.add(n);else SEL.delete(n);updateSel();}
function updateSel(){document.getElementById('selinfo').textContent=SEL.size?('已选 '+SEL.size):'';}
function selAll(on){if(on){LIST.forEach(e=>SEL.add(e.name));}else{SEL.clear();}loadList();updateSel();}
async function dlSel(){
  if(!SEL.size)return;
  let names=[...SEL];
  for(let i=0;i<names.length;i++){
    document.getElementById('status').textContent='下载 '+(i+1)+'/'+names.length+' '+names[i]+'…';
    let r=await j('/api/get?name='+encodeURIComponent(names[i]));
    if(!r.ok) document.getElementById('status').textContent='失败 '+names[i]+': '+r.msg;
  }
  document.getElementById('status').textContent='批量下载完成';
  loadList();
}
let _dlgRes=null;
function confirmBox(msg){return new Promise(function(r){_dlgRes=r;document.getElementById('dlgmsg').textContent=msg;document.getElementById('dlg').style.display='flex';});}
function dlgOk(){document.getElementById('dlg').style.display='none';if(_dlgRes){_dlgRes(true);_dlgRes=null;}}
function dlgCancel(){document.getElementById('dlg').style.display='none';if(_dlgRes){_dlgRes(false);_dlgRes=null;}}
async function delSel(){
  if(!SEL.size)return;
  let names=[...SEL];
  let yes=await confirmBox('确定从相机删除 '+names.length+' 张照片？\n\n'+names.join('\n')+'\n\n此操作不可恢复！');
  if(!yes)return;
  for(let i=0;i<names.length;i++){
    document.getElementById('status').textContent='删除 '+(i+1)+'/'+names.length+' '+names[i]+'…';
    let r=await j('/api/delete?name='+encodeURIComponent(names[i]));
    if(r.ok){SEL.delete(names[i]);} else {document.getElementById('status').textContent='删除失败 '+names[i]+': '+r.msg;break;}
  }
  updateSel();loadList();
  document.getElementById('status').textContent='已删除 '+names.length+' 张';
}
function setSize(v){document.getElementById('grid').style.gridTemplateColumns='repeat(auto-fill,minmax('+v+'px,1fr))';document.getElementById('szv').textContent=v;localStorage.setItem('fujisz',v);}
(function(){let v=localStorage.getItem('fujisz');if(v){document.getElementById('sz').value=v;document.getElementById('szv').textContent=v;document.getElementById('grid').style.gridTemplateColumns='repeat(auto-fill,minmax('+v+'px,1fr))';}})();
loadList();updateSel();
</script></body></html>'''


class H(BaseHTTPRequestHandler):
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

    def do_GET(self):
        u = urlparse(self.path)
        path = u.path
        q = parse_qs(u.query)
        try:
            if path == '/':
                self._send(200, HTML.encode(), 'text/html; charset=utf-8')
            elif path == '/api/refresh':
                with LOCK:
                    out = do_refresh()
                self._send(200, json.dumps(out or []).encode())
            elif path == '/api/list':
                out = []
                for e in load_listing():
                    nm = e['name']
                    out.append(dict(e, thumb=os.path.exists(os.path.join(THUMBS, nm)),
                                    full=os.path.exists(os.path.join(BASE, nm))))
                self._send(200, json.dumps(out).encode())
            elif path == '/api/status':
                self._send(200, json.dumps({'connected': STATE['connected'], 'msg': STATE['msg']}).encode())
            elif path == '/api/connect':
                with LOCK:
                    ok, msg = do_connect()
                self._send(200, json.dumps({'ok': ok, 'msg': msg}).encode())
            elif path == '/api/thumbs':
                with LOCK:
                    n, msg = fetch_thumbs()
                self._send(200, json.dumps({'ok': True, 'n': n, 'msg': msg}).encode())
            elif path == '/api/delete':
                name = os.path.basename(q.get('name', [''])[0])
                with LOCK:
                    ok, msg = delete_one(name)
                self._send(200, json.dumps({'ok': ok, 'msg': str(msg)}).encode())
            elif path == '/api/get':
                name = os.path.basename(q.get('name', [''])[0])
                with LOCK:
                    ok, msg = fetch_one(name)
                self._send(200, json.dumps({'ok': ok, 'msg': str(msg)}).encode())
            elif path.startswith('/thumb/'):
                self._file(os.path.join(THUMBS, os.path.basename(path[len('/thumb/'):])))
            elif path.startswith('/full/'):
                nm = os.path.basename(path[len('/full/'):])
                fn = os.path.join(BASE, nm)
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
            self._send(500, b'server error', 'text/plain')


if __name__ == '__main__':
    os.makedirs(THUMBS, exist_ok=True)
    srv = ThreadingHTTPServer(('0.0.0.0', PORT), H)
    print('album server on', PORT, flush=True)
    srv.serve_forever()
