package com.hermes.fujiapp;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiNetworkSpecifier;
import android.net.wifi.WifiNetworkSuggestion;
import android.net.wifi.WifiManager;
import android.os.Build;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Joins the camera hotspot via WifiNetworkSpecifier and exposes socket factory. */
public class Net {
    static ConnectivityManager cm;
    static volatile Network bound;
    static volatile ConnectivityManager.NetworkCallback curCb;
    public static volatile String joinErr = "";

    public static boolean join(Context ctx, long timeoutMs) {
        joinErr = "";
        try {
            cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            WifiNetworkSpecifier.Builder b = new WifiNetworkSpecifier.Builder().setSsid(Cam.SSID);
            b.setWpa2Passphrase(Cam.PSK);   // 相机热点是 WPA2-PSK（扫描结果 [WPA2-PSK-CCMP-128][RSN-PSK-CCMP-128]）
            WifiNetworkSpecifier spec = b.build();
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(spec)
                    .build();
            final CountDownLatch latch = new CountDownLatch(1);
            ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    bound = network;
                    try {
                        cm.bindProcessToNetwork(network);
                    } catch (Exception e) {
                    }
                    latch.countDown();
                }

                @Override
                public void onUnavailable() {
                    joinErr = "onUnavailable";
                    latch.countDown();
                }

                @Override
                public void onLost(Network network) {
                    if (bound == network) bound = null;
                }
            };
            curCb = cb;
            if (Build.VERSION.SDK_INT >= 26) cm.requestNetwork(req, cb, (int) timeoutMs);
            else cm.requestNetwork(req, cb);
            boolean ok = latch.await(timeoutMs + 5000, TimeUnit.MILLISECONDS);
            if (ok && bound != null) return true;
            if (joinErr.isEmpty()) joinErr = ok ? "onUnavailable" : "timeout";
            try {
                cm.unregisterNetworkCallback(cb);
            } catch (Exception e) {
            }
            curCb = null;
            return false;
        } catch (Throwable t) {
            joinErr = String.valueOf(t);
            return false;
        }
    }

    /** 把相机热点作为系统「网络建议」提交：用户允许一次后系统会像已保存网络一样自动连（切 app 不断） */
    public static int suggest(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiNetworkSuggestion sug = new WifiNetworkSuggestion.Builder()
                    .setSsid(Cam.SSID)
                    .setWpa2Passphrase(Cam.PSK)
                    .build();
            java.util.List<WifiNetworkSuggestion> list = new java.util.ArrayList<>();
            list.add(sug);
            int r = wm.addNetworkSuggestions(list);
            return r; // 0 = STATUS_NETWORK_SUGGESTIONS_SUCCESS
        } catch (Throwable t) {
            return -99;
        }
    }

    public static Socket open(String host, int port, int timeoutMs) {
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    /** 临时不用相机网络（给 LLM/天气这些需要外网的请求用） */
    public static void suspend() {
        try {
            if (cm != null) cm.bindProcessToNetwork(null);
        } catch (Exception e) {
        }
    }

    public static void resume() {
        try {
            if (cm != null && bound != null) cm.bindProcessToNetwork(bound);
        } catch (Exception e) {
        }
    }

    public static void release(Context ctx) {
        try {
            if (cm != null) cm.bindProcessToNetwork(null);
        } catch (Exception e) {
        }
        try {
            if (curCb != null && cm != null) cm.unregisterNetworkCallback(curCb);
        } catch (Exception e) {
        }
        curCb = null;
        bound = null;
    }
}
