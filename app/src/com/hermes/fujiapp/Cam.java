package com.hermes.fujiapp;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/** Fuji X-T5 PTP/IP core (live view, props, capture, album). Ported from the PC version. */
public class Cam {
    public static final String HOST = "192.168.0.1";
    public static final int PTP_PORT = 55740, EV_PORT = 55741, VID_PORT = 55742;
    // 相机热点 SSID / 密码 / BLE 名（由用户在 app 里「连接设置」填写，不写死在代码里）
    public static String SSID = "";
    public static String PSK = "";
    public static String IDEN_NAME = "fujiapp";

    public static Context ctx;
    public static File photosDir, thumbsDir, listingFile;

    public static volatile boolean live = false, gallery = false;
    public static volatile String initErr = "";
    public static volatile JSONObject baseInfo = null;
    public static volatile int joinTries = 0;
    public static volatile String lmsg = "idle", gmsg = "idle", msg = "idle";
    public static volatile byte[] frame = null;
    public static volatile int seq = 0, fsize = 0, fps = 0;
    static final LinkedList<Long> fts = new LinkedList<>();

    public static final Object LOCK = new Object();
    public static final Object COND = new Object();

    static Socket sock = null, evSock = null, vidSock = null;
    static InputStream pin = null;
    static OutputStream pout = null;
    static int txn = 1;
    static volatile boolean running = false, evRunning = false;
    static int[] handles = new int[0];
    static JSONArray listing = new JSONArray();

    public static class Ev {
        public int code, txn;
        public long p1, p2, p3;
        boolean used;
    }

    static final List<Ev> events = new ArrayList<>();

    static void P(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (Exception e) {
        }
    }

    public static void init(Context c) {
        ctx = c.getApplicationContext();
        photosDir = new File(ctx.getFilesDir(), "photos");
        photosDir.mkdirs();
        thumbsDir = new File(ctx.getFilesDir(), "thumbs");
        thumbsDir.mkdirs();
        listingFile = new File(ctx.getFilesDir(), "listing.json");
        loadListing();
        reloadConn();
    }

    /** 读取用户在「连接设置」里保存的热点/BLE 名 */
    public static void reloadConn() {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("conn", Context.MODE_PRIVATE);
            SSID = sp.getString("ssid", "");
            String pk = sp.getString("psk", "");
            if (!pk.isEmpty() && !pk.startsWith("enc1:")) {
                String e = Sec.enc(pk);              // 旧明文 → 加密迁移
                if (e != null) { sp.edit().putString("psk", e).apply(); pk = e; }
            }
            PSK = Sec.dec(pk);
            String id = sp.getString("iden", "fujiapp");
            IDEN_NAME = id.isEmpty() ? "fujiapp" : id;
        } catch (Exception e) {
        }
    }

    // ---------------- bytes helpers ----------------
    static void w16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >> 8) & 0xff);
    }

    static void w32(ByteArrayOutputStream o, long v) {
        o.write((int) (v & 0xff));
        o.write((int) ((v >> 8) & 0xff));
        o.write((int) ((v >> 16) & 0xff));
        o.write((int) ((v >> 24) & 0xff));
    }

    public static byte[] b16(int v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        w16(o, v);
        return o.toByteArray();
    }

    public static byte[] b32(long v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        w32(o, v);
        return o.toByteArray();
    }

    static int r16(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    static long r32(byte[] b, int o) {
        return (b[o] & 0xffL) | ((b[o + 1] & 0xffL) << 8) | ((b[o + 2] & 0xffL) << 16) | ((b[o + 3] & 0xffL) << 24);
    }

    static void readF(InputStream in, byte[] b, int off, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int n = in.read(b, off + got, len - got);
            if (n < 0) throw new EOFException("closed");
            got += n;
        }
    }

    static byte[] readFrame(InputStream in) throws IOException {
        byte[] lb = new byte[4];
        readF(in, lb, 0, 4);
        long L = r32(lb, 0);
        if (L < 12 || L > 20000000) throw new IOException("bad frame len " + L);
        byte[] f = new byte[(int) L];
        System.arraycopy(lb, 0, f, 0, 4);
        readF(in, f, 4, (int) L - 4);
        return f;
    }

    // ---------------- PTP transact ----------------
    public static class Resp {
        public int rc;
        public List<byte[]> datas = new ArrayList<>();
    }

    static Resp tx(int code, int... args) {
        return txd(code, null, args);
    }

    static Resp txd(int code, byte[] data, int... args) {
        try {
            txn++;
            int t = txn;
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            w32(b, 12 + 4 * args.length);
            w16(b, 1);
            w16(b, code);
            w32(b, t);
            for (int a : args) w32(b, a);
            pout.write(b.toByteArray());
            pout.flush();
            if (data != null) {
                ByteArrayOutputStream b2 = new ByteArrayOutputStream();
                w32(b2, 12 + data.length);
                w16(b2, 2);
                w16(b2, code);
                w32(b2, t);
                b2.write(data);
                pout.write(b2.toByteArray());
                pout.flush();
            }
            return readResp(t);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    static Resp readResp(int t) throws IOException {
        Resp r = new Resp();
        while (true) {
            byte[] f = readFrame(pin);
            int typ = r16(f, 4), cd = r16(f, 6);
            long tx = r32(f, 8);
            if (tx != t) continue;
            if (typ == 2) r.datas.add(Arrays.copyOfRange(f, 12, f.length));
            else if (typ == 3) {
                r.rc = cd;
                return r;
            }
        }
    }

    static byte[] buildInit(int ipn) {
        byte[] guid = new byte[]{(byte) 0xad, (byte) 0xa5, 0x48, 0x5d, (byte) 0x87, (byte) 0xb2, 0x7f, 0x0b,
                (byte) 0xd3, (byte) 0xd5, (byte) 0xde, (byte) 0xd0};
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        w32(o, 82);
        w16(o, 1);
        w16(o, 0);
        w32(o, 0x8f53e4f2L);
        o.write(guid, 0, 12);
        w32(o, ipn);
        try {
            byte[] nm = IDEN_NAME.getBytes("UTF-16LE");
            o.write(nm, 0, nm.length);
        } catch (Exception e) {
        }
        o.write(0);
        o.write(0);
        byte[] cur = o.toByteArray();
        for (int i = cur.length; i < 82; i++) o.write(0);
        return o.toByteArray();
    }

    static Socket connectInit(int totalMs, int perTryMs) {
        long end = System.currentTimeMillis() + totalMs;
        int nConn = 0, nErr = 0;
        String lastEx = "";
        initErr = "";
        while (System.currentTimeMillis() < end) {
            Socket s = Net.open(HOST, PTP_PORT, 2000);
            if (s == null) {
                nConn++;
                sleep(300);
                continue;
            }
            try {
                s.setSoTimeout(perTryMs);
                byte[] lip = s.getLocalAddress().getAddress();
                int ipn = ((lip[0] & 0xff) << 24) | ((lip[1] & 0xff) << 16) | ((lip[2] & 0xff) << 8) | (lip[3] & 0xff);
                s.getOutputStream().write(buildInit(ipn));
                s.getOutputStream().flush();
                InputStream in = s.getInputStream();
                byte[] h = new byte[4];
                readF(in, h, 0, 4);
                long alen = r32(h, 0);
                if (alen >= 8 && alen <= 2000) {
                    byte[] ab = new byte[(int) alen];
                    System.arraycopy(h, 0, ab, 0, 4);
                    readF(in, ab, 4, (int) alen - 4);
                    int typ = (int) r32(ab, 4);
                    if (typ == 2) {
                        sleep(50);
                        s.setSoTimeout(20000);
                        return s;
                    }
                    if (typ == 5) sleep(500);
                }
            } catch (Exception e) {
                nErr++;
                lastEx = String.valueOf(e);
            }
            try {
                s.close();
            } catch (Exception e) {
            }
        }
        initErr = "connFail=" + nConn + " err=" + nErr + " ex=" + lastEx + " bound=" + (Net.bound != null);
        return null;
    }

    static boolean openSession(Socket s) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        w32(b, 16);
        w16(b, 1);
        w16(b, 0x1002);
        w32(b, 1);
        w32(b, 1);
        s.getOutputStream().write(b.toByteArray());
        s.getOutputStream().flush();
        byte[] f = readFrame(s.getInputStream());
        int cd = r16(f, 6);
        return cd == 0x2001 || cd == 0x201e;
    }

    // ---------------- setup (remote/live) ----------------
    static boolean setupRemote() {
        tx(0x1015, 0xd212);
        tx(0x1015, 0xdf24);
        Resp r = txd(0x1016, b16(6), 0xdf00);
        if (r.rc != 0x2001) {
            lmsg = String.format("set DF00=6 failed 0x%04x", r.rc);
            return false;
        }
        r = txd(0x1016, b16(22), 0xdf01);
        if (r.rc != 0x2001) {
            lmsg = String.format("set DF01=22 failed 0x%04x", r.rc);
            return false;
        }
        Resp q = tx(0x1015, 0xdf2a);
        if (!q.datas.isEmpty()) txd(0x1016, q.datas.get(0), 0xdf2a);
        tx(0x902b);
        Resp z = tx(0x101c, 0, 0);
        if (z.rc != 0x2001) {
            sleep(1000);
            z = tx(0x101c, 0, 0);
        }
        if (z.rc != 0x2001) {
            lmsg = String.format("101C failed 0x%04x", z.rc);
            return false;
        }
        tx(0x1015, 0xd212);
        sleep(50);
        return true;
    }

    // ---------------- setup (gallery) ----------------
    static int[] setupGallery() {
        Map<Integer, Long> ev = null;
        long st = 0;
        for (int i = 0; i < 20; i++) {
            Resp r = tx(0x1015, 0xd212);
            if (!r.datas.isEmpty()) {
                ev = parse212(r.datas.get(0));
                Long v = ev.get(0xdf00);
                st = v == null ? 0 : v;
                if (st != 0) break;
            }
            sleep(500);
        }
        if (st == 0) return null;
        for (int prop : new int[]{0xdf22, 0xdf25, 0xdf21, 0xdf24}) tx(0x1015, prop);
        txd(0x1016, b16(20), 0xdf01);
        Resp r = tx(0x1015, 0xdf28);
        if (!r.datas.isEmpty()) {
            byte[] d = r.datas.get(0);
            txd(0x1016, Arrays.copyOf(d, Math.min(4, d.length)), 0xdf28);
        }
        txd(0x1016, b16(0), 0xd226);
        txd(0x1016, b16(0), 0xd227);
        tx(0x1015, 0xd244);
        tx(0x9054, 0x10000001);
        tx(0x9055, 0x10000001);
        tx(0x1015, 0xd212);
        tx(0x9050);
        tx(0x1015, 0xd22b);
        tx(0x9053, 0, 30000);
        Resp q = tx(0x1015, 0xd621);
        if (q.datas.isEmpty()) return null;
        byte[] b = q.datas.get(0);
        if (b.length < 4) return null;
        int n = (int) r32(b, 0);
        int[] hs = new int[n];
        for (int k = 0; k < n; k++) {
            if (4 + 4 * k + 4 <= b.length) hs[k] = (int) r32(b, 4 + 4 * k);
        }
        return hs;
    }

    static Map<Integer, Long> parse212(byte[] b) {
        HashMap<Integer, Long> m = new HashMap<>();
        if (b.length < 2) return m;
        int cnt = r16(b, 0);
        int off = 2;
        for (int k = 0; k < cnt && off + 6 <= b.length; k++) {
            int code = r16(b, off);
            long val = r32(b, off + 2);
            off += 6;
            m.put(code, val);
        }
        return m;
    }

    // ---------------- background readers ----------------
    static void startVideo() {
        running = true;
        new Thread(new Runnable() {
            public void run() {
                vidLoop();
            }
        }).start();
    }

    static void vidLoop() {
        try {
            InputStream in = vidSock.getInputStream();
            byte[] hdr = new byte[18];
            while (running) {
                try {
                    readF(in, hdr, 0, 18);
                } catch (java.net.SocketTimeoutException te) {
                    continue;
                }
                long n = r32(hdr, 0);
                if (n < 18 || n > 5000000) break;
                byte[] body = new byte[(int) n - 18];
                readF(in, body, 0, (int) n - 18);
                synchronized (COND) {
                    frame = body;
                    seq++;
                    fsize = body.length;
                    long now = System.currentTimeMillis();
                    fts.add(now);
                    while (!fts.isEmpty() && fts.getFirst() < now - 1000) fts.removeFirst();
                    fps = fts.size();
                    COND.notifyAll();
                }
            }
        } catch (Exception e) {
            if (running) lmsg = "stream ended " + e.getMessage();
        }
        running = false;
    }

    static void startEvents() {
        evRunning = true;
        new Thread(new Runnable() {
            public void run() {
                evLoop();
            }
        }).start();
    }

    static void evLoop() {
        try {
            InputStream in = evSock.getInputStream();
            while (evRunning) {
                byte[] lb = new byte[4];
                try {
                    readF(in, lb, 0, 4);
                } catch (java.net.SocketTimeoutException te) {
                    continue;
                }
                long n = r32(lb, 0);
                if (n < 8 || n > 100000) break;
                byte[] body = new byte[(int) n - 4];
                readF(in, body, 0, (int) n - 4);
                Ev e = new Ev();
                if (body.length >= 4) {
                    int dp = r16(body, 0);
                    if (dp == 4 && body.length >= 24) {
                        e.code = r16(body, 2);
                        e.txn = (int) r32(body, 8);
                        e.p1 = r32(body, 12);
                        e.p2 = r32(body, 16);
                        e.p3 = r32(body, 20);
                    }
                }
                synchronized (COND) {
                    events.add(e);
                    if (events.size() > 80) events.remove(0);
                    COND.notifyAll();
                }
            }
        } catch (Exception e) {
        }
        evRunning = false;
    }

    static Ev waitEvent(int code, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            synchronized (COND) {
                for (Ev e : events) {
                    if (e.code == code && !e.used) {
                        e.used = true;
                        return e;
                    }
                }
                try {
                    COND.wait(200);
                } catch (InterruptedException ie) {
                }
            }
        }
        return null;
    }

    static boolean joinRetry() {
        // 优先用 BLE 读到的热点 SSID/密码（读不到就用「连接设置」里手填的）
        if (Ble.wifiSsid != null && !Ble.wifiSsid.isEmpty()) SSID = Ble.wifiSsid;
        if (Ble.wifiPass != null && !Ble.wifiPass.isEmpty()) PSK = Ble.wifiPass;
        long end = System.currentTimeMillis() + 60000;
        int tries = 0;
        while (System.currentTimeMillis() < end) {
            tries++;
            if (Net.join(ctx, 10000)) {
                joinTries = tries;
                return true;
            }
            sleep(1500);
        }
        joinTries = tries;
        return false;
    }

    // ---------------- connect / disconnect ----------------
    public static boolean connectLive(boolean skipTrigger) {
        synchronized (LOCK) {
            try {
                if (!skipTrigger) {
                    lmsg = "trigger (BLE)";
                    sleep(600);
                    if (!Ble.trigger(ctx, "remote")) {
                        lmsg = "trigger failed (BLE: " + Ble.lastErr + ")";
                        return false;
                    }
                }
                lmsg = "wifi join";
                if (!joinRetry()) {
                    lmsg = "wifi failed (" + Net.joinErr + ", " + joinTries + " tries)";
                    return false;
                }
                lmsg = "ptp connect";
                Socket s = connectInit(30000, 8000);
                if (s == null) {
                    lmsg = "no init ack (" + initErr + ")";
                    Net.release(ctx);
                    return false;
                }
                boolean ok = false;
                try {
                    if (!openSession(s)) {
                        lmsg = "opensession failed";
                        return false;
                    }
                    pin = s.getInputStream();
                    pout = s.getOutputStream();
                    sock = s;
                    txn = 1;
                    if (!setupRemote()) return false;
                    evSock = Net.open(HOST, EV_PORT, 3000);
                    vidSock = Net.open(HOST, VID_PORT, 3000);
                    if (vidSock == null) {
                        lmsg = "video connect failed";
                        return false;
                    }
                    vidSock.setSoTimeout(10000);
                    if (evSock != null) evSock.setSoTimeout(2000);
                    startVideo();
                    if (evSock != null) startEvents();
                    live = true;
                    lmsg = "connected";
                    ok = true;
                    try {
                        sleep(700);
                        applyBaselineNow();
                    } catch (Exception e) {
                    }
                    return true;
                } finally {
                    if (!ok) {
                        try {
                            s.close();
                        } catch (Exception e) {
                        }
                        sock = null;
                    }
                }
            } catch (Exception e) {
                lmsg = "ptp error " + e;
                return false;
            }
        }
    }

    public static boolean connectGallery(boolean skipTrigger) {
        synchronized (LOCK) {
            try {
                if (!skipTrigger) {
                    gmsg = "trigger (BLE)";
                    sleep(600);
                    if (!Ble.trigger(ctx, "gallery")) {
                        gmsg = "trigger failed (BLE: " + Ble.lastErr + ")";
                        return false;
                    }
                }
                gmsg = "wifi join";
                if (!joinRetry()) {
                    gmsg = "wifi failed (" + Net.joinErr + ", " + joinTries + " tries)";
                    return false;
                }
                gmsg = "ptp connect";
                Socket s = connectInit(30000, 8000);
                if (s == null) {
                    gmsg = "no init ack (" + initErr + ")";
                    Net.release(ctx);
                    return false;
                }
                try {
                    if (!openSession(s)) {
                        gmsg = "opensession failed";
                        return false;
                    }
                    pin = s.getInputStream();
                    pout = s.getOutputStream();
                    sock = s;
                    txn = 1;
                    gmsg = "gallery setup";
                    int[] hs = setupGallery();
                    if (hs == null) {
                        gmsg = "gallery setup failed";
                        return false;
                    }
                    handles = hs;
                    gallery = true;
                    gmsg = "connected";
                    try {
                        refreshList();
                    } catch (Exception e) {
                    }
                    return true;
                } finally {
                    // gallery keeps the same socket for later ops
                }
            } catch (Exception e) {
                gmsg = "ptp error " + e;
                return false;
            }
        }
    }

    static double frameMean() {
        byte[] f = frame;
        if (f == null) return -1;
        try {
            android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeByteArray(f, 0, f.length);
            if (bm == null) return -1;
            int w = bm.getWidth(), h = bm.getHeight();
            int[] px = new int[w * h];
            bm.getPixels(px, 0, w, 0, 0, w, h);
            double s = 0;
            for (int c : px) {
                int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
                s += 0.299 * r + 0.587 * g + 0.114 * b;
            }
            bm.recycle();
            return s / px.length;
        } catch (Throwable t) {
            return -1;
        }
    }

    static double waitMean(long ms) {
        long end = System.currentTimeMillis() + ms;
        double m = -1;
        while (System.currentTimeMillis() < end) {
            m = frameMean();
            if (m >= 0) break;
            sleep(100);
        }
        return m;
    }

    static JSONObject bitem(String name, String want, String now, boolean ok) {
        JSONObject it = new JSONObject();
        try {
            it.put("name", name);
            it.put("want", want);
            it.put("now", now);
            it.put("ok", ok);
        } catch (Exception e) {
        }
        return it;
    }

    /** 目标基准（固定，不随相机现状变化）：快门 1/125、光圈 f/5.6、ISO 自动、曝光补偿 0、WB 自动、Provia。
     *  连上相机后自动把能设的设过去，然后逐项告诉用户哪些还得手动拨盘。 */
    public static JSONObject applyBaselineNow() {
        JSONObject o = new JSONObject();
        try {
            JSONObject ev = stateResp().optJSONObject("ev");
            JSONObject bl = Ai.blFor(ev);
            JSONArray applied = Ai.applyPlan(bl, ev);
            sleep(500);
            JSONObject ev2 = stateResp().optJSONObject("ev");
            JSONArray items = new JSONArray();
            JSONArray guide = new JSONArray();

            boolean isM = ev2 != null && ev2.optLong("500e", 0) == 1;
            boolean hasSh = ev2 != null && ev2.has("d240");
            long sh = hasSh ? ev2.optLong("d240", 0) : 0;
            if (!isM) {
                items.put(bitem("快门", "A 自动", "A 自动", true));
            } else {
                boolean shOk = hasSh && Math.abs(Ai.shutterSecs(sh) - 1.0 / 125) < 0.0005;
                items.put(bitem("快门", "1/125", hasSh ? Ai.fmtShutter(sh) : "—", shOk));
                if (!hasSh) guide.put("把机顶快门速度拨盘从 A 拨到 125");
            }

            long ap = ev2 == null ? 0 : ev2.optLong("5007", 0);
            boolean apOk = ap == 560;
            items.put(bitem("光圈", "f/5.6", ap > 0 ? String.format("f/%.1f", ap / 100.0) : "—", apOk));
            if (ap <= 0) guide.put("镜头光圈环的拨杆拨到「光圈图标」一侧，再把光圈环拧到 5.6");

            long iso = ev2 == null ? 0 : ev2.optLong("d02a", 0);
            boolean isoOk = iso >= 0x80000000L;
            items.put(bitem("ISO", "自动", isoOk ? "自动" : String.valueOf(iso), isoOk));
            if (!isoOk) guide.put("把 ISO 转盘拨到 A（自动）——在数字档上相机会锁死，程序改不动");

            boolean hasEc = ev2 != null && ev2.has("5010");
            boolean ecOk = hasEc && ev2.optLong("5010", 0) == 0;
            items.put(bitem("曝光补偿", "0", hasEc ? String.format("%+.2f", ev2.optLong("5010", 0) / 1000.0) : "—", ecOk));
            if (!hasEc) guide.put("把曝光补偿转盘从 C 拨到 0 档；仍读不到就说明 M 模式不吃补偿，把快门拨盘拨到 A（A 模式）");

            long wb = ev2 == null ? 0 : ev2.optLong("5005", 0);
            items.put(bitem("白平衡", "自动", wb == 2 ? "自动" : String.valueOf(wb), wb == 2));

            long fs = ev2 == null ? 0 : ev2.optLong("d001", 0);
            items.put(bitem("胶片模拟", "Provia", fs == 1 ? "Provia" : String.valueOf(fs), fs == 1));

            double mean = waitMean(1500);
            if (mean >= 0) o.put("mean", Math.round(mean));
            o.put("ok", true);
            o.put("ev0", ev == null ? new JSONObject() : ev);
            o.put("applied", applied);
            o.put("items", items);
            o.put("guide", guide);
            o.put("ev", ev2 == null ? new JSONObject() : ev2);
            baseInfo = o;
        } catch (Exception e) {
            try {
                o.put("ok", false);
                o.put("msg", String.valueOf(e));
            } catch (Exception ee) {
            }
        }
        return o;
    }

    public static void disconnect() {
        synchronized (LOCK) {
            running = false;
            evRunning = false;
            try {
                if (vidSock != null) vidSock.close();
            } catch (Exception e) {
            }
            try {
                if (evSock != null) evSock.close();
            } catch (Exception e) {
            }
            try {
                if (sock != null) sock.close();
            } catch (Exception e) {
            }
            vidSock = evSock = sock = null;
            pin = null;
            pout = null;
            live = false;
            gallery = false;
            lmsg = "disconnected";
            gmsg = "disconnected";
            Net.release(ctx);
        }
    }

    // ---------------- state / props ----------------
    public static JSONObject evJsonFrom(List<byte[]> datas) {
        JSONObject ev = new JSONObject();
        try {
            if (!datas.isEmpty()) {
                Map<Integer, Long> m = parse212(datas.get(0));
                for (Map.Entry<Integer, Long> en : m.entrySet()) {
                    ev.put(String.format("%04x", en.getKey()), en.getValue());
                }
            }
        } catch (Exception e) {
        }
        return ev;
    }

    public static JSONObject stateResp() {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                Resp r = tx(0x1015, 0xd212);
                P(o, "rc", String.format("%04x", r.rc));
                P(o, "ev", evJsonFrom(r.datas));
            } catch (Exception e) {
                P(o, "rc", "err");
                P(o, "ev", new JSONObject());
            }
            return o;
        }
    }

    public static Map<Integer, Long> readEv() {
        try {
            Resp r = tx(0x1015, 0xd212);
            if (!r.datas.isEmpty()) return parse212(r.datas.get(0));
        } catch (Exception e) {
        }
        return new HashMap<>();
    }

    public static JSONObject step(int op, int val) {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                Resp r = tx(op, val);
                P(o, "rc", String.format("%04x", r.rc));
                P(o, "ev", evJsonFrom(tx(0x1015, 0xd212).datas));
            } catch (Exception e) {
                P(o, "rc", "err");
            }
            return o;
        }
    }

    public static JSONObject setProp(int prop, long val, int size) {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                for (int i = 0; i < size; i++) b.write((int) ((val >> (8 * i)) & 0xff));
                Resp r = txd(0x1016, b.toByteArray(), prop);
                P(o, "rc", String.format("%04x", r.rc));
                P(o, "ev", evJsonFrom(tx(0x1015, 0xd212).datas));
            } catch (Exception e) {
                P(o, "rc", "err");
            }
            return o;
        }
    }

    public static JSONObject getProp(int prop) {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                Resp r = tx(0x1015, prop);
                P(o, "rc", String.format("%04x", r.rc));
                StringBuilder hx = new StringBuilder();
                for (byte x : (r.datas.isEmpty() ? new byte[0] : r.datas.get(0))) hx.append(String.format("%02x", x));
                P(o, "hex", hx.toString());
            } catch (Exception e) {
                P(o, "rc", "err");
                P(o, "hex", "");
            }
            return o;
        }
    }

    // ---------------- capture ----------------
    public static JSONObject shot() {
        synchronized (LOCK) {
            JSONObject d = new JSONObject();
            try {
                if (sock == null || !live) return err("not connected");
                synchronized (COND) {
                    events.clear();
                }
                int seq0 = seq;
                Resp r = tx(0x100e, 0, 0);
                d.put("100e", String.format("%04x", r.rc));
                Ev e4 = waitEvent(0xc004, 5000);
                d.put("c004", e4 != null);
                Ev e1 = waitEvent(0xc001, 5000);
                d.put("c001", e1 != null);
                if (e1 != null) d.put("pv_size", e1.p2);
                Resp r2 = null;
                try {
                    r2 = tx(0x9022, 0);
                    d.put("9022", String.format("%04x", r2.rc));
                    d.put("preview_len", dataLen(r2.datas));
                } catch (Exception e) {
                    d.put("9022_err", String.valueOf(e));
                }
                Ev ec = waitEvent(0x400d, 6000);
                d.put("400d", ec != null);
                JSONObject o = new JSONObject();
                P(o, "ok", r.rc == 0x2001);
                P(o, "msg", "100e=" + d.optString("100e") + " c001=" + d.optBoolean("c001") + " 400d=" + d.optBoolean("400d"));
                P(o, "diag", d);
                return o;
            } catch (Exception e) {
                return err("shot err " + e);
            }
        }
    }

    static int dataLen(List<byte[]> ds) {
        int n = 0;
        for (byte[] d : ds) n += d.length;
        return n;
    }

    static JSONObject err(String m) {
        JSONObject o = new JSONObject();
        try {
            P(o, "ok", false);
            P(o, "msg", m);
        } catch (Exception e) {
        }
        return o;
    }

    public static JSONObject recapture() {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                txd(0x1016, b16(6), 0xdf00);
                txd(0x1016, b16(5), 0xdf01);
                tx(0x902b);
                Resp r = tx(0x101c, 0, 0);
                P(o, "ok", r.rc == 0x2001);
                P(o, "diag", new JSONObject().put("101c", String.format("%04x", r.rc)));
            } catch (Exception e) {
                P(o, "ok", false);
                P(o, "diag", String.valueOf(e));
            }
            return o;
        }
    }

    // ---------------- album ----------------
    static void loadListing() {
        try {
            if (listingFile.exists()) {
                byte[] b = new byte[(int) listingFile.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(listingFile);
                readF(in, b, 0, b.length);
                in.close();
                listing = new JSONArray(new String(b, StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            listing = new JSONArray();
        }
    }

    static void saveListing() {
        try {
            FileOutputStream o = new FileOutputStream(listingFile);
            o.write(listing.toString().getBytes(StandardCharsets.UTF_8));
            o.close();
        } catch (Exception e) {
        }
    }

    public static JSONArray refreshList() {
        synchronized (LOCK) {
            try {
                txd(0x1016, b16(1), 0xd227);
                JSONArray out = new JSONArray();
                for (int h : handles) {
                    Resp r = tx(0x1008, h);
                    String nm = "h" + h + ".JPG";
                    long size = 0;
                    if (!r.datas.isEmpty()) {
                        byte[] b = r.datas.get(0);
                        if (b.length >= 12) size = r32(b, 8);
                        if (b.length > 52) {
                            int ln = b[52] & 0xff;
                            if (ln > 0 && 53 + ln * 2 - 2 <= b.length) {
                                nm = new String(b, 53, ln * 2 - 2, StandardCharsets.UTF_16LE);
                            }
                        }
                    }
                    JSONObject e = new JSONObject();
                    e.put("h", h);
                    e.put("name", nm);
                    e.put("size", size);
                    out.put(e);
                }
                listing = out;
                saveListing();
                return out;
            } catch (Exception e) {
                return listing;
            }
        }
    }

    public static JSONObject fetchThumbs() {
        synchronized (LOCK) {
            int n = 0;
            try {
                for (int h : handles) {
                    String nm = nameOf(h);
                    File fn = new File(thumbsDir, nm);
                    if (fn.exists()) continue;
                    tx(0x1008, h);
                    Resp r = tx(0x100a, h);
                    if (!r.datas.isEmpty()) {
                        byte[] data = concat(r.datas);
                        if (data.length > 2 && (data[0] & 0xff) == 0xff && (data[1] & 0xff) == 0xd8) {
                            FileOutputStream o = new FileOutputStream(fn);
                            o.write(data);
                            o.close();
                            n++;
                        }
                    }
                }
            } catch (Exception e) {
            }
            JSONObject o = new JSONObject();
            try {
                P(o, "ok", true);
                P(o, "n", n);
                P(o, "msg", "ok");
            } catch (Exception e) {
            }
            return o;
        }
    }

    static String nameOf(int h) {
        for (int i = 0; i < listing.length(); i++) {
            JSONObject e = listing.optJSONObject(i);
            if (e != null && e.optInt("h") == h) return e.optString("name");
        }
        return "h" + h + ".JPG";
    }

    static byte[] concat(List<byte[]> ds) {
        int n = 0;
        for (byte[] d : ds) n += d.length;
        byte[] out = new byte[n];
        int off = 0;
        for (byte[] d : ds) {
            System.arraycopy(d, 0, out, off, d.length);
            off += d.length;
        }
        return out;
    }

    public static JSONObject fetchOne(String name) {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                JSONObject ent = null;
                for (int i = 0; i < listing.length(); i++) {
                    JSONObject e = listing.optJSONObject(i);
                    if (e != null && name.equals(e.optString("name"))) {
                        ent = e;
                        break;
                    }
                }
                if (ent == null) {
                    P(o, "ok", false);
                    P(o, "msg", "not in listing");
                    return o;
                }
                File fn = new File(photosDir, name);
                if (fn.exists() && fn.length() > 1000) {
                    P(o, "ok", true);
                    P(o, "msg", "cached");
                    return o;
                }
                int h = ent.optInt("h");
                tx(0x1008, h);
                txd(0x1016, b16(2), 0xd226);
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                int off = 0;
                while (true) {
                    Resp r = tx(0x101b, h, off, 1024 * 1024);
                    byte[] chunk = r.datas.isEmpty() ? new byte[0] : concat(r.datas);
                    if (chunk.length == 0) break;
                    body.write(chunk);
                    off += chunk.length;
                    if (chunk.length >= 2 && (chunk[chunk.length - 2] & 0xff) == 0xff && (chunk[chunk.length - 1] & 0xff) == 0xd9)
                        break;
                    if (off > 80000000) break;
                }
                txd(0x1016, b16(0), 0xd226);
                byte[] data = body.toByteArray();
                if (!(data.length > 2 && (data[0] & 0xff) == 0xff && (data[1] & 0xff) == 0xd8)) {
                    P(o, "ok", false);
                    P(o, "msg", "bad data");
                    return o;
                }
                FileOutputStream fo = new FileOutputStream(fn);
                fo.write(data);
                fo.close();
                P(o, "ok", true);
                P(o, "msg", String.valueOf(data.length));
            } catch (Exception e) {
                try {
                    P(o, "ok", false);
                    P(o, "msg", String.valueOf(e));
                } catch (Exception ee) {
                }
            }
            return o;
        }
    }

    public static JSONObject deleteOne(String name) {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                JSONObject ent = null;
                for (int i = 0; i < listing.length(); i++) {
                    JSONObject e = listing.optJSONObject(i);
                    if (e != null && name.equals(e.optString("name"))) {
                        ent = e;
                        break;
                    }
                }
                if (ent == null) {
                    P(o, "ok", false);
                    P(o, "msg", "not in listing");
                    return o;
                }
                Resp r = tx(0x100b, ent.optInt("h"));
                if (r.rc != 0x2001) {
                    P(o, "ok", false);
                    P(o, "msg", String.format("rc 0x%04x", r.rc));
                    return o;
                }
                JSONArray nl = new JSONArray();
                for (int i = 0; i < listing.length(); i++) {
                    JSONObject e = listing.optJSONObject(i);
                    if (e != null && name.equals(e.optString("name"))) continue;
                    nl.put(e);
                }
                listing = nl;
                saveListing();
                new File(photosDir, name).delete();
                new File(thumbsDir, name).delete();
                P(o, "ok", true);
                P(o, "msg", "deleted");
            } catch (Exception e) {
                try {
                    P(o, "ok", false);
                    P(o, "msg", String.valueOf(e));
                } catch (Exception ee) {
                }
            }
            return o;
        }
    }

    public static JSONArray listingForUi() {
        JSONArray out = new JSONArray();
        try {
            for (int i = 0; i < listing.length(); i++) {
                JSONObject e = listing.optJSONObject(i);
                if (e == null) continue;
                JSONObject c = new JSONObject();
                c.put("h", e.optInt("h"));
                c.put("name", e.optString("name"));
                c.put("size", e.optLong("size"));
                c.put("thumb", new File(thumbsDir, e.optString("name")).exists());
                c.put("full", new File(photosDir, e.optString("name")).exists());
                out.put(c);
            }
        } catch (Exception e) {
        }
        return out;
    }

    public static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
        }
    }
}
