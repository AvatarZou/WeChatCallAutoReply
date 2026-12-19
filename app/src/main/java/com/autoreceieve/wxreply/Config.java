package com.autoreceieve.wxreply;

/**
 * 设置项键名、默认值，以及各场景文案的解析规则。
 * 模块 App 与注入到微信进程的代码共用这一份规则。
 */
public final class Config {

    public static final String PREFS = "config";

    public static final String K_ENABLED = "enabled";
    public static final String K_DELAY_SEC = "delay_sec";
    public static final String K_REPLY_DEFAULT = "reply_default";
    public static final String K_CUSTOM_ENABLED = "custom_enabled";
    public static final String K_VOICE_MISSED = "reply_voice_missed";
    public static final String K_VIDEO_MISSED = "reply_video_missed";
    public static final String K_VOICE_REJECTED = "reply_voice_rejected";
    public static final String K_VIDEO_REJECTED = "reply_video_rejected";
    public static final String K_GROUP_ENABLED = "group_enabled";
    public static final String K_LAST_PING = "last_ping";
    /** 最近一次点击“保存”的时间（毫秒），用于在多通道之间判断新旧 */
    public static final String K_SAVED_AT = "saved_at";

    // ---- 不依赖设置页进程存活的跨进程通道 ----
    /** 系统设置通道：Settings.System 自定义键（微信进程可直接读，无需启动本应用） */
    public static final String SYS_KEY = "wxreply_cfg_v1";
    /** 共享图片通道：本应用写入 MediaStore 的一张小 PNG，JSON 放在 iTXt 块里；微信用相册权限读取 */
    public static final String MEDIA_DIR = "Pictures/WxCallReply";
    public static final String MEDIA_NAME = "wxreply_cfg.png";
    public static final String PNG_KEYWORD = "wxreply";
    /** 微信进程内的本地缓存文件名（落在微信自己的 files 目录） */
    public static final String CACHE_FILE = "wxreply_cfg_cache.json";

    public static final boolean DEF_ENABLED = true;
    public static final int DEF_DELAY_SEC = 5;
    public static final String DEF_REPLY = "我现在不方便接听，稍后回复你。";
    public static final boolean DEF_CUSTOM_ENABLED = false;
    public static final boolean DEF_GROUP_ENABLED = true;

    public static final int MIN_DELAY_SEC = 0;
    public static final int MAX_DELAY_SEC = 120;

    /** 通话场景：语音/视频 × 未接/拒接 */
    public enum Scenario {
        VOICE_MISSED,
        VIDEO_MISSED,
        VOICE_REJECTED,
        VIDEO_REJECTED
    }

    private Config() {
    }

    /**
     * 取得某场景最终使用的文案。
     * 开启了分场景自定义且该场景文案非空时用专属文案，否则回退到默认文案。
     */
    public static String resolveText(ConfigSnapshot c, Scenario s) {
        if (c.customEnabled) {
            String t = null;
            switch (s) {
                case VOICE_MISSED:
                    t = c.voiceMissed;
                    break;
                case VIDEO_MISSED:
                    t = c.videoMissed;
                    break;
                case VOICE_REJECTED:
                    t = c.voiceRejected;
                    break;
                case VIDEO_REJECTED:
                    t = c.videoRejected;
                    break;
            }
            if (t != null && !t.trim().isEmpty()) {
                return t;
            }
        }
        return c.defaultReply;
    }

    /** 设置的一次性快照，供微信进程内读取使用 */
    public static final class ConfigSnapshot {
        public boolean enabled;
        public int delaySec;
        public String defaultReply;
        public boolean customEnabled;
        public String voiceMissed;
        public String videoMissed;
        public String voiceRejected;
        public String videoRejected;
        public boolean groupEnabled;
        /** 配置保存时间戳（毫秒），多通道取最新 */
        public long ts;
    }
}
