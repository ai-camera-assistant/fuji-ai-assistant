package com.hermes.fujiapp;

/**
 * 从富士 X-T5 拍的 JPEG 的 EXIF / Fuji MakerNote 里读「画质设置」。
 * (这些项在 WiFi 遥控 PTP 会话里读不到 —— 只有原片 EXIF 才带)
 */
public class FujiExif {

    private static int u16(byte[] d, int o, boolean le) {
        return le ? (d[o] & 0xff) | ((d[o + 1] & 0xff) << 8)
                : ((d[o] & 0xff) << 8) | (d[o + 1] & 0xff);
    }

    private static int u32(byte[] d, int o, boolean le) {
        return le ? (d[o] & 0xff) | ((d[o + 1] & 0xff) << 8) | ((d[o + 2] & 0xff) << 16) | ((d[o + 3] & 0xff) << 24)
                : ((d[o] & 0xff) << 24) | ((d[o + 1] & 0xff) << 16) | ((d[o + 2] & 0xff) << 8) | (d[o + 3] & 0xff);
    }

    /** 返回中文画质设置串；不是富士照片就返回 null */
    public static String readIq(byte[] jpg) {
        try {
            if (jpg == null || jpg.length < 1000) return null;
            // find APP1 Exif
            int i = 2, exOff = -1, exLen = 0;
            while (i + 4 < jpg.length && (jpg[i] & 0xff) == 0xFF) {
                int m = jpg[i + 1] & 0xff;
                if (m == 0xDA || m == 0xD9) break;
                int ln = u16(jpg, i + 2, false);
                if (m == 0xE1 && jpg[i + 4] == 'E' && jpg[i + 5] == 'x' && jpg[i + 6] == 'i' && jpg[i + 7] == 'f') {
                    exOff = i + 10;
                    exLen = ln - 8;
                    break;
                }
                i += 2 + ln;
            }
            if (exOff < 0) return null;
            boolean le = jpg[exOff] == 'I' && jpg[exOff + 1] == 'I';
            int tiff = exOff;
            int ifd0 = tiff + u32(jpg, tiff + 4, le);
            int exIfd = -1, mnOff = -1, mnLen = 0;
            int n = u16(jpg, ifd0, le);
            for (int k = 0; k < n; k++) {
                int e = ifd0 + 2 + k * 12;
                int tag = u16(jpg, e, le);
                if (tag == 0x8769) exIfd = tiff + u32(jpg, e + 8, le);
            }
            if (exIfd < 0) return null;
            n = u16(jpg, exIfd, le);
            for (int k = 0; k < n; k++) {
                int e = exIfd + 2 + k * 12;
                int tag = u16(jpg, e, le);
                if (tag == 0x927C) {
                    int cnt = u32(jpg, e + 4, le);
                    mnOff = tiff + u32(jpg, e + 8, le);
                    mnLen = cnt;
                }
            }
            if (mnOff < 0 || mnLen <= 0) return null;
            if (!(jpg[mnOff] == 'F' && jpg[mnOff + 1] == 'U' && jpg[mnOff + 2] == 'J')) return null;

            int fIfd = mnOff + u32(jpg, mnOff + 8, true);
            int fn = u16(jpg, fIfd, true);
            java.util.HashMap<Integer, Integer> t = new java.util.HashMap<>();
            int isData = -1;
            int[] wbFine = null;
            for (int k = 0; k < fn; k++) {
                int e = fIfd + 2 + k * 12;
                int tag = u16(jpg, e, true);
                if (tag == 0x1422) {
                    // count=3 的 int16 数组：值在偏移处
                    int off = u32(jpg, e + 8, true);
                    isData = (u16(jpg, mnOff + off, true) << 16) | u16(jpg, mnOff + off + 2, true);
                    continue;
                }
                if (tag == 0x100a) {
                    // 白平衡偏移：2 个 int32（Red、Blue），值在偏移处
                    int off = u32(jpg, e + 8, true);
                    wbFine = new int[]{u32(jpg, mnOff + off, true), u32(jpg, mnOff + off + 4, true)};
                    continue;
                }
                // 其它目标标签都是内联 int32/int16（值直接放在 4 字节里）
                t.put(tag, u32(jpg, e + 8, true));
            }

            StringBuilder sb = new StringBuilder();
            Integer v;

            v = t.get(0x1401);
            if (v != null) sb.append("胶片模拟:").append(film(v)).append(" ");
            v = t.get(0x1047);
            if (v != null) {
                int size = t.containsKey(0x104c) ? t.get(0x104c) : 0;
                sb.append("颗粒效果:").append(grain(v)).append("(").append(grainSize(size)).append(") ");
            }
            v = t.get(0x1048);
            if (v != null) sb.append("色彩效果:").append(weakStrong(v)).append(" ");
            v = t.get(0x104e);
            if (v != null) sb.append("色彩FX蓝:").append(weakStrong(v)).append(" ");
            v = t.get(0x1041);
            if (v != null) sb.append("高光:").append(tone(v)).append(" ");
            v = t.get(0x1040);
            if (v != null) sb.append("阴影:").append(tone(v)).append(" ");
            v = t.get(0x1003);
            if (v != null) sb.append("色彩:").append(signed(v / 128)).append(" ");
            v = t.get(0x100e);
            if (v != null) sb.append("高ISO降噪:").append(nr(v)).append(" ");
            v = t.get(0x100f);
            if (v != null) sb.append("清晰度:").append(signed(v / 1000)).append(" ");
            v = t.get(0x1400);
            if (v != null) {
                String dr = v == 3 ? "DR Wide" : "DR Standard";
                Integer s = t.get(0x1402);
                if (s != null) {
                    if (s == 0) dr += " Auto";
                    else if (s == 0x100) dr += " 100%";
                    else if (s == 0x200) dr += " 230%";
                    else if (s == 0x201) dr += " 400%";
                }
                sb.append("动态范围:").append(dr).append(" ");
            }
            v = t.get(0x1045);
            if (v != null) sb.append("镜头优化器:").append(v != 0 ? "开" : "关").append(" ");
            v = t.get(0x1050);
            if (v != null) sb.append("快门类型:").append(shutterType(v)).append(" ");
            v = isData >= 0 ? isData : null;
            if (v != null) {
                // 低16位=类型，高16位=状态（已在此前打包：high=type, low=state）
                int typ = (v >>> 16) & 0xffff, st = v & 0xffff;
                sb.append("防抖:").append(st == 0 ? "关" : "开");
                if (st == 1) sb.append("(连续)");
                else if (st == 2) sb.append("(仅拍摄)");
                sb.append(" ");
            }
            v = t.get(0x1002);
            if (v != null) sb.append("白平衡:").append(wb(v)).append(" ");
            if (wbFine != null) sb.append("白平衡偏移:R").append(signed(wbFine[0] / 20)).append(" B").append(signed(wbFine[1] / 20)).append(" ");
            v = t.get(0x1443);
            if (v != null) {
                if (v == 0) {
                    Integer a = t.get(0x1444);
                    sb.append("D范围优先级:自动").append(a == null ? "" : "(" + drp(a) + ")");
                } else {
                    Integer a = t.get(0x1445);
                    sb.append("D范围优先级:固定").append(a == null ? "" : "(" + drp(a) + ")");
                }
                sb.append(" ");
            }

            String out = sb.toString().trim();
            return out.isEmpty() ? null : out;
        } catch (Exception e) {
            return null;
        }
    }

    private static String drp(int v) {
        switch (v) {
            case 1: return "弱";
            case 2: return "强";
            case 3: return "加强";
            default: return String.valueOf(v);
        }
    }

    private static String signed(int v) {
        return v > 0 ? "+" + v : String.valueOf(v);
    }

    private static String tone(int v) {
        return signed(-v / 16);
    }

    private static String weakStrong(int v) {
        if (v == 0) return "关";
        if (v <= 32) return "弱";
        return "强";
    }

    private static String grain(int v) {
        switch (v) {
            case 0: return "关";
            case 16: return "弱/小";
            case 32: return "弱";
            case 48: return "强/小";
            case 64: return "强";
            default: return String.valueOf(v);
        }
    }

    private static String grainSize(int v) {
        if (v == 0) return "关";
        return v <= 16 ? "小" : "大";
    }

    private static String nr(int v) {
        switch (v) {
            case 0x000: return "0";
            case 0x100: return "+2";
            case 0x180: return "+1";
            case 0x1c0: return "+3";
            case 0x1e0: return "+4";
            case 0x200: return "-2";
            case 0x280: return "-1";
            case 0x2c0: return "-3";
            case 0x2e0: return "-4";
            default: return "0";
        }
    }

    private static String shutterType(int v) {
        switch (v) {
            case 0: return "机械";
            case 1: return "电子";
            case 2: return "电子(长曝光)";
            case 3: return "电子前帘";
            default: return String.valueOf(v);
        }
    }

    private static String wb(int v) {
        switch (v) {
            case 0x0: return "自动";
            case 0x1: return "自动(白色优先)";
            case 0x2: return "自动(氛围优先)";
            case 0x100: return "日光";
            case 0x200: return "阴天";
            case 0x300: return "日光荧光灯";
            case 0x301: return "暖白荧光灯";
            case 0x302: return "白荧光灯";
            case 0x303: return "暖白荧光灯2";
            case 0x400: return "白炽灯";
            case 0x500: return "闪光灯";
            case 0x600: return "水下";
            case 0xf00: return "自定义";
            case 0xff0: return "色温";
            default: return String.valueOf(v);
        }
    }

    private static String film(int v) {
        switch (v) {
            case 0x000: return "Provia";
            case 0x120: return "Astia";
            case 0x200: return "Velvia";
            case 0x400: return "Velvia";
            case 0x500: return "Pro Neg Std";
            case 0x501: return "Pro Neg Hi";
            case 0x600: return "Classic Chrome";
            case 0x700: return "Eterna";
            case 0x800: return "Classic Negative";
            case 0x900: return "Bleach Bypass";
            case 0xa00: return "Nostalgic Neg";
            case 0xb00: return "Reala ACE";
            default: return "0x" + Integer.toHexString(v);
        }
    }
}
