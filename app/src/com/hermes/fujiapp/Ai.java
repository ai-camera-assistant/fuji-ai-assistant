package com.hermes.fujiapp;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.ExifInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** AI helpers: config, prompt, LLM call, plan apply, env. */
public class Ai {
    static SharedPreferences sp;
    public static volatile boolean running = false;
    public static volatile String msg = "";
    public static volatile JSONObject env = null;

    static final Map<Integer, String> FS = new HashMap<>();
    static final Map<Integer, String> WB = new HashMap<>();
    static final int[] WB_ALLOWED = {2, 4, 6, 0x8001, 0x8002, 0x8003, 0x8006, 0x800a, 0x800b, 0x800c, 0x800d, 0x800e};
    static final Map<Integer, String> WMO = new HashMap<>();

    static {
        FS.put(1, "Provia"); FS.put(2, "Velvia"); FS.put(3, "Astia"); FS.put(4, "Monochrome"); FS.put(5, "Sepia");
        FS.put(6, "Pro Neg Hi"); FS.put(7, "Pro Neg Std"); FS.put(8, "Monochrome Ye"); FS.put(9, "Monochrome R");
        FS.put(10, "Monochrome G"); FS.put(11, "Classic Chrome"); FS.put(12, "ACROS"); FS.put(13, "ACROS Ye");
        FS.put(14, "ACROS R"); FS.put(15, "ACROS G"); FS.put(16, "Eterna"); FS.put(17, "Classic Neg");
        FS.put(18, "Eterna Bleach Bypass"); FS.put(19, "Nostalgic Neg"); FS.put(20, "Reala Ace");
        WB.put(2, "Auto"); WB.put(4, "Daylight"); WB.put(6, "Incandescent"); WB.put(0x8001, "Fluorescent1");
        WB.put(0x8002, "Fluorescent2"); WB.put(0x8003, "Fluorescent3"); WB.put(0x8006, "Shade");
        WB.put(0x800a, "Underwater"); WB.put(0x800b, "Temperature(K)"); WB.put(0x800c, "Custom");
        WB.put(0x800d, "Custom2"); WB.put(0x800e, "Custom3");
        WMO.put(0, "晴"); WMO.put(1, "少云"); WMO.put(2, "多云"); WMO.put(3, "阴"); WMO.put(45, "雾"); WMO.put(48, "冻雾");
        WMO.put(51, "小毛毛雨"); WMO.put(53, "毛毛雨"); WMO.put(55, "大毛毛雨"); WMO.put(61, "小雨"); WMO.put(63, "中雨");
        WMO.put(65, "大雨"); WMO.put(66, "冻雨"); WMO.put(67, "冻雨"); WMO.put(71, "小雪"); WMO.put(73, "中雪");
        WMO.put(75, "大雪"); WMO.put(77, "雪粒"); WMO.put(80, "阵雨"); WMO.put(81, "阵雨"); WMO.put(82, "强阵雨");
        WMO.put(85, "阵雪"); WMO.put(86, "强阵雪"); WMO.put(95, "雷暴"); WMO.put(96, "雷暴伴冰雹"); WMO.put(99, "强雷暴伴冰雹");
    }

    static final String SYSTEM_PROMPT =
            "你是一名精通富士(Fujifilm)相机的摄影指导。"
                    + "用户会发一张刚拍的照片（缩小版）和相机当前参数，请给出下一张照片最合适的参数建议。"
                    + "只输出一个 JSON 对象，不要输出其他文字。字段："
                    + "{\"aperture\": f值数字或null, \"shutter\": \"1/250\"这类字符串或null, \"iso\": 数字或null, "
                    + "\"exposure_comp\": EV数值或null, \"film_sim\": \"胶片模拟英文名\"或null, \"white_balance\": 数值或null, "
                    + "\"reason\": \"一句话中文理由\", \"manual_hints\": [\"给用户的中文提示\"] }";

    public static void init(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("cfg", Context.MODE_PRIVATE);
        try {
            JSONObject c0 = cfg();
            String k0 = c0.optString("api_key", "");
            if (!k0.isEmpty() && !k0.startsWith("enc1:")) {
                String e0 = Sec.enc(k0);             // 旧明文 → 加密迁移
                if (e0 != null) { c0.put("api_key", e0); saveCfg(c0); }
            }
        } catch (Exception e) {
        }
    }

    static String apiKey() {
        try {
            return Sec.dec(cfg().optString("api_key", ""));
        } catch (Exception e) {
            return "";
        }
    }

    static JSONObject cfg() {
        try {
            return new JSONObject(sp.getString("ai_cfg", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static void saveCfg(JSONObject c) {
        sp.edit().putString("ai_cfg", c.toString()).apply();
    }

    public static JSONObject configGet() {
        JSONObject c = cfg();
        JSONObject o = new JSONObject();
        try {
            o.put("base_url", c.optString("base_url", ""));
            o.put("model", c.optString("model", ""));
            o.put("style", c.optString("style", ""));
            o.put("scene", c.optString("scene", ""));
            o.put("lens", c.optString("lens", ""));
            o.put("src", c.optString("src", "photo"));
            o.put("baseline", c.optJSONObject("baseline") == null ? new JSONObject() : c.optJSONObject("baseline"));
            o.put("env", env == null ? new JSONObject() : env);
            o.put("has_key", !apiKey().isEmpty());
        } catch (Exception e) {
        }
        return o;
    }

    public static JSONObject configSave(JSONObject body) {
        JSONObject c = cfg();
        try {
            for (String k : new String[]{"base_url", "model", "style", "scene", "lens", "src"}) {
                if (body.has(k)) c.put(k, body.opt(k));
            }
            if (body.has("baseline")) c.put("baseline", body.opt("baseline"));
            String ak = body.optString("api_key", "");
            if (!ak.isEmpty()) {
                String enc = Sec.enc(ak);
                c.put("api_key", enc != null ? enc : ak);
            }
            saveCfg(c);
            return new JSONObject().put("ok", true);
        } catch (Exception e) {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", false);
            } catch (Exception ee) {
            }
            return o;
        }
    }

    // ---------------- formatting helpers ----------------
    static String fmtShutter(long v) {
        if (v == 0) return "?";
        if (v >= 0x80000000L) {
            double n = (v - 0x80000000L) / 1000.0;
            if (n >= 1) {
                if (n == Math.floor(n)) return "1/" + (long) n;
                return "1/" + n;
            }
            return n == 0 ? "?" : String.format("%.1fs", 1.0 / n);
        }
        return (v / 1000.0 == Math.floor(v / 1000.0) ? String.valueOf(v / 1000) : String.valueOf(v / 1000.0)) + "s";
    }

    static double shutterSecs(long v) {
        if (v == 0) return 0;
        if (v >= 0x80000000L) {
            double n = (v - 0x80000000L) / 1000.0;
            return n == 0 ? 0 : 1.0 / n;
        }
        return v / 1000.0;
    }

    static double parseShutter(String s) {
        try {
            s = s.trim().toLowerCase().replace("\"", "").replace("s", "").trim();
            if (s.contains("/")) {
                String[] p = s.split("/");
                return Double.parseDouble(p[0]) / Double.parseDouble(p[1]);
            }
            return Double.parseDouble(s);
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------------- prompt ----------------
    static String envStr() {
        if (env == null) return "";
        try {
            String sr = env.optString("sunrise", "");
            String ss = env.optString("sunset", "");
            if (sr.length() >= 16) sr = sr.substring(11, 16);
            if (ss.length() >= 16) ss = ss.substring(11, 16);
            String s = String.format("气温 %s°C，%s，云量 %s%%，湿度 %s%%，风速 %s km/h，日出 %s，日落 %s",
                    env.opt("temp"), WMO.containsKey(env.optInt("weather_code")) ? WMO.get(env.optInt("weather_code")) : "",
                    env.opt("cloud"), env.opt("humidity"), env.opt("wind"), sr, ss);
            JSONObject sun = env.optJSONObject("sun");
            if (sun != null) s += String.format("；太阳高度 %.1f°、方位角 %.0f°", sun.optDouble("elevation"), sun.optDouble("azimuth"));
            JSONObject moon = env.optJSONObject("moon");
            if (moon != null) s += "；月相 " + moon.optString("name") + "（照亮 " + moon.optInt("illum") + "%）";
            return s;
        } catch (Exception e) {
            return "";
        }
    }

    static String buildPrompt(JSONObject ev, String style, String scene, String photo, String qset, boolean bl) {
        StringBuilder fsEnum = new StringBuilder();
        for (Map.Entry<Integer, String> e : FS.entrySet()) {
            if (fsEnum.length() > 0) fsEnum.append(", ");
            fsEnum.append(e.getKey()).append("=").append(e.getValue());
        }
        StringBuilder wbEnum = new StringBuilder();
        for (Map.Entry<Integer, String> e : WB.entrySet()) {
            if (wbEnum.length() > 0) wbEnum.append(", ");
            wbEnum.append(e.getKey()).append("=").append(e.getValue());
        }
        String cur = String.format("当前参数：快门 %s，光圈 f/%.1f，ISO %s，曝光补偿 %s，胶片模拟 %s，白平衡 %s",
                fmtShutter(ev.optLong("d240", 0)),
                ev.optLong("5007", 0) / 100.0,
                ev.optLong("d02a", 0) >= 0x80000000L ? "自动" : String.valueOf(ev.optLong("d02a", 0)),
                ev.has("5010") ? String.format("%+.2f EV", ev.optLong("5010") / 1000.0) : "不可用(当前模式)",
                FS.containsKey(ev.optInt("d001")) ? FS.get(ev.optInt("d001")) : String.valueOf(ev.optLong("d001")),
                WB.containsKey(ev.optInt("5005")) ? WB.get(ev.optInt("5005")) : String.valueOf(ev.optLong("5005")));
        String rng = "可调整范围：光圈 f/2.8–f/22（1/3 档）、快门 1/4000–30s（1/3 档）、ISO 125–12800、"
                + "曝光补偿 -3..+3 EV（1/3 档，仅部分模式可用）、"
                + "胶片模拟：" + fsEnum + "；白平衡：" + wbEnum;
        String hint = "不能程序调整（请在 manual_hints 里提示用户）：焦距/变焦（镜头机械环，需手拧）、"
                + "对焦点位置、构图取景；以及这些画质设置——它们在本机 WiFi 遥控模式下相机不接受程序写入："
                + "颗粒效果、色彩效果、色彩FX蓝、光滑皮肤、清晰度、锐度、高光/阴影色调、色彩(饱和度)、"
                + "高ISO降噪、动态范围、D范围优先级、镜头优化器、色彩空间、长曝光降噪。"
                + "若你认为其中某项该改，请写入 manual_hints，格式 \"<设置名>：<当前值> → <建议值>（相机 IQ 菜单手动改）\"。";
        StringBuilder b = new StringBuilder();
        if (bl) b.append("（本次画面是在固定基准参数下拍的；上面的“当前参数”就是基准值；你给出的数值是相机最终的绝对设定值）\n");
        b.append("用户的拍摄风格要求：").append(style == null || style.isEmpty() ? "默认：自然、通透、符合大众审美" : style);
        if (scene != null && !scene.isEmpty()) b.append("\n拍摄场景：").append(scene);
        if (ev != null && ev.length() > 0) {
            b.append("\n").append(cur).append("\n").append(rng);
            if (!ev.has("d240")) b.append("\n注意：相机快门在 A 档（自动，由相机决定）——shutter 不能程序设置，plan 里 shutter 请留 null；要调整画面亮度请用 exposure_comp。");
        } else {
            b.append("\n").append(rng);
            b.append("\n（当前未连接相机：不知道相机当前参数，请按画面和手机照片信息给出一组适合的相机参数）");
        }
        if (photo != null && !photo.isEmpty()) b.append("\n这张照片的拍摄信息（来自 EXIF）：").append(photo);
        if (qset != null && !qset.isEmpty()) b.append("\n这张照片的机身画质设置（EXIF 实测）：").append(qset);
        try {
            String iq = cfg().optString("iq", "");
            if (!iq.isEmpty()) b.append("\n用户记录的本机画质设置（当前值，供你判断是否值得建议手改）：").append(iq);
        } catch (Exception e) {
        }
        String e = envStr();
        if (!e.isEmpty()) b.append("\n拍摄地实时环境（用户授权定位后自动获取）：").append(e);
        b.append("\n").append(hint);
        return b.toString();
    }

    // ---------------- apply plan ----------------
    static long gv(JSONObject ev, String k, long def) {
        return ev.has(k) ? ev.optLong(k, def) : def;
    }

    /** 默认基准：中性、曝光正确、颜色中性，让 AI 看到的画面最能代表当前环境 */
    public static JSONObject effBaseline() {
        JSONObject bl = cfg().optJSONObject("baseline");
        if (bl != null && bl.length() > 0) return bl;
        bl = new JSONObject();
        try {
            bl.put("shutter", "1/125");
            bl.put("aperture", 5.6);
            bl.put("iso", "auto");
            bl.put("white_balance", 2);
            bl.put("film_sim", 1);
            bl.put("exposure_comp", 0);
        } catch (Exception e) {
        }
        return bl;
    }

    /** 基准里"快门 1/125"只在 M 档有意义；A/S/P（快门自动）档不设快门 */
    static JSONObject blFor(JSONObject ev) {
        JSONObject bl = effBaseline();
        if (ev != null && ev.has("500e") && ev.optLong("500e", 0) != 1) {
            try {
                bl = new JSONObject(bl.toString());
                bl.remove("shutter");
            } catch (Exception e) {
            }
        }
        return bl;
    }

    public static JSONArray applyPlan(JSONObject plan, JSONObject ev) {
        JSONArray out = new JSONArray();
        try {
            Object fs = plan.opt("film_sim");
            if (fs != null && fs != JSONObject.NULL && !String.valueOf(fs).isEmpty()) {
                int idx = -1;
                if (fs instanceof Number) idx = ((Number) fs).intValue();
                else {
                    String s = String.valueOf(fs).trim().toLowerCase();
                    for (Map.Entry<Integer, String> e : FS.entrySet())
                        if (e.getValue().toLowerCase().equals(s)) idx = e.getKey();
                }
                long cur = ev.optLong("d001", -1);
                if (idx > 0 && cur != idx) {
                    Cam.Resp r = Cam.txd(0x1016, Cam.b16(idx), 0xd001);
                    out.put("胶片模拟 → " + FS.get(idx) + " (rc " + String.format("%04x", r.rc) + ")");
                    ev.put("d001", idx);
                }
            }
            Object iso = plan.opt("iso");
            if (iso != null && iso != JSONObject.NULL && !String.valueOf(iso).isEmpty()) {
                String ss = String.valueOf(iso).trim().toLowerCase();
                boolean auto = ss.equals("auto") || ss.equals("a") || ss.equals("自动");
                long val = auto ? 0x80000c80L : Long.parseLong(ss);
                long cur = ev.optLong("d02a", 0);
                if (cur != val) {
                    Cam.Resp r = Cam.txd(0x1016, Cam.b32(val), 0xd02a);
                    out.put(String.format("ISO %s → %s (rc %04x)",
                            cur >= 0x80000000L ? "自动" : String.valueOf(cur), auto ? "自动" : String.valueOf(val), r.rc));
                    ev.put("d02a", val);
                }
            }
            Object wb = plan.opt("white_balance");
            if (wb != null && wb != JSONObject.NULL && !String.valueOf(wb).isEmpty()) {
                try {
                    int val = Integer.parseInt(String.valueOf(wb).trim());
                    boolean ok = false;
                    for (int a : WB_ALLOWED) if (a == val) ok = true;
                    if (ok) {
                        Cam.Resp r = Cam.txd(0x1016, Cam.b16(val), 0x5005);
                        out.put("白平衡 → " + (WB.containsKey(val) ? WB.get(val) : String.valueOf(val)) + " (rc " + String.format("%04x", r.rc) + ")");
                        ev.put("5005", val);
                    }
                } catch (Exception e) {
                }
            }
            Object ap = plan.opt("aperture");
            if (ap != null && ap != JSONObject.NULL && !String.valueOf(ap).isEmpty()) {
                double target = Double.parseDouble(String.valueOf(ap));
                long t100 = Math.round(target * 100);
                for (int i = 0; i < 15; i++) {
                    long cur = gv(ev, "5007", -1);
                    if (cur == t100) break;
                    if (cur < 0) break;
                    int dir = t100 > cur ? 1 : 0;
                    Cam.tx(0x902d, dir);
                    JSONObject ne = Cam.stateResp().optJSONObject("ev");
                    if (ne != null) ev = ne;
                    if (gv(ev, "5007", -1) == cur) break;
                }
                out.put(String.format("光圈 → f/%.1f (当前 %s)", t100 / 100.0,
                        ev.has("5007") ? String.format("f/%.1f", ev.optLong("5007") / 100.0) : "?"));
            }
            Object sh = plan.opt("shutter");
            if (sh != null && sh != JSONObject.NULL && !String.valueOf(sh).isEmpty() && !ev.has("d240")) {
                out.put("快门：A 档自动（相机决定），跳过");
            } else if (sh != null && sh != JSONObject.NULL && !String.valueOf(sh).isEmpty()) {
                double tgt = parseShutter(String.valueOf(sh));
                if (tgt > 0) {
                    for (int i = 0; i < 45; i++) {
                        double cur = shutterSecs(ev.optLong("d240", 0));
                        if (cur <= 0) break;
                        if (Math.abs(cur - tgt) / tgt < 0.03) break;
                        int dir = tgt < cur ? 1 : 0;
                        long before = ev.optLong("d240", 0);
                        Cam.tx(0x902c, dir);
                        JSONObject ne = Cam.stateResp().optJSONObject("ev");
                        if (ne != null) ev = ne;
                        if (ev.optLong("d240", 0) == before) break;
                    }
                    out.put("快门 → " + sh + " (当前 " + fmtShutter(ev.optLong("d240", 0)) + ")");
                } else {
                    out.put("快门：无法解析 " + sh);
                }
            }
            Object ec = plan.opt("exposure_comp");
            if (ec != null && ec != JSONObject.NULL && !String.valueOf(ec).isEmpty()) {
                if (ev.has("5010")) {
                    long target = Math.round(Double.parseDouble(String.valueOf(ec)) * 1000);
                    for (int i = 0; i < 15; i++) {
                        long cur = ev.optLong("5010", 0);
                        if (cur == target) break;
                        int dir = target > cur ? 1 : 0;
                        Cam.tx(0x902e, dir);
                        JSONObject ne = Cam.stateResp().optJSONObject("ev");
                        if (ne != null) ev = ne;
                        if (ev.optLong("5010", 0) == cur) break;
                    }
                    out.put(String.format("曝光补偿 → %+.2f EV (当前 %+.2f)", target / 1000.0, ev.optLong("5010", 0) / 1000.0));
                } else {
                    out.put("曝光补偿：当前模式下不可调（d212 无 5010）");
                }
            }
        } catch (Exception e) {
            try {
                out.put("apply err " + e);
            } catch (Exception ee) {
            }
        }
        return out;
    }

    // ---------------- LLM ----------------
    static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    static String httpGet(String url, int timeoutMs) throws Exception {
        Net.suspend();
        try {
            return httpGet0(url, timeoutMs);
        } finally {
            Net.resume();
        }
    }

    static String httpGet0(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(timeoutMs);
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String s = readAll(in);
        if (code >= 400) throw new Exception("HTTP " + code);
        return s;
    }

    static String llmChat(JSONObject cfg, String b64, String prompt) throws Exception {
        Net.suspend();
        try {
            return llmChat0(cfg, b64, prompt);
        } finally {
            Net.resume();
        }
    }

    static String llmChat0(JSONObject cfg, String b64, String prompt) throws Exception {
        String url = cfg.optString("base_url").trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (!url.endsWith("/chat/completions")) url += "/chat/completions";
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(180000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Authorization", "Bearer " + apiKey().trim());
        JSONObject body = new JSONObject();
        body.put("model", cfg.optString("model").trim());
        JSONArray msgs = new JSONArray();
        JSONObject sys = new JSONObject();
        sys.put("role", "system");
        sys.put("content", SYSTEM_PROMPT);
        msgs.put(sys);
        JSONObject usr = new JSONObject();
        usr.put("role", "user");
        JSONArray content = new JSONArray();
        JSONObject t = new JSONObject();
        t.put("type", "text");
        t.put("text", prompt);
        content.put(t);
        JSONObject img = new JSONObject();
        img.put("type", "image_url");
        JSONObject iu = new JSONObject();
        iu.put("url", "data:image/jpeg;base64," + b64);
        img.put("image_url", iu);
        content.put(img);
        usr.put("content", content);
        msgs.put(usr);
        body.put("messages", msgs);
        body.put("temperature", 0.3);
        body.put("max_tokens", 600);
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        c.setFixedLengthStreamingMode(payload.length);
        OutputStream os = c.getOutputStream();
        os.write(payload);
        os.close();
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String resp = in == null ? "" : readAll(in);
        if (code >= 400) throw new Exception("HTTP " + code + " " + (resp.length() > 200 ? resp.substring(0, 200) : resp));
        JSONObject r = new JSONObject(resp);
        JSONObject m = r.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        Object cc = m.opt("content");
        if (cc instanceof JSONArray) {
            StringBuilder sb = new StringBuilder();
            JSONArray a = (JSONArray) cc;
            for (int i = 0; i < a.length(); i++) {
                Object x = a.get(i);
                if (x instanceof JSONObject) sb.append(((JSONObject) x).optString("text", ""));
                else sb.append(String.valueOf(x));
            }
            return sb.toString();
        }
        return String.valueOf(cc);
    }

    static JSONObject parsePlan(String text) {
        try {
            int i = text.indexOf('{');
            int j = text.lastIndexOf('}');
            if (i < 0 || j <= i) return null;
            return new JSONObject(text.substring(i, j + 1));
        } catch (Exception e) {
            return null;
        }
    }

    static String b64(byte[] data) {
        return Base64.getEncoder().encodeToString(data);
    }

    // ---------------- analyze ----------------
    public static JSONObject analyze() {
        JSONObject cfg = cfg();
        try {
            if (cfg.optString("base_url").isEmpty() || apiKey().isEmpty() || cfg.optString("model").isEmpty()) {
                return err("AI 未配置：请先填写 Base URL / API Key / Model 并保存");
            }
            if (!Cam.live) return err("请先连接相机（实时取景模式）");
            running = true;
            JSONObject bl = cfg.optJSONObject("baseline");
            if (bl != null && bl.length() > 0) {
                msg = "AI: 设为基准参数…";
                synchronized (Cam.LOCK) {
                    JSONObject ev0 = Cam.stateResp().optJSONObject("ev");
                    applyPlan(blFor(ev0), ev0);
                }
                try {
                    Thread.sleep(600);
                } catch (InterruptedException e) {
                }
            }
            if (!"live".equals(cfg.optString("src", "photo"))) {
                return analyzePhoto(cfg, bl);
            }
            msg = "AI: 取当前取景帧…";
            byte[] fr = null;
            long end = System.currentTimeMillis() + 8000;
            synchronized (Cam.COND) {
                while (Cam.frame == null && System.currentTimeMillis() < end) {
                    try {
                        Cam.COND.wait(300);
                    } catch (InterruptedException e) {
                    }
                }
                fr = Cam.frame;
            }
            if (fr == null) return err("还没有取景帧");
            String b64 = b64(fr);
            JSONObject ev;
            synchronized (Cam.LOCK) {
                ev = Cam.stateResp().optJSONObject("ev");
            }
            String prompt = "【图片来源】这张画面是富士 X-T5 的实时取景帧（相机本身拍的，640x480 JPEG，有压缩）。\n" + buildPrompt(ev, cfg.optString("style"), cfg.optString("scene"), "", "", bl != null && bl.length() > 0);
            msg = "AI: 模型分析中（取景器帧）…";
            String text = llmChat(cfg, b64, prompt);
            JSONObject plan = parsePlan(text);
            if (plan == null) return err("AI 返回无法解析: " + (text.length() > 300 ? text.substring(0, 300) : text));
            msg = "AI: 应用参数…";
            JSONArray applied;
            synchronized (Cam.LOCK) {
                applied = applyPlan(plan, ev);
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("photo", "取景器帧");
            o.put("plan", plan);
            o.put("applied", applied);
            o.put("qset", "");
            o.put("photo_info", "");
            return o;
        } catch (Exception e) {
            return err("AI 错误 " + e);
        } finally {
            running = false;
            msg = "";
        }
    }

    /** 手机直接拍的现场照片 → AI 分析 → 若相机已连接则应用参数 */
    public static JSONObject analyzeUploaded(byte[] jpg) {
        JSONObject cfg = cfg();
        try {
            if (cfg.optString("base_url").isEmpty() || apiKey().isEmpty() || cfg.optString("model").isEmpty())
                return err("AI 未配置：请先填写 Base URL / API Key / Model 并保存");
            if (jpg == null || jpg.length < 100) return err("手机照片为空");
            running = true;
            msg = "AI: 手机照片分析中…";
            String b64 = b64(jpg);
            JSONObject ev = null;
            synchronized (Cam.LOCK) {
                if (Cam.live) ev = Cam.stateResp().optJSONObject("ev");
            }
            String prompt = buildPrompt(ev == null ? new JSONObject() : ev, cfg.optString("style"), cfg.optString("scene"), "", "", false);
            prompt = "【图片来源】这是用户用手机相机现场拍的参考照片（不是富士相机拍的）：它的亮度/色彩/HDR 被手机算法处理过，不代表富士相机的成像；请用它判断现场的光线方向、色温、明暗和场景，并给出适合这台富士 X-T5 的最终拍摄参数（不要按手机照片的曝光/色调直接照搬）。\n" + prompt;
            msg = "AI: 模型分析中（手机照片）…";
            String text = llmChat(cfg, b64, prompt);
            JSONObject plan = parsePlan(text);
            if (plan == null) return err("AI 返回无法解析: " + (text.length() > 300 ? text.substring(0, 300) : text));
            JSONArray applied = new JSONArray();
            if (ev != null) {
                synchronized (Cam.LOCK) {
                    applied = applyPlan(plan, ev);
                }
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("photo", "手机照片");
            o.put("plan", plan);
            o.put("applied", applied);
            o.put("qset", "");
            o.put("photo_info", "");
            return o;
        } catch (Exception e) {
            return err("AI 错误 " + e);
        } finally {
            running = false;
            msg = "";
        }
    }

    static JSONObject analyzePhoto(JSONObject cfg, JSONObject bl) {
        try {
            msg = "AI: 拍照…";
            JSONObject sh = Cam.shot();
            if (!sh.optBoolean("ok")) return err("拍照失败: " + sh.optString("msg"));
            msg = "AI: 切到相册下载照片…";
            Cam.disconnect();
            if (!Cam.connectGallery(false)) return err("切相册失败");
            msg = "AI: 刷新列表…";
            JSONArray lst = Cam.refreshList();
            if (lst.length() == 0) return err("相册列表为空");
            JSONObject newest = lst.optJSONObject(0);
            for (int i = 1; i < lst.length(); i++) {
                JSONObject e = lst.optJSONObject(i);
                if (e != null && e.optInt("h") > newest.optInt("h")) newest = e;
            }
            String name = newest.optString("name");
            msg = "AI: 下载 " + name + "…";
            JSONObject gr = Cam.fetchOne(name);
            if (!gr.optBoolean("ok")) return err("下载失败 " + name + ": " + gr.optString("msg"));
            File pf = new File(Cam.photosDir, name);
            msg = "AI: 切回实时取景…";
            Cam.disconnect();
            if (!Cam.connectLive(false)) return err("切回实时取景失败");
            msg = "AI: 准备图片…";
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = 8;
            Bitmap bm = BitmapFactory.decodeFile(pf.getAbsolutePath(), opt);
            if (bm == null) return err("图片解码失败");
            int w = bm.getWidth(), h = bm.getHeight();
            if (w > 1024 || h > 1024) {
                float sc = 1024f / Math.max(w, h);
                bm = Bitmap.createScaledBitmap(bm, Math.round(w * sc), Math.round(h * sc), true);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.JPEG, 85, bos);
            String b64 = b64(bos.toByteArray());
            String info = exifInfo(pf.getAbsolutePath());
            JSONObject ev;
            synchronized (Cam.LOCK) {
                ev = Cam.stateResp().optJSONObject("ev");
            }
            String prompt = "【图片来源】这是富士 X-T5 相机拍的原图（相机本身拍的）。\n" + buildPrompt(ev, cfg.optString("style"), cfg.optString("scene"), info, "", bl != null && bl.length() > 0);
            msg = "AI: 模型分析中…";
            String text = llmChat(cfg, b64, prompt);
            JSONObject plan = parsePlan(text);
            if (plan == null) return err("AI 返回无法解析: " + (text.length() > 300 ? text.substring(0, 300) : text));
            msg = "AI: 应用参数…";
            JSONArray applied;
            synchronized (Cam.LOCK) {
                applied = applyPlan(plan, ev);
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("photo", name);
            o.put("plan", plan);
            o.put("applied", applied);
            o.put("qset", "");
            o.put("photo_info", info);
            return o;
        } catch (Exception e) {
            return err("AI 错误 " + e);
        }
    }

    static String exifInfo(String path) {
        try {
            ExifInterface e = new ExifInterface(path);
            StringBuilder b = new StringBuilder();
            String m = e.getAttribute(ExifInterface.TAG_MODEL);
            if (m != null) b.append("机型 ").append(m);
            String fl = e.getAttribute(ExifInterface.TAG_FOCAL_LENGTH);
            if (fl != null) b.append("，焦距 ").append(fl);
            String fn = e.getAttribute(ExifInterface.TAG_F_NUMBER);
            if (fn != null) b.append("，光圈 f/").append(fn);
            String et = e.getAttribute(ExifInterface.TAG_EXPOSURE_TIME);
            if (et != null) b.append("，快门 ").append(et);
            String iso = e.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS);
            if (iso != null) b.append("，ISO ").append(iso);
            return b.toString();
        } catch (Exception e) {
            return "";
        }
    }

    static JSONObject err(String m) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("msg", m);
        } catch (Exception e) {
        }
        return o;
    }

    // ---------------- env ----------------
    public static JSONObject fetchEnv(double lat, double lon) throws Exception {
        String url = String.format(
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,relative_humidity_2m,weather_code,cloud_cover,wind_speed_10m"
                        + "&daily=sunrise,sunset&timezone=auto&forecast_days=1", lat, lon);
        JSONObject d = new JSONObject(httpGet(url, 15000));
        JSONObject cur = d.optJSONObject("current");
        JSONObject daily = d.optJSONObject("daily");
        double t = System.currentTimeMillis() / 1000.0;
        JSONObject o = new JSONObject();
        o.put("lat", lat);
        o.put("lon", lon);
        if (cur != null) {
            o.put("temp", cur.opt("temperature_2m"));
            o.put("humidity", cur.opt("relative_humidity_2m"));
            o.put("weather_code", cur.opt("weather_code"));
            o.put("cloud", cur.opt("cloud_cover"));
            o.put("wind", cur.opt("wind_speed_10m"));
        }
        if (daily != null) {
            JSONArray a = daily.optJSONArray("sunrise");
            JSONArray b2 = daily.optJSONArray("sunset");
            if (a != null && a.length() > 0) o.put("sunrise", a.optString(0));
            if (b2 != null && b2.length() > 0) o.put("sunset", b2.optString(0));
        }
        o.put("sun", sunPos(lat, lon, t));
        o.put("moon", moonPhase(t));
        env = o;
        return o;
    }

    static JSONObject sunPos(double lat, double lon, double t) {
        JSONObject o = new JSONObject();
        try {
            double dd = (t / 86400.0) + 2440587.5 - 2451545.0;
            double g = Math.toRadians(357.529 + 0.98560028 * dd);
            double q = dd + 0.0334 * Math.sin(g) + 0.00015 * Math.sin(2 * g);
            double L = (280.459 + 0.98564736 * q) % 360;
            double lam = Math.toRadians(L + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g));
            double e = Math.toRadians(23.439 - 0.00000036 * dd);
            double ra = Math.atan2(Math.cos(e) * Math.sin(lam), Math.cos(lam));
            double dec = Math.asin(Math.sin(e) * Math.sin(lam));
            double gmst = (18.697374558 + 24.06570982441908 * dd) % 24;
            double lst = Math.toRadians((gmst * 15 + lon) % 360);
            double ha = lst - ra;
            double latr = Math.toRadians(lat);
            double el = Math.asin(Math.sin(latr) * Math.sin(dec) + Math.cos(latr) * Math.cos(dec) * Math.cos(ha));
            double az = Math.atan2(-Math.sin(ha), Math.tan(dec) * Math.cos(latr) - Math.sin(latr) * Math.cos(ha));
            o.put("elevation", Math.round(Math.toDegrees(el) * 10) / 10.0);
            o.put("azimuth", Math.round(((Math.toDegrees(az) + 360) % 360) * 10) / 10.0);
        } catch (Exception ex) {
        }
        return o;
    }

    static JSONObject moonPhase(double t) {
        JSONObject o = new JSONObject();
        try {
            double dd = t / 86400.0 + 2440587.5 - 2451550.1;
            double ph = (dd % 29.530588853) / 29.530588853;
            String nm;
            if (ph < 0.03 || ph > 0.97) nm = "新月";
            else if (ph < 0.22) nm = "蛾眉月";
            else if (ph < 0.28) nm = "上弦月";
            else if (ph < 0.47) nm = "盈凸月";
            else if (ph < 0.53) nm = "满月";
            else if (ph < 0.72) nm = "亏凸月";
            else if (ph < 0.78) nm = "下弦月";
            else nm = "残月";
            o.put("phase", Math.round(ph * 1000) / 1000.0);
            o.put("name", nm);
            o.put("illum", Math.round((1 - Math.cos(2 * Math.PI * ph)) / 2 * 100));
        } catch (Exception ex) {
        }
        return o;
    }
}
