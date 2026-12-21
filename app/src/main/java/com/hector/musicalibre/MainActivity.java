package com.hector.musicalibre;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    static MainActivity inst;
    static final String HOME = "file:///android_asset/home.html";
    static final int C1 = 0xFF121212, C2 = 0xFF242424, C3 = 0xFF303030, C4 = 0xFF1DB954, C5 = 0xFF1ED760;

    // Mantiene la página "visible" para que el audio no se pause con la pantalla apagada
    static final String VIS_JS = """
        (()=>{if(window.__mlVis)return;window.__mlVis=1;
        try{Object.defineProperty(document,'hidden',{get:()=>false});
        Object.defineProperty(document,'visibilityState',{get:()=>'visible'});}catch(e){}
        ['visibilitychange','webkitvisibilitychange'].forEach(n=>document.addEventListener(n,e=>e.stopImmediatePropagation(),true));
        })();
        """;

    // Lee qué está sonando (título, artista, si reproduce)
    static final String STATE_JS = """
        (()=>{const m=navigator.mediaSession&&navigator.mediaSession.metadata;
        const v=document.querySelector('video')||document.querySelector('audio');
        return {t:(m&&m.title)||document.title,a:(m&&m.artist)||'',p:!!(v&&!v.paused&&!v.ended),h:!!v};})()
        """;

    static final String SEL_NEXT = ".next-button, .ytp-next-button, .skipControl__next, button[aria-label='Next'], button[aria-label='Next song'], button[aria-label='Siguiente']";
    static final String SEL_PREV = ".previous-button, .ytp-prev-button, .skipControl__previous, button[aria-label='Previous'], button[aria-label='Previous song'], button[aria-label='Anterior']";
    static final String MEDIA = "const v=document.querySelector('video')||document.querySelector('audio');";

    TextView now; ImageButton play; boolean playingNow;
    WebView web;
    WebChromeClient chrome;
    EditText addr;
    TextView shieldTxt;
    ProgressBar progress;
    FrameLayout root;
    View customView;
    WebChromeClient.CustomViewCallback customCb;
    NetworkFilter filter;
    final java.util.concurrent.atomic.AtomicInteger blocked = new java.util.concurrent.atomic.AtomicInteger();
    final java.util.concurrent.atomic.AtomicBoolean pending = new java.util.concurrent.atomic.AtomicBoolean();
    boolean serviceStarted = false;
    final Handler ui = new Handler(Looper.getMainLooper());

    int generation;
    final Runnable poll = new Runnable() {
        @Override public void run() {
            int page = generation;
            web.evaluateJavascript(STATE_JS, v -> {
                if (page != generation || isDestroyed()) return;
                int delay = 5000;
                if (v != null && v.startsWith("{")) {
                    try {
                        JSONObject o = new JSONObject(v);
                        if (o.optBoolean("h")) delay = 2500;
                        onMedia(o.optBoolean("h"), o.optBoolean("p"), o.optString("t"), o.optString("a"));
                    } catch (Exception ignored) {}
                }
                ui.postDelayed(this, delay);
            });
        }
    };

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    GradientDrawable rr(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radiusDp));
        return g;
    }

    ImageButton ib(int res) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(res);
        b.setColorFilter(C5);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x4420DBC1), null, null));
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        return b;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        inst = this;
        filter = new NetworkFilter(this);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(C1);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(C1);
        bar.setPadding(dp(4), dp(6), dp(10), dp(6));

        ImageButton bk = ib(R.drawable.ic_back), rl = ib(R.drawable.ic_reload), hm = ib(R.drawable.ic_home);

        addr = new EditText(this);
        addr.setSingleLine(true);
        addr.setHint("Busca o escribe una dirección");
        addr.setHintTextColor(0x99FFFFFF & 0x00FFFFFF | 0x99000000 | (C4 & 0x00FFFFFF));
        addr.setTextColor(Color.WHITE);
        addr.setTextSize(14);
        addr.setBackground(rr(C2, 22));
        addr.setPadding(dp(14), 0, dp(14), 0);
        addr.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0);
        addr.setCompoundDrawableTintList(ColorStateList.valueOf(C4));
        addr.setCompoundDrawablePadding(dp(8));
        addr.setImeOptions(EditorInfo.IME_ACTION_GO);
        addr.setSelectAllOnFocus(true);

        LinearLayout pill = new LinearLayout(this);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(rr(C3, 16));
        pill.setPadding(dp(8), dp(5), dp(10), dp(5));
        ImageView sh = new ImageView(this);
        sh.setImageResource(R.drawable.ic_shield);
        sh.setColorFilter(C5);
        shieldTxt = new TextView(this);
        shieldTxt.setText("0");
        shieldTxt.setTextColor(C5);
        shieldTxt.setTextSize(12);
        shieldTxt.setPadding(dp(4), 0, 0, 0);
        pill.addView(sh);
        pill.addView(shieldTxt);

        bar.addView(bk); bar.addView(rl); bar.addView(hm);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(0, dp(42), 1);
        alp.setMargins(dp(4), 0, dp(8), 0);
        bar.addView(addr, alp);
        bar.addView(pill);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(C5));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(C1));
        progress.setVisibility(View.GONE);

        web = new WebView(this);
        web.setBackgroundColor(C1);
        col.addView(bar, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));
        col.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout mini = new LinearLayout(this);
        mini.setGravity(Gravity.CENTER_VERTICAL);
        mini.setPadding(dp(12),dp(6),dp(8),dp(6));
        mini.setBackgroundColor(C2);
        now = new TextView(this); now.setText("Nada en reproducción"); now.setTextColor(Color.WHITE);
        now.setMaxLines(2);
        mini.addView(now,new LinearLayout.LayoutParams(0,dp(48),1));
        ImageButton previous = ib(R.drawable.ic_prev), next = ib(R.drawable.ic_next);
        play = ib(R.drawable.ic_play);
        previous.setContentDescription("Anterior"); next.setContentDescription("Siguiente"); play.setContentDescription("Reproducir o pausar");
        previous.setOnClickListener(v -> control("prev")); next.setOnClickListener(v -> control("next"));
        play.setOnClickListener(v -> control(playingNow ? "pause" : "play"));
        mini.addView(previous); mini.addView(play); mini.addView(next); col.addView(mini);
        LinearLayout nav = new LinearLayout(this);
        nav.setBackgroundColor(C1);
        String[] labels = {"Inicio","Buscar","Biblioteca"};
        for(int i=0;i<labels.length;i++){
          final int tab=i; TextView item=new TextView(this); item.setText(labels[i]); item.setTextColor(Color.WHITE); item.setGravity(Gravity.CENTER);
          nav.addView(item,new LinearLayout.LayoutParams(0,dp(52),1));
          item.setOnClickListener(v -> { if(tab==0) web.loadUrl(HOME); else if(tab==1){addr.requestFocus(); ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(addr,InputMethodManager.SHOW_IMPLICIT);} else web.loadUrl("https://music.youtube.com/library"); });
        }
        col.addView(nav);
        root = new FrameLayout(this);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setUserAgentString(s.getUserAgentString().replace("; wv", "").replace("Version/4.0 ", ""));
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (filter.isBlocked(u.getHost(), u.toString())) {
                    blocked.incrementAndGet();
                    if (pending.compareAndSet(false, true)) {
                        ui.postDelayed(() -> { pending.set(false); shieldTxt.setText(String.valueOf(blocked.get())); }, 400);
                    }
                    return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                }
                return null;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String sc = r.getUrl().getScheme();
                return !("http".equals(sc) || "https".equals(sc) || "file".equals(sc));
            }
            @Override public void onPageStarted(WebView v, String url, Bitmap f) {
                generation++;
                ui.removeCallbacks(poll);
                if (HOME.equals(url)) {
                    onMedia(false, false, "Música Libre", "");
                } else {
                    ui.postDelayed(poll, 1000);
                }
                v.evaluateJavascript(VIS_JS, null);
                showUrl(url);
            }
            @Override public void onPageFinished(WebView v, String url) {
                v.evaluateJavascript(VIS_JS, null);
                if (url != null && isYouTube(url)) v.evaluateJavascript(NetworkFilter.SCRIPT, null);
                showUrl(url);
            }
        });

        chrome = new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) {
                progress.setProgress(p);
                progress.setVisibility(p < 100 ? View.VISIBLE : View.GONE);
            }
            @Override public void onShowCustomView(View v, CustomViewCallback cb) {
                if (customView != null) { cb.onCustomViewHidden(); return; }
                customView = v; customCb = cb;
                root.addView(v, new FrameLayout.LayoutParams(-1, -1));
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
            @Override public void onHideCustomView() {
                if (customView == null) return;
                root.removeView(customView);
                customView = null;
                customCb.onCustomViewHidden();
                getWindow().getDecorView().setSystemUiVisibility(0);
            }
        };
        web.setWebChromeClient(chrome);

        bk.setOnClickListener(v -> { if (web.canGoBack()) web.goBack(); });
        rl.setOnClickListener(v -> web.reload());
        hm.setOnClickListener(v -> web.loadUrl(HOME));
        addr.setOnEditorActionListener((v, id, e) -> {
            web.loadUrl(normalize(addr.getText().toString()));
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.hideSoftInputFromWindow(addr.getWindowToken(), 0);
            addr.clearFocus();
            web.requestFocus();
            return true;
        });

        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);

        Uri d = getIntent().getData();
        web.loadUrl(d != null ? d.toString() : HOME);

    }

    /** Se llama a intervalos adaptativos con lo que suena en la página. */
    void onMedia(boolean has, boolean playing, String t, String a) {
        playingNow=playing; if(now!=null) now.setText(has ? t + (a.isEmpty()?"":"\n"+a) : "Nada en reproducción"); if(play!=null) play.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        if (has && playing && !serviceStarted) {
            try { startForegroundService(new Intent(this, MusicService.class)); serviceStarted = true; } catch (Exception ignored) {}
        }
        if (MusicService.inst != null) MusicService.inst.update(t, a, playing);
    }

    /** Controles desde la notificación / pantalla de bloqueo. */
    void control(String c) {
        runOnUiThread(() -> {
            String js;
            switch (c) {
                case "play": js = "(()=>{" + MEDIA + "if(v)v.play();})()"; break;
                case "pause": js = "(()=>{" + MEDIA + "if(v)v.pause();})()"; break;
                case "next": js = "(()=>{const b=document.querySelector(\"" + SEL_NEXT + "\");if(b)b.click();})()"; break;
                case "prev": js = "(()=>{const b=document.querySelector(\"" + SEL_PREV + "\");if(b)b.click();else{" + MEDIA + "if(v)v.currentTime=0;}})()"; break;
                default: return;
            }
            web.evaluateJavascript(js, null);
        });
    }

    boolean isYouTube(String url) {
        String h = Uri.parse(url).getHost();
        return h != null && (h.equals("youtube.com") || h.endsWith(".youtube.com"));
    }
    void showUrl(String url) {
        if (addr.hasFocus()) return;
        addr.setText(url == null || url.startsWith("file:///android_asset") ? "" : url);
    }

    static final Pattern DOMAIN = Pattern.compile("^[\\w-]+(\\.[\\w-]+)+(:\\d+)?(/\\S*)?$");
    String normalize(String t) {
        t = t == null ? "" : t.trim();
        if (t.isEmpty()) return HOME;
        if (t.matches("(?i)^(https?)://.*")) return t;
        if (DOMAIN.matcher(t).matches()) return "https://" + t;
        return "https://music.youtube.com/search?q=" + Uri.encode(t);
    }

    @Override public void onBackPressed() {
        if (customView != null) chrome.onHideCustomView();
        else if (web.canGoBack()) web.goBack();
        else moveTaskToBack(true); // la música sigue; ciérrala desde la notificación
    }

    @Override protected void onDestroy() {
        generation++;
        ui.removeCallbacksAndMessages(null);
        inst = null;
        stopService(new Intent(this, MusicService.class));
        web.destroy();
        super.onDestroy();
    }
}
