#!/usr/bin/env python3
"""Fuji X-T5 WiFi PTP/IP session.  usage: fuji_wifi2.py list | get <latest|all|NAME|handle>"""
import json
import os
import socket
import struct
import sys
import time

HOST, PORT = '192.168.0.1', 55740
OUTDIR = '/home/administrator/fuji_dl'
LISTFILE = os.path.join(OUTDIR, 'listing.json')


def build_init(ipn):
    guid = bytes.fromhex('ada5485d87b27f0bd3d5ded0')
    name = 'fuji-py'.encode('utf-16-le') + b'\x00\x00'
    return struct.pack('<IHHI', 82, 1, 0, 0x8f53e4f2) + guid + struct.pack('<I', ipn) + name + b'\x00' * (70 - 16 - len(name))


class Reader:
    def __init__(self, s):
        self.s = s
        self.buf = b''

    def frame(self):
        while len(self.buf) < 4:
            d = self.s.recv(65536)
            if not d:
                raise EOFError('connection closed')
            self.buf += d
        L = struct.unpack_from('<I', self.buf, 0)[0]
        if L < 12 or L > 20_000_000:
            raise ValueError('bad frame length %d' % L)
        while len(self.buf) < L:
            d = self.s.recv(65536)
            if not d:
                raise EOFError('connection closed')
            self.buf += d
        f, self.buf = self.buf[:L], self.buf[L:]
        typ, code, txn = struct.unpack_from('<HHI', f, 4)
        return typ, code, txn, f[12:]


class Ptp:
    def __init__(self, s):
        self.s = s
        self.r = Reader(s)
        self.txn = 1

    def transact(self, code, args=(), data=None):
        self.txn += 1
        t = self.txn
        pkt = struct.pack('<IHHI', 12 + 4 * len(args), 1, code, t) + b''.join(struct.pack('<I', a) for a in args)
        self.s.sendall(pkt)
        if data is not None:
            self.s.sendall(struct.pack('<IHHI', 12 + len(data), 2, code, t) + data)
        datas = []
        while True:
            typ, cd, tx, d = self.r.frame()
            if tx != t:
                continue
            if typ == 2:
                datas.append(d)
            elif typ == 3:
                return cd, datas


def parse_d212(b):
    if len(b) < 2:
        return {}
    cnt = struct.unpack_from('<H', b, 0)[0]
    off = 2
    ev = {}
    for k in range(cnt):
        if off + 6 > len(b):
            break
        code, val = struct.unpack_from('<HI', b, off)
        off += 6
        ev[code] = val
    return ev


def connect_init():
    for t in range(1, 40):
        try:
            s = socket.create_connection((HOST, PORT), timeout=3)
        except Exception:
            time.sleep(1)
            continue
        s.settimeout(20)
        lip = s.getsockname()[0]
        a, b, c, d = [int(x) for x in lip.split('.')]
        ipn = (a << 24) | (b << 16) | (c << 8) | d
        try:
            s.sendall(build_init(ipn))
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


def open_session(p):
    p.s.sendall(struct.pack('<IHHI', 16, 1, 0x1002, 1) + struct.pack('<I', 1))
    typ, cd, tx, d = p.r.frame()
    if cd != 0x2001:
        print('OpenSession failed 0x%04x' % cd)
        return False
    return True


def setup_gallery(p):
    st = None
    for i in range(20):
        rc, ds = p.transact(0x1015, [0xd212])
        ev = parse_d212(ds[0]) if ds else {}
        st = ev.get(0xdf00)
        if st:
            break
        time.sleep(0.5)
    if not st:
        print('DF00 never nonzero')
        return None
    for prop in (0xdf22, 0xdf25, 0xdf21, 0xdf24):
        p.transact(0x1015, [prop])
    p.transact(0x1016, [0xdf01], data=struct.pack('<H', 20))
    rc, ds = p.transact(0x1015, [0xdf28])
    if ds:
        p.transact(0x1016, [0xdf28], data=ds[0][:4])
    p.transact(0x1016, [0xd226], data=struct.pack('<H', 0))
    p.transact(0x1016, [0xd227], data=struct.pack('<H', 0))
    p.transact(0x1015, [0xd244])
    p.transact(0x9054, [0x10000001])
    p.transact(0x9055, [0x10000001])
    p.transact(0x1015, [0xd212])
    p.transact(0x9050)
    p.transact(0x1015, [0xd22b])
    p.transact(0x9053, [0, 30000])
    rc, ds = p.transact(0x1015, [0xd621])
    if not ds:
        print('D621 no data')
        return None
    b = ds[0]
    n = struct.unpack_from('<I', b, 0)[0]
    handles = [struct.unpack_from('<I', b, 4 + 4 * k)[0] for k in range(n)]
    return handles


def parse_objinfo(b):
    size = struct.unpack_from('<I', b, 8)[0] if len(b) >= 12 else 0
    nm = ''
    if len(b) > 52:
        ln = b[52]
        if ln and 52 + 1 + ln * 2 <= len(b):
            nm = b[53:53 + ln * 2 - 2].decode('utf-16-le', 'ignore')
    return nm, size


def set_real_sizes(p, on=True):
    p.transact(0x1016, [0xd227], data=struct.pack('<H', 1 if on else 0))


def do_list(p, handles):
    set_real_sizes(p, True)
    out = []
    for h in handles:
        rc, ds = p.transact(0x1008, [h])
        if not ds:
            out.append({'h': h, 'name': '?', 'size': 0})
            continue
        nm, size = parse_objinfo(ds[0])
        out.append({'h': h, 'name': nm, 'size': size})
    os.makedirs(OUTDIR, exist_ok=True)
    json.dump(out, open(LISTFILE, 'w'), ensure_ascii=False)
    print('listed %d photos -> %s' % (len(out), LISTFILE))
    for e in out:
        print('  %5d  %10d  %s' % (e['h'], e['size'], e['name']))
    return out


def do_get(p, handles, target):
    set_real_sizes(p, True)
    if target == 'latest':
        sel = [max(handles)]
    elif target == 'all':
        sel = handles
    elif target.isdigit():
        sel = [int(target)]
    else:
        sel = []
        for h in handles:
            rc, ds = p.transact(0x1008, [h])
            nm = parse_objinfo(ds[0])[0] if ds else ''
            if target.lower() in nm.lower():
                sel = [h]
                break
    print('targets:', sel)
    os.makedirs(OUTDIR, exist_ok=True)
    for h in sel:
        rc, ds = p.transact(0x1008, [h])
        nm, size = parse_objinfo(ds[0]) if ds else ('h%d.JPG' % h, 0)
        print('download h=%d %s (reported %d)' % (h, nm, size), flush=True)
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
        fn = os.path.join(OUTDIR, nm or ('h%d.jpg' % h))
        open(fn, 'wb').write(data)
        print('  saved %s (%d bytes)' % (fn, len(data)), flush=True)
    p.transact(0x1016, [0xd226], data=struct.pack('<H', 0))
    set_real_sizes(p, False)


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else 'list'
    target = sys.argv[2] if len(sys.argv) > 2 else 'latest'
    s = connect_init()
    if s is None:
        print('no init ack')
        sys.exit(2)
    p = Ptp(s)
    if not open_session(p):
        sys.exit(3)
    handles = setup_gallery(p)
    if not handles:
        sys.exit(4)
    print('handles: %d' % len(handles))
    if mode == 'list':
        do_list(p, handles)
    elif mode == 'get':
        do_get(p, handles, target)
    try:
        s.close()
    except Exception:
        pass


if __name__ == '__main__':
    main()
