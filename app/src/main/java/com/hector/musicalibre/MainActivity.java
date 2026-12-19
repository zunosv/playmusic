package com.hector.musicalibre;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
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
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    static final String HOME = "file:///android_asset/home.html";

    // Mantiene la página "visible" para que el audio no se pause con la pantalla apagada
    static final String VIS_JS = """
        (()=>{if(window.__mlVis)return;window.__mlVis=1;
        try{Object.defineProperty(document,'hidden',{get:()=>false});
        Object.defineProperty(document,'visibilityState',{get:()=>'visible'});}catch(e){}
        ['visibilitychange','webkitvisibilitychange'].forEach(n=>document.addEventListener(n,e=>e.stopImmediatePropagation(),true));
        })();
        """;

    // Salta y oculta anuncios de YouTube
    static final String YT_JS = """
        (()=>{if(window.__mlAd)return;window.__mlAd=1;
        const st=document.createElement('style');
        st.textContent='.ytp-ad-module,.ytp-ad-overlay-container,#masthead-ad,ytd-ad-slot-renderer,ytd-promoted-sparkles-web-renderer,ytd-display-ad-renderer,#player-ads,ytd-banner-promo-renderer,ytm-promoted-sparkles-web-renderer,.ad-container,ytm-companion-slot{display:none!important}';
        document.documentElement.appendChild(st);
        let muted=false;
        setInterval(()=>{
          const v=document.querySelector('video'),ad=document.querySelector('.ad-showing');
          if(ad&&v){muted=true;v.muted=true;if(isFinite(v.duration)&&v.duration>0)v.currentTime=v.duration}
          else if(muted&&v){v.muted=false;muted=false}
          const b=document.querySelector('.ytp-ad-skip-button,.ytp-skip-ad-button,.ytp-ad-skip-button-modern,.ytp-ad-skip-button-container button');
          if(b)b.click();
        },400)})();
        """;

    WebView web;
    WebChromeClient chrome;
    EditText addr;
    TextView shield;
    FrameLayout root;
    View customView;
    WebChromeClient.CustomViewCallback customCb;
    final Set<String> hosts = new HashSet<>();
    volatile int blocked = 0;
    volatile boolean pending = false;
    final Handler ui = new Handler(Looper.getMainLooper());

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    Button btn(String t) {
        Button b = new Button(this);
        b.setText(t); b.setTextColor(Color.WHITE); b.setTextSize(16);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setPadding(dp(8), 0, dp(8), 0);
        return b;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        loadHosts();

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(0xFF101010);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFF2B2B2B);
        bar.setPadding(dp(4), dp(2), dp(8), dp(2));

        Button bk = btn("◀"), rl = btn("⟳"), hm = btn("🏠");
        addr = new EditText(this);
        addr.setSingleLine(true);
        addr.setHint("Busca o escribe una dirección");
        addr.setHintTextColor(0xFF888888);
        addr.setTextColor(Color.WHITE);
        addr.setTextSize(14);
        addr.setImeOptions(EditorInfo.IME_ACTION_GO);
        addr.setSelectAllOnFocus(true);
        shield = new TextView(this);
        shield.setText("🛡 0");
        shield.setTextColor(0xFF1ED760);
        shield.setTextSize(12);
        shield.setPadding(dp(8), 0, 0, 0);

        bar.addView(bk); bar.addView(rl); bar.addView(hm);
        bar.addView(addr, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(shield);

        web = new WebView(this);
        col.addView(bar, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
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
                if (isBlocked(u.getHost(), u.toString())) {
                    blocked++;
                    if (!pending) {
                        pending = true;
                        ui.postDelayed(() -> { pending = false; shield.setText("🛡 " + blocked); }, 400);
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
                v.evaluateJavascript(VIS_JS, null);
                showUrl(url);
            }
            @Override public void onPageFinished(WebView v, String url) {
                v.evaluateJavascript(VIS_JS, null);
                if (url != null && url.contains("youtube.com")) v.evaluateJavascript(YT_JS, null);
                showUrl(url);
            }
        });

        chrome = new WebChromeClient() {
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
        try { startForegroundService(new Intent(this, MusicService.class)); } catch (Exception ignored) {}

        Uri d = getIntent().getData();
        web.loadUrl(d != null ? d.toString() : HOME);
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
        return "https://search.brave.com/search?q=" + Uri.encode(t);
    }

    void loadHosts() {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(getAssets().open("hosts.txt")))) {
            String l;
            while ((l = br.readLine()) != null) { l = l.trim(); if (!l.isEmpty() && !l.startsWith("#")) hosts.add(l); }
        } catch (Exception ignored) {}
    }

    boolean isBlocked(String host, String url) {
        if (host == null) return false;
        String h = host;
        while (true) {
            if (hosts.contains(h)) return true;
            int i = h.indexOf('.');
            if (i < 0) break;
            h = h.substring(i + 1);
        }
        return url.contains("/pagead/") || url.contains("/api/stats/ads") || url.contains("googleads.");
    }

    @Override public void onBackPressed() {
        if (customView != null) { chrome.onHideCustomView(); }
        else if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
}
