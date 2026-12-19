package com.autoreceieve.wxreply;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * 配置的跨进程通道（设置页进程 & 注入到微信的模块代码共用）。
 *
 * 微信 8.0.80 读取配置原来只走本应用的 SettingsProvider；HyperOS 的后台启动拦截
 * （WakePathChecker / MIUILOG-AutoStart）会在本应用被划掉后拒绝微信启动该 Provider，
 * 导致微信退回内置默认文案。
 *
 * 这里增加两条“不依赖本应用进程存活”的通道，微信模块直接读取磁盘/系统数据：
 *  1) 共享图片：设置页写入 MediaStore 的一张极小 PNG（JSON 放在 iTXt 块），
 *     微信用已授予的相册读取权限直接读 MediaStore，设置页无需任何权限；
 *  2) 系统设置：Settings.System 自定义键（设置页需被授予“修改系统设置”，微信读取无需权限）；
 *  3) 微信进程内本地缓存：模块每次成功读取后落在微信 files 目录，作为最后兜底。
 * 多通道以 JSON 里的 ts（保存时间）取最新。
 */
public final class ConfigChannel {

    private static final byte[] PNG_SIG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

    /** 最近一次读取的诊断信息（仅用于日志排查） */
    public static volatile String errSystem = "not-tried";
    public static volatile String errMedia = "not-tried";
    public static volatile String errCache = "not-tried";

    private ConfigChannel() {
    }

    // ------------------------------------------------------------------ JSON

    public static Config.ConfigSnapshot defaults() {
        Config.ConfigSnapshot c = new Config.ConfigSnapshot();
        c.enabled = Config.DEF_ENABLED;
        c.delaySec = Config.DEF_DELAY_SEC;
        c.defaultReply = Config.DEF_REPLY;
        c.customEnabled = Config.DEF_CUSTOM_ENABLED;
        c.groupEnabled = Config.DEF_GROUP_ENABLED;
        c.voiceMissed = "";
        c.videoMissed = "";
        c.voiceRejected = "";
        c.videoRejected = "";
        c.ts = 0L;
        return c;
    }

    /** 解析失败返回 null */
    public static Config.ConfigSnapshot fromJson(String json) {
        if (json == null) return null;
        try {
            JSONObject o = new JSONObject(json);
            Config.ConfigSnapshot c = defaults();
            c.enabled = o.optBoolean("enabled", Config.DEF_ENABLED);
            c.delaySec = o.optInt("delay", Config.DEF_DELAY_SEC);
            c.defaultReply = o.optString("defaultReply", Config.DEF_REPLY);
            c.customEnabled = o.optBoolean("customEnabled", Config.DEF_CUSTOM_ENABLED);
            c.voiceMissed = o.optString("voiceMissed", "");
            c.videoMissed = o.optString("videoMissed", "");
            c.voiceRejected = o.optString("voiceRejected", "");
            c.videoRejected = o.optString("videoRejected", "");
            c.groupEnabled = o.optBoolean("groupEnabled", Config.DEF_GROUP_ENABLED);
            c.ts = o.optLong("ts", 0L);
            return c;
        } catch (Throwable t) {
            return null;
        }
    }

    public static String toJson(Config.ConfigSnapshot c) {
        JSONObject o = new JSONObject();
        try {
            o.put("enabled", c.enabled);
            o.put("delay", c.delaySec);
            o.put("defaultReply", c.defaultReply);
            o.put("customEnabled", c.customEnabled);
            o.put("voiceMissed", c.voiceMissed == null ? "" : c.voiceMissed);
            o.put("videoMissed", c.videoMissed == null ? "" : c.videoMissed);
            o.put("voiceRejected", c.voiceRejected == null ? "" : c.voiceRejected);
            o.put("videoRejected", c.videoRejected == null ? "" : c.videoRejected);
            o.put("groupEnabled", c.groupEnabled);
            o.put("ts", c.ts);
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    // ------------------------------------------------------------------ 共享图片通道（MediaStore）

    /** 把 JSON 写进 MediaStore 里一张 1x1 的 PNG（iTXt 块）。设置页调用，无需任何权限。 */
    public static boolean writeMediaStore(Context ctx, String json) {
        if (ctx == null || json == null) return false;
        Uri inserted = null;
        try {
            byte[] png = encodePng(json);
            ContentResolver cr = ctx.getContentResolver();
            Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            Uri target = findOwnImage(cr, collection);
            boolean isNew = false;
            if (target == null) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, Config.MEDIA_NAME);
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                v.put(MediaStore.Images.Media.RELATIVE_PATH, Config.MEDIA_DIR);
                v.put(MediaStore.Images.Media.IS_PENDING, 1);
                target = cr.insert(collection, v);
                if (target == null) return false;
                inserted = target;
                isNew = true;
            }
            OutputStream os = cr.openOutputStream(target, "wt");
            if (os == null) {
                if (isNew) tryDelete(cr, target);
                return false;
            }
            try {
                os.write(png);
                os.flush();
            } finally {
                try {
                    os.close();
                } catch (Throwable ignored) {
                }
            }
            if (isNew) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                cr.update(target, done, null, null);
            }
            return true;
        } catch (Throwable t) {
            if (inserted != null) tryDelete(ctx.getContentResolver(), inserted);
            return false;
        }
    }

    private static Uri findOwnImage(ContentResolver cr, Uri collection) {
        Cursor c = null;
        try {
            c = cr.query(collection,
                    new String[]{MediaStore.Images.Media._ID},
                    MediaStore.Images.Media.DISPLAY_NAME + "=?",
                    new String[]{Config.MEDIA_NAME},
                    MediaStore.Images.Media.DATE_MODIFIED + " DESC");
            if (c != null && c.moveToFirst()) {
                return ContentUris.withAppendedId(collection, c.getLong(0));
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void tryDelete(ContentResolver cr, Uri uri) {
        try {
            cr.delete(uri, null, null);
        } catch (Throwable ignored) {
        }
    }

    /** 微信进程内调用：用已授予的相册权限从 MediaStore 找到配置图片并解出 JSON。 */
    public static String readMediaStore(Context ctx) {
        errMedia = "start";
        if (ctx == null) {
            errMedia = "ctx=null";
            return null;
        }
        Cursor c = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            c = cr.query(collection,
                    new String[]{MediaStore.Images.Media._ID},
                    MediaStore.Images.Media.DISPLAY_NAME + "=?",
                    new String[]{Config.MEDIA_NAME},
                    MediaStore.Images.Media.DATE_MODIFIED + " DESC");
            if (c == null) {
                errMedia = "query-null";
                return null;
            }
            int rows = c.getCount();
            if (rows <= 0) {
                errMedia = "rows=0";
                return null;
            }
            while (c.moveToNext()) {
                Uri uri = ContentUris.withAppendedId(collection, c.getLong(0));
                InputStream in = null;
                try {
                    in = cr.openInputStream(uri);
                    if (in == null) {
                        errMedia = "open-null";
                        continue;
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > 512 * 1024) break;
                        bos.write(buf, 0, n);
                    }
                    byte[] bytes = bos.toByteArray();
                    String json = decodePng(bytes);
                    if (json != null) {
                        errMedia = "ok rows=" + rows + " bytes=" + bytes.length;
                        return json;
                    }
                    errMedia = "decode-null bytes=" + bytes.length;
                } catch (Throwable t) {
                    errMedia = "row-err:" + t;
                } finally {
                    if (in != null) try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            errMedia = "err:" + t;
        } finally {
            if (c != null) try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- PNG 编码/解码

    /** 生成一张合法 1x1 灰度 PNG，把 JSON（UTF-8）放在关键字为 wxreply 的 iTXt 块中 */
    static byte[] encodePng(String json) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(PNG_SIG);
        // IHDR: 1x1, 8bit 灰度
        byte[] ihdr = {0, 0, 0, 1, 0, 0, 0, 1, 8, 0, 0, 0, 0};
        writeChunk(out, "IHDR", ihdr);
        // iTXt: keyword \0 compFlag=0 compMethod=0 lang \0 trans \0 text(UTF-8)
        ByteArrayOutputStream txt = new ByteArrayOutputStream();
        txt.write(Config.PNG_KEYWORD.getBytes(StandardCharsets.ISO_8859_1));
        txt.write(0);
        txt.write(0);
        txt.write(0);
        txt.write(0);
        txt.write(0);
        txt.write(json.getBytes(StandardCharsets.UTF_8));
        writeChunk(out, "iTXt", txt.toByteArray());
        // IDAT: 1 像素行（过滤字节 0 + 灰度 0），zlib 压缩
        Deflater def = new Deflater();
        byte[] raw = {0, 0};
        def.setInput(raw);
        def.finish();
        byte[] comp = new byte[64];
        int clen = def.deflate(comp);
        def.end();
        byte[] idat = new byte[clen];
        System.arraycopy(comp, 0, idat, 0, clen);
        writeChunk(out, "IDAT", idat);
        writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) throws Exception {
        byte[] tb = type.getBytes(StandardCharsets.ISO_8859_1);
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeInt(data.length);
        dos.write(tb);
        dos.write(data);
        CRC32 crc = new CRC32();
        crc.update(tb);
        crc.update(data);
        dos.writeInt((int) crc.getValue());
    }

    /** 从 PNG 的 iTXt（兼容 tEXt）块中取出 wxreply 的 JSON；不是这种 PNG 返回 null */
    static String decodePng(byte[] data) {
        if (data == null || data.length < 16) return null;
        for (int i = 0; i < PNG_SIG.length; i++) {
            if (data[i] != PNG_SIG[i]) return null;
        }
        int off = 8;
        while (off + 8 <= data.length) {
            int len = readInt(data, off);
            if (len < 0 || off + 12 + len > data.length) return null;
            String type = new String(data, off + 4, 4, StandardCharsets.ISO_8859_1);
            int ds = off + 8;
            try {
                if ("iTXt".equals(type)) {
                    int p = ds;
                    int end = ds + len;
                    // keyword
                    int kwEnd = p;
                    while (kwEnd < end && data[kwEnd] != 0) kwEnd++;
                    if (kwEnd >= end) return null;
                    String kw = new String(data, p, kwEnd - p, StandardCharsets.ISO_8859_1);
                    if (Config.PNG_KEYWORD.equals(kw) && kwEnd + 2 <= end) {
                        int compFlag = data[kwEnd + 1];
                        int q = kwEnd + 3; // skip compFlag & compMethod
                        // langTag
                        while (q < end && data[q] != 0) q++;
                        if (q >= end) return null;
                        q++;
                        // translatedKeyword
                        while (q < end && data[q] != 0) q++;
                        if (q >= end) return null;
                        q++;
                        if (compFlag == 0 && q <= end) {
                            return new String(data, q, end - q, StandardCharsets.UTF_8);
                        }
                    }
                } else if ("tEXt".equals(type)) {
                    int end = ds + len;
                    int kwEnd = ds;
                    while (kwEnd < end && data[kwEnd] != 0) kwEnd++;
                    if (kwEnd >= end) return null;
                    String kw = new String(data, ds, kwEnd - ds, StandardCharsets.ISO_8859_1);
                    if (Config.PNG_KEYWORD.equals(kw)) {
                        return new String(data, kwEnd + 1, end - (kwEnd + 1), StandardCharsets.UTF_8);
                    }
                }
            } catch (Throwable ignored) {
            }
            if ("IEND".equals(type)) break;
            off += 12 + len;
        }
        return null;
    }

    private static int readInt(byte[] d, int off) {
        return ((d[off] & 0xFF) << 24) | ((d[off + 1] & 0xFF) << 16)
                | ((d[off + 2] & 0xFF) << 8) | (d[off + 3] & 0xFF);
    }

    // ------------------------------------------------------------------ 系统设置通道

    /** 设置页调用：写入 Settings.System（需“修改系统设置”权限，未授权则返回 false） */
    public static boolean writeSystem(Context ctx, String json) {
        if (ctx == null || json == null) return false;
        try {
            if (!Settings.System.canWrite(ctx)) return false;
            return Settings.System.putString(ctx.getContentResolver(), Config.SYS_KEY, json);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 微信进程内调用：读取自定义 Settings.System 键，无需权限 */
    public static String readSystem(Context ctx) {
        errSystem = "start";
        if (ctx == null) {
            errSystem = "ctx=null";
            return null;
        }
        try {
            String v = Settings.System.getString(ctx.getContentResolver(), Config.SYS_KEY);
            errSystem = v == null ? "null" : ("ok len=" + v.length());
            return v;
        } catch (Throwable t) {
            errSystem = "err:" + t;
            return null;
        }
    }

    // ------------------------------------------------------------------ 微信进程内本地缓存

    public static String readCache(Context ctx) {
        errCache = "start";
        if (ctx == null) {
            errCache = "ctx=null";
            return null;
        }
        File f = cacheFile(ctx);
        if (f == null) {
            errCache = "file-null";
            return null;
        }
        if (!f.isFile() || f.length() <= 0 || f.length() > 128 * 1024) {
            errCache = "missing:" + f.getAbsolutePath();
            return null;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            errCache = "ok len=" + bos.size();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            errCache = "err:" + t;
            return null;
        } finally {
            if (in != null) try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    public static void writeCache(Context ctx, String json) {
        if (ctx == null || json == null) return;
        File f = cacheFile(ctx);
        if (f == null) return;
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.close();
            out = null;
            if (f.exists()) f.delete();
            if (!tmp.renameTo(f)) {
                // 某些场景 rename 失败，退回直接写
                out = new FileOutputStream(f);
                out.write(json.getBytes(StandardCharsets.UTF_8));
                out.close();
                out = null;
                tmp.delete();
            }
        } catch (Throwable ignored) {
            if (out != null) try {
                out.close();
            } catch (Throwable ignored2) {
            }
            tmp.delete();
        }
    }

    private static File cacheFile(Context ctx) {
        try {
            File dir = ctx.getFilesDir();
            if (dir == null) return null;
            if (!dir.exists()) dir.mkdirs();
            return new File(dir, Config.CACHE_FILE);
        } catch (Throwable t) {
            return null;
        }
    }
}
