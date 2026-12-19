package com.autoreceieve.wxreply;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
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

        loadFromPrefs();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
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
                .apply();

        Toast.makeText(this, "已保存，返回微信后立即生效", Toast.LENGTH_SHORT).show();
    }

    private void refreshStatus() {
        long last = sp.getLong(Config.K_LAST_PING, 0L);
        if (last <= 0) {
            tvStatus.setText("尚未检测到微信进程读取配置。\n请确认：① 已在 LSPosed 中启用本模块并勾选作用域「微信」；② 已强行停止并重新打开微信；③ 微信版本为 8.0.80。");
        } else {
            String time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(last));
            tvStatus.setText("模块已生效（最近一次被微信进程读取：" + time + "）");
        }
    }
}
