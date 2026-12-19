package com.autoreceieve.wxreply;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import org.json.JSONObject;

/**
 * 只读配置提供者。注入到微信进程的模块代码通过它读取用户在设置页编辑的文案与延迟。
 */
public class SettingsProvider extends ContentProvider {

    public static final String AUTHORITY = "com.autoreceieve.wxreply.settings";
    public static final Uri URI = Uri.parse("content://" + AUTHORITY + "/config");
    public static final String COL_JSON = "json";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        Context ctx = getContext();
        if (ctx == null) {
            return null;
        }
        SharedPreferences sp = ctx.getSharedPreferences(Config.PREFS, Context.MODE_PRIVATE);
        JSONObject o = new JSONObject();
        try {
            o.put("enabled", sp.getBoolean(Config.K_ENABLED, Config.DEF_ENABLED));
            int delay = sp.getInt(Config.K_DELAY_SEC, Config.DEF_DELAY_SEC);
            if (delay < Config.MIN_DELAY_SEC) delay = Config.MIN_DELAY_SEC;
            if (delay > Config.MAX_DELAY_SEC) delay = Config.MAX_DELAY_SEC;
            o.put("delay", delay);
            o.put("defaultReply", sp.getString(Config.K_REPLY_DEFAULT, Config.DEF_REPLY));
            o.put("customEnabled", sp.getBoolean(Config.K_CUSTOM_ENABLED, Config.DEF_CUSTOM_ENABLED));
            o.put("voiceMissed", sp.getString(Config.K_VOICE_MISSED, ""));
            o.put("videoMissed", sp.getString(Config.K_VIDEO_MISSED, ""));
            o.put("voiceRejected", sp.getString(Config.K_VOICE_REJECTED, ""));
            o.put("videoRejected", sp.getString(Config.K_VIDEO_REJECTED, ""));
            o.put("groupEnabled", sp.getBoolean(Config.K_GROUP_ENABLED, Config.DEF_GROUP_ENABLED));
        } catch (Exception ignored) {
        }
        // 记录最近一次被微信进程读取的时间，设置页用来显示模块是否已生效
        try {
            sp.edit().putLong(Config.K_LAST_PING, System.currentTimeMillis()).apply();
        } catch (Exception ignored) {
        }
        MatrixCursor c = new MatrixCursor(new String[]{COL_JSON});
        c.addRow(new Object[]{o.toString()});
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.item/vnd." + AUTHORITY;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
