package io.dsh.xdm;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/** Cross-process config provider read by the Xposed hook inside the X app process. */
public class ConfigProvider extends ContentProvider {
    public static final String AUTHORITY = "io.dsh.xdm.config";
    public static final String PREFS = "xdm";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/config");

    static final String[] COLS = {"enabled", "incoming", "outgoing", "my_lang", "peer_lang", "bilingual",
            "provider", "openai_base", "openai_key", "openai_model", "openai_temp", "openai_extra", "openai_prompt"};

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        Context ctx = getContext();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        MatrixCursor c = new MatrixCursor(COLS);
        String myLang = sp.getString("my_lang", sp.getString("incoming_lang", ""));
        c.addRow(new Object[]{
                sp.getBoolean("enabled", true) ? 1 : 0,
                sp.getBoolean("incoming", true) ? 1 : 0,
                sp.getBoolean("outgoing", true) ? 1 : 0,
                myLang,
                sp.getString("peer_lang", "en"),
                sp.getBoolean("bilingual", false) ? 1 : 0,
                sp.getString("provider", "auto"),
                sp.getString("openai_base", "https://api.openai.com/v1"),
                sp.getString("openai_key", ""),
                sp.getString("openai_model", "gpt-4o-mini"),
                sp.getString("openai_temp", "0.1"),
                sp.getString("openai_extra", ""),
                sp.getString("openai_prompt", "")
        });
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.item/xdm-config";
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
        try {
            Context ctx = getContext();
            if (ctx != null && values != null) {
                SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                SharedPreferences.Editor ed = sp.edit();
                if (values.containsKey("provider") && values.getAsString("provider") != null) {
                    ed.putString("provider", values.getAsString("provider"));
                }
                if (values.containsKey("bilingual")) {
                    Boolean b = values.getAsBoolean("bilingual");
                    if (b != null) ed.putBoolean("bilingual", b);
                }
                ed.apply();
                return 1;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }
}
