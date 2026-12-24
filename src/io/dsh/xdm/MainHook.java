package io.dsh.xdm;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed module for X (com.twitter.android 12.54.2).
 *
 * Incoming DMs: any foreign language -> "my language" translation appended under the original
 *   (display-level hooks on DM message text getters + stored-payload hook as a fallback).
 * Outgoing DMs: a small floating "译" button appears once the DM composer has text. Tap it to get a
 *   preview bubble with the translated message; the bubble's send button sends the translation (or a
 *   bilingual original+translation text) through X's own sender without touching the draft in the
 *   input box.
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "XDm";
    private static final String X_PKG = "com.twitter.android";
    private static final String CONFIG_URI = "content://io.dsh.xdm.config/config";
    private static final String ZWSP = "\u200B";
    private static final String[] TEXT_CLASSES = {
            "com.x.dm.api.model.k5", "com.x.dm.api.model.l5", "com.x.dm.api.model.m5",
            "com.x.dm.api.model.p5", "com.x.dm.api.model.q5", "com.x.dm.api.model.r5",
            "com.x.dm.api.model.t5", "com.x.dm.api.model.u5", "com.x.dm.api.model.v5"
    };
    private static final String MC_CLASS = "com.x.dmv2.thriftjava.MessageContents";

    private static volatile ClassLoader hookedLoader;
    private static volatile Context APP;
    private static volatile Cfg CONFIG = new Cfg();
    private static volatile long CONFIG_AT = 0;
    private static volatile String autoPeerLang = "";
    private static final Map<String, String> convLang = new HashMap<String, String>();
    private static final Map<String, String> autoLangByConv = new HashMap<String, String>();

    // compose recompose trigger
    private static volatile Object STATE;
    private static volatile Method STATE_GET;
    private static volatile Method STATE_SET;
    private static final AtomicLong VERSION = new AtomicLong(0);

    // composer capture
    private static volatile Object LAST_B2;
    private static volatile Object LAST_F1;
    private static volatile Object LAST_C1;
    private static volatile String LAST_DRAFT = "";
    private static volatile String LAST_CONV_ID = "";
    private static volatile long LAST_COMPOSER_AT = 0;
    private static volatile Class<?> C1_CLASS;

    // floating ball / dialog
    private static volatile Activity LAST_ACTIVITY;
    private static volatile TextView FLOAT_BALL;
    private static volatile Activity BALL_ACTIVITY;
    private static volatile boolean MAIN_LOOP_STARTED = false;
    private static final java.util.concurrent.atomic.AtomicInteger LOG_C1 = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger LOG_B2 = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger LOG_ACT = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile boolean BALL_SHOWN = false;
    private static volatile Handler MAIN;
    private static Handler mainHandler() {
        Handler h = MAIN;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            MAIN = h;
        }
        return h;
    }

    static final class Cfg {
        boolean enabled = true;
        boolean incoming = true;
        boolean outgoing = true;
        String myLang = "";
        String peerLang = "en";
        boolean bilingual = false;
        String provider = "auto";
        String openaiBase = "https://api.openai.com/v1";
        String openaiKey = "";
        String openaiModel = "gpt-4o-mini";
        String openaiTemp = "0.1";
        String openaiExtra = "";
        String openaiPrompt = "";
    }

    private static void log(String s) {
        try {
            XposedBridge.log(TAG + ": " + s);
        } catch (Throwable ignored) {
        }
    }

    private static String abbrev(String s) {
        if (s == null) return "null";
        String t = s.replace('\n', ' ');
        if (t.length() > 70) t = t.substring(0, 70) + "…";
        return t;
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!X_PKG.equals(lpparam.packageName)) return;
        final ClassLoader cl = lpparam.classLoader;
        if (cl == hookedLoader) return;
        hookedLoader = cl;
        try {
            initComposeState(cl);
            hookDisplay(cl);
            hookMessageContents(cl);
            hookComposer(cl);
            hookActivity(cl);
            startBallLoop();
            log("loaded v3 hooks");
        } catch (Throwable t) {
            log("init failed: " + t);
        }
    }

    // ---------------- reflection helpers ----------------
    private static Object field(Object o, String name) {
        if (o == null) return null;
        Class<?> c = o.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    // ---------------- config ----------------
    private static Context app() {
        Context a = APP;
        if (a != null) return a;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method cur = at.getMethod("currentApplication");
            Object o = cur.invoke(null);
            if (o instanceof Context) {
                a = (Context) o;
                APP = a;
                Translation.initCache(a);
                loadRuntimePrefs(a);
            }
        } catch (Throwable ignored) {
        }
        return a;
    }

    private static void loadRuntimePrefs(Context ctx) {
        try {
            android.content.SharedPreferences sp = ctx.getSharedPreferences("xdm_runtime", Context.MODE_PRIVATE);
            for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                if (e.getKey().startsWith("lang_") && e.getValue() instanceof String) {
                    convLang.put(e.getKey().substring(5), (String) e.getValue());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void saveConvLang(Context ctx, String convId, String lang) {
        if (convId == null || convId.isEmpty() || lang == null || lang.isEmpty()) return;
        convLang.put(convId, lang);
        if (ctx != null) {
            try {
                ctx.getSharedPreferences("xdm_runtime", Context.MODE_PRIVATE).edit().putString("lang_" + convId, lang).apply();
            } catch (Throwable ignored) {
            }
        }
    }

    private static Cfg config() {
        long now = SystemClock.uptimeMillis();
        if (now - CONFIG_AT < 2500L) return CONFIG;
        Cfg c = new Cfg();
        try {
            Context ctx = app();
            if (ctx != null) {
                Cursor cur = ctx.getContentResolver().query(Uri.parse(CONFIG_URI), null, null, null, null);
                if (cur != null) {
                    try {
                        if (cur.moveToFirst() && cur.getColumnCount() >= 6) {
                            c.enabled = cur.getInt(0) != 0;
                            c.incoming = cur.getInt(1) != 0;
                            c.outgoing = cur.getInt(2) != 0;
                            c.myLang = cur.getString(3) == null ? "" : cur.getString(3).trim();
                            c.peerLang = cur.getString(4) == null ? "en" : cur.getString(4).trim();
                            c.bilingual = cur.getInt(5) != 0;
                            if (cur.getColumnCount() >= 10) {
                                String pv = cur.getString(6);
                                c.provider = (pv == null || pv.trim().isEmpty()) ? "auto" : pv.trim();
                                String ob = cur.getString(7);
                                if (ob != null && !ob.trim().isEmpty()) c.openaiBase = ob.trim();
                                String ok = cur.getString(8);
                                c.openaiKey = ok == null ? "" : ok.trim();
                                String om = cur.getString(9);
                                if (om != null && !om.trim().isEmpty()) c.openaiModel = om.trim();
                            }
                            if (cur.getColumnCount() >= 13) {
                                String ot = cur.getString(10);
                                c.openaiTemp = ot == null ? "" : ot.trim();
                                String oe = cur.getString(11);
                                c.openaiExtra = oe == null ? "" : oe.trim();
                                String op = cur.getString(12);
                                c.openaiPrompt = op == null ? "" : op.trim();
                            }
                        }
                    } finally {
                        cur.close();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        CONFIG = c;
        CONFIG_AT = now;
        try {
            Translation.configure(c.provider, c.openaiBase, c.openaiKey, c.openaiModel, c.openaiTemp, c.openaiExtra, c.openaiPrompt);
        } catch (Throwable ignored) {
        }
        return c;
    }

    private static String incomingTarget(Cfg cfg) {
        if (cfg.myLang != null && !cfg.myLang.isEmpty()) return cfg.myLang;
        try {
            Context ctx = app();
            Resources r = ctx != null ? ctx.getResources() : null;
            return Translation.systemTargetLang(r);
        } catch (Throwable t) {
            return "zh-CN";
        }
    }

    private static String effectivePeerLang(Cfg cfg) {
        String cid = LAST_CONV_ID;
        if (cid != null && !cid.isEmpty()) {
            String l = convLang.get(cid);
            if (l != null && !l.isEmpty()) return l;
            String a = autoLangByConv.get(cid);
            if (a != null && !a.isEmpty()) return a;
        }
        if (autoPeerLang != null && !autoPeerLang.isEmpty()) return autoPeerLang;
        if (cfg.peerLang != null && !cfg.peerLang.isEmpty()) return cfg.peerLang;
        return "en";
    }

    // ---------------- compose recompose trigger ----------------
    private static void initComposeState(ClassLoader cl) {
        // Fast path: X 12.54.2 uses androidx.compose.runtime.i.A(Object)
        try {
            Class<?> k = Class.forName("androidx.compose.runtime.i", false, cl);
            Method a = k.getMethod("A", Object.class);
            Object st = a.invoke(null, Long.valueOf(0L));
            STATE_GET = st.getClass().getMethod("getValue");
            STATE_SET = st.getClass().getMethod("setValue", Object.class);
            STATE = st;
            log("compose state ready (fast): " + st.getClass().getName());
            return;
        } catch (Throwable t) {
            // fall through to discovery
        }
        // Fallback: scan androidx.compose.runtime obfuscated classes for a static
        // one-arg mutableStateOf-like factory returning a getValue/setValue object.
        String[] names = {"i", "j", "k", "l", "h", "g", "f", "e", "d", "c", "b", "a",
                "m", "n", "o", "p", "q", "r", "s", "t", "u", "v", "w", "x", "y", "z",
                "a0", "b0", "c0", "d0", "e0", "f0", "g0", "h0", "i0", "j0", "k0", "l0",
                "m0", "n0", "o0", "p0", "q0", "r0", "s0", "t0", "u0", "v0", "w0", "x0", "y0", "z0"};
        for (String n : names) {
            try {
                Class<?> k = Class.forName("androidx.compose.runtime." + n, false, cl);
                for (Method m : k.getDeclaredMethods()) {
                    if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length != 1 || pt[0] != Object.class) continue;
                    if (m.getReturnType().isPrimitive() || m.getReturnType() == void.class) continue;
                    if (m.getReturnType() == Object.class) continue;
                    Object st = null;
                    try {
                        m.setAccessible(true);
                        st = m.invoke(null, Long.valueOf(0L));
                    } catch (Throwable ignored) {
                    }
                    if (st == null) continue;
                    try {
                        Method gv = st.getClass().getMethod("getValue");
                        Method sv = st.getClass().getMethod("setValue", Object.class);
                        STATE = st;
                        STATE_GET = gv;
                        STATE_SET = sv;
                        log("compose state ready (discovered): " + k.getName() + "." + m.getName() + " -> " + st.getClass().getName());
                        return;
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        log("compose state init failed: no mutableStateOf-like factory found");
    }

    private static boolean touchState() {
        try {
            if (STATE_GET != null && STATE != null) {
                STATE_GET.invoke(STATE);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void bumpState() {
        try {
            if (STATE_SET != null && STATE != null) {
                STATE_SET.invoke(STATE, Long.valueOf(VERSION.incrementAndGet()));
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------- display hooks (incoming translation) ----------------
    private static void hookDisplay(ClassLoader cl) {
        int found = 0;
        final XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object res = param.getResult();
                    if (res instanceof String) {
                        String out = handleDisplay((String) res);
                        if (out != null) param.setResult(out);
                    }
                } catch (Throwable t) {
                    // ignore
                }
            }
        };
        for (String name : TEXT_CLASSES) {
            try {
                Class<?> c = XposedHelpers.findClassIfExists(name, cl);
                if (c == null) continue;
                XposedBridge.hookAllMethods(c, "getTextContent", hook);
                XposedBridge.hookAllMethods(c, "r", hook);
                found++;
            } catch (Throwable t) {
                log("hookDisplay " + name + " failed: " + t);
            }
        }
        log("display hooks installed: " + found + "/" + TEXT_CLASSES.length);
    }

    private static void noteSrc(String src, String target) {
        try {
            String s = Translation.baseLang(src);
            if (s == null || s.isEmpty() || "und".equals(s) || "auto".equals(s)) return;
            String t = Translation.baseLang(target);
            if (s.equals(t)) return;
            if (!s.equals("zh")) autoPeerLang = s;
            if (!s.equals("zh")) {
                String cid = LAST_CONV_ID;
                if (cid != null && !cid.isEmpty()) autoLangByConv.put(cid, s);
            }
        } catch (Throwable ignored) {
        }
    }

    static String handleDisplay(String text) {
        if (text == null || text.length() < 2) return null;
        Cfg cfg = config();
        if (!cfg.enabled || !cfg.incoming) return null;
        if (Translation.hasMark(text)) return null;
        if (Translation.trivial(text)) return null;
        String tl = incomingTarget(cfg);
        if (tl == null || tl.isEmpty()) tl = "zh-CN";
        final String finalTl = tl;
        boolean targetZh = "zh".equals(Translation.baseLang(finalTl));
        if (targetZh && Translation.looksChinese(text)) return null;
        Translation.Result c = Translation.getCached(text, finalTl);
        boolean st = touchState();
        if (c != null) {
            noteSrc(c.src, finalTl);
            if (Translation.baseLang(c.src).length() > 0
                    && Translation.baseLang(c.src).equals(Translation.baseLang(finalTl))) return null;
            if (c.text.trim().equals(text.trim())) return null;
            return text + Translation.mark(finalTl) + c.text;
        }
        if (st) {
            Translation.async(text, finalTl, new Runnable() {
                @Override
                public void run() {
                    Translation.Result r = Translation.getCached(text, finalTl);
                    if (r != null) {
                        noteSrc(r.src, finalTl);
                        bumpState();
                    }
                }
            });
            return null;
        }
        Translation.Result r = Translation.translateCached(text, finalTl, 1500);
        if (r == null) return null;
        noteSrc(r.src, finalTl);
        if (Translation.baseLang(r.src).length() > 0
                && Translation.baseLang(r.src).equals(Translation.baseLang(finalTl))) return null;
        if (r.text.trim().equals(text.trim())) return null;
        return text + Translation.mark(finalTl) + r.text;
    }

    // ---------------- stored incoming payload hook ----------------
    private static void hookMessageContents(ClassLoader cl) {
        try {
            Class<?> mc = XposedHelpers.findClassIfExists(MC_CLASS, cl);
            if (mc == null) return;
            XposedBridge.hookAllConstructors(mc, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        onMessageContentsCtor(param.args);
                    } catch (Throwable t) {
                        // ignore
                    }
                }
            });
        } catch (Throwable t) {
            log("hookMessageContents failed: " + t);
        }
    }

    static void onMessageContentsCtor(Object[] args) {
        if (args == null || args.length == 0 || !(args[0] instanceof String)) return;
        String text = (String) args[0];
        if (text.length() < 2) return;
        Cfg cfg = config();
        if (!cfg.enabled || !cfg.incoming) return;
        if (Translation.hasMark(text) || text.contains(ZWSP)) return;
        if (Translation.trivial(text)) return;
        if (Translation.looksChinese(text)) return; // only foreign -> my language here
        String tl = incomingTarget(cfg);
        if (tl == null || tl.isEmpty()) tl = "zh-CN";
        Translation.Result r = Translation.translateCached(text, tl, 1500);
        if (r == null) return;
        String srcBase = Translation.baseLang(r.src);
        if (srcBase.length() > 0 && srcBase.equals(Translation.baseLang(tl))) return;
        if (r.text.trim().equals(text.trim())) return;
        args[0] = text + Translation.mark(tl) + r.text;
        noteSrc(r.src, tl);
    }

    // ---------------- composer / sender capture ----------------
    private static void hookComposer(ClassLoader cl) {
        try {
            C1_CLASS = XposedHelpers.findClassIfExists("com.x.dms.components.composer.c1", cl);
            Class<?> mcls = XposedHelpers.findClassIfExists("com.x.dm.composer.m", cl);
            if (C1_CLASS != null && mcls != null) {
                final Field fa = C1_CLASS.getDeclaredField("a");
                fa.setAccessible(true);
                XC_MethodHook cb = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args != null && param.args.length > 0 && C1_CLASS.isInstance(param.args[0])) {
                                Object c1 = param.args[0];
                                Object t = fa.get(c1);
                                if (t instanceof String) {
                                    LAST_C1 = c1;
                                    LAST_DRAFT = (String) t;
                                    LAST_COMPOSER_AT = SystemClock.uptimeMillis();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                };
                XposedBridge.hookAllMethods(mcls, "h", cb);
                XposedBridge.hookAllMethods(mcls, "a", cb);
                XposedBridge.hookAllMethods(mcls, "f", cb);
                XposedBridge.hookAllConstructors(C1_CLASS, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object c1 = param.thisObject;
                            if (c1 == null) return;
                            Object t = fa.get(c1);
                            if (t instanceof String) {
                                LAST_C1 = c1;
                                LAST_DRAFT = (String) t;
                                LAST_COMPOSER_AT = SystemClock.uptimeMillis();
                                if (LOG_C1.getAndIncrement() < 3) log("c1 captured draft='" + abbrev((String) t) + "'");
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("composer capture installed");
            }
        } catch (Throwable t) {
            log("composer capture failed: " + t);
        }
        // chat composer controller (holds conversation + sender facade)
        try {
            Class<?> b2 = XposedHelpers.findClassIfExists("com.x.dms.components.composer.b2", cl);
            if (b2 != null) {
                XposedBridge.hookAllConstructors(b2, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object b = param.thisObject;
                            if (b == null) return;
                            LAST_B2 = b;
                            LAST_F1 = field(b, "c");
                            Object w9 = field(b, "b");
                            Object id = field(w9, "a");
                            LAST_CONV_ID = id instanceof String ? (String) id : "";
                            LAST_DRAFT = "";
                            LAST_C1 = null;
                            LAST_COMPOSER_AT = 0;
                            if (LOG_B2.getAndIncrement() < 4) log("b2 created conv=" + LAST_CONV_ID);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("composer controller captured");
            } else {
                log("b2 class missing");
            }
        } catch (Throwable t) {
            log("b2 capture failed: " + t);
        }
    }

    // ---------------- activity hook ----------------
    private static void hookActivity(ClassLoader cl) {
        try {
            Class<?> act = Class.forName("android.app.Activity");
            XposedBridge.hookAllMethods(act, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object a = param.thisObject;
                        if (a instanceof Activity && a.getClass().getName().startsWith("com.twitter.android")) {
                            LAST_ACTIVITY = (Activity) a;
                            if (LOG_ACT.getAndIncrement() < 4) log("activity resumed: " + a.getClass().getSimpleName());
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            log("activity hook failed: " + t);
        }
    }

    // ---------------- float ball + preview dialog ----------------
    private static int dp(float v) {
        try {
            Context c = app();
            return Math.round(v * (c != null ? c.getResources().getDisplayMetrics().density : 3f));
        } catch (Throwable t) {
            return Math.round(v * 3f);
        }
    }

    private static void startBallLoop() {
        if (MAIN_LOOP_STARTED) return;
        MAIN_LOOP_STARTED = true;
        mainHandler().post(new Runnable() {
            @Override
            public void run() {
                try {
                    tickBall();
                } catch (Throwable ignored) {
                }
                mainHandler().postDelayed(this, 350L);
            }
        });
    }

    private static void tickBall() {
        refreshFromComposer();
        Activity act = currentActivity();
        if (act != null) LAST_ACTIVITY = act;
        Cfg cfg = config();
        long now = SystemClock.uptimeMillis();
        boolean show = act != null && !act.isFinishing() && cfg.enabled && cfg.outgoing;
        if (show != BALL_SHOWN) {
            BALL_SHOWN = show;
            log("ball show=" + show + " draft='" + abbrev(LAST_DRAFT) + "' act=" + (act == null ? "null" : act.getClass().getSimpleName())
                    + " b2=" + (LAST_B2 != null) + " c1=" + (LAST_C1 != null) + " age=" + (now - LAST_COMPOSER_AT));
        }
        if (!show) {
            TextView b = FLOAT_BALL;
            if (b != null && b.getVisibility() != View.GONE) b.setVisibility(View.GONE);
            return;
        }
        if (FLOAT_BALL == null || BALL_ACTIVITY != act || FLOAT_BALL.getParent() == null) {
            attachBall(act);
        }
        if (FLOAT_BALL != null && FLOAT_BALL.getVisibility() != View.VISIBLE) {
            FLOAT_BALL.setVisibility(View.VISIBLE);
        }
        try {
            TextView b = FLOAT_BALL;
            if (b != null && b.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) b.getLayoutParams();
                int[] wh = parentSize(b);
                if (wh[0] > 0 && wh[1] > 0) {
                    int[] c = clampPos(flp.leftMargin, flp.topMargin, dp(42), wh[0], wh[1]);
                    if (c[0] != flp.leftMargin || c[1] != flp.topMargin) {
                        flp.leftMargin = c[0];
                        flp.topMargin = c[1];
                        b.setLayoutParams(flp);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refreshFromComposer() {
        Object b2 = LAST_B2;
        if (b2 == null) return;
        try {
            String t = null;
            try {
                Method jm = b2.getClass().getMethod("j");
                Object o = jm.invoke(b2);
                if (o instanceof String) t = (String) o;
            } catch (Throwable ignored) {
            }
            if (t == null) return;
            if (!t.equals(LAST_DRAFT)) {
                LAST_DRAFT = t;
                LAST_COMPOSER_AT = SystemClock.uptimeMillis();
            }
            try {
                Method lm = b2.getClass().getMethod("l");
                Object st = lm.invoke(b2);
                if (st != null) {
                    Object c1 = st.getClass().getMethod("getValue").invoke(st);
                    if (c1 != null && C1_CLASS != null && C1_CLASS.isInstance(c1)) LAST_C1 = c1;
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static Activity currentActivity() {
        Activity a = LAST_ACTIVITY;
        if (a != null && !a.isFinishing()) return a;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object cur = at.getMethod("currentActivityThread").invoke(null);
            if (cur == null) return null;
            try {
                Method top = at.getMethod("getTopResumedActivity");
                Object r = top.invoke(cur);
                if (r instanceof Activity) return (Activity) r;
            } catch (Throwable ignored) {
            }
            Field f = at.getDeclaredField("mActivities");
            f.setAccessible(true);
            Object maps = f.get(cur);
            if (maps instanceof Map) {
                for (Object rec : ((Map<?, ?>) maps).values()) {
                    if (rec == null) continue;
                    try {
                        Field fa = rec.getClass().getDeclaredField("activity");
                        fa.setAccessible(true);
                        Object v = fa.get(rec);
                        if (v instanceof Activity && !((Activity) v).isFinishing()) return (Activity) v;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int[] parentSize(View v) {
        int w = 0, h = 0;
        try {
            ViewParent p = v.getParent();
            if (p instanceof View) {
                w = ((View) p).getWidth();
                h = ((View) p).getHeight();
            }
        } catch (Throwable ignored) {
        }
        if (w <= 0 || h <= 0) {
            try {
                Context c = app();
                if (c != null) {
                    w = c.getResources().getDisplayMetrics().widthPixels;
                    h = c.getResources().getDisplayMetrics().heightPixels;
                }
            } catch (Throwable ignored) {
            }
        }
        return new int[]{w, h};
    }

    private static int[] clampPos(int left, int top, int size, int w, int h) {
        int maxL = Math.max(0, w - size);
        int maxT = Math.max(0, h - size);
        return new int[]{Math.max(0, Math.min(left, maxL)), Math.max(0, Math.min(top, maxT))};
    }

    private static int[] loadBallPos() {
        try {
            Context c = app();
            if (c != null) {
                android.content.SharedPreferences sp = c.getSharedPreferences("xdm_runtime", Context.MODE_PRIVATE);
                int x = sp.getInt("ball_x", -1);
                int y = sp.getInt("ball_y", -1);
                if (x >= 0 && y >= 0) return new int[]{x, y};
            }
        } catch (Throwable ignored) {
        }
        return new int[]{-1, -1};
    }

    private static void saveBallPos(int x, int y) {
        try {
            Context c = app();
            if (c != null) {
                c.getSharedPreferences("xdm_runtime", Context.MODE_PRIVATE).edit()
                        .putInt("ball_x", x).putInt("ball_y", y).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void attachBall(final Activity act) {
        try {
            if (FLOAT_BALL != null) {
                ViewGroup p = (ViewGroup) FLOAT_BALL.getParent();
                if (p != null) p.removeView(FLOAT_BALL);
            }
            final TextView ball = new TextView(act);
            ball.setText("译");
            ball.setTextColor(Color.WHITE);
            ball.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            ball.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0xE61D9BF0);
            ball.setBackground(bg);
            ball.setElevation(dp(4));
            ball.setAlpha(0.92f);
            ball.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openTranslateDialog(act);
                }
            });
            final int size = dp(42);
            int[] screen = parentSize(ball);
            int[] saved = loadBallPos();
            int left;
            int top;
            if (saved[0] >= 0 && saved[1] >= 0) {
                left = saved[0];
                top = saved[1];
            } else {
                left = screen[0] - size - dp(6);
                top = (screen[1] - size) / 2;
            }
            final int[] pos = clampPos(left, top, size, screen[0], screen[1]);
            final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = pos[0];
            lp.topMargin = pos[1];
            final int[] startLp = new int[2];
            final int[] startRaw = new int[2];
            final boolean[] moved = new boolean[1];
            final int touchSlop = dp(6);
            ball.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent ev) {
                    try {
                        FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) v.getLayoutParams();
                        switch (ev.getActionMasked()) {
                            case MotionEvent.ACTION_DOWN:
                                startLp[0] = flp.leftMargin;
                                startLp[1] = flp.topMargin;
                                startRaw[0] = (int) ev.getRawX();
                                startRaw[1] = (int) ev.getRawY();
                                moved[0] = false;
                                v.setPressed(true);
                                v.setAlpha(1f);
                                return true;
                            case MotionEvent.ACTION_MOVE:
                                int dx = (int) ev.getRawX() - startRaw[0];
                                int dy = (int) ev.getRawY() - startRaw[1];
                                if (!moved[0] && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) moved[0] = true;
                                if (moved[0]) {
                                    int[] wh = parentSize(v);
                                    int[] c = clampPos(startLp[0] + dx, startLp[1] + dy, dp(42), wh[0], wh[1]);
                                    flp.leftMargin = c[0];
                                    flp.topMargin = c[1];
                                    v.setLayoutParams(flp);
                                }
                                return true;
                            case MotionEvent.ACTION_UP:
                                v.setPressed(false);
                                v.setAlpha(0.92f);
                                if (moved[0]) {
                                    saveBallPos(flp.leftMargin, flp.topMargin);
                                    log("ball moved to " + flp.leftMargin + "," + flp.topMargin);
                                } else {
                                    v.performClick();
                                }
                                return true;
                            case MotionEvent.ACTION_CANCEL:
                                v.setPressed(false);
                                v.setAlpha(0.92f);
                                return true;
                        }
                    } catch (Throwable ignored) {
                    }
                    return false;
                }
            });
            act.addContentView(ball, lp);
            FLOAT_BALL = ball;
            BALL_ACTIVITY = act;
            log("ball attached to " + act.getClass().getSimpleName() + " at " + lp.leftMargin + "," + lp.topMargin);
        } catch (Throwable t) {
            log("attachBall failed: " + t);
        }
    }

    private static void toast(final String msg) {
        try {
            final Activity act = LAST_ACTIVITY;
            if (act == null) return;
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Toast.makeText(act, msg, Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // ---------------- language table (Google Translate supported targets) ----------------
    private static final String[][] LANGS = {
            {"zh-CN", "中文（简体）", "Chinese Simplified"},
            {"zh-TW", "中文（繁体）", "Chinese Traditional"},
            {"en", "英语", "English"},
            {"ja", "日语", "Japanese"},
            {"ko", "韩语", "Korean"},
            {"fr", "法语", "French"},
            {"de", "德语", "German"},
            {"es", "西班牙语", "Spanish"},
            {"ru", "俄语", "Russian"},
            {"pt", "葡萄牙语", "Portuguese"},
            {"it", "意大利语", "Italian"},
            {"ar", "阿拉伯语", "Arabic"},
            {"hi", "印地语", "Hindi"},
            {"bn", "孟加拉语", "Bengali"},
            {"ur", "乌尔都语", "Urdu"},
            {"tr", "土耳其语", "Turkish"},
            {"vi", "越南语", "Vietnamese"},
            {"th", "泰语", "Thai"},
            {"id", "印尼语", "Indonesian"},
            {"ms", "马来语", "Malay"},
            {"fil", "菲律宾语", "Filipino"},
            {"nl", "荷兰语", "Dutch"},
            {"pl", "波兰语", "Polish"},
            {"uk", "乌克兰语", "Ukrainian"},
            {"ro", "罗马尼亚语", "Romanian"},
            {"el", "希腊语", "Greek"},
            {"cs", "捷克语", "Czech"},
            {"sv", "瑞典语", "Swedish"},
            {"hu", "匈牙利语", "Hungarian"},
            {"bg", "保加利亚语", "Bulgarian"},
            {"he", "希伯来语", "Hebrew"},
            {"fa", "波斯语", "Persian"},
            {"ta", "泰米尔语", "Tamil"},
            {"te", "泰卢固语", "Telugu"},
            {"mr", "马拉地语", "Marathi"},
            {"gu", "古吉拉特语", "Gujarati"},
            {"kn", "卡纳达语", "Kannada"},
            {"ml", "马拉雅拉姆语", "Malayalam"},
            {"pa", "旁遮普语", "Punjabi"},
            {"ne", "尼泊尔语", "Nepali"},
            {"si", "僧伽罗语", "Sinhala"},
            {"my", "缅甸语", "Burmese"},
            {"km", "高棉语", "Khmer"},
            {"lo", "老挝语", "Lao"},
            {"mn", "蒙古语", "Mongolian"},
            {"kk", "哈萨克语", "Kazakh"},
            {"uz", "乌兹别克语", "Uzbek"},
            {"ky", "吉尔吉斯语", "Kyrgyz"},
            {"tg", "塔吉克语", "Tajik"},
            {"az", "阿塞拜疆语", "Azerbaijani"},
            {"ka", "格鲁吉亚语", "Georgian"},
            {"hy", "亚美尼亚语", "Armenian"},
            {"sw", "斯瓦希里语", "Swahili"},
            {"am", "阿姆哈拉语", "Amharic"},
            {"ha", "豪萨语", "Hausa"},
            {"yo", "约鲁巴语", "Yoruba"},
            {"ig", "伊博语", "Igbo"},
            {"zu", "祖鲁语", "Zulu"},
            {"af", "南非荷兰语", "Afrikaans"},
            {"sq", "阿尔巴尼亚语", "Albanian"},
            {"be", "白俄罗斯语", "Belarusian"},
            {"bs", "波斯尼亚语", "Bosnian"},
            {"ca", "加泰罗尼亚语", "Catalan"},
            {"hr", "克罗地亚语", "Croatian"},
            {"et", "爱沙尼亚语", "Estonian"},
            {"fi", "芬兰语", "Finnish"},
            {"gl", "加利西亚语", "Galician"},
            {"is", "冰岛语", "Icelandic"},
            {"ga", "爱尔兰语", "Irish"},
            {"jv", "爪哇语", "Javanese"},
            {"la", "拉丁语", "Latin"},
            {"lv", "拉脱维亚语", "Latvian"},
            {"lt", "立陶宛语", "Lithuanian"},
            {"lb", "卢森堡语", "Luxembourgish"},
            {"mk", "马其顿语", "Macedonian"},
            {"mg", "马尔加什语", "Malagasy"},
            {"mt", "马耳他语", "Maltese"},
            {"mi", "毛利语", "Maori"},
            {"no", "挪威语", "Norwegian"},
            {"ps", "普什图语", "Pashto"},
            {"sr", "塞尔维亚语", "Serbian"},
            {"sk", "斯洛伐克语", "Slovak"},
            {"sl", "斯洛文尼亚语", "Slovenian"},
            {"so", "索马里语", "Somali"},
            {"su", "巽他语", "Sundanese"},
            {"cy", "威尔士语", "Welsh"},
            {"yi", "意第绪语", "Yiddish"},
            {"ht", "海地克里奥尔语", "Haitian Creole"},
            {"haw", "夏威夷语", "Hawaiian"},
            {"co", "科西嘉语", "Corsican"},
            {"fy", "弗里西语", "Frisian"},
            {"hmn", "苗语", "Hmong"},
            {"ku", "库尔德语", "Kurdish"},
            {"sd", "信德语", "Sindhi"},
            {"sm", "萨摩亚语", "Samoan"},
            {"sn", "修纳语", "Shona"},
            {"st", "塞索托语", "Sesotho"},
            {"tt", "鞑靼语", "Tatar"},
            {"ug", "维吾尔语", "Uyghur"},
            {"xh", "科萨语", "Xhosa"},
            {"ceb", "宿务语", "Cebuano"},
            {"as", "阿萨姆语", "Assamese"},
            {"ay", "艾马拉语", "Aymara"},
            {"bm", "班巴拉语", "Bambara"},
            {"eu", "巴斯克语", "Basque"},
            {"bho", "博杰普尔语", "Bhojpuri"},
            {"dv", "迪维希语", "Dhivehi"},
            {"doi", "多格拉语", "Dogri"},
            {"eo", "世界语", "Esperanto"},
            {"ee", "埃维语", "Ewe"},
            {"gn", "瓜拉尼语", "Guarani"},
            {"ilo", "伊洛卡诺语", "Ilocano"},
            {"rw", "卢旺达语", "Kinyarwanda"},
            {"gom", "孔卡尼语", "Konkani"},
            {"kri", "克里奥尔语", "Krio"},
            {"ckb", "索拉尼库尔德语", "Kurdish Sorani"},
            {"ln", "林加拉语", "Lingala"},
            {"lg", "卢干达语", "Luganda"},
            {"mai", "迈蒂利语", "Maithili"},
            {"mni-Mtei", "梅泰语", "Meiteilon"},
            {"lus", "米佐语", "Mizo"},
            {"ny", "齐切瓦语", "Chichewa"},
            {"or", "奥里亚语", "Odia"},
            {"om", "奥罗莫语", "Oromo"},
            {"qu", "克丘亚语", "Quechua"},
            {"sa", "梵语", "Sanskrit"},
            {"gd", "苏格兰盖尔语", "Scots Gaelic"},
            {"nso", "塞佩迪语", "Sepedi"},
            {"ti", "提格里尼亚语", "Tigrinya"},
            {"ts", "宗加语", "Tsonga"},
            {"tk", "土库曼语", "Turkmen"},
            {"ak", "契维语", "Twi"},
            {"da", "丹麦语", "Danish"}
    };

    private static String langDisplay(String code) {
        if (code == null) code = "";
        for (String[] l : LANGS) {
            if (l[0].equalsIgnoreCase(code)) return l[1] + " " + l[2] + " (" + l[0] + ")";
        }
        return code;
    }

    private static String[] langFilter(String q) {
        if (q == null) q = "";
        q = q.trim().toLowerCase();
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        for (String[] l : LANGS) {
            String disp = l[1] + " " + l[2] + " (" + l[0] + ")";
            if (q.isEmpty()
                    || l[1].toLowerCase().contains(q)
                    || l[2].toLowerCase().contains(q)
                    || l[0].toLowerCase().contains(q)) {
                out.add(disp);
            }
        }
        return out.toArray(new String[0]);
    }

    private static String langCodeOfDisplay(String disp) {
        if (disp == null) return null;
        int a = disp.lastIndexOf('(');
        int b = disp.lastIndexOf(')');
        if (a >= 0 && b > a) return disp.substring(a + 1, b);
        return null;
    }

    private static final AtomicInteger TRANS_GEN = new AtomicInteger();

    private static String readClipboard(Activity act) {
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData cd = cm.getPrimaryClip();
                if (cd != null && cd.getItemCount() > 0) {
                    CharSequence t = cd.getItemAt(0).coerceToText(act);
                    if (t != null) return t.toString();
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void copyToClipboard(Activity act, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("translation", text));
        } catch (Throwable ignored) {
        }
    }

    private static String providerLabel(String p) {
        if ("google".equals(p)) return "Google 免费 Web 接口";
        if ("mymemory".equals(p)) return "MyMemory 免费接口";
        if ("openai".equals(p)) return "OpenAI 兼容大模型 API";
        return "自动（Google→MyMemory→已配置的 API）";
    }

    private static String[] PROVIDER_CODES = {"auto", "google", "mymemory", "openai"};

    private static void saveProvider(Activity act, String code) {
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put("provider", code);
            act.getContentResolver().update(Uri.parse(CONFIG_URI), cv, null, null);
        } catch (Throwable ignored) {
        }
        CONFIG_AT = 0;
        config();
    }

    private static void openTranslateDialog(final Activity act) {
        final Cfg cfg = config();
        final String convId = LAST_CONV_ID;
        final String effective = effectivePeerLang(cfg);
        final long now = SystemClock.uptimeMillis();
        final boolean dmContext = LAST_B2 != null && LAST_C1 != null && (now - LAST_COMPOSER_AT < 120000L);
        final String draftNow = LAST_DRAFT == null ? "" : LAST_DRAFT;
        final String initialSrc = dmContext ? draftNow : "";
        log("dialog open src='" + abbrev(initialSrc) + "' conv=" + convId + " target=" + effective + " dm=" + dmContext
                + " provider=" + cfg.provider + (cfg.openaiKey != null && !cfg.openaiKey.isEmpty() ? "+openai" : ""));

        final String[] selectedLang = {effective};
        final String[] selectedProvider = {cfg.provider == null || cfg.provider.isEmpty() ? "auto" : cfg.provider};
        final String[] shownText = {null};
        final String[] sendText = {null};
        final String[] rawTrans = {null};
        final String[] transSrc = {null};
        final String[] transLang = {null};
        final boolean[] translating = {false};

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(act);
        title.setText("翻译（私信里可直接发送，其它地方可复制译文）");
        title.setTextSize(16f);
        root.addView(title);

        TextView lp = new TextView(act);
        lp.setText("翻译源（点下方按钮切换，只影响翻译）");
        lp.setTextSize(12f);
        lp.setPadding(0, dp(8), 0, dp(2));
        root.addView(lp);

        final Button btnProvider = new Button(act);
        btnProvider.setText("翻译源：" + providerLabel(selectedProvider[0]));
        btnProvider.setAllCaps(false);
        btnProvider.setTextSize(13f);
        root.addView(btnProvider);

        TextView l1 = new TextView(act);
        l1.setText("原文（可编辑 / 粘贴；输入时不会自动请求接口，点「翻译」才会）");
        l1.setTextSize(12f);
        l1.setPadding(0, dp(10), 0, dp(4));
        root.addView(l1);

        final EditText etSrc = new EditText(act);
        etSrc.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        etSrc.setMinLines(3);
        etSrc.setMaxLines(6);
        etSrc.setGravity(Gravity.TOP | Gravity.START);
        etSrc.setHint("输入或粘贴要翻译的文字");
        etSrc.setText(initialSrc);
        root.addView(etSrc);

        Button btnPaste = new Button(act);
        btnPaste.setText("从剪贴板粘贴");
        btnPaste.setAllCaps(false);
        btnPaste.setTextSize(13f);
        btnPaste.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String c = readClipboard(act);
                if (c != null && !c.isEmpty()) etSrc.setText(c);
            }
        });
        root.addView(btnPaste);

        TextView l2 = new TextView(act);
        l2.setText("目标语言（点下方按钮搜索并选择）");
        l2.setTextSize(12f);
        l2.setPadding(0, dp(8), 0, dp(4));
        root.addView(l2);

        final Button btnLang = new Button(act);
        btnLang.setText("目标语言：" + langDisplay(effective));
        btnLang.setAllCaps(false);
        root.addView(btnLang);

        final CheckBox cbBi = new CheckBox(act);
        cbBi.setText("双语（原文 + 译文）");
        cbBi.setChecked(cfg.bilingual);
        cbBi.setPadding(0, dp(4), 0, 0);
        root.addView(cbBi);

        TextView l3 = new TextView(act);
        l3.setText("译文预览：");
        l3.setTextSize(12f);
        l3.setPadding(0, dp(10), 0, dp(2));
        root.addView(l3);

        final TextView tvPreview = new TextView(act);
        tvPreview.setTextSize(15f);
        tvPreview.setTextIsSelectable(true);
        tvPreview.setPadding(dp(10), dp(10), dp(10), dp(10));
        GradientDrawable box = new GradientDrawable();
        box.setShape(GradientDrawable.RECTANGLE);
        box.setCornerRadius(dp(10));
        box.setColor(0x22888888);
        tvPreview.setBackground(box);
        tvPreview.setMinHeight(dp(60));
        tvPreview.setText(initialSrc.trim().isEmpty() ? "输入或粘贴文字后，点下方「翻译」" : "点下方「翻译」按钮开始翻译（输入时不会自动请求接口）");
        root.addView(tvPreview);

        final Button btnGo = new Button(act);
        btnGo.setText("翻译");
        btnGo.setAllCaps(false);
        btnGo.setTextSize(14f);
        root.addView(btnGo);

        LinearLayout btns = new LinearLayout(act);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        final Button btnCopy = new Button(act);
        btnCopy.setText("复制译文");
        btnCopy.setAllCaps(false);
        btnCopy.setTextSize(13f);
        final Button btnSend = new Button(act);
        btnSend.setText(dmContext ? "发送到私信" : "发送到私信（不可用）");
        btnSend.setAllCaps(false);
        btnSend.setTextSize(13f);
        btns.addView(btnCopy, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btns.addView(btnSend, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(btns);
        btnCopy.setEnabled(false);
        btnSend.setEnabled(false);

        TextView tip = new TextView(act);
        tip.setText("提示：私信里直接改输入框后点悬浮按钮，点「翻译」得到译文，再点「发送到私信」只会发译文、输入框不变；在发帖/回复等其它地方，输入你的文字后点「翻译」，再点「复制译文」去粘贴即可。");
        tip.setTextSize(11f);
        tip.setPadding(0, dp(6), 0, 0);
        root.addView(tip);

        ScrollView sv = new ScrollView(act);
        sv.addView(root);

        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setView(sv);
        b.setNegativeButton("关闭", null);
        final AlertDialog dlg = b.create();

        final Runnable[] applyPreview = new Runnable[1];
        applyPreview[0] = new Runnable() {
            @Override
            public void run() {
                String rt = rawTrans[0];
                if (rt == null) {
                    shownText[0] = null;
                    sendText[0] = null;
                    btnCopy.setEnabled(false);
                    btnSend.setEnabled(false);
                    return;
                }
                String srcNow = etSrc.getText().toString().trim();
                boolean bilingual = cbBi.isChecked();
                String shown = bilingual ? (srcNow + "\n\n" + rt) : rt;
                tvPreview.setText(shown);
                shownText[0] = shown;
                sendText[0] = shown + ZWSP;
                btnCopy.setEnabled(true);
                btnSend.setEnabled(dmContext);
            }
        };
        final boolean[] valid = {false};
        final Runnable[] syncState = new Runnable[1];
        syncState[0] = new Runnable() {
            @Override
            public void run() {
                try {
                    String srcNow = etSrc.getText().toString().trim();
                    boolean ok = rawTrans[0] != null
                            && srcNow.equals(transSrc[0])
                            && selectedLang[0].equals(transLang[0]);
                    valid[0] = ok;
                    if (ok) {
                        applyPreview[0].run();
                    } else {
                        shownText[0] = null;
                        sendText[0] = null;
                        btnCopy.setEnabled(false);
                        btnSend.setEnabled(false);
                        if (srcNow.isEmpty()) {
                            tvPreview.setText("输入或粘贴文字后，点下方「翻译」");
                        } else if (rawTrans[0] != null) {
                            tvPreview.setText("内容或语言已修改，点下方「翻译」重新翻译");
                        } else {
                            tvPreview.setText("点下方「翻译」按钮开始翻译（输入时不会自动请求接口）");
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        };

        final Runnable[] doTranslate = new Runnable[1];
        doTranslate[0] = new Runnable() {
            @Override
            public void run() {
                if (translating[0]) return;
                final String src = etSrc.getText().toString().trim();
                if (src.isEmpty()) {
                    tvPreview.setText("请先输入或粘贴要翻译的文字");
                    return;
                }
                final boolean bilingual = cbBi.isChecked();
                final String tl0 = selectedLang[0];
                final String tl = (tl0 == null || tl0.trim().isEmpty()) ? "en" : tl0.trim();
                final int gen = TRANS_GEN.incrementAndGet();
                translating[0] = true;
                btnGo.setEnabled(false);
                btnGo.setText("翻译中…");
                btnCopy.setEnabled(false);
                btnSend.setEnabled(false);
                tvPreview.setText("翻译中…");
                Translation.POOL.execute(new Runnable() {
                    @Override
                    public void run() {
                        final Translation.Result r = Translation.translateCached(src, tl, 6000);
                        final String err = Translation.LAST_ERROR;
                        mainHandler().post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    translating[0] = false;
                                    btnGo.setEnabled(true);
                                    btnGo.setText("翻译");
                                    if (!dlg.isShowing() || gen != TRANS_GEN.get()) return;
                                    if (r == null) {
                                        log("translate fail tl=" + tl + " err=" + err);
                                        rawTrans[0] = null;
                                        transSrc[0] = null;
                                        transLang[0] = null;
                                        tvPreview.setText("翻译失败" + (err == null || err.isEmpty() ? "，请检查网络或「翻译源」设置后重试" : ("：" + err)));
                                        btnCopy.setEnabled(false);
                                        btnSend.setEnabled(false);
                                        return;
                                    }
                                    rawTrans[0] = r.text;
                                    transSrc[0] = src;
                                    transLang[0] = tl;
                                    valid[0] = true;
                                    String shown = bilingual ? (src + "\n\n" + r.text) : r.text;
                                    tvPreview.setText(shown);
                                    shownText[0] = shown;
                                    sendText[0] = shown + ZWSP;
                                    btnCopy.setEnabled(true);
                                    btnSend.setEnabled(dmContext);
                                    saveConvLang(app(), convId, tl);
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                    }
                });
            }
        };

        etSrc.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                syncState[0].run();
            }
        });

        btnGo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doTranslate[0].run();
            }
        });
        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String t = shownText[0];
                if (t == null) return;
                copyToClipboard(act, t);
                Toast.makeText(act, "已复制译文", Toast.LENGTH_SHORT).show();
            }
        });
        btnSend.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String t = sendText[0];
                if (t == null || !dmContext) return;
                sendTranslated(t);
                try {
                    dlg.dismiss();
                } catch (Throwable ignored) {
                }
            }
        });
        cbBi.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                // only recompute preview locally from the existing translation; no API call
                syncState[0].run();
            }
        });
        btnLang.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openLangPicker(act, selectedLang[0], new LangPicked() {
                    @Override
                    public void onPicked(String code) {
                        selectedLang[0] = code;
                        btnLang.setText("目标语言：" + langDisplay(code));
                        syncState[0].run();
                    }
                });
            }
        });

        btnProvider.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String[] labels = new String[PROVIDER_CODES.length];
                for (int i = 0; i < PROVIDER_CODES.length; i++) labels[i] = providerLabel(PROVIDER_CODES[i]);
                new AlertDialog.Builder(act)
                        .setTitle("选择翻译源")
                        .setItems(labels, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                String code = PROVIDER_CODES[which];
                                selectedProvider[0] = code;
                                btnProvider.setText("翻译源：" + providerLabel(code));
                                saveProvider(act, code);
                                syncState[0].run();
                            }
                        })
                        .show();
            }
        });
        dlg.show();
    }

    private interface LangPicked {
        void onPicked(String code);
    }

    private static void openLangPicker(final Activity act, String current, final LangPicked cb) {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, dp(8), pad, 0);

        final EditText search = new EditText(act);
        search.setSingleLine(true);
        search.setHint("搜索语言（中文名 / English / 代码，如 ja、日语）");
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        root.addView(search);

        final android.widget.ListView list = new android.widget.ListView(act);
        final java.util.ArrayList<String> items = new java.util.ArrayList<String>();
        final android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<String>(act,
                android.R.layout.simple_list_item_1, items);
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(340)));

        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle("选择目标语言（共 " + LANGS.length + " 种）");
        b.setView(root);
        b.setNegativeButton("取消", null);
        final AlertDialog pd = b.create();

        final Runnable refresh = new Runnable() {
            @Override
            public void run() {
                String[] arr = langFilter(search.getText().toString());
                items.clear();
                for (String s : arr) items.add(s);
                adapter.notifyDataSetChanged();
            }
        };
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                refresh.run();
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                String disp = items.get(position);
                String code = langCodeOfDisplay(disp);
                pd.dismiss();
                if (code != null) cb.onPicked(code);
            }
        });
        refresh.run();
        pd.show();
    }

    /** Send final text through X's own DM sender (same call the composer send button uses). */
    private static void sendTranslated(final String text) {
        try {
            final Object b2 = LAST_B2;
            final Object c1 = LAST_C1;
            if (b2 == null || c1 == null) {
                toast("请先打开一个私信聊天");
                return;
            }
            Object f1 = field(b2, "c");
            if (f1 == null) {
                toast("找不到发送器，请重新打开聊天");
                return;
            }
            Object attachments = field(c1, "c");
            Object y5v = field(c1, "f");
            Object c3v = field(c1, "g");
            Method y = null;
            for (Method m : f1.getClass().getMethods()) {
                if ("y".equals(m.getName()) && m.getParameterCount() == 5) {
                    y = m;
                    break;
                }
            }
            if (y == null) y = f1.getClass().getMethod("y", String.class, java.util.List.class,
                    Class.forName("com.x.dm.api.model.y5"), Class.forName("com.x.dm.api.c3"),
                    Class.forName("com.x.models.dm.i8"));
            y.setAccessible(true);
            y.invoke(f1, text, attachments, y5v, c3v, null);
            log("sent via f1.y: '" + abbrev(text) + "'");
            toast("已发送译文（输入框内容未改动）");
        } catch (Throwable t) {
            log("sendTranslated failed: " + t);
            toast("发送失败：" + t.getClass().getSimpleName());
        }
    }
}
