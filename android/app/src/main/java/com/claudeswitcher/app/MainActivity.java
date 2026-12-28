package com.claudeswitcher.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    static final String SITE = "https://claude.ai";
    static final int MAX_CHARS = 150000;
    static final int BG = 0xFF14161A, PANEL = 0xFF1C1F25, LINE = 0xFF2A2E36, SEL = 0xFF262B33,
            TXT = 0xFFE8E6E1, DIM = 0xFF8C919B, ACC = 0xFFF2823A,
            OK = 0xFF4FBF80, WAIT = 0xFFE0A030, ERR = 0xFFE5605A;

    static class Acct {
        String id, name, cookies = "", usageErr;
        long until, fiveResets, weekResets, usageT, etaMs = -1;
        boolean auto;
        double fivePct = -1, weekPct = -1, rate = -1;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("name", name); o.put("cookies", cookies);
            o.put("until", until); o.put("auto", auto);
            o.put("fp", fivePct); o.put("fr", fiveResets);
            o.put("wp", weekPct); o.put("wr", weekResets);
            o.put("ut", usageT); o.put("rate", rate); o.put("eta", etaMs);
            return o;
        }

        static Acct fromJson(JSONObject o) {
            Acct a = new Acct();
            a.id = o.optString("id", "a" + System.currentTimeMillis());
            a.name = o.optString("name", "Аккаунт");
            a.cookies = o.optString("cookies", "");
            a.until = o.optLong("until", 0);
            a.auto = o.optBoolean("auto", false);
            a.fivePct = o.optDouble("fp", -1);
            a.fiveResets = o.optLong("fr", 0);
            a.weekPct = o.optDouble("wp", -1);
            a.weekResets = o.optLong("wr", 0);
            a.usageT = o.optLong("ut", 0);
            a.rate = o.optDouble("rate", -1);
            a.etaMs = o.optLong("eta", -1);
            return a;
        }
    }

    static class Holder {
        String id;
        TextView status, u1, u2, u3;
    }

    SharedPreferences sp;
    final List<Acct> accts = new ArrayList<>();
    final List<Holder> holders = new ArrayList<>();
    final ArrayList<double[]> samples = new ArrayList<>();
    String activeId, pendingPrompt, handoffTarget;
    boolean handoffArmed, pollSoon;
    long lastPoll, lastCookieSave, pageDoneAt;
    ValueCallback<Uri[]> fileCb;

    final Handler h = new Handler(Looper.getMainLooper());
    WebView web;
    ProgressBar progress;
    TextView tTitle, tSub;
    ScrollView panel;
    LinearLayout panelList;

    final Runnable ticker = new Runnable() {
        @Override public void run() {
            tick();
            h.postDelayed(this, 1000);
        }
    };

    // ---------- данные ----------
    Acct find(String id) {
        for (Acct a : accts) if (a.id.equals(id)) return a;
        return null;
    }

    void load() {
        try {
            String s = sp.getString("accts", null);
            if (s != null) {
                JSONArray arr = new JSONArray(s);
                for (int i = 0; i < arr.length(); i++) accts.add(Acct.fromJson(arr.getJSONObject(i)));
            }
        } catch (Exception e) { /* начнём с нуля */ }
        if (accts.isEmpty()) {
            Acct a = new Acct();
            a.id = "a1"; a.name = "Аккаунт 1";
            accts.add(a);
        }
        activeId = sp.getString("active", accts.get(0).id);
        if (find(activeId) == null) activeId = accts.get(0).id;
    }

    void save() {
        try {
            JSONArray arr = new JSONArray();
            for (Acct a : accts) arr.put(a.toJson());
            sp.edit().putString("accts", arr.toString()).putString("active", activeId).apply();
        } catch (Exception e) { /* ignore */ }
    }

    // ---------- помощники интерфейса ----------
    int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    GradientDrawable rr(int fill, int stroke, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(2), stroke);
        return g;
    }

    Button btn(String text, int fill, int stroke, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(fg);
        b.setAllCaps(false);
        b.setBackground(rr(fill, stroke, 8));
        b.setMinHeight(0); b.setMinimumHeight(0); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        return b;
    }

    TextView tv(String text, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    AlertDialog.Builder dlg() {
        return new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert);
    }

    // ---------- форматирование ----------
    static String hms(long ms) {
        long t = Math.max(0, (ms + 999) / 1000);
        return String.format(Locale.US, "%d:%02d:%02d", t / 3600, (t % 3600) / 60, t % 60);
    }

    static String hm(long ms) {
        long m = Math.max(0, Math.round(ms / 60000.0));
        long hh = m / 60;
        return hh > 0 ? hh + " ч " + String.format(Locale.US, "%02d", m % 60) + " м" : m + " м";
    }

    static String dh(long ms) {
        long hh = ms / 3600000;
        return hh >= 24 ? (hh / 24) + " д " + (hh % 24) + " ч" : hm(ms);
    }

    String asset(String name) {
        try (InputStream in = getAssets().open(name); ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
            byte[] b = new byte[4096];
            int r;
            while ((r = in.read(b)) > 0) bo.write(b, 0, r);
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    // ---------- жизненный цикл ----------
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = getSharedPreferences("cs", MODE_PRIVATE);
        load();
        buildUi();
        buildPanel();
        refreshToolbar();
        web.loadUrl(SITE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        h.removeCallbacks(ticker);
        h.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveActiveCookies();
        CookieManager.getInstance().flush();
        web.onPause();
        h.removeCallbacks(ticker);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (panel.getVisibility() == View.VISIBLE) {
            panel.setVisibility(View.GONE);
        } else if (web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == 1 && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
        } else {
            super.onActivityResult(req, res, data);
        }
    }

    // ---------- интерфейс ----------
    void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(PANEL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), 0, dp(8), 0);

        Button bMenu = btn("☰", ACC, 0, 0xFF111111);
        Button bBack = btn("←", SEL, 0, TXT);
        Button bReload = btn("⟳", SEL, 0, TXT);
        bMenu.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        bBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        bReload.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(10), 0, dp(6), 0);
        tTitle = tv("", 15, TXT, true);
        tTitle.setSingleLine(true);
        tSub = tv("", 11, DIM, false);
        tSub.setSingleLine(true);
        titles.addView(tTitle);
        titles.addView(tSub);

        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        bp.rightMargin = dp(6);
        bar.addView(bMenu, bp);
        LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        bp2.rightMargin = dp(2);
        bar.addView(bBack, bp2);
        bar.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(bReload, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        content.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        content.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        web = new WebView(this);
        web.setBackgroundColor(BG);
        content.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        panel = new ScrollView(this);
        panel.setBackgroundColor(BG);
        panel.setVisibility(View.GONE);
        panelList = new LinearLayout(this);
        panelList.setOrientation(LinearLayout.VERTICAL);
        panelList.setPadding(dp(14), dp(14), dp(14), dp(24));
        panel.addView(panelList, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        pl.topMargin = dp(52);
        root.addView(panel, pl);

        setContentView(root);

        bMenu.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean show = panel.getVisibility() != View.VISIBLE;
                if (show) updateHolders();
                panel.setVisibility(show ? View.VISIBLE : View.GONE);
            }
        });
        bBack.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (web.canGoBack()) web.goBack();
            }
        });
        bReload.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                web.reload();
            }
        });

        setupWeb();
    }

    boolean allowedHost(String host) {
        String[] ok = {"claude.ai", "claude.com", "anthropic.com", "google.com", "gstatic.com", "googleapis.com",
                "apple.com", "cloudflare.com", "stripe.com"};
        for (String d : ok) if (host.equals(d) || host.endsWith("." + d)) return true;
        return false;
    }

    void openExternal(Uri u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception e) {
            toast("Не удалось открыть ссылку");
        }
    }

    void setupWeb() {
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setMediaPlaybackRequiresUserGesture(true);
        ws.setUserAgentString(ws.getUserAgentString().replace("; wv", "").replace(" Version/4.0", ""));

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "CSBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (!r.isForMainFrame()) return false;
                Uri u = r.getUrl();
                String scheme = u.getScheme() == null ? "" : u.getScheme();
                String host = u.getHost() == null ? "" : u.getHost();
                if (!scheme.equals("http") && !scheme.equals("https")) {
                    openExternal(u);
                    return true;
                }
                if (allowedHost(host)) return false;
                openExternal(u);
                return true;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                pageDoneAt = System.currentTimeMillis();
                if (url != null && url.startsWith(SITE)) {
                    if (handoffArmed && pendingPrompt != null) {
                        handoffArmed = false;
                        String js = asset("inject.js").replace("__TEXT__", JSONObject.quote(pendingPrompt));
                        pendingPrompt = null;
                        web.evaluateJavascript(js, null);
                    } else {
                        pollSoon = true;
                    }
                }
                refreshToolbar();
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int p) {
                progress.setProgress(p);
                progress.setVisibility(p < 100 ? View.VISIBLE : View.GONE);
            }

            @Override
            public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    startActivityForResult(p.createIntent(), 1);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });

        web.setDownloadListener(new android.webkit.DownloadListener() {
            @Override
            public void onDownloadStart(String url, String ua, String cd, String mime, long len) {
                if (url != null && url.startsWith("http")) openExternal(Uri.parse(url));
                else toast("Скачивание этого файла здесь не поддерживается");
            }
        });
    }

    // ---------- панель аккаунтов ----------
    void buildPanel() {
        panelList.removeAllViews();
        holders.clear();

        TextView head = tv("Аккаунты", 22, TXT, true);
        panelList.addView(head);

        Button add = btn("＋ Добавить аккаунт", ACC, 0, 0xFF111111);
        add.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        add.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        alp.topMargin = dp(12); alp.bottomMargin = dp(12);
        panelList.addView(add, alp);
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { addAccount(); }
        });

        for (final Acct a : accts) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            boolean act = a.id.equals(activeId);
            card.setBackground(rr(act ? SEL : PANEL, act ? ACC : LINE, 10));

            TextView name = tv(a.name + (act ? "  ●" : ""), 18, TXT, true);
            card.addView(name);

            Holder hd = new Holder();
            hd.id = a.id;
            hd.status = tv("", 14, OK, true);
            hd.u1 = tv("", 12, DIM, false);
            hd.u2 = tv("", 12, DIM, false);
            hd.u3 = tv("", 12, DIM, false);
            card.addView(hd.status);
            card.addView(hd.u1);
            card.addView(hd.u2);
            card.addView(hd.u3);
            holders.add(hd);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(10), 0, 0);
            Button open = btn(act ? "Открыт" : "Открыть", act ? SEL : BG, ACC, ACC);
            Button tm = btn("⏱", BG, LINE, TXT);
            Button rn = btn("✎", BG, LINE, TXT);
            Button dl = btn("✕", BG, LINE, TXT);
            LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, dp(42), 1f);
            l1.rightMargin = dp(6);
            row.addView(open, l1);
            LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(dp(46), dp(42));
            l2.rightMargin = dp(6);
            row.addView(tm, l2);
            LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(dp(46), dp(42));
            l3.rightMargin = dp(6);
            row.addView(rn, l3);
            row.addView(dl, new LinearLayout.LayoutParams(dp(46), dp(42)));
            card.addView(row);

            open.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchTo(a.id, null); }
            });
            tm.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { timerDialog(a); }
            });
            rn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { renameDialog(a); }
            });
            dl.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { deleteDialog(a); }
            });

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = dp(10);
            panelList.addView(card, clp);
        }

        Button hand = btn("⇄ Подхватить чат на другом аккаунте", BG, ACC, ACC);
        hand.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        hlp.topMargin = dp(6);
        panelList.addView(hand, hlp);
        hand.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { handoffDialog(); }
        });

        TextView hint = tv("Вход через Google в окне приложения часто блокируется. Входи по e-mail и коду из письма.", 12, DIM, false);
        hint.setPadding(0, dp(14), 0, 0);
        panelList.addView(hint);

        updateHolders();
    }

    void updateHolders() {
        long now = System.currentTimeMillis();
        for (Holder hd : holders) {
            Acct a = find(hd.id);
            if (a == null) continue;
            if (a.until > now) {
                hd.status.setText("Лимит: ещё " + hms(a.until - now));
                hd.status.setTextColor(WAIT);
            } else {
                hd.status.setText("Доступен");
                hd.status.setTextColor(OK);
            }
            hd.u1.setText(""); hd.u2.setText(""); hd.u3.setText("");
            hd.u2.setTextColor(DIM);
            if (a.fivePct < 0) {
                hd.u1.setText(a.usageErr != null && a.id.equals(activeId)
                        ? "Нет данных о лимите (войди в аккаунт)"
                        : "Расход лимита появится после открытия аккаунта");
                continue;
            }
            hd.u1.setText("5 ч: потрачено " + Math.round(a.fivePct) + "% · осталось " + Math.round(100 - a.fivePct) + "%"
                    + (a.fiveResets > now ? " · сброс через " + hm(a.fiveResets - now) : ""));
            if (a.fivePct < 100 && a.rate >= 0) {
                if (a.rate < 0.3) {
                    hd.u2.setText("Сейчас почти не тратится");
                } else {
                    String t = "Темп ≈ " + (a.rate >= 10 ? String.valueOf(Math.round(a.rate)) : String.format(Locale.US, "%.1f", a.rate)) + "%/ч";
                    if (a.etaMs >= 0) {
                        long eta = Math.max(0, a.etaMs - (now - a.usageT));
                        t += " · хватит ещё на ~" + hm(eta);
                        if (a.fiveResets > now && eta < a.fiveResets - now) hd.u2.setTextColor(WAIT);
                    }
                    hd.u2.setText(t);
                }
            }
            if (a.weekPct >= 0) {
                hd.u3.setText("Неделя: " + Math.round(a.weekPct) + "%"
                        + (a.weekResets > now ? " · сброс через " + dh(a.weekResets - now) : ""));
            }
            if (a.usageT > 0 && !a.id.equals(activeId)) {
                hd.u3.setText(hd.u3.getText() + (hd.u3.getText().length() > 0 ? "\n" : "") + "Данные обновлены " + hm(now - a.usageT) + " назад");
            }
        }
    }

    void refreshToolbar() {
        Acct a = find(activeId);
        if (a == null) return;
        long now = System.currentTimeMillis();
        tTitle.setText(a.name);
        String s = a.until > now ? "Лимит: ещё " + hms(a.until - now) : "Доступен";
        if (a.fivePct >= 0) s += " · 5 ч: " + Math.round(a.fivePct) + "%";
        tSub.setText(s);
        tSub.setTextColor(a.until > now ? WAIT : OK);
    }

    // ---------- действия над аккаунтами ----------
    void addAccount() {
        Acct a = new Acct();
        a.id = "a" + System.currentTimeMillis();
        a.name = "Аккаунт " + (accts.size() + 1);
        accts.add(a);
        save();
        switchTo(a.id, null);
    }

    void timerDialog(final Acct a) {
        final String[] items = {"5 часов", "4 часа", "3 часа", "2 часа", "1 час", "30 минут", "Снять таймер"};
        final long[] mins = {300, 240, 180, 120, 60, 30, 0};
        dlg().setTitle("Таймер: " + a.name).setItems(items, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                a.until = mins[which] == 0 ? 0 : System.currentTimeMillis() + mins[which] * 60000L;
                a.auto = false;
                save();
                updateHolders();
                refreshToolbar();
            }
        }).show();
    }

    void renameDialog(final Acct a) {
        final EditText et = new EditText(this);
        et.setText(a.name);
        et.setSelectAllOnFocus(true);
        dlg().setTitle("Название аккаунта").setView(et)
                .setPositiveButton("Ок", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String n = et.getText().toString().trim();
                        if (n.length() > 0) {
                            a.name = n;
                            save();
                            buildPanel();
                            refreshToolbar();
                        }
                    }
                }).setNegativeButton("Отмена", null).show();
    }

    void deleteDialog(final Acct a) {
        if (accts.size() < 2) {
            toast("Нельзя удалить последний аккаунт");
            return;
        }
        dlg().setTitle("Удалить «" + a.name + "»?")
                .setMessage("Вход в этот аккаунт на телефоне будет забыт.")
                .setPositiveButton("Удалить", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (a.id.equals(activeId)) {
                            Acct other = null;
                            for (Acct x : accts) if (x != a) { other = x; break; }
                            if (other != null) switchTo(other.id, null);
                        }
                        accts.remove(a);
                        save();
                        buildPanel();
                    }
                }).setNegativeButton("Отмена", null).show();
    }

    // ---------- переключение: подмена cookie ----------
    String readCookies() {
        String c = CookieManager.getInstance().getCookie(SITE);
        return c == null ? "" : c;
    }

    void saveActiveCookies() {
        Acct cur = find(activeId);
        if (cur == null) return;
        String c = readCookies();
        if (c.length() > 0) {
            cur.cookies = c;
            save();
        }
        lastCookieSave = System.currentTimeMillis();
    }

    void switchTo(final String id, final String afterUrl) {
        final Acct nxt = find(id);
        if (nxt == null) return;
        panel.setVisibility(View.GONE);
        if (id.equals(activeId) && afterUrl == null) return;

        Acct cur = find(activeId);
        if (cur != null && !id.equals(activeId)) cur.cookies = readCookies();
        activeId = id;
        save();
        samples.clear();
        pollSoon = false;

        final CookieManager cm = CookieManager.getInstance();
        cm.removeAllCookies(new ValueCallback<Boolean>() {
            @Override public void onReceiveValue(Boolean ok) {
                if (nxt.cookies != null && nxt.cookies.length() > 0) {
                    for (String c : nxt.cookies.split(";\\s*")) {
                        if (c.indexOf('=') > 0) cm.setCookie(SITE, c.trim() + "; Path=/; Secure; Max-Age=31536000");
                    }
                }
                cm.flush();
                WebStorage.getInstance().deleteAllData();
                web.clearCache(true);
                web.loadUrl(afterUrl != null ? afterUrl : SITE);
                web.clearHistory();
                buildPanel();
                refreshToolbar();
            }
        });
    }

    // ---------- расход лимита ----------
    boolean onSite() {
        String u = web.getUrl();
        return u != null && u.startsWith(SITE);
    }

    void pollUsage() {
        lastPoll = System.currentTimeMillis();
        if (onSite()) web.evaluateJavascript(asset("usage.js"), null);
    }

    void handleUsage(String json) {
        Acct a = find(activeId);
        if (a == null) return;
        try {
            JSONObject o = new JSONObject(json);
            double fp = o.optDouble("fp", -1), wp = o.optDouble("wp", -1);
            long fr = o.optLong("fr", 0), wr = o.optLong("wr", 0);
            long now = System.currentTimeMillis();
            a.fivePct = fp; a.fiveResets = fr; a.weekPct = wp; a.weekResets = wr;
            a.usageT = now; a.usageErr = null; a.rate = -1; a.etaMs = -1;

            if (fp >= 0) {
                for (Iterator<double[]> it = samples.iterator(); it.hasNext();) {
                    double[] s = it.next();
                    if (fr == 0 || Math.abs(s[2] - fr) >= 120000) it.remove();
                }
                samples.add(new double[]{now, fp, fr});
                while (samples.size() > 60) samples.remove(0);

                double[] first = null, last = samples.get(samples.size() - 1);
                for (double[] s : samples) {
                    if (now - s[0] <= 30 * 60000L) { first = s; break; }
                }
                double dhrs = first == null ? 0 : (last[0] - first[0]) / 3600000.0;
                if (dhrs >= 0.1) {
                    a.rate = Math.max(0, (last[1] - first[1]) / dhrs);
                } else if (fr > 0 && fp > 0) {
                    double el = (now - (fr - 5 * 3600000L)) / 3600000.0;
                    if (el > 0.05) a.rate = fp / el;
                }
                if (a.rate > 0.3 && fp < 100) a.etaMs = (long) ((100 - fp) / a.rate * 3600000.0);
            }

            long best = 0;
            if (fp >= 99.5 && fr > now) best = Math.max(best, fr);
            if (wp >= 99.5 && wr > now) best = Math.max(best, wr);
            if (best > 0) {
                a.until = best;
                a.auto = true;
            } else if (a.auto) {
                a.until = 0;
                a.auto = false;
            }
            save();
            updateHolders();
            refreshToolbar();
        } catch (Exception e) { /* ignore */ }
    }

    // ---------- «Подхватить чат» ----------
    void handoffDialog() {
        final List<Acct> others = new ArrayList<>();
        for (Acct a : accts) if (!a.id.equals(activeId)) others.add(a);
        if (others.isEmpty()) {
            toast("Сначала добавь второй аккаунт");
            return;
        }
        long now = System.currentTimeMillis();
        String[] items = new String[others.size()];
        for (int i = 0; i < items.length; i++) {
            Acct a = others.get(i);
            items[i] = a.name + (a.until > now ? "  (лимит ещё " + hm(a.until - now) + ")" : "  (доступен)");
        }
        dlg().setTitle("Подхватить чат на…").setItems(items, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                startHandoff(others.get(which).id);
            }
        }).show();
    }

    void startHandoff(String targetId) {
        String u = web.getUrl();
        if (u == null || !u.startsWith(SITE) || !u.contains("/chat/")) {
            panel.setVisibility(View.GONE);
            toast("Сначала открой чат, который нужно перенести");
            return;
        }
        handoffTarget = targetId;
        panel.setVisibility(View.GONE);
        toast("Читаю чат…");
        web.evaluateJavascript(asset("chat.js"), null);
    }

    void handleChat(String text) {
        if (text == null || text.trim().length() < 20) {
            toast("Не нашёл переписку. Открой нужный чат и попробуй снова.");
            return;
        }
        String note = "";
        if (text.length() > MAX_CHARS) {
            text = text.substring(text.length() - MAX_CHARS);
            note = "(Начало переписки обрезано из-за размера, ниже — последняя часть.)\n";
        }
        pendingPrompt = "Это продолжение разговора из другого аккаунта: там закончился лимит. Ниже вся переписка. "
                + "Прочитай её и продолжи ровно с того места, где остановились: доделай последний незавершённый ответ или задачу. "
                + "Ничего заново не пересказывай.\n" + note + "\n=== ПЕРЕПИСКА ===\n" + text
                + "\n=== КОНЕЦ ПЕРЕПИСКИ ===\n\nПродолжай.";
        handoffArmed = true;
        toast("Переношу чат…");
        switchTo(handoffTarget, SITE + "/new");
    }

    // ---------- такт раз в секунду ----------
    void tick() {
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (Acct a : accts) {
            if (a.until > 0 && a.until <= now) {
                a.until = 0;
                a.auto = false;
                changed = true;
                toast("Лимит сброшен: " + a.name);
            }
        }
        if (changed) save();
        if (pollSoon && now - pageDoneAt > 2500) {
            pollSoon = false;
            pollUsage();
        } else if (now - lastPoll > 60000 && onSite()) {
            pollUsage();
        }
        if (now - lastCookieSave > 30000) saveActiveCookies();
        refreshToolbar();
        if (panel.getVisibility() == View.VISIBLE) updateHolders();
    }

    // ---------- мост JS → Java ----------
    class Bridge {
        @JavascriptInterface
        public void onUsage(final String json) {
            h.post(new Runnable() { @Override public void run() { handleUsage(json); } });
        }

        @JavascriptInterface
        public void onUsageError(final String err) {
            h.post(new Runnable() {
                @Override public void run() {
                    Acct a = find(activeId);
                    if (a != null) {
                        a.usageErr = err;
                        updateHolders();
                    }
                }
            });
        }

        @JavascriptInterface
        public void onChat(final String text) {
            h.post(new Runnable() { @Override public void run() { handleChat(text); } });
        }

        @JavascriptInterface
        public void onHandoff(final String res) {
            h.post(new Runnable() {
                @Override public void run() {
                    if ("ok".equals(res)) toast("Чат перенесён, Claude продолжает");
                    else if ("nofield".equals(res)) toast("На втором аккаунте нет входа: войди в него и повтори перенос");
                    else if ("nosend".equals(res)) toast("Текст вставлен, нажми «Отправить» сам");
                    else toast("Не получилось перенести чат");
                }
            });
        }
    }
}
