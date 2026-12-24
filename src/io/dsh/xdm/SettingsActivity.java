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
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Minimal settings UI (programmatic, no XML resources). */
public class SettingsActivity extends Activity {
    private CheckBox cbEnabled, cbIncoming, cbOutgoing, cbBilingual;
    private EditText etMyLang, etPeerLang, etOpenaiBase, etOpenaiKey, etOpenaiModel, etOpenaiTemp, etOpenaiExtra, etOpenaiPrompt;
    private TextView tvTestResult;
    private RadioGroup rgProvider;
    private RadioButton rbAuto, rbGoogle, rbMyMemory, rbOpenai;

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
        cbOutgoing.setText("在 X 界面显示悬浮「译」按钮（可拖动；点开可翻译任意文字 / 发送私信译文）");
        cbOutgoing.setChecked(sp.getBoolean("outgoing", true));
        cbOutgoing.setPadding(0, dp(10), 0, 0);
        root.addView(cbOutgoing);

        cbBilingual = new CheckBox(this);
        cbBilingual.setText("默认双语发送（原文 + 译文）");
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

        TextView l3 = new TextView(this);
        l3.setText("翻译源（点击「翻译」时才请求接口；输入过程中不会自动请求）");
        l3.setPadding(0, dp(14), 0, 0);
        l3.setTextSize(14);
        root.addView(l3);

        rgProvider = new RadioGroup(this);
        String prov = sp.getString("provider", "auto");
        rbAuto = new RadioButton(this);
        rbAuto.setText("自动（Google 免费接口 → MyMemory 免费接口 → 下面配置的 API，失败依次回退）");
        rbAuto.setTextSize(13);
        rbGoogle = new RadioButton(this);
        rbGoogle.setText("Google 免费 Web 接口（translate.googleapis.com，无需密钥，可能被限流 429）");
        rbGoogle.setTextSize(13);
        rbMyMemory = new RadioButton(this);
        rbMyMemory.setText("MyMemory 免费接口（无需密钥，公益限额）");
        rbMyMemory.setTextSize(13);
        rbOpenai = new RadioButton(this);
        rbOpenai.setText("OpenAI 兼容大模型 API（需填下面 Base URL / API Key / 模型）");
        rbOpenai.setTextSize(13);
        rgProvider.addView(rbAuto);
        rgProvider.addView(rbGoogle);
        rgProvider.addView(rbMyMemory);
        rgProvider.addView(rbOpenai);
        if ("google".equals(prov)) rbGoogle.setChecked(true);
        else if ("mymemory".equals(prov)) rbMyMemory.setChecked(true);
        else if ("openai".equals(prov)) rbOpenai.setChecked(true);
        else rbAuto.setChecked(true);
        root.addView(rgProvider);

        TextView l4 = new TextView(this);
        l4.setText("OpenAI 兼容 API（Base URL 例：https://api.openai.com/v1 或 https://api.deepseek.com/v1 等）");
        l4.setPadding(0, dp(10), 0, 0);
        l4.setTextSize(13);
        root.addView(l4);

        etOpenaiBase = new EditText(this);
        etOpenaiBase.setSingleLine(true);
        etOpenaiBase.setHint("https://api.openai.com/v1");
        etOpenaiBase.setText(sp.getString("openai_base", "https://api.openai.com/v1"));
        root.addView(etOpenaiBase);

        etOpenaiKey = new EditText(this);
        etOpenaiKey.setSingleLine(true);
        etOpenaiKey.setHint("API Key（sk-...）");
        etOpenaiKey.setText(sp.getString("openai_key", ""));
        root.addView(etOpenaiKey);

        etOpenaiModel = new EditText(this);
        etOpenaiModel.setSingleLine(true);
        etOpenaiModel.setHint("模型，例如 gpt-4o-mini / deepseek-chat / qwen-plus");
        etOpenaiModel.setText(sp.getString("openai_model", "gpt-4o-mini"));
        root.addView(etOpenaiModel);

        TextView l5 = new TextView(this);
        l5.setText("temperature（留空则不发送该参数；默认 0.1）");
        l5.setPadding(0, dp(8), 0, 0);
        l5.setTextSize(13);
        root.addView(l5);
        etOpenaiTemp = new EditText(this);
        etOpenaiTemp.setSingleLine(true);
        etOpenaiTemp.setHint("0.1（留空不发送）");
        etOpenaiTemp.setText(sp.getString("openai_temp", "0.1"));
        root.addView(etOpenaiTemp);

        TextView l6 = new TextView(this);
        l6.setText("额外请求参数 JSON（可选，合并进请求体；用于关闭思考等，例如 {\"enable_thinking\": false} 或 {\"reasoning_effort\": \"low\"}）");
        l6.setPadding(0, dp(8), 0, 0);
        l6.setTextSize(13);
        root.addView(l6);
        etOpenaiExtra = new EditText(this);
        etOpenaiExtra.setSingleLine(true);
        etOpenaiExtra.setHint("例如 {\"enable_thinking\": false}");
        etOpenaiExtra.setText(sp.getString("openai_extra", ""));
        root.addView(etOpenaiExtra);

        TextView l7 = new TextView(this);
        l7.setText("自定义系统提示词（可选；留空使用默认的「只输出 {source,translation} JSON」提示）");
        l7.setPadding(0, dp(8), 0, 0);
        l7.setTextSize(13);
        root.addView(l7);
        etOpenaiPrompt = new EditText(this);
        etOpenaiPrompt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        etOpenaiPrompt.setMinLines(2);
        etOpenaiPrompt.setHint("留空用默认提示词");
        etOpenaiPrompt.setText(sp.getString("openai_prompt", ""));
        root.addView(etOpenaiPrompt);

        Button btnTest = new Button(this);
        btnTest.setText("测试翻译源 / API 是否可用");
        btnTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testCurrent();
            }
        });
        root.addView(btnTest);
        tvTestResult = new TextView(this);
        tvTestResult.setText("点上方按钮测试：会用「Hello, how are you?」翻译成中文来验证当前配置。");
        tvTestResult.setTextSize(13);
        tvTestResult.setPadding(dp(8), dp(6), dp(8), dp(6));
        root.addView(tvTestResult);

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
        tip.setText("\n说明：翻译使用所选翻译源，需要联网；收到的所有外文私信会自动译成「我的语言」。发私信时正常在输入框打字，点悬浮「译」会弹出翻译窗口，点「翻译」得到译文后，点「发送到私信」只发译文/双语内容、输入框文字保持不动；直接点 X 自己的发送按钮则照常发原文。在发帖/回复等其它界面，点「翻译」后点「复制译文」去粘贴即可。点「翻译」按钮才会请求接口，输入时不会发请求。");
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
        String prov = "auto";
        if (rbGoogle.isChecked()) prov = "google";
        else if (rbMyMemory.isChecked()) prov = "mymemory";
        else if (rbOpenai.isChecked()) prov = "openai";
        sp.edit()
                .putBoolean("enabled", cbEnabled.isChecked())
                .putBoolean("incoming", cbIncoming.isChecked())
                .putBoolean("outgoing", cbOutgoing.isChecked())
                .putBoolean("bilingual", cbBilingual.isChecked())
                .putString("my_lang", etMyLang.getText().toString().trim())
                .putString("peer_lang", etPeerLang.getText().toString().trim().isEmpty() ? "en" : etPeerLang.getText().toString().trim())
                .putString("provider", prov)
                .putString("openai_base", etOpenaiBase.getText().toString().trim().isEmpty() ? "https://api.openai.com/v1" : etOpenaiBase.getText().toString().trim())
                .putString("openai_key", etOpenaiKey.getText().toString().trim())
                .putString("openai_model", etOpenaiModel.getText().toString().trim().isEmpty() ? "gpt-4o-mini" : etOpenaiModel.getText().toString().trim())
                .putString("openai_temp", etOpenaiTemp.getText().toString().trim())
                .putString("openai_extra", etOpenaiExtra.getText().toString().trim())
                .putString("openai_prompt", etOpenaiPrompt.getText().toString().trim())
                .apply();
        Toast.makeText(this, "已保存。强制停止 X 再打开即可生效。", Toast.LENGTH_SHORT).show();
    }

    private String selectedProvider() {
        if (rbGoogle.isChecked()) return "google";
        if (rbMyMemory.isChecked()) return "mymemory";
        if (rbOpenai.isChecked()) return "openai";
        return "auto";
    }

    private void testCurrent() {
        final String provider = selectedProvider();
        final String base = etOpenaiBase.getText().toString().trim();
        final String key = etOpenaiKey.getText().toString().trim();
        final String model = etOpenaiModel.getText().toString().trim();
        final String temp = etOpenaiTemp.getText().toString().trim();
        final String extra = etOpenaiExtra.getText().toString().trim();
        final String prompt = etOpenaiPrompt.getText().toString().trim();
        tvTestResult.setText("测试中…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String res = Translation.testProvider(provider, base, key, model, temp, extra, prompt);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        tvTestResult.setText("[" + provider + "] " + res);
                        Toast.makeText(SettingsActivity.this, res, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }
}
