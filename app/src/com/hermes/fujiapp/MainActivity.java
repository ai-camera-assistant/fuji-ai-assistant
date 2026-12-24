package com.hermes.fujiapp;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContentValues;
import android.location.Location;
import android.location.LocationManager;
import android.content.Intent;
import android.net.Uri;
import android.provider.MediaStore;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 原生界面：实时取景 + 参数 + 基准 + AI + 手机取景（Camera2） */
public class MainActivity extends Activity {
    private TextView tvStatus, tvBase, tvAiOut, tvShutter, tvAp, tvEc, tvPhoneStat, tvAiStat;
    private ImageView imgLive;
    private Button btnConnect, btnDisc, btnShot, btnAi, btnPhoneCam, btnPhoneSnap, btnFs, btnWb;
    private LinearLayout phoneBox;
    private TextureView preview;
    private NativeCam ncam;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ex = Executors.newFixedThreadPool(4);
    private byte[] lastFrame;
    private ScaleGestureDetector scaleDet;
    private float scaleBase = 1f;
    private Uri camUri;
    private volatile boolean connecting = false;
    private volatile long connectT0 = 0;
    private volatile String busyMsg = null;
    private LinearLayout advBox;
    private Button btnAdv;
    private TextView tvAdv;
    private boolean advOpen = false;
    private String lastHints = "";

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private Button mkBtn(String s, View.OnClickListener c) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(Color.parseColor("#cfe0ff"));
        b.setBackgroundColor(Color.parseColor("#223049"));
        b.setOnClickListener(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        lp.rightMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private TextView mkTv(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.parseColor("#0a0c10")));
        Cam.init(this);
        Ai.init(this);
        LocalServer.start(this);
        try { Net.suggest(this); } catch (Exception e) {}

        ScrollView sc = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(10), dp(14), dp(24));

        // 顶部状态
        LinearLayout top = row();
        tvStatus = mkTv("未连接", 14, Color.parseColor("#9aa5b1"));
        tvStatus.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        btnConnect = mkBtn("连接相机", v -> doConnect());
        btnDisc = mkBtn("断开", v -> doDisconnect());
        top.addView(tvStatus);
        top.addView(btnConnect);
        top.addView(btnDisc);
        root.addView(top);

        // 实时取景
        imgLive = new ImageView(this);
        imgLive.setAdjustViewBounds(true);
        imgLive.setBackgroundColor(Color.BLACK);
        LinearLayout.LayoutParams lpImg = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(260));
        lpImg.topMargin = dp(8);
        imgLive.setLayoutParams(lpImg);
        imgLive.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(imgLive);

        // 拍照 / AI
        LinearLayout r2 = row();
        r2.setPadding(0, dp(8), 0, 0);
        btnShot = mkBtn("拍照", v -> doShot());
        btnAi = mkBtn("AI 一键调参", v -> doAi());
        tvAiStat = mkTv("", 11, Color.parseColor("#8d9aab"));
        r2.addView(btnShot);
        r2.addView(btnAi);
        r2.addView(tvAiStat);
        root.addView(r2);

        // 参数
        root.addView(mkParamRow("快门", 0x902c, "sh"));
        root.addView(mkParamRow("光圈", 0x902d, "ap"));
        root.addView(mkParamRow("曝光补偿", 0x902e, "ec"));

        // 胶片模拟 / 白平衡
        LinearLayout rp2 = row();
        rp2.setPadding(0, dp(6), 0, 0);
        btnFs = mkBtn("胶片模拟 …", v -> pickFs());
        btnWb = mkBtn("白平衡 …", v -> pickWb());
        rp2.addView(btnFs);
        rp2.addView(btnWb);
        root.addView(rp2);

        // 进阶区（折叠）
        btnAdv = mkBtn("进阶 ▸", v -> toggleAdv());
        root.addView(btnAdv);
        root.addView(mkBtn("📍 获取定位环境（天气/日出日落）", v -> doEnv()));
        advBox = new LinearLayout(this);
        advBox.setOrientation(LinearLayout.VERTICAL);
        advBox.setVisibility(android.view.View.GONE);
        tvAdv = mkTv("", 11, Color.parseColor("#a9b7c7"));
        advBox.addView(tvAdv);
        advBox.addView(mkBtn("编辑画质设置（手动机身参数）", v -> editIq()));
        root.addView(advBox);

        // 基准状态
        tvBase = mkTv("", 11, Color.parseColor("#a9b7c7"));
        tvBase.setPadding(0, dp(8), 0, 0);
        root.addView(tvBase);
        LinearLayout rb = row();
        rb.addView(mkBtn("↺ 重设基准", v -> rebase()));
        rb.addView(mkBtn("AI 设置", v -> editAiConfig()));
        rb.addView(mkBtn("连接设置", v -> editConn()));
        root.addView(rb);

        // 手机取景（Camera2）
        btnPhoneCam = mkBtn("📷 手机相机拍一张", v -> doSystemCam());
        Button btnAlbum = mkBtn("🖼 相机相册", v -> doAlbum());
        btnPhoneSnap = mkBtn("拍照给 AI", v -> doPhoneShot());
        btnPhoneSnap.setVisibility(View.GONE);
        LinearLayout r3 = row();
        r3.setPadding(0, dp(10), 0, 0);
        r3.addView(btnPhoneCam);
        r3.addView(btnAlbum);
        r3.addView(btnPhoneSnap);
        root.addView(r3);

        phoneBox = new LinearLayout(this);
        phoneBox.setOrientation(LinearLayout.VERTICAL);
        phoneBox.setVisibility(View.GONE);
        preview = new TextureView(this);
        LinearLayout.LayoutParams lpPv = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320));
        preview.setLayoutParams(lpPv);
        preview.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (ncam != null && (r - l) > 0) ncam.configureTransform(r - l, b - t);
            }
        });
        phoneBox.addView(preview);
        tvPhoneStat = mkTv("", 11, Color.parseColor("#8d9aab"));
        root.addView(tvPhoneStat);

        // AI 输出
        tvAiOut = mkTv("", 12, Color.parseColor("#9fd6ff"));
        tvAiOut.setPadding(0, dp(10), 0, 0);
        root.addView(tvAiOut);

        sc.addView(root);
        setContentView(sc);

        scaleDet = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                if (ncam != null) ncam.setZoom(scaleBase * d.getScaleFactor());
                return true;
            }

            @Override
            public boolean onScaleBegin(ScaleGestureDetector d) {
                scaleBase = ncam == null ? 1f : ncam.getZoom();
                return true;
            }
        });
        preview.setOnTouchListener((v, e) -> {
            scaleDet.onTouchEvent(e);
            if (e.getAction() == MotionEvent.ACTION_UP && ncam != null && !scaleDet.isInProgress()) {
                float nx = e.getX() / v.getWidth();
                float ny = e.getY() / v.getHeight();
                ncam.focusAt(Math.max(0f, Math.min(1f, nx)), Math.max(0f, Math.min(1f, ny)));
                tvPhoneStat.setText("点按对焦 " + Math.round(nx * 100) + "%," + Math.round(ny * 100) + "%");
            }
            return true;
        });

        askPerms();
        main.postDelayed(framePump, 120);
        main.postDelayed(pollPump, 800);
    }

    private LinearLayout mkParamRow(String name, int op, String key) {
        LinearLayout r = row();
        r.setPadding(0, dp(6), 0, 0);
        TextView t = mkTv(name, 12, Color.parseColor("#8d9aab"));
        t.setWidth(dp(64));
        r.addView(t);
        Button m = mkBtn("−", v -> doStep(op, 0));
        TextView val = mkTv("—", 16, Color.WHITE);
        val.setGravity(Gravity.CENTER);
        val.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button p = mkBtn("+", v -> doStep(op, 1));
        r.addView(m);
        r.addView(val);
        r.addView(p);
        if ("sh".equals(key)) tvShutter = val;
        else if ("ap".equals(key)) tvAp = val;
        else tvEc = val;
        return r;
    }

    private final Runnable framePump = new Runnable() {
        public void run() {
            try {
                if (Cam.live) {
                    byte[] f = Cam.frame;
                    if (f != null && f != lastFrame) {
                        lastFrame = f;
                        Bitmap bm = BitmapFactory.decodeByteArray(f, 0, f.length);
                        if (bm != null) imgLive.setImageBitmap(bm);
                    }
                }
            } catch (Exception e) {
            }
            main.postDelayed(this, 120);
        }
    };

    private final Runnable pollPump = new Runnable() {
        public void run() {
            try {
                if (Cam.live) {
                    connecting = false;
                    busyMsg = null;
                    tvStatus.setText("已连接 · 实时取景中");
                    tvStatus.setTextColor(Color.parseColor("#2dd4bf"));
                } else if (connecting) {
                    long el = (System.currentTimeMillis() - connectT0) / 1000;
                    String st = Cam.lmsg == null ? "" : Cam.lmsg;
                    String step;
                    if (st.startsWith("trigger")) step = "① 蓝牙触发相机（约 10–20 秒）";
                    else if (st.startsWith("wifi")) step = "② 连接相机热点（约 10–20 秒）";
                    else if (st.startsWith("ptp")) step = "③ PTP 握手（约 5–10 秒）";
                    else if (st.startsWith("opensession") || st.contains("setup")) step = "④ 遥控设置 / 取景（约 5 秒）";
                    else if (st.contains("failed") || st.contains("error") || st.startsWith("no init")) { step = "连接失败：" + st; connecting = false; }
                    else step = "连接中…";
                    tvStatus.setText(step + " · 已用 " + el + "s（预计共约 45s）");
                    tvStatus.setTextColor(Color.parseColor("#9aa5b1"));
                } else if (Cam.gallery) {
                    tvStatus.setText("相册模式（已连接）");
                    tvStatus.setTextColor(Color.parseColor("#2dd4bf"));
                } else if (busyMsg != null) {
                    tvStatus.setText(busyMsg);
                    tvStatus.setTextColor(Color.parseColor("#9aa5b1"));
                } else {
                    tvStatus.setText("未连接");
                    tvStatus.setTextColor(Color.parseColor("#9aa5b1"));
                }
                if (Cam.live) {
                    final JSONObject ev0 = Cam.stateResp().optJSONObject("ev");
                    if (ev0 != null) main.post(() -> showEv(ev0));
                }
                JSONObject bi = Cam.baseInfo;
                if (bi != null) main.post(() -> showBase(bi));
            } catch (Exception e) {
            }
            main.postDelayed(this, 600);
        }
    };

    private void showEv(JSONObject ev) {
        try {
            tvShutter.setText(ev.has("d240") ? Ai.fmtShutter(ev.optLong("d240", 0)) : "A 自动");
            tvAp.setText(ev.has("5007") ? String.format("f/%.1f", ev.optLong("5007", 0) / 100.0) : "—");
            tvEc.setText(ev.has("5010") ? String.format("%+.2f EV", ev.optLong("5010", 0) / 1000.0) : "—");
            if (btnFs != null && ev.has("d001")) btnFs.setText("胶片模拟: " + Ai.FS.getOrDefault(ev.optInt("d001"), String.valueOf(ev.optInt("d001"))));
            if (btnWb != null && ev.has("5005")) btnWb.setText("白平衡: " + Ai.WB.getOrDefault(ev.optInt("5005"), String.valueOf(ev.optInt("5005"))));
        } catch (Exception e) {
        }
    }

    private void showBase(JSONObject bi) {
        try {
            JSONArray items = bi.optJSONArray("items");
            if (items == null) return;
            StringBuilder sb = new StringBuilder("目标基准 ");
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                sb.append(it.optBoolean("ok") ? "✓ " : "✗ ").append(it.optString("name")).append(" ").append(it.optString("want"));
                if (!it.optBoolean("ok")) sb.append("(现 ").append(it.optString("now")).append(")");
                sb.append("  ");
            }
            JSONArray g = bi.optJSONArray("guide");
            if (g != null && g.length() > 0) {
                sb.append("\n");
                for (int i = 0; i < g.length(); i++) sb.append("▶ ").append(g.optString(i)).append("\n");
            }
            tvBase.setText(sb.toString());
        } catch (Exception e) {
        }
    }

    private void startConnService() {
        try {
            Intent it = new Intent(this, ConnService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(it); else startService(it);
        } catch (Exception e) {
        }
    }

    private void stopConnService() {
        try { stopService(new Intent(this, ConnService.class)); } catch (Exception e) {}
    }

    private void doConnect() {
        connecting = true;
        connectT0 = System.currentTimeMillis();
        busyMsg = null;
        tvStatus.setText("① 蓝牙触发相机（约 10–20 秒）· 已用 0s（预计共约 45s）");
        startConnService();
        ex.execute(() -> {
            if (Cam.gallery) Cam.disconnect();
            boolean ok = Cam.connectLive(false);
            main.post(() -> {
                connecting = false;
                if (!ok) {
                    tvStatus.setText("连接失败：" + Cam.lmsg);
                    busyMsg = "连接失败：" + Cam.lmsg;
                }
            });
        });
    }

    private void doDisconnect() {
        connecting = false;
        busyMsg = null;
        stopConnService();
        ex.execute(() -> {
            Cam.disconnect();
            main.post(() -> tvStatus.setText("已断开"));
        });
    }

    private void doShot() {
        busyMsg = "拍照中…（约 2–3 秒）";
        ex.execute(() -> {
            JSONObject r = Cam.shot();
            main.post(() -> {
                busyMsg = null;
                tvAiStat.setText(r.optBoolean("ok") ? "拍照成功" : "拍照失败 " + r.optString("msg"));
            });
        });
    }

    private void doStep(int op, int dir) {
        ex.execute(() -> {
            try {
                Cam.tx(op, dir);
            } catch (Exception e) {
            }
        });
    }

    private void doAi() {
        busyMsg = "AI 分析中…（约 10–40 秒）";
        tvAiStat.setText("AI 分析中…");
        tvAiOut.setText("");
        ex.execute(() -> {
            JSONObject r = Ai.analyze();
            main.post(() -> {
                busyMsg = null;
                tvAiStat.setText(r.optBoolean("ok") ? "AI 完成" : "AI 失败");
                showPlan(r);
            });
        });
    }

    private void showPlan(JSONObject r) {
        try {
            if (!r.optBoolean("ok")) {
                tvAiOut.setText("失败: " + r.optString("msg"));
                return;
            }
            JSONObject plan = r.optJSONObject("plan");
            StringBuilder sb = new StringBuilder();
            if (plan != null) sb.append("AI 建议: ").append(plan.optString("reason")).append("\n");
            JSONArray ap = r.optJSONArray("applied");
            if (ap != null) for (int i = 0; i < ap.length(); i++) sb.append("· ").append(ap.optString(i)).append("\n");
            if (plan != null) {
                JSONArray h = plan.optJSONArray("manual_hints");
                if (h != null) {
                    StringBuilder hb = new StringBuilder();
                    for (int i = 0; i < h.length(); i++) {
                        sb.append("📌 ").append(h.optString(i)).append("\n");
                        hb.append("· ").append(h.optString(i)).append("\n");
                    }
                    lastHints = hb.toString();
                    refreshAdv();
                }
            }
            tvAiOut.setText(sb.toString());
        } catch (Exception e) {
        }
    }

    private void toggleAdv() {
        advOpen = !advOpen;
        advBox.setVisibility(advOpen ? android.view.View.VISIBLE : android.view.View.GONE);
        btnAdv.setText(advOpen ? "进阶 ▾" : "进阶 ▸");
        if (advOpen) refreshAdv();
    }

    private void refreshAdv() {
        try {
            String iq = Ai.cfg().optString("iq", "");
            StringBuilder sb = new StringBuilder();
            sb.append("当前记录的本机画质设置：\n").append(iq.isEmpty() ? "（未填写 —— 点下面「编辑画质设置」填好，AI 的手动建议会更准）" : iq);
            if (lastHints != null && !lastHints.isEmpty()) sb.append("\n\nAI 建议手动调整（画质项）：\n").append(lastHints);
            tvAdv.setText(sb.toString());
        } catch (Exception e) {
        }
    }

    private void editIq() {
        final String cur = Ai.cfg().optString("iq", "");
        final EditText et = new EditText(this);
        et.setHint("例：颗粒效果:关 色彩效果:强 色彩FX蓝:关 高光:0 阴影:0 色彩:0 锐度:0 高ISO降噪:0 清晰度:0 DR:DR100 D范围优先级:关 镜头优化器:开 色彩空间:sRGB 白平衡偏移:R0 B0 快门类型:机械 防抖:开 对焦模式:AF-S");
        et.setText(cur);
        et.setTextSize(12);
        LinearLayout l = new LinearLayout(this);
        l.setPadding(dp(16), dp(16), dp(16), 0);
        l.addView(et);
        new AlertDialog.Builder(this).setTitle("本机画质设置（手动记录）").setView(l)
                .setPositiveButton("保存", (d, i) -> {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("iq", et.getText().toString().trim());
                        Ai.configSave(body);
                        refreshAdv();
                    } catch (Exception e) {
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void setProp(final int prop, final int val, final int size) {
        ex.execute(() -> {
            try {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                for (int i = 0; i < size; i++) b.write((val >> (8 * i)) & 0xff);
                Cam.txd(0x1016, b.toByteArray(), prop);
            } catch (Exception e) {
            }
        });
    }

    private void pickFs() {
        final java.util.List<Integer> keys = new java.util.ArrayList<>(Ai.FS.keySet());
        java.util.Collections.sort(keys);
        String[] names = new String[keys.size()];
        for (int i = 0; i < keys.size(); i++) names[i] = keys.get(i) + ". " + Ai.FS.get(keys.get(i));
        new AlertDialog.Builder(this).setTitle("胶片模拟").setItems(names, (d, i) -> setProp(0xd001, keys.get(i), 2)).show();
    }

    private void pickWb() {
        final int[] vals = Ai.WB_ALLOWED;
        String[] names = new String[vals.length];
        for (int i = 0; i < vals.length; i++) names[i] = Ai.WB.containsKey(vals[i]) ? Ai.WB.get(vals[i]) : String.valueOf(vals[i]);
        new AlertDialog.Builder(this).setTitle("白平衡").setItems(names, (d, i) -> setProp(0x5005, vals[i], 2)).show();
    }

    private void rebase() {
        if (!Cam.live) {
            tvAiStat.setText("请先连接相机");
            return;
        }
        busyMsg = "应用基准中…";
        tvAiStat.setText("应用基准中…");
        ex.execute(() -> {
            JSONObject r = Cam.applyBaselineNow();
            main.post(() -> {
                busyMsg = null;
                tvAiStat.setText("基准已应用");
                showBase(r);
            });
        });
    }

    private void editConn() {
        android.content.SharedPreferences sp = getSharedPreferences("conn", MODE_PRIVATE);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        l.setPadding(pad, pad, pad, 0);
        final EditText e1 = new EditText(this);
        final EditText e2 = new EditText(this);
        final EditText e3 = new EditText(this);
        e1.setHint("相机热点 SSID（留空 = 自动从蓝牙读取）");
        e1.setText(sp.getString("ssid", ""));
        e2.setHint("热点密码（留空 = 自动从蓝牙读取）");
        e2.setText(Sec.dec(sp.getString("psk", "")));
        e3.setHint("BLE 设备名（默认 fujiapp）");
        e3.setText(sp.getString("iden", "fujiapp"));
        e1.setTextSize(12);
        e2.setTextSize(12);
        e3.setTextSize(12);
        l.addView(e1);
        l.addView(e2);
        l.addView(e3);
        new AlertDialog.Builder(this).setTitle("连接设置").setView(l)
                .setPositiveButton("保存", (d, i) -> {
                    sp.edit().putString("ssid", e1.getText().toString().trim())
                            .putString("psk", Sec.enc(e2.getText().toString().trim()))
                            .putString("iden", e3.getText().toString().trim()).apply();
                    Cam.reloadConn();
                    tvAiStat.setText("连接设置已保存");
                }).setNegativeButton("取消", null).show();
    }

    private void editAiConfig() {
        final JSONObject c = Ai.configGet();
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        l.setPadding(pad, pad, pad, 0);
        final EditText e1 = new EditText(this);
        final EditText e2 = new EditText(this);
        final EditText e3 = new EditText(this);
        final EditText e4 = new EditText(this);
        final EditText e5 = new EditText(this);
        e4.setHint("拍摄风格（可空）");
        e4.setText(c.optString("style"));
        e4.setTextSize(12);
        e5.setHint("拍摄场景（可空）");
        e5.setText(c.optString("scene"));
        e5.setTextSize(12);
        l.addView(e4);
        l.addView(e5);
        e1.setHint("Base URL（建议 https://…；http:// 仅本地模型可用，Key 会明文传输）");
        e1.setText(c.optString("base_url"));
        e3.setHint("Model（如 gpt-5.6-sol）");
        e3.setText(c.optString("model"));
        e2.setHint("API Key（留空=不改）");
        e1.setTextSize(12);
        e3.setTextSize(12);
        e2.setTextSize(12);
        l.addView(e1);
        l.addView(e3);
        l.addView(e2);
        new AlertDialog.Builder(this).setTitle("AI 设置").setView(l)
                .setPositiveButton("保存", (d, i) -> {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("base_url", e1.getText().toString().trim());
                        body.put("model", e3.getText().toString().trim());
                        body.put("style", e4.getText().toString().trim());
                        body.put("scene", e5.getText().toString().trim());
                        String k = e2.getText().toString().trim();
                        if (!k.isEmpty()) body.put("api_key", k);
                        Ai.configSave(body);
                        tvAiStat.setText("AI 设置已保存");
                    } catch (Exception e) {
                    }
                })
                .setNegativeButton("取消", null).show();
    }

    private void doAlbum() {
        busyMsg = "切换到相册模式…（约 30 秒）";
        tvAiStat.setText("切相册模式…（约 30 秒）");
        ex.execute(() -> {
            try {
                if (Cam.live || Cam.gallery) Cam.disconnect();
                final boolean ok = Cam.connectGallery(false);
                if (ok) {
                    Cam.refreshList();
                    Cam.fetchThumbs();
                }
                final JSONArray list = Cam.listing;
                main.post(() -> {
                    if (!ok) {
                        tvAiStat.setText("相册连接失败");
                        return;
                    }
                    busyMsg = null;
                    tvAiStat.setText("相册已连接：" + list.length() + " 张");
                    showAlbum(list);
                });
            } catch (Exception e) {
                main.post(() -> tvAiStat.setText("相册异常 " + e));
            }
        });
    }

    private void showAlbum(final JSONArray list) {
        final int n = list.length();
        final String[] names = new String[n];
        for (int i = 0; i < n; i++) {
            JSONObject o = list.optJSONObject(i);
            names[i] = o.optString("name") + "   " + (o.optLong("size") / 1024) + " KB";
        }
        ListView lv = new ListView(this);
        lv.setAdapter(new BaseAdapter() {
            public int getCount() {
                return n;
            }

            public Object getItem(int i) {
                return i;
            }

            public long getItemId(int i) {
                return i;
            }

            public View getView(int i, View cv, ViewGroup p) {
                LinearLayout ll = new LinearLayout(MainActivity.this);
                ll.setOrientation(LinearLayout.HORIZONTAL);
                ll.setPadding(dp(8), dp(6), dp(8), dp(6));
                ImageView iv = new ImageView(MainActivity.this);
                iv.setLayoutParams(new LinearLayout.LayoutParams(dp(64), dp(64)));
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                String nm = list.optJSONObject(i).optString("name");
                java.io.File tf = new java.io.File(Cam.thumbsDir, nm);
                if (tf.exists()) {
                    Bitmap bm = BitmapFactory.decodeFile(tf.getAbsolutePath());
                    if (bm != null) iv.setImageBitmap(bm);
                }
                ll.addView(iv);
                TextView tv = new TextView(MainActivity.this);
                tv.setText(names[i]);
                tv.setTextSize(13);
                tv.setTextColor(Color.parseColor("#e6e6e6"));
                tv.setPadding(dp(10), dp(8), 0, 0);
                ll.addView(tv);
                return ll;
            }
        });
        final AlertDialog dlg = new AlertDialog.Builder(this).setTitle("相机相册（点一张下载到手机）").setView(lv)
                .setPositiveButton("刷新列表", (d, i) -> doAlbum())
                .setNegativeButton("回实时取景", (d, i) -> {
                    busyMsg = "回实时取景…（约 30 秒）";
                    ex.execute(() -> {
                        Cam.disconnect();
                        boolean ok = Cam.connectLive(false);
                        main.post(() -> {
                            busyMsg = null;
                            tvAiStat.setText(ok ? "已回实时取景" : "回取景失败 " + Cam.lmsg);
                        });
                    });
                }).show();
        lv.setOnItemClickListener((p, v, i, id) -> {
            dlg.dismiss();
            downloadAlbumItem(list, i);
        });
    }

    private void downloadAlbumItem(final JSONArray list, int i) {
        final String nm = list.optJSONObject(i).optString("name");
        tvAiStat.setText("下载 " + nm + "…");
        ex.execute(() -> {
            JSONObject r = Cam.fetchOne(nm);
            String iq = null;
            if (r.optBoolean("ok")) {
                try {
                    java.io.File f = new java.io.File(Cam.photosDir, nm);
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream fis = new java.io.FileInputStream(f);
                    int rd = 0;
                    while (rd < b.length) {
                        int q = fis.read(b, rd, b.length - rd);
                        if (q <= 0) break;
                        rd += q;
                    }
                    fis.close();
                    iq = FujiExif.readIq(b);
                    if (iq != null) {
                        JSONObject body = new JSONObject();
                        body.put("iq", iq);
                        Ai.configSave(body);
                    }
                } catch (Exception e) {
                }
            }
            final String fiq = iq;
            main.post(() -> {
                tvAiStat.setText(r.optBoolean("ok") ? ("已下载 " + nm + " → " + Cam.photosDir.getAbsolutePath() + (fiq != null ? "\n已自动读画质设置 ✓" : "")) : "下载失败 " + r.optString("msg"));
                if (fiq != null) refreshAdv();
            });
        });
    }

    private void doEnv() {
        try {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 3002);
                tvAiStat.setText("请先允许定位权限，然后再点一次");
                return;
            }
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            Location best = null;
            for (String pv : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(pv);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            if (best == null) {
                tvAiStat.setText("拿不到定位：请打开手机 GPS/定位后再试");
                return;
            }
            final double lat = best.getLatitude(), lon = best.getLongitude();
            busyMsg = "获取环境信息（天气/日出日落）…";
            ex.execute(() -> {
                try {
                    Ai.fetchEnv(lat, lon);
                    main.post(() -> {
                        busyMsg = null;
                        tvAiStat.setText("环境已更新：" + Ai.envStr());
                    });
                } catch (Exception e2) {
                    main.post(() -> {
                        busyMsg = null;
                        tvAiStat.setText("环境获取失败 " + e2);
                    });
                }
            });
        } catch (Exception e) {
            tvAiStat.setText("定位失败 " + e);
        }
    }

    private void doSystemCam() {
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.TITLE, "fuji_phone_shot");
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            camUri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, camUri);
            startActivityForResult(i, 2001);
        } catch (Exception e) {
            tvPhoneStat.setText("打不开系统相机 " + e);
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == 2001) {
            if (res == RESULT_OK && camUri != null) {
                try {
                    InputStream in = getContentResolver().openInputStream(camUri);
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                    in.close();
                    final byte[] jpg = bo.toByteArray();
                    tvPhoneStat.setText("照片 " + jpg.length / 1024 + "KB → 发 AI…");
                    busyMsg = "AI 分析手机照片…（约 10–40 秒）";
                    ex.execute(() -> {
                        JSONObject r = Ai.analyzeUploaded(jpg);
                        main.post(() -> {
                            busyMsg = null;
                            tvPhoneStat.setText(r.optBoolean("ok") ? "AI 完成 ✓" : "AI 失败 " + r.optString("msg"));
                            showPlan(r);
                        });
                    });
                } catch (Exception e) {
                    tvPhoneStat.setText("读照片失败 " + e);
                }
            }
            return;
        }
        super.onActivityResult(req, res, data);
    }

    private void togglePhoneCam() {
        if (phoneBox.getVisibility() == View.VISIBLE) {
            if (ncam != null) {
                ncam.stop();
                ncam = null;
            }
            phoneBox.setVisibility(View.GONE);
            btnPhoneSnap.setVisibility(View.GONE);
            btnPhoneCam.setText("📷 手机取景");
            return;
        }
        phoneBox.setVisibility(View.VISIBLE);
        btnPhoneSnap.setVisibility(View.VISIBLE);
        btnPhoneCam.setText("关闭手机取景");
        preview.setVisibility(View.VISIBLE);
        ncam = new NativeCam(this, preview);
        ncam.listener = new NativeCam.Listener() {
            public void onShot(byte[] jpeg) {
                tvPhoneStat.setText("照片 " + jpeg.length / 1024 + "KB → 发 AI…");
                ex.execute(() -> {
                    JSONObject r = Ai.analyzeUploaded(jpeg);
                    main.post(() -> {
                        tvPhoneStat.setText(r.optBoolean("ok") ? "AI 完成 ✓" : "AI 失败 " + r.optString("msg"));
                        showPlan(r);
                    });
                });
            }

            public void onError(String msg) {
                main.post(() -> tvPhoneStat.setText(msg));
            }
        };
        if (!ncam.start()) tvPhoneStat.setText("打开手机相机失败（检查权限）");
    }

    private void doPhoneShot() {
        if (ncam != null) ncam.takePhoto();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        main.postDelayed(new Runnable() {
            public void run() {
                int w = preview.getWidth(), h = preview.getHeight();
                if (w > 0 && h > 0) {
                    int nh = w * 3 / 4;
                    if (h != nh) {
                        ViewGroup.LayoutParams lp = preview.getLayoutParams();
                        lp.height = nh;
                        preview.setLayoutParams(lp);
                    }
                    if (ncam != null) ncam.configureTransform(w, nh);
                }
            }
        }, 300);
    }

    private void askPerms() {
        if (Build.VERSION.SDK_INT < 23) return;
        List<String> need = new ArrayList<>();
        String[] ps;
        if (Build.VERSION.SDK_INT >= 31) {
            ps = new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.CAMERA};
        } else {
            ps = new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.CAMERA};
        }
        for (String p : ps)
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        if (Build.VERSION.SDK_INT >= 33) {
            String nw = "android.permission.NEARBY_WIFI_DEVICES";
            if (checkSelfPermission(nw) != PackageManager.PERMISSION_GRANTED) need.add(nw);
        }
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1001);
    }
}
