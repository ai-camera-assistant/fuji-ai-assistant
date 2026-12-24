package com.hermes.fujiapp;

import android.content.Context;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** Tiny embedded HTTP server (127.0.0.1:8090) serving the same API as the PC version. */
public class LocalServer {
    static final int PORT = 8090;
    static Context ctx;
    static ServerSocket ss;

    public static void start(Context c) {
        ctx = c.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            public void run() {
                loop();
            }
        });
        t.start();
    }

    static void loop() {
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress("127.0.0.1", PORT));
            while (true) {
                final Socket s = ss.accept();
                Thread t = new Thread(new Runnable() {
                    public void run() {
                        handle(s);
                    }
                });
                t.start();
            }
        } catch (Exception e) {
        }
    }

    static void handle(Socket s) {
        try {
            InputStream in = s.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int c;
            int n1 = 0, n2 = 0;
            while ((c = in.read()) >= 0) {
                head.write(c);
                if (c == '\r') n1++;
                else if (c == '\n') n2++;
                else {
                    n1 = 0;
                    n2 = 0;
                }
                if (n1 >= 2 && n2 >= 2) break;
                if (head.size() > 16384) break;
            }
            String hs = new String(head.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] lines = hs.split("\r\n");
            if (lines.length == 0) return;
            String[] rl = lines[0].split(" ");
            if (rl.length < 2) return;
            String method = rl[0], target = rl[1];
            int contentLen = 0;
            for (String ln : lines) {
                int i = ln.indexOf(':');
                if (i > 0 && ln.substring(0, i).trim().equalsIgnoreCase("Content-Length")) {
                    try {
                        contentLen = Integer.parseInt(ln.substring(i + 1).trim());
                    } catch (Exception e) {
                    }
                }
            }
            byte[] body = new byte[0];
            if (contentLen > 0) {
                body = new byte[contentLen];
                int got = 0;
                while (got < contentLen) {
                    int r = in.read(body, got, contentLen - got);
                    if (r < 0) break;
                    got += r;
                }
            }

            String path = target;
            String qs = "";
            int qi = target.indexOf('?');
            if (qi >= 0) {
                path = target.substring(0, qi);
                qs = target.substring(qi + 1);
            }
            Map<String, String> q = parseQuery(qs);

            if (path.equals("/")) {
                send(s, 200, "text/html; charset=utf-8", asset("live.html"));
            } else if (path.equals("/album")) {
                send(s, 200, "text/html; charset=utf-8", asset("album.html"));
            } else if (path.equals("/last.jpg")) {
                byte[] f = Cam.frame;
                if (f == null) send(s, 404, "text/plain", "no frame".getBytes());
                else send(s, 200, "image/jpeg", f);
            } else if (path.equals("/stream")) {
                stream(s);
            } else if (path.equals("/api/status")) {
                sendJson(s, statusJson());
            } else if (path.equals("/api/connect")) {
                String mode = q.containsKey("mode") ? q.get("mode") : "live";
                boolean skip = q.containsKey("skip_trigger");
                boolean ok;
                String m;
                if ("gallery".equals(mode)) {
                    if (Cam.live || Cam.sock != null) Cam.disconnect();
                    ok = Cam.connectGallery(skip);
                    m = Cam.gmsg;
                } else {
                    if (Cam.gallery) Cam.disconnect();
                    ok = Cam.connectLive(skip);
                    m = Cam.lmsg;
                }
                JSONObject o = new JSONObject();
                o.put("ok", ok);
                o.put("msg", ok ? "connected" : m);
                sendJson(s, o);
            } else if (path.equals("/api/disconnect")) {
                Cam.disconnect();
                sendJson(s, new JSONObject().put("ok", true));
            } else if (path.equals("/api/baseline")) {
                JSONObject br;
                synchronized (Cam.LOCK) {
                    br = Cam.applyBaselineNow();
                }
                sendJson(s, br);
            } else if (path.equals("/api/state")) {
                sendJson(s, Cam.stateResp());
            } else if (path.equals("/api/step")) {
                int op = Integer.parseInt(q.getOrDefault("op", "902c"), 16);
                int val = Integer.parseInt(q.getOrDefault("val", "1"));
                sendJson(s, Cam.step(op, val));
            } else if (path.equals("/api/setprop")) {
                int prop = Integer.parseInt(q.getOrDefault("prop", "0"), 16);
                long val = Long.decode(q.getOrDefault("val", "0"));
                int size = Integer.parseInt(q.getOrDefault("size", "2"));
                sendJson(s, Cam.setProp(prop, val, size));
            } else if (path.equals("/api/getprop")) {
                int prop = Integer.parseInt(q.getOrDefault("prop", "0"), 16);
                sendJson(s, Cam.getProp(prop));
            } else if (path.equals("/api/shot")) {
                sendJson(s, Cam.shot());
            } else if (path.equals("/api/recapture")) {
                sendJson(s, Cam.recapture());
            } else if (path.equals("/api/list")) {
                if (Cam.gallery && Cam.listing.length() == 0) {
                    synchronized (Cam.LOCK) {
                        Cam.refreshList();
                    }
                }
                send(s, 200, "application/json", Cam.listingForUi().toString().getBytes(StandardCharsets.UTF_8));
            } else if (path.equals("/api/refresh")) {
                send(s, 200, "application/json", Cam.refreshList().toString().getBytes(StandardCharsets.UTF_8));
            } else if (path.equals("/api/thumbs")) {
                sendJson(s, Cam.fetchThumbs());
            } else if (path.equals("/api/get")) {
                sendJson(s, Cam.fetchOne(q.getOrDefault("name", "")));
            } else if (path.equals("/api/delete")) {
                sendJson(s, Cam.deleteOne(q.getOrDefault("name", "")));
            } else if (path.startsWith("/thumb/")) {
                file(s, new File(Cam.thumbsDir, safe(path.substring(7))));
            } else if (path.startsWith("/full/")) {
                file(s, new File(Cam.photosDir, safe(path.substring(6))));
            } else if (path.equals("/api/ai/config")) {
                if ("POST".equals(method)) {
                    try {
                        sendJson(s, Ai.configSave(new JSONObject(new String(body, StandardCharsets.UTF_8))));
                    } catch (Exception e) {
                        sendJson(s, new JSONObject().put("ok", false));
                    }
                } else {
                    sendJson(s, Ai.configGet());
                }
            } else if (path.equals("/api/ai/analyze")) {
                boolean done = false;
                if ("POST".equals(method) && body.length > 100) {
                    try {
                        JSONObject jb = new JSONObject(new String(body, StandardCharsets.UTF_8));
                        String b64s = jb.optString("image_b64", "");
                        if (!b64s.isEmpty()) {
                            byte[] img = Base64.getDecoder().decode(b64s);
                            sendJson(s, Ai.analyzeUploaded(img));
                            done = true;
                        }
                    } catch (Exception e) {
                    }
                }
                if (!done) sendJson(s, Ai.analyze());
            } else if (path.equals("/api/ai/apply")) {
                try {
                    JSONObject plan = new JSONObject(new String(body, StandardCharsets.UTF_8));
                    JSONArray applied;
                    synchronized (Cam.LOCK) {
                        JSONObject ev = Cam.stateResp().optJSONObject("ev");
                        applied = Ai.applyPlan(plan, ev);
                    }
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("applied", applied);
                    sendJson(s, o);
                } catch (Exception e) {
                    sendJson(s, new JSONObject().put("ok", false).put("msg", String.valueOf(e)));
                }
            } else if (path.equals("/api/env")) {
                try {
                    double lat = Double.parseDouble(q.getOrDefault("lat", "0"));
                    double lon = Double.parseDouble(q.getOrDefault("lon", "0"));
                    JSONObject e = Ai.fetchEnv(lat, lon);
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("env", e);
                    sendJson(s, o);
                } catch (Exception e) {
                    sendJson(s, new JSONObject().put("ok", false).put("msg", "env 获取失败 " + e));
                }
            } else {
                send(s, 404, "text/plain", "nf".getBytes());
            }
        } catch (Exception e) {
        } finally {
            try {
                s.close();
            } catch (Exception e) {
            }
        }
    }

    static String safe(String n) {
        int i = n.lastIndexOf('/');
        if (i >= 0) n = n.substring(i + 1);
        return n;
    }

    static Map<String, String> parseQuery(String qs) {
        HashMap<String, String> m = new HashMap<>();
        if (qs == null || qs.isEmpty()) return m;
        for (String kv : qs.split("&")) {
            int i = kv.indexOf('=');
            try {
                if (i >= 0) m.put(URLDecoder.decode(kv.substring(0, i), "UTF-8"), URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
                else m.put(URLDecoder.decode(kv, "UTF-8"), "");
            } catch (Exception e) {
            }
        }
        return m;
    }

    static JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            boolean live = Cam.live, gal = Cam.gallery;
            o.put("connected", live || gal);
            o.put("live", live);
            o.put("gallery", gal);
            o.put("mode", live ? "live" : (gal ? "gallery" : ""));
            o.put("msg", live ? Cam.lmsg : (gal ? Cam.gmsg : "idle"));
            o.put("lmsg", Cam.lmsg);
            o.put("gmsg", Cam.gmsg);
            o.put("ai", Ai.running ? Ai.msg : "");
            o.put("seq", Cam.seq);
            o.put("size", Cam.fsize);
            o.put("fps", Cam.fps);
            if (Cam.baseInfo != null) o.put("base", Cam.baseInfo);
        } catch (Exception e) {
        }
        return o;
    }

    static byte[] asset(String name) {
        try {
            AssetManager am = ctx.getAssets();
            InputStream in = am.open(name);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            in.close();
            return o.toByteArray();
        } catch (Exception e) {
            return ("missing " + name).getBytes();
        }
    }

    static void send(Socket s, int code, String ctype, byte[] body) throws IOException {
        OutputStream o = s.getOutputStream();
        String h = "HTTP/1.1 " + code + " OK\r\nContent-Type: " + ctype
                + "\r\nContent-Length: " + body.length + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        o.write(h.getBytes(StandardCharsets.UTF_8));
        o.write(body);
        o.flush();
    }

    static void sendJson(Socket s, JSONObject o) throws IOException {
        send(s, 200, "application/json", o.toString().getBytes(StandardCharsets.UTF_8));
    }

    static void file(Socket s, File f) throws IOException {
        if (!f.exists()) {
            send(s, 404, "text/plain", "nf".getBytes());
            return;
        }
        byte[] b = new byte[(int) f.length()];
        FileInputStream in = new FileInputStream(f);
        int got = 0;
        while (got < b.length) {
            int r = in.read(b, got, b.length - got);
            if (r < 0) break;
            got += r;
        }
        in.close();
        String ct = f.getName().toLowerCase().endsWith(".png") ? "image/png" : "image/jpeg";
        send(s, 200, ct, b);
    }

    static void stream(Socket s) throws IOException {
        OutputStream o = s.getOutputStream();
        o.write(("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n"
                + "Cache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes());
        o.flush();
        int lastSeq = -1;
        while (true) {
            byte[] f = null;
            synchronized (Cam.COND) {
                long end = System.currentTimeMillis() + 30000;
                while (Cam.seq == lastSeq && System.currentTimeMillis() < end) {
                    try {
                        Cam.COND.wait(500);
                    } catch (InterruptedException e) {
                    }
                }
                if (Cam.seq != lastSeq && Cam.frame != null) {
                    f = Cam.frame;
                    lastSeq = Cam.seq;
                }
            }
            if (f == null) continue;
            o.write(("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.length + "\r\n\r\n").getBytes());
            o.write(f);
            o.write("\r\n".getBytes());
            o.flush();
        }
    }
}
