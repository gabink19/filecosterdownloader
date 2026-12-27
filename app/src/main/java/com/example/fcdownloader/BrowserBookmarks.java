package com.example.fcdownloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.function.Consumer;

import okhttp3.HttpUrl;

/** Daftar lokal per profil. Alamat lengkap hanya dipakai untuk identitas dan navigasi. */
final class BrowserBookmarks extends LinearLayout {
    private final SharedPreferences state;
    private final String key;
    private final LinkedHashMap<HttpUrl, String> entries = new LinkedHashMap<>();
    private final ArrayList<HttpUrl> results = new ArrayList<>();
    private final EditText search;
    private final TextView empty, heading, close;
    private final ListView list;
    private final Rows adapter = new Rows();
    private final Consumer<HttpUrl> open, edit;

    BrowserBookmarks(Context context, SharedPreferences state, String profile,
                     Consumer<HttpUrl> open, Consumer<HttpUrl> edit, Runnable dismiss) {
        super(context);
        this.state = state;
        key = profile + ".bookmarks";
        this.open = open;
        this.edit = edit;
        try {
            JSONArray data = new JSONArray(state.getString(key, "[]"));
            for (int i = 0; i < data.length(); i++) {
                JSONArray item = data.optJSONArray(i);
                if (item == null) continue;
                HttpUrl url = BrowserPolicy.parse(item.optString(0, null));
                if (BrowserPolicy.allowed(url)) entries.put(url, name(url, item.optString(1, "")));
            }
        } catch (org.json.JSONException ignored) { /* Data rusak tidak menghalangi navigasi. */ }

        setOrientation(VERTICAL);
        int pad = Ui.dp(context, 12);
        setPadding(pad, 0, pad, 0);
        setBackgroundColor(Ui.ABYSS);
        setVisibility(GONE);
        LinearLayout header = Ui.row(context);
        heading = Ui.title(context, "");
        header.addView(heading, Ui.weight(1));
        close = Ui.text(context, "Tutup", 14, Ui.ION, Ui.MEDIUM);
        close.setGravity(Gravity.CENTER);
        close.setFocusable(true);
        close.setOnClickListener(v -> dismiss.run());
        header.addView(close, Ui.lp(Ui.dp(context, 64), Ui.dp(context, 48)));
        addView(header, Ui.lp(LayoutParams.MATCH_PARENT, Ui.dp(context, 48)));

        search = Ui.input(context, "Cari judul atau situs");
        search.setHintTextColor(Ui.MUTED);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refresh(); }
        });
        addView(search);
        empty = Ui.text(context, "", 15, Ui.MUTED, Ui.BODY);
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(0, 1.2f);
        addView(empty, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        list = new ListView(context);
        list.setDivider(null);
        list.setPadding(0, pad, 0, pad);
        list.setClipToPadding(false);
        list.setAdapter(adapter);
        list.setEmptyView(empty);
        addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
    }

    String title(HttpUrl url) { return entries.get(url); }

    private static String name(HttpUrl url, String title) {
        String value = title == null ? "" : title.trim();
        if (value.isEmpty() || BrowserPolicy.parse(value) != null) return url.host();
        return value.substring(0, Math.min(120, value.length())).replaceAll("\\s+", " ");
    }

    void save(HttpUrl url, String title) {
        if (!BrowserPolicy.allowed(url)) return;
        entries.put(url, name(url, title));
        persist();
    }

    void remove(HttpUrl url) {
        entries.remove(url);
        persist();
    }

    private void persist() {
        JSONArray data = new JSONArray();
        entries.forEach((url, title) -> data.put(new JSONArray().put(url.toString()).put(title)));
        state.edit().putString(key, data.toString()).apply();
        if (getVisibility() == VISIBLE) refresh();
    }

    void showList(boolean canClose) {
        close.setVisibility(canClose ? VISIBLE : GONE);
        search.setText("");
        list.setSelection(0);
        setVisibility(VISIBLE);
    }

    private void refresh() {
        heading.setText(entries.isEmpty() ? "Bookmark" : "Bookmark  ·  " + entries.size());
        search.setVisibility(entries.isEmpty() ? GONE : VISIBLE);
        empty.setText(entries.isEmpty()
                ? "Belum ada bookmark\n\nBuka situs atau cari lewat Google di atas.\nKetuk ☆ untuk menyimpan halaman."
                : "Bookmark tidak ditemukan");
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        results.clear();
        entries.forEach((url, title) -> {
            if (title.toLowerCase(Locale.ROOT).contains(query)
                    || BrowserNavigation.preview(url).toLowerCase(Locale.ROOT).contains(query))
                results.add(url);
        });
        adapter.notifyDataSetChanged();
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return results.size(); }
        @Override public HttpUrl getItem(int index) { return results.get(getCount() - 1 - index); }
        @Override public long getItemId(int index) { return index; }

        @Override public View getView(int index, View recycled, ViewGroup parent) {
            Row row = recycled == null ? new Row(getContext()) : (Row) recycled;
            HttpUrl url = getItem(index);
            row.title.setText(entries.get(url));
            row.subtitle.setText(BrowserNavigation.preview(url));
            row.link.setOnClickListener(v -> open.accept(url));
            row.options.setContentDescription("Edit bookmark " + entries.get(url));
            row.options.setOnClickListener(v -> edit.accept(url));
            return row;
        }
    }

    private static final class Row extends LinearLayout {
        final LinearLayout link;
        final TextView title, subtitle, options;

        Row(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            int pad = Ui.dp(c, 12);
            setPadding(0, 0, 0, Ui.dp(c, 8));
            link = Ui.col(c);
            link.setFocusable(true);
            link.setBackground(Ui.box(c, Ui.PANEL, 12, Ui.LINE));
            link.setPadding(pad, pad, pad, pad);
            title = Ui.text(c, "", 15, Ui.TEXT, Ui.MEDIUM);
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            link.addView(title);
            subtitle = Ui.hint(c, "");
            subtitle.setTextDirection(TEXT_DIRECTION_LTR);
            subtitle.setMaxLines(1);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            link.addView(subtitle, Ui.fill(c, 3));
            addView(link, Ui.weight(1));
            options = Ui.text(c, "Edit", 13, Ui.ION, Ui.MEDIUM);
            options.setGravity(Gravity.CENTER);
            options.setFocusable(true);
            addView(options, Ui.lp(Ui.dp(c, 52), Ui.dp(c, 52)));
        }
    }
}
