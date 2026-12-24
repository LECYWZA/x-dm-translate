package io.dsh.xdm;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Minimal settings UI (programmatic, no XML resources). */
public class SettingsActivity extends Activity {
    private CheckBox cbEnabled, cbIncoming, cbOutgoing, cbBilingual;
    private EditText etMyLang, etPeerLang;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences sp = getSharedPreferences(ConfigProvider.PREFS, MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("X 私信自动翻译");
        title.setTextSize(20);
        root.addView(title);

        TextView note = new TextView(this);
        note.setText("对 X (com.twitter.android) 生效。修改设置后强制停止 X 再打开即可（无需重启手机，也不用改 LSPosed 作用域）。");
        note.setTextSize(13);
        note.setPadding(0, dp(8), 0, dp(12));
        root.addView(note);

        cbEnabled = new CheckBox(this);
        cbEnabled.setText("启用私信翻译");
        cbEnabled.setChecked(sp.getBoolean("enabled", true));
        root.addView(cbEnabled);

        cbIncoming = new CheckBox(this);
        cbIncoming.setText("收到的私信自动翻译成我的语言（原文保留，译文附在下方；点「显示更多」看全文时也有译文）");
        cbIncoming.setChecked(sp.getBoolean("incoming", true));
        root.addView(cbIncoming);

        TextView l1 = new TextView(this);
        l1.setText("我的语言（只要填这个即可；留空跟随系统，中文填 zh-CN）");
        l1.setPadding(0, dp(10), 0, 0);
        root.addView(l1);
        etMyLang = new EditText(this);
        etMyLang.setSingleLine(true);
        etMyLang.setInputType(InputType.TYPE_CLASS_TEXT);
        etMyLang.setHint("zh-CN（留空跟随系统）");
        etMyLang.setText(sp.getString("my_lang", ""));
        root.addView(etMyLang);

        cbOutgoing = new CheckBox(this);
        cbOutgoing.setText("私信输入框里输入文字后，显示悬浮「译」按钮（点开选择语言，预览译文后一键发送给对方）");
        cbOutgoing.setChecked(sp.getBoolean("outgoing", true));
        cbOutgoing.setPadding(0, dp(10), 0, 0);
        root.addView(cbOutgoing);

        cbBilingual = new CheckBox(this);
        cbBilingual.setText("默认双语发送（中文原文 + 对方语言译文）");
        cbBilingual.setChecked(sp.getBoolean("bilingual", false));
        root.addView(cbBilingual);

        TextView l2 = new TextView(this);
        l2.setText("对方语言默认值（自动识别不到对方语言时用；如 en、ja、ko）");
        l2.setPadding(0, dp(10), 0, 0);
        root.addView(l2);
        etPeerLang = new EditText(this);
        etPeerLang.setSingleLine(true);
        etPeerLang.setHint("en");
        etPeerLang.setText(sp.getString("peer_lang", "en"));
        root.addView(etPeerLang);

        Button save = new Button(this);
        save.setText("保存");
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save();
            }
        });
        root.addView(save);

        TextView tip = new TextView(this);
        tip.setText("\n说明：翻译使用在线翻译服务，需要联网；收到的所有外文私信会自动译成「我的语言」，无需按语言单独设置。发私信时正常在输入框打字，点悬浮「译」会弹出译文预览气泡，在气泡里点「发送」只发译文、输入框文字保持不动；直接点 X 自己的发送按钮则照常发原文。");
        tip.setTextSize(12);
        root.addView(tip);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void save() {
        SharedPreferences sp = getSharedPreferences(ConfigProvider.PREFS, MODE_PRIVATE);
        sp.edit()
                .putBoolean("enabled", cbEnabled.isChecked())
                .putBoolean("incoming", cbIncoming.isChecked())
                .putBoolean("outgoing", cbOutgoing.isChecked())
                .putBoolean("bilingual", cbBilingual.isChecked())
                .putString("my_lang", etMyLang.getText().toString().trim())
                .putString("peer_lang", etPeerLang.getText().toString().trim().isEmpty() ? "en" : etPeerLang.getText().toString().trim())
                .apply();
        Toast.makeText(this, "已保存。强制停止 X 再打开即可生效。", Toast.LENGTH_SHORT).show();
    }
}
