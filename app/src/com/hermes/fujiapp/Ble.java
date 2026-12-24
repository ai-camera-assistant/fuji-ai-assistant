package com.hermes.fujiapp;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** BLE trigger for the X-T5 (same GATT sequence as the PC script) + LE bonding support. */
public class Ble {
    static final UUID SEC = UUID.fromString("f557d96b-8284-4667-8793-b971c1deca2a");
    static final UUID IDEN = UUID.fromString("85b9163e-62d1-49ff-a6f5-054b4630d4a1");
    static final UUID SHUT = UUID.fromString("7fcf49c6-4ff0-4777-a03d-1a79166af7a8");
    static final UUID TRIG = UUID.fromString("600655e6-3637-42f1-8fb2-44efc5c63b13");
    static final UUID IND1 = UUID.fromString("a68e3f66-0fcc-4395-8d4c-aa980b5877fa");
    static final UUID IND2 = UUID.fromString("bd17ba04-b76b-4892-a545-b73ba1f74dae");
    static final UUID NOT9 = UUID.fromString("82a9f452-c5ce-4ef5-8203-3fc9a47f8171");
    static final UUID SSIDC = UUID.fromString("bf6dc9cf-3606-4ec9-a4c8-d77576e93ea4");
    static final UUID PASSW = UUID.fromString("e809256a-915c-4967-92e8-53b7d4cad213");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public static volatile String lastErr = "";
    public static volatile String wifiSsid = null;
    public static volatile String wifiPass = null;

    public static boolean trigger(Context ctx, String mode) {
        lastErr = "";
        wifiSsid = null;
        wifiPass = null;
        try {
            return doTrigger(ctx, mode);
        } catch (Throwable t) {
            lastErr = "异常 " + t;
            return false;
        }
    }

    static boolean doTrigger(Context ctx, String mode) throws Exception {
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm == null) {
            lastErr = "无蓝牙服务";
            return false;
        }
        BluetoothAdapter ad = bm.getAdapter();
        if (ad == null) {
            lastErr = "无蓝牙适配器";
            return false;
        }
        if (!ad.isEnabled()) {
            lastErr = "蓝牙未开启";
            return false;
        }
        BluetoothLeScanner sc = ad.getBluetoothLeScanner();
        if (sc == null) {
            lastErr = "无 BLE 扫描器";
            return false;
        }

        final AtomicReference<BluetoothDevice> found = new AtomicReference<>();
        ScanCallback cb = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                if (found.get() != null) return;
                BluetoothDevice d = result.getDevice();
                String nm = null;
                try {
                    if (result.getScanRecord() != null) nm = result.getScanRecord().getDeviceName();
                } catch (Exception e) {
                }
                if (nm == null) {
                    try {
                        nm = d.getName();
                    } catch (Exception e) {
                    }
                }
                if (nm != null && nm.toUpperCase().contains("X-T5")) found.set(d);
            }

            @Override
            public void onBatchScanResults(List<ScanResult> results) {
                for (ScanResult r : results) onScanResult(0, r);
            }

            @Override
            public void onScanFailed(int errorCode) {
                lastErr = "扫描失败 code=" + errorCode;
            }
        };
        ScanSettings ss = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        sc.startScan(null, ss, cb);
        long end = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < end && found.get() == null && lastErr.isEmpty()) Thread.sleep(100);
        try {
            sc.stopScan(cb);
        } catch (Exception e) {
        }
        BluetoothDevice dev = found.get();
        if (dev == null) {
            if (lastErr.isEmpty()) lastErr = "扫描不到 X-T5（请确认相机在拍摄界面）";
            return false;
        }

        G g = connectGatt(ctx, dev);
        if (g == null) return false;

        // ---- LE bonding (X-T5 fw 4.3x 的安全配置) ----
        if (dev.getBondState() != BluetoothDevice.BOND_BONDED) {
            if (dev.getBondState() == BluetoothDevice.BOND_NONE) {
                try {
                    dev.createBond();
                } catch (Exception e) {
                }
            }
            lastErr = "等待蓝牙配对确认（相机需进入 菜单›蓝牙设置›配对注册，确认 6 位码）";
            long bend = System.currentTimeMillis() + 90000;
            while (System.currentTimeMillis() < bend) {
                if (dev.getBondState() == BluetoothDevice.BOND_BONDED) break;
                Thread.sleep(500);
            }
            if (dev.getBondState() != BluetoothDevice.BOND_BONDED) {
                lastErr = "配对未完成：相机要在『配对注册』界面，并在两边都点确认";
                g.close();
                return false;
            }
            lastErr = "";
            Thread.sleep(1200);
            if (!g.connected) {
                g.close();
                g = connectGatt(ctx, dev);
                if (g == null) return false;
            }
        }

        byte[] sec = readSec(g);
        if (sec == null && dev.getBondState() == BluetoothDevice.BOND_BONDED) {
            // 配对刚完成时相机可能断过链路，重连一次再试
            g.close();
            Thread.sleep(500);
            g = connectGatt(ctx, dev);
            if (g != null) sec = readSec(g);
        }
        if (g == null) return false;

        boolean secFixed = false;
        if (sec == null || sec.length < 4) {
            // 读不了就退而用固定值写（dump 里 SEC 一直是 0eaf0200，第三字节改 0x20）
            secFixed = true;
            sec = new byte[]{0x0e, (byte) 0xaf, 0x02, 0x20};
        } else {
            sec[3] = 0x20;
        }
        if (!g.write(SEC, sec)) {
            lastErr = "写 SEC 失败 status=" + g.lastWriteStatus + (secFixed ? " (固定值)" : "");
            g.close();
            return false;
        }
        if (!g.write(IDEN, Cam.IDEN_NAME.getBytes("UTF-8"))) {
            lastErr = "写 IDEN 失败 status=" + g.lastWriteStatus;
            g.close();
            return false;
        }
        for (UUID u : new UUID[]{IND1, IND2, NOT9, SSIDC}) {
            if (!g.enableNotify(u)) {
                lastErr = "开通知失败 " + u.toString().substring(0, 8) + " st=" + g.lastWriteStatus;
                g.close();
                return false;
            }
            Thread.sleep(50);
        }
        if (!g.write(SHUT, new byte[]{0x01, 0x00})) {
            lastErr = "写 SHUT1 失败 st=" + g.lastWriteStatus;
            g.close();
            return false;
        }
        if (!g.write(SHUT, new byte[]{0x00, 0x00})) {
            lastErr = "写 SHUT2 失败 st=" + g.lastWriteStatus;
            g.close();
            return false;
        }
        Thread.sleep(1000);
        byte[] tv = "gallery".equals(mode) ? new byte[]{0x03, 0x00} : new byte[]{0x04, 0x00};
        if (!g.write(TRIG, tv)) {
            lastErr = "写 TRIG 失败 st=" + g.lastWriteStatus;
            g.close();
            return false;
        }

        long tend = System.currentTimeMillis() + 30000;
        boolean ok = false;
        int k = 0;
        while (System.currentTimeMillis() < tend) {
            if (g.indReady) {
                ok = true;
                break;
            }
            Thread.sleep(200);
            if ((++k % 8) == 0) {
                byte[] v = g.read(IND1);
                if (v != null && v.length > 0 && v[0] == 1) {
                    ok = true;
                    break;
                }
            }
        }
        if (!ok) lastErr = "等 READY 超时（30s 没收到 IND1 通知）";
        if (ok) {
            Thread.sleep(800);
            try {
                if (wifiSsid == null) {
                    byte[] sv = g.read(SSIDC);
                    if (sv != null && sv.length > 0) wifiSsid = new String(sv, "UTF-8").trim();
                }
                if (wifiPass == null) {
                    byte[] pv = g.read(PASSW);
                    if (pv != null && pv.length > 0) wifiPass = new String(pv, "UTF-8").trim();
                }
            } catch (Exception e) {
            }
        }
        g.close();
        return ok;
    }

    static byte[] readSec(G g) throws InterruptedException {
        byte[] sec = null;
        long[] waits = new long[]{0, 400, 800, 1500};
        for (int i = 0; i < waits.length && sec == null; i++) {
            if (waits[i] > 0) Thread.sleep(waits[i]);
            sec = g.read(SEC);
            if (sec == null) {
                BluetoothGattCharacteristic scc = g.find(SEC);
                lastErr = "读 SEC 失败 status=" + g.lastReadStatus + " found=" + (scc != null)
                        + " props=" + (scc == null ? "?" : String.format("0x%02x", scc.getProperties()));
            } else {
                lastErr = "";
            }
        }
        return sec;
    }

    static G connectGatt(Context ctx, BluetoothDevice dev) throws Exception {
        G g = new G();
        g.gatt = dev.connectGatt(ctx, false, g.cb, BluetoothDevice.TRANSPORT_LE);
        if (g.gatt == null) {
            lastErr = "connectGatt 返回 null";
            return null;
        }
        if (!g.conn.await(10, TimeUnit.SECONDS)) {
            lastErr = "GATT 连接超时";
            g.close();
            return null;
        }
        if (!g.connected) {
            lastErr = "GATT 连接失败 status=" + g.connStatus;
            g.close();
            return null;
        }
        boolean discOk = g.disc.await(10, TimeUnit.SECONDS) && g.discStatus == 0 && !g.gatt.getServices().isEmpty();
        if (!discOk) {
            g.disc = new CountDownLatch(1);
            g.discStatus = -1;
            try {
                g.gatt.discoverServices();
            } catch (Exception e) {
            }
            discOk = g.disc.await(10, TimeUnit.SECONDS) && g.discStatus == 0 && !g.gatt.getServices().isEmpty();
        }
        if (!discOk) {
            lastErr = "服务发现失败 status=" + g.discStatus + " svc=" + g.gatt.getServices().size();
            g.close();
            return null;
        }
        Thread.sleep(300);
        return g;
    }

    static class G {
        BluetoothGatt gatt;
        final CountDownLatch conn = new CountDownLatch(1);
        volatile CountDownLatch disc = new CountDownLatch(1);
        volatile int discStatus = -1;
        volatile boolean connected = false;
        volatile int connStatus = -1;
        volatile boolean indReady = false;
        volatile int lastWriteStatus = -1;
        volatile int lastReadStatus = -1;
        volatile CountDownLatch wl = null;
        volatile CountDownLatch rl = null;
        volatile CountDownLatch dl = null;
        volatile byte[] readVal;

        final BluetoothGattCallback cb = new BluetoothGattCallback() {
            @Override
            public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                connStatus = status;
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connected = true;
                    final BluetoothGatt gg = g;
                    new Thread(new Runnable() {
                        public void run() {
                            try {
                                Thread.sleep(200);
                            } catch (InterruptedException e) {
                            }
                            try {
                                gg.discoverServices();
                            } catch (Exception e) {
                            }
                        }
                    }).start();
                } else {
                    connected = false;
                }
                conn.countDown();
            }

            @Override
            public void onServicesDiscovered(BluetoothGatt g, int status) {
                discStatus = status;
                disc.countDown();
            }

            @Override
            public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
                lastWriteStatus = status;
                CountDownLatch l = wl;
                if (l != null) l.countDown();
            }

            @Override
            public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
                lastWriteStatus = status;
                CountDownLatch l = dl;
                if (l != null) l.countDown();
            }

            @Override
            public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
                lastReadStatus = status;
                readVal = c.getValue();
                CountDownLatch l = rl;
                if (l != null) l.countDown();
            }

            @Override
            public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value, int status) {
                lastReadStatus = status;
                readVal = value;
                CountDownLatch l = rl;
                if (l != null) l.countDown();
            }

            @Override
            public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
                if (value != null && value.length > 0) {
                    if (c.getUuid().equals(IND1) && value[0] == 1) indReady = true;
                    try {
                        if (c.getUuid().equals(SSIDC)) wifiSsid = new String(value, "UTF-8").trim();
                        else if (c.getUuid().equals(PASSW)) wifiPass = new String(value, "UTF-8").trim();
                    } catch (Exception e) {
                    }
                }
            }

            @Override
            public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
                onCharacteristicChanged(g, c, c.getValue());
            }
        };

        BluetoothGattCharacteristic find(UUID u) {
            if (gatt == null) return null;
            for (BluetoothGattService s : gatt.getServices()) {
                BluetoothGattCharacteristic c = s.getCharacteristic(u);
                if (c != null) return c;
            }
            return null;
        }

        boolean write(UUID u, byte[] v) throws InterruptedException {
            BluetoothGattCharacteristic c = find(u);
            if (c == null) {
                lastWriteStatus = -100;
                return false;
            }
            wl = new CountDownLatch(1);
            lastWriteStatus = -1;
            boolean st;
            if (Build.VERSION.SDK_INT >= 33) {
                st = gatt.writeCharacteristic(c, v, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                        == android.bluetooth.BluetoothStatusCodes.SUCCESS;
                if (!st) lastWriteStatus = -2;
            } else {
                c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                c.setValue(v);
                st = gatt.writeCharacteristic(c);
                if (!st) lastWriteStatus = -2;
            }
            if (!st) return false;
            boolean done = wl.await(5, TimeUnit.SECONDS);
            return done && lastWriteStatus == 0;
        }

        byte[] read(UUID u) throws InterruptedException {
            BluetoothGattCharacteristic c = find(u);
            if (c == null) {
                lastReadStatus = -100;
                return null;
            }
            rl = new CountDownLatch(1);
            readVal = null;
            lastReadStatus = -1;
            if (!gatt.readCharacteristic(c)) {
                lastReadStatus = -2;
                return null;
            }
            if (!rl.await(3, TimeUnit.SECONDS)) return null;
            return readVal;
        }

        boolean enableNotify(UUID u) throws InterruptedException {
            BluetoothGattCharacteristic c = find(u);
            if (c == null) return false;
            try {
                gatt.setCharacteristicNotification(c, true);
            } catch (Exception e) {
            }
            BluetoothGattDescriptor d = c.getDescriptor(CCCD);
            if (d == null) return true;
            dl = new CountDownLatch(1);
            lastWriteStatus = -1;
            boolean st;
            if (Build.VERSION.SDK_INT >= 33) {
                st = gatt.writeDescriptor(d, new byte[]{0x01, 0x00}) == android.bluetooth.BluetoothStatusCodes.SUCCESS;
                if (!st) lastWriteStatus = -2;
            } else {
                d.setValue(new byte[]{0x01, 0x00});
                st = gatt.writeDescriptor(d);
                if (!st) lastWriteStatus = -2;
            }
            if (!st) return false;
            boolean done = dl.await(3, TimeUnit.SECONDS);
            return done && lastWriteStatus == 0;
        }

        void close() {
            try {
                if (gatt != null) gatt.disconnect();
            } catch (Exception e) {
            }
            try {
                if (gatt != null) gatt.close();
            } catch (Exception e) {
            }
        }
    }
}
