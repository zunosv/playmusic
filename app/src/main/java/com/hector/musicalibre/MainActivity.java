package com.hector.musicalibre;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.json.JSONObject;

public class MainActivity extends Activity {
    static MainActivity inst;
    static final String HOST = "com.hector.musicalibre";
    static final String HOME = "https://" + HOST + "/";
    WebView web;
    NetworkFilter filter;
    boolean ready, starting;
    String pending, title, artist;
    boolean playing;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        inst = this;
        filter = new NetworkFilter(this);
        getWindow().setStatusBarColor(0xff170e13);
        getWindow().setNavigationBarColor(0xff101012);
        web = new WebView(this);
        web.setBackgroundColor(0xff09090b);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (!r.isForMainFrame()) return !"https".equals(r.getUrl().getScheme());
                if (r.hasGesture() && "https".equals(r.getUrl().getScheme())) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW,r.getUrl())); }
                    catch (android.content.ActivityNotFoundException ignored) {}
                }
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) {
                    try {
                        if (HOME.equals(u.toString()))
                            return new WebResourceResponse("text/html","UTF-8",getAssets().open("home.html"));
                        if (("/search".equals(u.getPath()) || "/radio".equals(u.getPath())) && !r.isForMainFrame()
                                && r.getRequestHeaders().keySet().stream().anyMatch("X-PlayMusic"::equalsIgnoreCase))
                            return search(u.getQueryParameter("q"), "/radio".equals(u.getPath()));
                    } catch (IOException ignored) {}
                    return response("{}");
                }
                if (filter.isBlocked(u.getHost(),u.toString())) return response("");
                return null;
            }
            @Override public void onPageFinished(WebView v,String url) {
                if (HOME.equals(url)) { ready = true; deliver(); }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onReceivedTitle(WebView view,String value) {
                if (!HOME.equals(view.getUrl()) || value == null || !value.startsWith("{")) return;
                try {
                    JSONObject o = new JSONObject(value);
                    if (o.optBoolean("closed")) {
                        starting=false; title=null;
                        stopService(new Intent(MainActivity.this,MusicService.class));
                        return;
                    }
                    title = o.getString("title");
                    artist = o.getString("artist");
                    playing = o.getBoolean("playing");
                    if (playing && MusicService.inst == null && !starting) {
                        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != 0
                            && !getPreferences(0).getBoolean("asked",false)) {
                            getPreferences(0).edit().putBoolean("asked",true).apply();
                            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},1);
                        }
                        startForegroundService(new Intent(MainActivity.this,MusicService.class));
                        starting = true;
                    }
                    syncService();
                } catch (Exception ignored) {}
            }
        });
        pending = getIntent().getDataString();
        web.loadUrl(HOME);
    }

    void syncService() {
        if (MusicService.inst != null && title != null) {
            starting = false;
            MusicService.inst.update(title,artist,playing);
        }
    }

    WebResourceResponse response(String data) {
        return new WebResourceResponse("application/json","UTF-8",200,"OK",
            Collections.singletonMap("Cache-Control","no-store"),
            new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)));
    }

    // Only public catalog data is read. Never execute its HTML or scripts.
    WebResourceResponse search(String q, boolean radio) throws IOException {
        if (q == null || q.length() > 160) return response("{}");
        if (radio && !q.matches("[a-zA-Z0-9_-]{11}")) return response("{}");
        String endpoint = radio ? "watch?hl=es&v=" : "results?hl=es&search_query=";
        HttpURLConnection c = (HttpURLConnection)new URL(
            "https://www.youtube.com/"+endpoint+Uri.encode(q)).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(8000);
        c.setInstanceFollowRedirects(false);
        try {
            if (c.getResponseCode()!=200) return response("{}");
            try (Reader in = new InputStreamReader(c.getInputStream(),StandardCharsets.UTF_8)) {
                StringBuilder page = new StringBuilder();
                char[] buf = new char[8192];
                int n, start = -1, end;
                while (page.length()<4000000 && (n=in.read(buf))!=-1) {
                    int from = Math.max(0,page.length()-40);
                    page.append(buf,0,n);
                    if (start<0) {
                        int pos=page.indexOf("var ytInitialData =",from);
                        if (pos>=0) start=page.indexOf("{",pos);
                    }
                    if (start>=0 && (end=page.indexOf("</script>",Math.max(from,start)))>=0) {
                        int last=page.lastIndexOf("}",end);
                        if (last>start) return response(page.substring(start,last+1));
                        break;
                    }
                }
            }
        } finally { c.disconnect(); }
        return response("{}");
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        pending=i.getDataString();
        deliver();
    }
    void deliver() {
        if (ready && pending!=null) {
            web.evaluateJavascript("openLink("+JSONObject.quote(pending)+")",null);
            pending=null;
        }
    }
    void control(String c) {
        web.evaluateJavascript("control("+JSONObject.quote(c)+")",null);
    }
    @Override public void onBackPressed() {
        web.evaluateJavascript("back()",v->{if (!"true".equals(v)) moveTaskToBack(true);});
    }
    @Override protected void onDestroy() {
        inst=null;
        stopService(new Intent(this,MusicService.class));
        web.destroy();
        super.onDestroy();
    }
}
