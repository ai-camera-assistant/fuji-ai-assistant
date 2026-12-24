package com.hermes.fujiapp;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 用 Android Keystore 里的 AES-256-GCM 密钥加密敏感值（API Key、热点密码）。
 * 密文格式：enc1:<base64(ivLen|iv|ct)>；读取到旧明文时原样返回（兼容旧数据）。
 */
public class Sec {
    private static final String KS = "AndroidKeyStore";
    private static final String ALIAS = "fuji_sec_key";
    private static SecretKey key;

    private static synchronized SecretKey key() throws Exception {
        if (key != null) return key;
        KeyStore ks = KeyStore.getInstance(KS);
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            key = (SecretKey) ks.getKey(ALIAS, null);
            if (key != null) return key;
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS);
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        key = kg.generateKey();
        return key;
    }

    public static synchronized String enc(String plain) {
        if (plain == null) return "";
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
            byte[] out = new byte[1 + iv.length + ct.length];
            out[0] = (byte) iv.length;
            System.arraycopy(iv, 0, out, 1, iv.length);
            System.arraycopy(ct, 0, out, 1 + iv.length, ct.length);
            return "enc1:" + Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    public static synchronized String dec(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        if (!stored.startsWith("enc1:")) return stored; // 旧的明文
        try {
            byte[] all = Base64.decode(stored.substring(5), Base64.NO_WRAP);
            int ivLen = all[0] & 0xff;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 1, ivLen));
            return new String(c.doFinal(all, 1 + ivLen, all.length - 1 - ivLen), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
