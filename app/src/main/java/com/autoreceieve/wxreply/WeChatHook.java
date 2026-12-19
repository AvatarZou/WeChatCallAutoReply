package com.autoreceieve.wxreply;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;


import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 微信 8.0.80 通话监听与自动回复核心（libxposed 现代 API 102，全部自写反射，不依赖 legacy XposedBridge）。
 *
 * 适配版本：com.tencent.mm 8.0.80 (versionCode 3220)，CallActivity 实测：
 *
 * 微信 8.0.80 的通话（含 1v1 与群聊）结束落定都经由 VoIPMP 的 nx5.n3.Ji 回调写气泡：
 *   nx5.n3.Ji(String toUser, boolean caller, int roomType, long timeInSec, long inviteId, long roomId, int msgType)
 *     toUser  = 会话 id（好友 wxid 或群 xxx@chatroom）
 *     caller  = true 表示本机是主叫（出呼），false 表示本机是来电方（被叫）
 *     roomType 1=视频，2=语音
 *     来电方 msgType：3=已拒绝（我方拒接）；1/2/4/5/8=未接（已取消/忙线未接听/未应答/对方已取消/对方无应答）
 *
 * 单人通话（com.tencent.mm.plugin.voip.model）为旧版链路，8.0.80 实测来电时不触发，保留作兼容兜底：
 *   c0.A() = onReject；c0.B(int status, pb7) status 1=拒接、3=超时；n.v(int) = 对方取消
 *   pb7 = 来电 roomInfo：i=对方 username, d=roomId, e=roomKey, m==0 表示视频来电
 *
 * 发送消息：微信自身文本发送管线 q61.t1.a(talker) -> q61.s1（g=talker / e=文案 / h=msgType /
 *   f=0 / i=5）-> s1.a().a()；若同步管线不可用则退回 s1.b()（PPC 协程发送）。
 */
final class WeChatHook {

    private static final String CLS_INCOMING_MGR = "com.tencent.mm.plugin.voip.model.c0";
    private static final String CLS_INCOMING_BASE = "com.tencent.mm.plugin.voip.model.n";
    private static final String CLS_MULTITALK = "nx5.n3";
    private static final String CLS_SEND_FACTORY = "q61.t1";
    private static final String CLS_MSG_TYPE = "w41.e2";
    private static final String CLS_WX_CTX = "com.tencent.mm.sdk.platformtools.x2";
    private static final String AUTHORITY = "com.autoreceieve.wxreply.settings";
    private static final Uri CONFIG_URI = Uri.parse("content://" + AUTHORITY + "/config");

    private static volatile XposedModule sModule;
    private static ClassLoader sClassLoader;
    private static String sDataDir;
    private static Handler sWork;

    /** 去重：同一通来电的多个回调只回复一次 */
    private static final Map<String, Long> RECENT = new HashMap<String, Long>();
    private static final long DEDUPE_WINDOW_MS = 10 * 60 * 1000L;

    private WeChatHook() {
    }

    static void setModule(XposedModule module) {
        sModule = module;
    }

    static void install(XposedModule module, ClassLoader cl, ApplicationInfo ai) {
        sModule = module;
        sClassLoader = cl;
        sDataDir = ai != null ? ai.dataDir : null;
        log("install start: loader=" + cl + " dataDir=" + sDataDir);
        HandlerThread ht = new HandlerThread("WxCallReply");
        ht.start();
        sWork = new Handler(ht.getLooper());

        hookIncomingReject();
        hookIncomingManager();
        hookIncomingCancel();
        hookMultitalk();

        log("hooks installed on WeChat 8.0.80");
        // 启动后稍等 Application 初始化完成再探测一遍配置通道，便于确认微信能否读到自定义文案
        try {
            if (sWork != null) {
                sWork.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            readConfig();
                        } catch (Throwable t) {
                            log("delayed readConfig failed: " + t);
                        }
                    }
                }, 4000L);
            }
        } catch (Throwable t) {
            log("schedule readConfig failed: " + t);
        }
    }

    /**
     * 统一日志：1) LSPosed 模块日志（现代 API log） 2) logcat(tag=WxCallReply)
     * 3) /sdcard/Android/data/com.tencent.mm/files/wxreply/log.txt
     *（外部目录不可写时退回微信内部 files/wxreply/log.txt）
     */
    static void log(String msg) {
        try {
            XposedModule m = sModule;
            if (m != null) {
                m.log(Log.INFO, "WxCallReply", msg);
            }
        } catch (Throwable ignored) {
        }
        try {
            Log.i("WxCallReply", msg);
        } catch (Throwable ignored) {
        }
        try {
            appendLogFile(msg);
        } catch (Throwable ignored) {
        }
    }

    private static void appendLogFile(String msg) throws Exception {
        File f = null;
        Context ctx = appContext();
        if (ctx != null) {
            try {
                File ext = ctx.getExternalFilesDir(null);
                if (ext != null) f = new File(new File(ext, "wxreply"), "log.txt");
            } catch (Throwable ignored) {
            }
        }
        if (f == null) {
            try {
                File root = Environment.getExternalStorageDirectory();
                if (root != null) {
                    f = new File(root, "Android/data/com.tencent.mm/files/wxreply/log.txt");
                }
            } catch (Throwable ignored) {
            }
        }
        if (f == null && sDataDir != null) {
            f = new File(sDataDir, "files/wxreply/log.txt");
        }
        if (f == null) return;
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        if (f.length() > 256 * 1024) f.delete();
        OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8");
        w.write(System.currentTimeMillis() + " " + msg + "\n");
        w.close();
    }

    /** 取得微信 Application Context（微信自己的 x2.a 静态字段，失败再试 ActivityThread） */
    static Context appContext() {
        ClassLoader cl = sClassLoader;
        if (cl != null) {
            try {
                Class<?> x2 = Class.forName(CLS_WX_CTX, false, cl);
                Field f = x2.getDeclaredField("a");
                f.setAccessible(true);
                Object v = f.get(null);
                if (v instanceof Context) return (Context) v;
            } catch (Throwable ignored) {
            }
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getDeclaredMethod("currentApplication");
            m.setAccessible(true);
            Object v = m.invoke(null);
            if (v instanceof Context) return (Context) v;
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ 单人通话

    /** c0.A()：我方拒接（任何入口最终都到这里） */
    private static void hookIncomingReject() {
        hookAll(CLS_INCOMING_MGR, "A", new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                try {
                    Object roomInfo = getField(chain.getThisObject(), "n");
                    handleRoomInfo(roomInfo, true, 1);
                } catch (Throwable t) {
                    log("hook A error: " + t);
                }
                return chain.proceed();
            }
        });
    }

    /** c0.B(int status, pb7 roomInfo)：status 1=我方拒接，3=超时未接 */
    private static void hookIncomingManager() {
        hookAll(CLS_INCOMING_MGR, "B", new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                try {
                    if (chain.getArgs().size() < 2) return chain.proceed();
                    Object a0 = chain.getArg(0);
                    Object a1 = chain.getArg(1);
                    if (!(a0 instanceof Integer)) return chain.proceed();
                    int status = ((Integer) a0).intValue();
                    if (status != 1 && status != 3) return chain.proceed();
                    handleRoomInfo(a1, status == 1, status);
                } catch (Throwable t) {
                    log("hook B error: " + t);
                }
                return chain.proceed();
            }
        });
    }

    /** n.v(int roomId)：对方取消来电（响铃期间），按未接处理 */
    private static void hookIncomingCancel() {
        hookAll(CLS_INCOMING_BASE, "v", new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                try {
                    Object roomInfo = getField(chain.getThisObject(), "n");
                    handleRoomInfo(roomInfo, false, -1);
                } catch (Throwable t) {
                    log("hook cancel error: " + t);
                }
                return chain.proceed();
            }
        });
    }

    private static void handleRoomInfo(Object pb7, boolean rejected, int status) {
        if (pb7 == null) return;
        String talker;
        int roomId;
        long roomKey;
        int callType;
        try {
            talker = (String) getField(pb7, "i");
            roomId = ((Integer) getField(pb7, "d")).intValue();
            roomKey = ((Long) getField(pb7, "e")).longValue();
            callType = ((Integer) getField(pb7, "m")).intValue();
        } catch (Throwable t) {
            log("read roomInfo error: " + t);
            return;
        }
        if (talker == null || talker.length() == 0) return;
        boolean isVideo = (callType == 0);
        String key = "v:" + roomId + ":" + roomKey;
        log("1v1 call ended: talker=" + talker + " video=" + isVideo
                + " rejected=" + rejected + " status=" + status + " room=" + key);
        dispatch(key, talker, isVideo, rejected);
    }

    // ------------------------------------------------------------------ 群聊通话

    /** 挂 nx5.n3.Ji：微信 8.0.80 的 1v1 / 群聊通话结束事件都在这里 */
    private static void hookMultitalk() {
        hookAll(CLS_MULTITALK, "Ji", new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                try {
                    if (chain.getArgs().size() >= 7) {
                        handleMultitalk(chain.getArg(0), chain.getArg(1), chain.getArg(2),
                                chain.getArg(3), chain.getArg(4), chain.getArg(5), chain.getArg(6));
                    }
                } catch (Throwable t) {
                    log("hook Ji error: " + t);
                }
                return chain.proceed();
            }
        });
    }

    /**
     * nx5.n3.Ji(toUser, caller, roomType, timeInSec, inviteId, roomId, msgType)
     * 由 VoIPMP native 层（ZIDL_DVO6HrxwB.ZIDL_DCV）在通话状态落定、写入通话气泡时回调，
     * 微信 8.0.80 实测：1v1 与群聊通话都会走这里（toUser 为好友 wxid 或 xxx@chatroom）。
     *
     *   caller  = true 本机是主叫（出呼）；false 本机是来电方（被叫）——只处理来电方
     *   roomType 1=视频，2=语音
     *   来电方（caller=false）的 msgType：
     *       3        = 已拒绝（我方点了拒绝）          -> 拒接
     *       1 / 2 / 4 / 5 / 8 = 已取消、忙线未接听、未应答、对方已取消、对方无应答 -> 未接
     *   出呼/已接通相关（6、7、9、10、13~17）忽略
     */
    private static void handleMultitalk(Object oToUser, Object oCaller, Object oRoomType,
                                        Object oTimeInSec, Object oInviteId, Object oRoomId, Object oMsgType) {
        if (!(oToUser instanceof String)) return;
        String toUser = (String) oToUser;
        if (toUser.length() == 0) return;
        boolean caller = Boolean.TRUE.equals(oCaller);
        int roomType = oRoomType instanceof Integer ? ((Integer) oRoomType).intValue() : -1;
        int timeInSec = oTimeInSec instanceof Number ? ((Number) oTimeInSec).intValue() : 0;
        long inviteId = oInviteId instanceof Number ? ((Number) oInviteId).longValue() : 0L;
        long roomId = oRoomId instanceof Number ? ((Number) oRoomId).longValue() : 0L;
        int msgType = oMsgType instanceof Integer ? ((Integer) oMsgType).intValue() : -1;
        boolean video = (roomType == 1);
        String roomKind = toUser.endsWith("@chatroom") ? "group" : "1v1";
        log(roomKind + " call msg: to=" + toUser + " caller=" + caller + " video=" + video
                + " roomType=" + roomType + " timeInSec=" + timeInSec
                + " inviteId=" + inviteId + " roomId=" + roomId + " msgType=" + msgType);
        if (caller) return;
        boolean rejected;
        if (msgType == 3) {
            rejected = true;
        } else if (msgType == 1 || msgType == 2 || msgType == 4 || msgType == 5 || msgType == 8) {
            rejected = false;
        } else {
            return;
        }
        long dedupeRoom = roomId != 0L ? roomId : inviteId;
        dispatch(roomKind.charAt(0) + ":" + toUser + ":" + dedupeRoom, toUser, video, rejected);
    }

    // ------------------------------------------------------------------ 公共逻辑

    private static void dispatch(String dedupeKey, final String talker, boolean isVideo, boolean rejected) {
        if (!markOnce(dedupeKey)) {
            log("duplicate event ignored: " + dedupeKey);
            return;
        }
        final Config.ConfigSnapshot cfg = readConfig();
        if (!cfg.enabled) {
            log("module disabled in settings, skip");
            return;
        }
        boolean group = talker.endsWith("@chatroom");
        if (group && !cfg.groupEnabled) {
            log("group reply disabled in settings, skip");
            return;
        }
        Config.Scenario scenario;
        if (isVideo) {
            scenario = rejected ? Config.Scenario.VIDEO_REJECTED : Config.Scenario.VIDEO_MISSED;
        } else {
            scenario = rejected ? Config.Scenario.VOICE_REJECTED : Config.Scenario.VOICE_MISSED;
        }
        String text = Config.resolveText(cfg, scenario);
        if (text == null || text.trim().length() == 0) {
            log("empty reply text, skip");
            return;
        }
        int delaySec = cfg.delaySec;
        if (delaySec < Config.MIN_DELAY_SEC) delaySec = Config.MIN_DELAY_SEC;
        if (delaySec > Config.MAX_DELAY_SEC) delaySec = Config.MAX_DELAY_SEC;
        final String finalText = text;
        log("schedule reply in " + delaySec + "s -> " + talker + " : " + finalText);
        Handler h = sWork;
        if (h == null) return;
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                sendText(talker, finalText);
            }
        }, delaySec * 1000L);
    }

    private static boolean markOnce(String key) {
        long now = SystemClock.elapsedRealtime();
        synchronized (RECENT) {
            Long last = RECENT.get(key);
            if (last != null && now - last.longValue() < DEDUPE_WINDOW_MS) {
                return false;
            }
            RECENT.put(key, Long.valueOf(now));
            if (RECENT.size() > 64) {
                Iterator<Map.Entry<String, Long>> it = RECENT.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, Long> e = it.next();
                    if (now - e.getValue().longValue() > DEDUPE_WINDOW_MS) {
                        it.remove();
                    }
                }
            }
            return true;
        }
    }

    /**
     * 读取模块设置页里的配置。按优先级尝试多条通道，按 JSON 内 ts（保存时间）取最新：
     *   1) SettingsProvider（设置页进程存活时可读，并顺便记录 last_ping）
     *   2) Settings.System 自定义键（不依赖设置页进程，无需权限）
     *   3) MediaStore 里的共享配置图片（不依赖设置页进程，用微信相册权限读取）
     *   4) 微信进程内本地缓存（上次成功读取的副本，最终兜底）
     * 全部不可用时才回退内置默认文案。
     */
    private static Config.ConfigSnapshot readConfig() {
        Context ctx = appContext();
        Config.ConfigSnapshot best = null;
        String bestJson = null;
        String bestSrc = null;

        // 1) ContentProvider（设置页进程被划掉后，HyperOS 会拦截启动，query 返回 null）
        if (ctx != null) {
            Cursor cur = null;
            try {
                cur = ctx.getContentResolver().query(CONFIG_URI, null, null, null, null);
                if (cur != null && cur.moveToFirst()) {
                    int idx = cur.getColumnIndex("json");
                    if (idx >= 0) {
                        String json = cur.getString(idx);
                        Config.ConfigSnapshot c = ConfigChannel.fromJson(json);
                        if (c != null) {
                            best = c;
                            bestJson = json;
                            bestSrc = "provider";
                        }
                    }
                }
            } catch (Throwable t) {
                log("readConfig provider error: " + t);
            } finally {
                if (cur != null) {
                    try {
                        cur.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        // 2) Settings.System 通道
        if (ctx != null) {
            try {
                String json = ConfigChannel.readSystem(ctx);
                Config.ConfigSnapshot c = ConfigChannel.fromJson(json);
                if (c != null && (best == null || c.ts > best.ts)) {
                    best = c;
                    bestJson = json;
                    bestSrc = "system";
                }
            } catch (Throwable t) {
                log("readConfig system error: " + t);
            }
        }

        // 3) MediaStore 共享图片通道
        if (ctx != null) {
            try {
                String json = ConfigChannel.readMediaStore(ctx);
                Config.ConfigSnapshot c = ConfigChannel.fromJson(json);
                if (c != null && (best == null || c.ts > best.ts)) {
                    best = c;
                    bestJson = json;
                    bestSrc = "media";
                }
            } catch (Throwable t) {
                log("readConfig media error: " + t);
            }
        }

        // 4) 微信进程内本地缓存
        if (ctx != null) {
            try {
                String json = ConfigChannel.readCache(ctx);
                Config.ConfigSnapshot c = ConfigChannel.fromJson(json);
                if (c != null && (best == null || c.ts > best.ts)) {
                    best = c;
                    bestJson = json;
                    bestSrc = "cache";
                }
            } catch (Throwable t) {
                log("readConfig cache error: " + t);
            }
        }

        if (best == null) {
            log("readConfig: no channel available -> use built-in defaults; ctx=" + (ctx != null)
                    + " sys=[" + ConfigChannel.errSystem + "] media=[" + ConfigChannel.errMedia
                    + "] cache=[" + ConfigChannel.errCache + "]");
            return ConfigChannel.defaults();
        }

        // 成功读到非缓存来源时刷新微信本地缓存，之后即使其他通道都失效也能保持自定义文案
        if (ctx != null && !"cache".equals(bestSrc)) {
            try {
                ConfigChannel.writeCache(ctx, bestJson);
            } catch (Throwable ignored) {
            }
        }
        log("readConfig source=" + bestSrc + " ts=" + best.ts
                + " enabled=" + best.enabled + " delay=" + best.delaySec
                + " custom=" + best.customEnabled + " group=" + best.groupEnabled
                + " text=" + oneLine(best.defaultReply, 60));
        return best;
    }

    private static String oneLine(String s, int max) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > max ? t.substring(0, max) + "..." : t;
    }

    /** 以当前登录账号身份向 talker（好友 username 或群 xxx@chatroom）发送一条文本消息 */
    private static void sendText(String talker, String text) {
        try {
            Class<?> t1 = Class.forName(CLS_SEND_FACTORY, false, sClassLoader);
            Object s1 = invokeStatic(t1, "a", talker);
            if (s1 == null) {
                log("sendText: s1 is null");
                return;
            }
            invoke(s1, "e", text);
            invoke(s1, "g", talker);
            int msgType = 1;
            try {
                Class<?> e2 = Class.forName(CLS_MSG_TYPE, false, sClassLoader);
                Object r = invokeStatic(e2, "C", talker);
                if (r instanceof Integer) {
                    msgType = ((Integer) r).intValue();
                }
            } catch (Throwable ignored) {
            }
            invoke(s1, "h", Integer.valueOf(msgType));
            setField(s1, "f", Integer.valueOf(0));
            setField(s1, "i", Integer.valueOf(5));

            boolean usePpc = false;
            try {
                Class<?> u1 = Class.forName("q61.u1", false, sClassLoader);
                Object u = invokeStatic(u1, "a", talker);
                usePpc = Boolean.TRUE.equals(u);
            } catch (Throwable ignored) {
            }

            boolean sent = false;
            if (!usePpc) {
                try {
                    Object o1 = invoke(s1, "a");
                    Object r = invoke(o1, "a");
                    sent = Boolean.TRUE.equals(r);
                    log("sync send result=" + r + " to " + talker);
                } catch (Throwable t) {
                    log("sync send unavailable (" + t + "), fallback to ppc");
                }
            }
            if (!sent) {
                try {
                    invoke(s1, "b");
                    log("ppc send invoked to " + talker);
                } catch (Throwable t) {
                    log("ppc send failed: " + t);
                }
            }
        } catch (Throwable t) {
            log("sendText error: " + t);
        }
    }

    // ------------------------------------------------------------------ 现代 API Hook / 反射工具

    /** 按方法名 hook 该类的所有同名重载，避免混淆后签名不匹配导致整体失败 */
    private static void hookAll(String className, String methodName, XposedInterface.Hooker hooker) {
        XposedModule module = sModule;
        if (module == null) {
            log("hookAll: module is null");
            return;
        }
        try {
            Class<?> clazz = Class.forName(className, false, sClassLoader);
            int count = 0;
            for (Method m : clazz.getDeclaredMethods()) {
                if (!m.getName().equals(methodName)) continue;
                try {
                    module.hook(m)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(hooker);
                    count++;
                } catch (Throwable t) {
                    log("hook method failed " + className + "." + m.getName() + ": " + t);
                }
            }
            if (count == 0) {
                log("no method " + methodName + " in " + className);
            } else {
                log("hooked " + className + "." + methodName + " x" + count);
            }
        } catch (Throwable t) {
            log("hook " + className + "." + methodName + " failed: " + t);
        }
    }

    private static Method findMethod(Class<?> start, String name, Object[] args) throws NoSuchMethodException {
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length != args.length) continue;
                if (!compatible(pt, args)) continue;
                m.setAccessible(true);
                return m;
            }
        }
        throw new NoSuchMethodException(start.getName() + "." + name + "/" + args.length);
    }

    private static boolean compatible(Class<?>[] pt, Object[] args) {
        for (int i = 0; i < pt.length; i++) {
            Class<?> p = pt[i];
            Object a = args[i];
            if (a == null) {
                if (p.isPrimitive()) return false;
                continue;
            }
            if (p.isInstance(a)) continue;
            if (p == int.class && a instanceof Integer) continue;
            if (p == long.class && a instanceof Long) continue;
            if (p == boolean.class && a instanceof Boolean) continue;
            if (p == short.class && a instanceof Short) continue;
            if (p == byte.class && a instanceof Byte) continue;
            if (p == char.class && a instanceof Character) continue;
            if (p == float.class && a instanceof Float) continue;
            if (p == double.class && a instanceof Double) continue;
            return false;
        }
        return true;
    }

    private static Object invokeStatic(Class<?> c, String name, Object... args) throws Exception {
        return findMethod(c, name, args).invoke(null, args);
    }

    private static Object invoke(Object obj, String name, Object... args) throws Exception {
        return findMethod(obj.getClass(), name, args).invoke(obj, args);
    }

    private static Field findField(Class<?> start, String name) throws NoSuchFieldException {
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(start.getName() + "." + name);
    }

    private static Object getField(Object obj, String name) throws Exception {
        return findField(obj.getClass(), name).get(obj);
    }

    private static void setField(Object obj, String name, Object value) throws Exception {
        findField(obj.getClass(), name).set(obj, value);
    }
}
