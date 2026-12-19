package com.autoreceieve.wxreply;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity {

    private Switch swEnabled;
    private Switch swCustom;
    private Switch swGroup;
    private View llCustom;
    private EditText etDefault;
    private EditText etDelay;
    private EditText etVoiceMissed;
    private EditText etVideoMissed;
    private EditText etVoiceRejected;
    private EditText etVideoRejected;
    private TextView tvStatus;

    private SharedPreferences sp;
    private boolean mMediaOk;
    private boolean mSysOk;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        sp = getSharedPreferences(Config.PREFS, MODE_PRIVATE);

        swEnabled = findViewById(R.id.sw_enabled);
        swCustom = findViewById(R.id.sw_custom);
        swGroup = findViewById(R.id.sw_group);
        llCustom = findViewById(R.id.ll_custom);
        etDefault = findViewById(R.id.et_default);
        etDelay = findViewById(R.id.et_delay);
        etVoiceMissed = findViewById(R.id.et_voice_missed);
        etVideoMissed = findViewById(R.id.et_video_missed);
        etVoiceRejected = findViewById(R.id.et_voice_rejected);
        etVideoRejected = findViewById(R.id.et_video_rejected);
        tvStatus = findViewById(R.id.tv_status);

        swCustom.setOnCheckedChangeListener((buttonView, isChecked) ->
                llCustom.setVisibility(isChecked ? View.VISIBLE : View.GONE));

        findViewById(R.id.btn_save).setOnClickListener(v -> save());
        findViewById(R.id.btn_reset).setOnClickListener(v -> {
            loadDefaults();
            Toast.makeText(this, "已填入默认值，请点击保存", Toast.LENGTH_SHORT).show();
        });

        // 未授予“修改系统设置”时可点击状态文字去授权，作为共享图片通道之外的备用通道
        tvStatus.setOnClickListener(v -> {
            if (!Settings.System.canWrite(this)) {
                openWriteSettings();
            }
        });

        loadFromPrefs();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 每次回到页面都把当前已保存的配置同步到离线通道，升级后打开一次即可生效，无需重新保存
        if (sp.getLong(Config.K_SAVED_AT, 0L) <= 0L) {
            sp.edit().putLong(Config.K_SAVED_AT, System.currentTimeMillis()).apply();
        }
        syncChannels(false);
        refreshStatus();
    }

    private void openWriteSettings() {
        try {
            Intent it = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(it);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS));
            } catch (Throwable t2) {
                Toast.makeText(this, "无法打开系统授权页，请手动在系统设置中授予「修改系统设置」", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void loadFromPrefs() {
        swEnabled.setChecked(sp.getBoolean(Config.K_ENABLED, Config.DEF_ENABLED));
        swGroup.setChecked(sp.getBoolean(Config.K_GROUP_ENABLED, Config.DEF_GROUP_ENABLED));
        boolean custom = sp.getBoolean(Config.K_CUSTOM_ENABLED, Config.DEF_CUSTOM_ENABLED);
        swCustom.setChecked(custom);
        llCustom.setVisibility(custom ? View.VISIBLE : View.GONE);
        etDefault.setText(sp.getString(Config.K_REPLY_DEFAULT, Config.DEF_REPLY));
        etDelay.setText(String.valueOf(sp.getInt(Config.K_DELAY_SEC, Config.DEF_DELAY_SEC)));
        etVoiceMissed.setText(sp.getString(Config.K_VOICE_MISSED, ""));
        etVideoMissed.setText(sp.getString(Config.K_VIDEO_MISSED, ""));
        etVoiceRejected.setText(sp.getString(Config.K_VOICE_REJECTED, ""));
        etVideoRejected.setText(sp.getString(Config.K_VIDEO_REJECTED, ""));
    }

    /** 只把界面填成默认值，不落盘，避免误触覆盖用户已有文案 */
    private void loadDefaults() {
        swEnabled.setChecked(Config.DEF_ENABLED);
        swGroup.setChecked(Config.DEF_GROUP_ENABLED);
        swCustom.setChecked(Config.DEF_CUSTOM_ENABLED);
        llCustom.setVisibility(Config.DEF_CUSTOM_ENABLED ? View.VISIBLE : View.GONE);
        etDefault.setText(Config.DEF_REPLY);
        etDelay.setText(String.valueOf(Config.DEF_DELAY_SEC));
        etVoiceMissed.setText("");
        etVideoMissed.setText("");
        etVoiceRejected.setText("");
        etVideoRejected.setText("");
    }

    private Config.ConfigSnapshot snapshotFromPrefs() {
        Config.ConfigSnapshot c = ConfigChannel.defaults();
        c.enabled = sp.getBoolean(Config.K_ENABLED, Config.DEF_ENABLED);
        c.delaySec = sp.getInt(Config.K_DELAY_SEC, Config.DEF_DELAY_SEC);
        if (c.delaySec < Config.MIN_DELAY_SEC) c.delaySec = Config.MIN_DELAY_SEC;
        if (c.delaySec > Config.MAX_DELAY_SEC) c.delaySec = Config.MAX_DELAY_SEC;
        c.defaultReply = sp.getString(Config.K_REPLY_DEFAULT, Config.DEF_REPLY);
        c.customEnabled = sp.getBoolean(Config.K_CUSTOM_ENABLED, Config.DEF_CUSTOM_ENABLED);
        c.voiceMissed = sp.getString(Config.K_VOICE_MISSED, "");
        c.videoMissed = sp.getString(Config.K_VIDEO_MISSED, "");
        c.voiceRejected = sp.getString(Config.K_VOICE_REJECTED, "");
        c.videoRejected = sp.getString(Config.K_VIDEO_REJECTED, "");
        c.groupEnabled = sp.getBoolean(Config.K_GROUP_ENABLED, Config.DEF_GROUP_ENABLED);
        c.ts = sp.getLong(Config.K_SAVED_AT, 0L);
        return c;
    }

    /** 把当前配置写入不依赖本应用进程存活的通道（共享图片 + 系统设置） */
    private void syncChannels(boolean showToast) {
        String json = ConfigChannel.toJson(snapshotFromPrefs());
        mMediaOk = ConfigChannel.writeMediaStore(this, json);
        mSysOk = ConfigChannel.writeSystem(this, json);
        if (showToast) {
            String msg;
            if (mMediaOk || mSysOk) {
                msg = "已保存，离线通道已同步，无需保持本应用在后台";
            } else {
                msg = "已保存，但离线通道写入失败；请确认已授予相册/系统设置权限";
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        }
    }

    private void save() {
        String def = etDefault.getText().toString().trim();
        if (def.isEmpty()) {
            Toast.makeText(this, "默认文案不能为空", Toast.LENGTH_SHORT).show();
            etDefault.requestFocus();
            return;
        }
        int delay;
        try {
            delay = Integer.parseInt(etDelay.getText().toString().trim());
        } catch (Exception e) {
            delay = Config.DEF_DELAY_SEC;
        }
        if (delay < Config.MIN_DELAY_SEC) delay = Config.MIN_DELAY_SEC;
        if (delay > Config.MAX_DELAY_SEC) delay = Config.MAX_DELAY_SEC;
        etDelay.setText(String.valueOf(delay));

        sp.edit()
                .putBoolean(Config.K_ENABLED, swEnabled.isChecked())
                .putBoolean(Config.K_GROUP_ENABLED, swGroup.isChecked())
                .putBoolean(Config.K_CUSTOM_ENABLED, swCustom.isChecked())
                .putString(Config.K_REPLY_DEFAULT, def)
                .putInt(Config.K_DELAY_SEC, delay)
                .putString(Config.K_VOICE_MISSED, etVoiceMissed.getText().toString().trim())
                .putString(Config.K_VIDEO_MISSED, etVideoMissed.getText().toString().trim())
                .putString(Config.K_VOICE_REJECTED, etVoiceRejected.getText().toString().trim())
                .putString(Config.K_VIDEO_REJECTED, etVideoRejected.getText().toString().trim())
                .putLong(Config.K_SAVED_AT, System.currentTimeMillis())
                .apply();

        syncChannels(true);
        refreshStatus();
    }

    private void refreshStatus() {
        long savedAt = sp.getLong(Config.K_SAVED_AT, 0L);
        long last = sp.getLong(Config.K_LAST_PING, 0L);
        StringBuilder sb = new StringBuilder();
        if (savedAt > 0) {
            sb.append("文案保存于 ").append(fmt(savedAt)).append("\n");
        }
        sb.append("离线读取通道：共享图片 ").append(mMediaOk ? "✓" : "✗")
                .append(" ｜ 系统设置 ").append(mSysOk ? "✓" : "未授权（点此可授权，备用）")
                .append("\n");
        sb.append("无需保持本应用在后台；微信划掉重开后直接读取。\n");
        if (last > 0) {
            sb.append("设置页接口最近被微信读取：").append(fmt(last));
        } else {
            sb.append("已启用离线读取通道：微信划掉重开后即可直接读取，无需本应用留在后台。");
        }
        tvStatus.setText(sb.toString());
    }

    private static String fmt(long ms) {
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(ms));
    }
}
