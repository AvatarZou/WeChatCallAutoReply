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
    }
}
