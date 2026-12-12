package com.ringerhider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.text.TextUtils;

/**
 * 配置查询 ContentProvider（供 hook 端冷加载跨进程读取 corner_prefs）。
 *
 * v3.5 修复：系统界面进程重启后内存配置丢失。XSharedPreferences 在新版
 * LSPosed 失效（读到全默认值），root cat 被 SELinux 拒绝（system_app 不能
 * exec su）。本 Provider 由模块 App 进程持有（正常应用沙箱，能读自己的
 * SharedPreferences），hook 端经 ContentResolver 跨进程查询。
 *
 * URI: content://com.ringerhider.prefs/corner
 * 返回列：key (TEXT), value (TEXT)
 */
public class PrefsProvider extends ContentProvider {

    public static final Uri URI = Uri.parse("content://com.ringerhider.prefs/corner");

    private static final int MATCH_CORNER = 1;

    private static final UriMatcher MATCHER = new UriMatcher(UriMatcher.NO_MATCH);
    static {
        MATCHER.addURI("com.ringerhider.prefs", "corner", MATCH_CORNER);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        if (MATCHER.match(uri) != MATCH_CORNER) {
            return null;
        }
        try {
            Context ctx = getContext();
            if (ctx == null) {
                return null;
            }
            android.content.SharedPreferences prefs = ctx.getSharedPreferences(
                    CornerPrefs.PREFS_NAME, Context.MODE_PRIVATE);
            MatrixCursor cursor = new MatrixCursor(
                    new String[]{"key", "value"});
            for (String k : CornerPrefs.BOOL_KEYS) {
                cursor.addRow(new Object[]{k, String.valueOf(prefs.getBoolean(k, false))});
            }
            for (String k : CornerPrefs.INT_KEYS) {
                cursor.addRow(new Object[]{k, String.valueOf(prefs.getInt(k, 0))});
            }
            return cursor;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.dir/vnd.ringerhider.corner";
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
    public int update(Uri uri, ContentValues values, String selection,
            String[] selectionArgs) {
        return 0;
    }
}
