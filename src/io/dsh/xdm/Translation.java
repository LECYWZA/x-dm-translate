package io.dsh.xdm;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.DisplayMetrics;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Text translation helper: Google translate free endpoint with persistent LRU-ish cache. */
final class Translation {
    static final String MARK = "\n\n[译] ";

    // ---- provider config (set by MainHook from module config) ----
    static volatile String PROVIDER = "auto"; // auto | google | mymemory | openai
    static volatile String OPENAI_BASE = "https://api.openai.com/v1";
    static volatile String OPENAI_KEY = "";
    static volatile String OPENAI_MODEL = "gpt-4o-mini";
    static volatile String OPENAI_TEMP = "0.1"; // empty = do not send temperature
    static volatile String OPENAI_EXTRA = "";   // extra JSON merged into the request body (optional)
    static volatile String OPENAI_PROMPT = "";  // custom system prompt (empty = default)
    static volatile String LAST_ERROR = "";

    static final String DEFAULT_PROMPT = "You are a precise translation engine. Translate the user's text into the language with ISO code '%s'. Preserve line breaks, emoji, mentions, hashtags and URLs. Do not add any explanation. Return ONLY a JSON object with two string fields: {\"source\":\"<ISO 639-1 code of the input language>\",\"translation\":\"<translated text>\"}";

    static void configure(String provider, String base, String key, String model) {
        configure(provider, base, key, model, null, null, null);
    }

    static void configure(String provider, String base, String key, String model, String temp, String extra, String prompt) {
        if (provider != null) PROVIDER = provider;
        if (base != null && !base.isEmpty()) OPENAI_BASE = base;
        if (key != null) OPENAI_KEY = key;
        if (model != null && !model.isEmpty()) OPENAI_MODEL = model;
        if (temp != null) OPENAI_TEMP = temp;
        if (extra != null) OPENAI_EXTRA = extra;
        if (prompt != null) OPENAI_PROMPT = prompt;
    }

    /** Localized marker label for the target language of the translation shown to this user. */
    static String label(String lang) {
        String b = baseLang(lang);
        if ("zh".equals(b)) {
            String l = lang == null ? "" : lang.toLowerCase();
            return (l.contains("tw") || l.contains("hk")) ? "譯" : "译";
        }
        if ("en".equals(b)) return "Translated";
        if ("ja".equals(b)) return "訳";
        if ("ko".equals(b)) return "번역";
        if ("fr".equals(b)) return "Traduit";
        if ("de".equals(b)) return "Übersetzt";
        if ("es".equals(b)) return "Traducido";
        if ("pt".equals(b)) return "Traduzido";
        if ("it".equals(b)) return "Tradotto";
        if ("ru".equals(b)) return "Перевод";
        if ("ar".equals(b)) return "ترجمة";
        if ("hi".equals(b)) return "अनुवाद";
        if ("th".equals(b)) return "แปล";
        if ("vi".equals(b)) return "Dịch";
        if ("id".equals(b) || "ms".equals(b)) return "Terjemahan";
        if ("tr".equals(b)) return "Çeviri";
        if ("nl".equals(b)) return "Vertaald";
        if ("pl".equals(b)) return "Tłumaczenie";
        if ("sv".equals(b)) return "Översatt";
        if ("da".equals(b)) return "Oversat";
        if ("fi".equals(b)) return "Käännetty";
        if ("no".equals(b)) return "Oversatt";
        if ("cs".equals(b)) return "Překlad";
        if ("el".equals(b)) return "Μετάφραση";
        if ("he".equals(b)) return "תרגום";
        if ("uk".equals(b)) return "Переклад";
        if ("ro".equals(b)) return "Traducere";
        if ("hu".equals(b)) return "Fordítás";
        if ("bg".equals(b)) return "Превод";
        if ("fa".equals(b)) return "ترجمه";
        if ("tl".equals(b) || "fil".equals(b)) return "Isinalin";
        return "Translated";
    }

    static String mark(String lang) {
        return "\n\n[" + label(lang) + "] ";
    }

    /** True if the text already carries an appended translation marker like "\n\n[译] ..." / "\n\n[Translated] ...". */
    static boolean hasMark(String text) {
        if (text == null) return false;
        int idx = text.indexOf("\n\n[");
        while (idx >= 0) {
            int end = text.indexOf(']', idx + 3);
            if (end > idx && end - idx <= 20 && end + 1 < text.length() && text.charAt(end + 1) == ' ') return true;
            idx = text.indexOf("\n\n[", idx + 1);
        }
        return text.contains(MARK);
    }

    static final class Result {
        final String text;
        final String src;
        Result(String text, String src) {
            this.text = text;
            this.src = src;
        }
    }

    private static final int MAX_ENTRIES = 500;
    private static final LinkedHashMap<String, Result> CACHE = new LinkedHashMap<String, Result>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
            if (size() > MAX_ENTRIES) {
                if (PREFS != null) {
                    try {
                        PREFS.edit().remove(persistKey(eldest.getKey())).apply();
                    } catch (Throwable ignored) {
                    }
                }
                return true;
            }
            return false;
        }
    };
    private static final Set<String> INFLIGHT = new HashSet<String>();
    static final ExecutorService POOL = Executors.newFixedThreadPool(2);
    private static SharedPreferences PREFS;
    private static boolean cacheLoaded = false;

    private Translation() {
    }

    static synchronized void initCache(Context app) {
        if (cacheLoaded || app == null) return;
        cacheLoaded = true;
        try {
            PREFS = app.getSharedPreferences("xdm_xlat_cache", Context.MODE_PRIVATE);
            for (Map.Entry<String, ?> e : PREFS.getAll().entrySet()) {
                Object v = e.getValue();
                if (!(v instanceof String)) continue;
                String s = (String) v;
                int i = s.indexOf('\u0002');
                if (i < 0) continue;
                String[] p = e.getKey().split("\\|", 2);
                if (p.length != 2) continue;
                CACHE.put(p[0] + "\u0001" + p[1], new Result(s.substring(0, i), s.substring(i + 1)));
            }
        } catch (Throwable ignored) {
        }
    }

    private static String persistKey(String key) {
        int i = key.indexOf('\u0001');
        if (i < 0) return key;
        return key.substring(0, i) + "|" + key.substring(i + 1);
    }

    private static String key(String text, String tl) {
        return tl + "\u0001" + text;
    }

    static synchronized Result getCached(String text, String tl) {
        return CACHE.get(key(text, tl));
    }

    private static void put(String text, String tl, Result r) {
        synchronized (Translation.class) {
            String k = key(text, tl);
            CACHE.put(k, r);
            SharedPreferences sp = PREFS;
            if (sp != null) {
                try {
                    sp.edit().putString(persistKey(k), r.text + "\u0002" + r.src).apply();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** Blocking translate with cache. Returns null on failure. */
    static Result translateCached(String text, String tl, int timeoutMs) {
        Result c = getCached(text, tl);
        if (c != null) return c;
        try {
            Result r = translate(text, tl, timeoutMs);
            if (r != null) put(text, tl, r);
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Fire an async translation; done.run() is invoked on a worker thread when finished (even on failure). */
    static void async(final String text, final String tl, final Runnable done) {
        final String k = key(text, tl);
        synchronized (Translation.class) {
            if (CACHE.containsKey(k)) {
                if (done != null) done.run();
                return;
            }
            if (!INFLIGHT.add(k)) return;
        }
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Result r = translate(text, tl, 4000);
                    if (r != null) put(text, tl, r);
                } catch (Throwable ignored) {
                } finally {
                    synchronized (Translation.class) {
                        INFLIGHT.remove(k);
                    }
                    if (done != null) {
                        try {
                            done.run();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        });
    }

    private static String httpGet(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(Math.min(2500, timeoutMs));
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android)");
        c.setRequestProperty("Accept", "application/json,text/plain,*/*");
        try {
            int code = c.getResponseCode();
            if (code != 200) return null;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static Result googleTranslate(String text, String tl, int timeoutMs) throws Exception {
        String q = encode(text);
        String t = encode(tl);
        String body = httpGet("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=" + t + "&dt=t&q=" + q, timeoutMs);
        if (body == null) {
            body = httpGet("https://clients5.google.com/translate_a/single?client=gtx&sl=auto&tl=" + t + "&dt=t&q=" + q, timeoutMs);
        }
        if (body == null) return null;
        JSONArray arr = new JSONArray(body);
        JSONArray segs = arr.optJSONArray(0);
        if (segs == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segs.length(); i++) {
            JSONArray seg = segs.optJSONArray(i);
            if (seg != null) sb.append(seg.optString(0, ""));
        }
        String out = sb.toString();
        if (out.isEmpty()) return null;
        String src = arr.optString(2, "");
        return new Result(out, src);
    }

    private static Result myMemoryTranslate(String text, String tl, int timeoutMs) throws Exception {
        String url = "https://api.mymemory.translated.net/get?q=" + encode(text) + "&langpair=" + encode("Autodetect|" + tl);
        String body = httpGet(url, timeoutMs);
        if (body == null) return null;
        org.json.JSONObject o = new org.json.JSONObject(body);
        int st = o.optInt("responseStatus", 0);
        org.json.JSONObject rd = o.optJSONObject("responseData");
        if (rd == null) return null;
        String out = rd.optString("translatedText", "");
        if (out.isEmpty()) return null;
        if (st != 200) return null;
        String src = rd.optString("detectedLanguage", "");
        return new Result(out, src);
    }

    private static String httpPostJson(String url, String json, String bearer, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(Math.min(3000, timeoutMs));
        c.setReadTimeout(timeoutMs);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android)");
        if (bearer != null && !bearer.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + bearer);
        try {
            byte[] data = json.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(data.length);
            java.io.OutputStream os = c.getOutputStream();
            os.write(data);
            os.flush();
            os.close();
            int code = c.getResponseCode();
            java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            String resp = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            if (code != 200) {
                LAST_ERROR = "openai http " + code + " " + (resp.length() > 160 ? resp.substring(0, 160) : resp);
                return null;
            }
            return resp;
        } finally {
            c.disconnect();
        }
    }

    private static Result openAiTranslate(String text, String tl, int timeoutMs) throws Exception {
        return openAiTranslateExplicit(OPENAI_BASE, OPENAI_KEY, OPENAI_MODEL, OPENAI_TEMP, OPENAI_EXTRA, OPENAI_PROMPT, text, tl, timeoutMs);
    }

    private static Result openAiTranslateExplicit(String baseIn, String key, String model, String temp, String extraIn, String promptIn,
                                                  String text, String tl, int timeoutMs) throws Exception {
        if (key == null || key.isEmpty()) {
            LAST_ERROR = "api key is empty";
            return null;
        }
        String base = baseIn == null || baseIn.trim().isEmpty() ? "https://api.openai.com/v1" : baseIn.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        String url = base.endsWith("/chat/completions") ? base : base + "/chat/completions";
        String sys = (promptIn != null && !promptIn.trim().isEmpty()) ? promptIn.trim() : String.format(DEFAULT_PROMPT, tl);
        org.json.JSONObject req = new org.json.JSONObject();
        req.put("model", model == null || model.isEmpty() ? "gpt-4o-mini" : model);
        org.json.JSONArray msgs = new org.json.JSONArray();
        msgs.put(new org.json.JSONObject().put("role", "system").put("content", sys));
        msgs.put(new org.json.JSONObject().put("role", "user").put("content", text));
        req.put("messages", msgs);
        if (temp != null) {
            String tt = temp.trim();
            if (!tt.isEmpty()) {
                try {
                    req.put("temperature", Double.parseDouble(tt));
                } catch (Throwable ignored) {
                }
            }
        }
        if (extraIn != null && !extraIn.trim().isEmpty()) {
            try {
                org.json.JSONObject ex = new org.json.JSONObject(extraIn.trim());
                java.util.Iterator<String> it = ex.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if ("model".equals(k) || "messages".equals(k)) continue;
                    req.put(k, ex.get(k));
                }
            } catch (Throwable te) {
                LAST_ERROR = "extra json invalid: " + te.getMessage();
            }
        }
        String body = httpPostJson(url, req.toString(), key, Math.max(20000, timeoutMs));
        if (body == null) {
            if (LAST_ERROR == null || LAST_ERROR.isEmpty()) LAST_ERROR = "openai request failed";
            return null;
        }
        org.json.JSONObject resp = new org.json.JSONObject(body);
        if (resp.has("error")) {
            LAST_ERROR = "openai error: " + resp.opt("error");
            return null;
        }
        org.json.JSONArray choices = resp.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            LAST_ERROR = "openai response has no choices";
            return null;
        }
        org.json.JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
        if (msg == null) {
            LAST_ERROR = "openai response has no message";
            return null;
        }
        String content = msg.optString("content", "").trim();
        if (content.isEmpty()) {
            LAST_ERROR = "openai returned empty content";
            return null;
        }
        String jsonPart = content;
        int a = content.indexOf('{');
        int b = content.lastIndexOf('}');
        if (a >= 0 && b > a) jsonPart = content.substring(a, b + 1);
        String src = "";
        String out = content;
        try {
            org.json.JSONObject j = new org.json.JSONObject(jsonPart);
            if (j.has("translation")) {
                out = j.optString("translation", "");
                src = j.optString("source", "");
            }
        } catch (Throwable ignored) {
        }
        if (out.isEmpty()) {
            LAST_ERROR = "openai translation empty";
            return null;
        }
        return new Result(out, src);
    }

    /** Test the given provider config with a sample text. Returns a human-readable result string. */
    static String testProvider(String provider, String base, String key, String model, String temp, String extra, String prompt) {
        String oldP = PROVIDER, oldB = OPENAI_BASE, oldK = OPENAI_KEY, oldM = OPENAI_MODEL;
        String oldT = OPENAI_TEMP, oldE = OPENAI_EXTRA, oldS = OPENAI_PROMPT;
        try {
            configure(provider, base, key, model, temp, extra, prompt);
            LAST_ERROR = "";
            Result r = translate("Hello, how are you?", "zh-CN", 30000);
            if (r != null) return "成功：" + r.text + "（源语言 " + (r.src == null || r.src.isEmpty() ? "?" : r.src) + "）";
            String e = LAST_ERROR;
            return "失败：" + (e == null || e.isEmpty() ? "未知错误" : e);
        } catch (Throwable t) {
            return "失败：" + t.getClass().getSimpleName() + " " + t.getMessage();
        } finally {
            PROVIDER = oldP; OPENAI_BASE = oldB; OPENAI_KEY = oldK; OPENAI_MODEL = oldM;
            OPENAI_TEMP = oldT; OPENAI_EXTRA = oldE; OPENAI_PROMPT = oldS;
        }
    }

    private static String[] chunk(String text, int max) {
        if (text.length() <= max) return new String[]{text};
        java.util.ArrayList<String> parts = new java.util.ArrayList<String>();
        int i = 0;
        while (i < text.length()) {
            int end = Math.min(text.length(), i + max);
            if (end < text.length()) {
                int cut = text.lastIndexOf('\n', end);
                if (cut <= i) cut = text.lastIndexOf(' ', end);
                if (cut <= i) cut = end;
                end = cut + 1;
            }
            parts.add(text.substring(i, Math.min(end, text.length())));
            i = end;
        }
        return parts.toArray(new String[0]);
    }

    private static Result translateChunked(Result f1) throws Exception {
        return f1;
    }

    private interface Single {
        Result apply(String text) throws Exception;
    }

    private static Result translateWith(String which, String text, String tl, int timeoutMs) throws Exception {
        final String fTl = tl;
        final int fTimeout = timeoutMs;
        final String fText = text;
        if ("openai".equals(which)) {
            return openAiTranslate(fText, fTl, fTimeout);
        }
        if ("mymemory".equals(which)) {
            return chunked(fText, 450, new Single() {
                @Override
                public Result apply(String t) throws Exception {
                    return myMemoryTranslate(t, fTl, fTimeout);
                }
            });
        }
        // google
        return chunked(fText, 1400, new Single() {
            @Override
            public Result apply(String t) throws Exception {
                return googleTranslate(t, fTl, fTimeout);
            }
        });
    }

    private static Result chunked(String text, int max, Single fn) throws Exception {
        String[] parts = chunk(text, max);
        if (parts.length == 1) return fn.apply(parts[0]);
        StringBuilder sb = new StringBuilder();
        String src = "";
        for (String p : parts) {
            Result r = fn.apply(p);
            if (r == null) return null;
            if (src.isEmpty()) src = r.src;
            sb.append(r.text);
        }
        return new Result(sb.toString(), src);
    }

    private static Result translate(String text, String tl, int timeoutMs) throws Exception {
        String prov = PROVIDER == null ? "auto" : PROVIDER.trim().toLowerCase();
        LAST_ERROR = "";
        if ("openai".equals(prov)) {
            Result r = translateWith("openai", text, tl, timeoutMs);
            if (r == null) { if (LAST_ERROR.isEmpty()) LAST_ERROR = "openai failed (check base url / api key / model)"; throw new Exception(LAST_ERROR); }
            return r;
        }
        if ("mymemory".equals(prov)) {
            Result r = translateWith("mymemory", text, tl, timeoutMs);
            if (r == null) { LAST_ERROR = "mymemory failed"; throw new Exception(LAST_ERROR); }
            return r;
        }
        if ("google".equals(prov)) {
            Result r = translateWith("google", text, tl, timeoutMs);
            if (r == null) { LAST_ERROR = "google failed"; throw new Exception(LAST_ERROR); }
            return r;
        }
        // auto: google -> mymemory -> openai (if configured)
        StringBuilder errs = new StringBuilder();
        try {
            Result r = translateWith("google", text, tl, timeoutMs);
            if (r != null) return r;
            errs.append("google:null; ");
        } catch (Throwable e) {
            errs.append("google:").append(e.getMessage()).append("; ");
        }
        try {
            Result r = translateWith("mymemory", text, tl, timeoutMs);
            if (r != null) return r;
            errs.append("mymemory:null; ");
        } catch (Throwable e) {
            errs.append("mymemory:").append(e.getMessage()).append("; ");
        }
        if (OPENAI_KEY != null && !OPENAI_KEY.isEmpty()) {
            try {
                Result r = translateWith("openai", text, tl, timeoutMs);
                if (r != null) return r;
                errs.append("openai:null(").append(LAST_ERROR).append("); ");
            } catch (Throwable e) {
                errs.append("openai:").append(e.getMessage()).append("; ");
            }
        }
        LAST_ERROR = errs.toString();
        return null;
    }

    // ---------- language heuristics ----------
    static boolean hasLetters(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) return true;
        }
        return false;
    }

    static boolean looksChinese(String s) {
        int cjk = 0, kana = 0, hangul = 0, latin = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF || c >= 0x3400 && c <= 0x4DBF || c >= 0xF900 && c <= 0xFAFF) cjk++;
            else if (c >= 0x3040 && c <= 0x30FF) kana++;
            else if (c >= 0xAC00 && c <= 0xD7AF) hangul++;
            else if (c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z') latin++;
        }
        if (kana >= 2 && kana * 2 >= cjk) return false;
        if (hangul >= 2 && hangul >= cjk) return false;
        return cjk >= 2 && cjk * 2 >= latin;
    }

    static boolean trivial(String s) {
        if (s == null) return true;
        String t = s.trim();
        if (t.length() < 2) return true;
        if (hasMark(t)) return true;
        if (!hasLetters(t)) return true;
        String stripped = t.replaceAll("https?://\\S+", "").replaceAll("@\\w+", "").trim();
        if (!hasLetters(stripped)) return true;
        return false;
    }

    static String baseLang(String tag) {
        if (tag == null) return "";
        int i = tag.indexOf('-');
        if (i < 0) i = tag.indexOf('_');
        String s = i > 0 ? tag.substring(0, i) : tag;
        return s.toLowerCase();
    }

    static String systemTargetLang(Resources res) {
        try {
            if (res != null) {
                Configuration cfg = res.getConfiguration();
                if (cfg.getLocales() != null && cfg.getLocales().size() > 0) {
                    String lang = cfg.getLocales().get(0).getLanguage();
                    String country = cfg.getLocales().get(0).getCountry();
                    if (lang != null && !lang.isEmpty()) {
                        if (lang.equals("zh")) {
                            if ("TW".equalsIgnoreCase(country)) return "zh-TW";
                            if ("HK".equalsIgnoreCase(country)) return "zh-HK";
                            return "zh-CN";
                        }
                        return lang;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            java.util.Locale l = java.util.Locale.getDefault();
            String lang = l.getLanguage();
            if (lang == null || lang.isEmpty()) return "zh-CN";
            if (lang.equals("zh")) {
                String country = l.getCountry();
                if ("TW".equalsIgnoreCase(country)) return "zh-TW";
                if ("HK".equalsIgnoreCase(country)) return "zh-HK";
                return "zh-CN";
            }
            return lang;
        } catch (Throwable t) {
            return "zh-CN";
        }
    }
}
