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

public class MainActivity extends androidx.activity.ComponentActivity {
    NativePlayer ui;
    static MainActivity inst;
    final String HOST = BuildConfig.APPLICATION_ID;
     final String HOME = "https://" + HOST + "/";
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
        root=new android.widget.FrameLayout(this);
        root.addView(web,new android.widget.FrameLayout.LayoutParams(1,1));
        web.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        web.setFocusable(false);
        setContentView(root);
        ui=new NativePlayer(this);
        ui.mount(root);
        WebSettings s = web.getSettings();
        agent=s.getUserAgentString();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (!r.isForMainFrame()) return !"https".equals(r.getUrl().getScheme());
                if ("playmusic".equals(r.getUrl().getScheme()) && HOME.equals(v.getUrl()) &&
                        ("station".equals(r.getUrl().getHost())||"musicsearch".equals(r.getUrl().getHost()))){
                    v.post(()->{if(!isDestroyed())requestMusic(r.getUrl());});
                    return true;
                }
                if ("playmusic".equals(r.getUrl().getScheme()) && "mood".equals(r.getUrl().getHost())
                        && HOME.equals(v.getUrl())) {
                    v.post(()->{if(!isDestroyed())loadMood(r.getUrl());});
                    return true;
                }
                if ("playmusic".equals(r.getUrl().getScheme()) && "catalog".equals(r.getUrl().getHost())
                        && HOME.equals(v.getUrl())) {
                    v.post(()->{if(!isDestroyed())renderSearch(r.getUrl());});
                    return true;
                }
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
                        if ("/search".equals(u.getPath()) && !r.isForMainFrame()
                                && r.getRequestHeaders().keySet().stream().anyMatch("X-PlayMusic"::equalsIgnoreCase))
                            return search(u.getQueryParameter("q"));
                    } catch (UnknownHostException e) {return error("DNS");}
                    catch (SocketTimeoutException e) {return error("tiempo");}
                    catch (IOException e) {return error("conexion");}
                    return error("solicitud");
                }
                if (filter.isBlocked(u.getHost(),u.toString())) return response("");
                return null;
            }
            @Override public void onPageFinished(WebView v,String url) {
                if (HOME.equals(url)) { ready = true; ui.connected(); deliver(); }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onReceivedTitle(WebView view,String value) {
                if (HOME.equals(view.getUrl()) && value!=null && value.startsWith("native-"))ui.read();
            }
        });
        pending = getIntent().getDataString();
        web.loadUrl(HOME);
    }
    void publish(String t,String a,boolean active){
        if(t==null){
            starting=false;title=null;
            stopService(new Intent(this,MusicService.class));
            return;
        }
        title=t;artist=a;playing=active;
        try{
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
        } catch(Exception e){android.util.Log.w("PlayMusic","Notificación no disponible",e);}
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

    private volatile String agent;
    private WebView moodView;
    private int moodTicket;
    private String moodScript;
    private android.widget.FrameLayout root;

    private boolean reusable;
    private void releaseMood(){
        WebView old=moodView;
        moodView=null;
        reusable=false;
        if(old!=null){
            root.removeView(old);
            old.stopLoading();
            old.destroy();
        }
    }
    void finishMood(int ticket,String json){
        if(moodView==null||ticket!=moodTicket)return;
        moodTicket=0;
        WebView old=moodView;
        if(!reusable||!json.startsWith("[{"))releaseMood();
        else handler.postDelayed(()->{
            if(moodView==old&&moodTicket==0)releaseMood();
        },12000);
        web.evaluateJavascript("catalogDone("+ticket+","+JSONObject.quote(json)+")",null);
    }

    void loadMood(Uri request){
        String name=request.getQueryParameter("q");
        int ticket;
        try{ticket=Integer.parseInt(request.getQueryParameter("id"));}catch(Exception e){return;}
        if(name==null||name.length()>40||ticket<=0)return;
        if(moodView!=null&&moodTicket!=0)finishMood(moodTicket,"[]");
        if(moodView!=null&&reusable){
            moodTicket=ticket;
            readMood(moodView,ticket,name,false,0);
            handler.postDelayed(()->finishMood(ticket,"[]"),23000);
            return;
        }
        reusable=true;
        moodTicket=ticket;
        WebView v=new WebView(this);
        moodView=v;
        v.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        v.setFocusable(false);
        v.setClickable(false);
        root.addView(v,0,new android.widget.FrameLayout.LayoutParams(-1,-1));
        try(BufferedReader reader=new BufferedReader(new InputStreamReader(getAssets().open("moods.js"),StandardCharsets.UTF_8))){
            StringBuilder code=new StringBuilder();
            String line;
            while((line=reader.readLine())!=null)code.append(line).append('\n');
            moodScript=code.toString();
        }catch(IOException e){finishMood(ticket,"[]");return;}
        WebSettings settings=v.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setBlockNetworkImage(true);
        v.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){
                return r.isForMainFrame() && !r.getUrl().toString().startsWith("https://music.youtube.com/");
            }
        });
        v.loadUrl("https://music.youtube.com/?hl=es");
        handler.postDelayed(()->readMood(v,ticket,name,false,0),350);
        handler.postDelayed(()->finishMood(ticket,"[]"),23000);
    }

    void readMood(WebView v,int ticket,String name,boolean playlist,int attempt){
        if(moodView!=v||ticket!=moodTicket)return;
        String url=v.getUrl();
        if(url==null||!url.startsWith("https://music.youtube.com/")||
                (playlist&&!url.contains("/playlist?"))){
            handler.postDelayed(()->readMood(v,ticket,name,playlist,attempt),450);
            return;
        }
        String script="("+moodScript+")("+JSONObject.quote(name)+","+playlist+","+attempt+")";
        v.evaluateJavascript(script,json->{
            if(moodView!=v||ticket!=moodTicket)return;
            if(json!=null&&json.startsWith("[{")){finishMood(ticket,json);return;}
            if("\"missing\"".equals(json)){finishMood(ticket,"[]");return;}
            if(!playlist&&"\"reload\"".equals(json)){
                v.loadUrl("https://music.youtube.com/?hl=es");
                handler.postDelayed(()->readMood(v,ticket,name,false,0),850);
                return;
            }
            if(!playlist&&json!=null&&json.matches("\"[A-Za-z0-9_-]{10,100}\"")){
                reusable=false;
                v.loadUrl("https://music.youtube.com/playlist?hl=es&list="+json.substring(1,json.length()-1));
                handler.postDelayed(()->readMood(v,ticket,name,true,0),900);
                return;
            }
            handler.postDelayed(()->readMood(v,ticket,name,playlist,attempt+1),attempt<6?320:650);
        });
    }

    private WebView catalogView;
    private int catalogTicket;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());

    private static boolean youtube(Uri url) {
        return "https".equals(url.getScheme()) && url.getPort()==-1 &&
            ("www.youtube.com".equals(url.getHost()) || "m.youtube.com".equals(url.getHost())
            || "youtube.com".equals(url.getHost()));
    }

    private WebResourceResponse error(String code) {
        return response("{\"error\":"+JSONObject.quote(code)+"}");
    }

    private final class MusicRequest {
        final int ticket;
        final String seed;
        final WebView view;
        String script;
        String previous="";
        boolean done;
        MusicRequest(int id,String track){
            ticket=id;
            seed=track;
            view=new WebView(MainActivity.this);
        }
        void start(String query){
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(getAssets().open("readMusic.js"),StandardCharsets.UTF_8))){
                StringBuilder code=new StringBuilder();
                String line;
                while((line=reader.readLine())!=null)code.append(line).append('\n');
                script="("+code+")("+JSONObject.quote(seed)+")";
            }catch(IOException e){finish("[]","formato");return;}
            view.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            view.setFocusable(false);
            view.setClickable(false);
            root.addView(view,0,new android.widget.FrameLayout.LayoutParams(-1,-1));
            WebSettings settings=view.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setAllowContentAccess(false);
            settings.setAllowFileAccess(false);
            settings.setDomStorageEnabled(true);
            settings.setBlockNetworkImage(true);
            settings.setMediaPlaybackRequiresUserGesture(true);
            view.setWebViewClient(new WebViewClient(){
                @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){
                    if(!r.isForMainFrame())return false;
                    if(r.getUrl().toString().startsWith("https://music.youtube.com/"))return false;
                    handler.post(()->finish("[]","redireccion"));
                    return true;
                }
                @Override public void onReceivedError(WebView v,WebResourceRequest r,WebResourceError e){
                    if(r.isForMainFrame())handler.post(()->finish("[]",e.getErrorCode()==ERROR_HOST_LOOKUP?"DNS":"conexion"));
                }
                @Override public void onReceivedHttpError(WebView v,WebResourceRequest r,WebResourceResponse e){
                    if(r.isForMainFrame())handler.post(()->finish("[]","HTTP "+e.getStatusCode()));
                }
            });
            String path=seed.isEmpty()?"search?hl=es&q="+Uri.encode(query):"watch?v="+seed+"&list=RDAMVM"+seed+"&hl=es";
            view.loadUrl("https://music.youtube.com/"+path);
            handler.postDelayed(this::read,550);
            handler.postDelayed(()->finish(previous.isEmpty()?"[]":previous,"sincola"),14500);
        }
        void read(){
            if(done)return;
            view.evaluateJavascript(script,json->{
                if(done)return;
                if(json!=null&&json.startsWith("[{")){
                    if(json.equals(previous)){finish(json,"");return;}
                    previous=json;
                }
                handler.postDelayed(this::read,500);
            });
        }
        void finish(String rows,String reason){
            if(done)return;
            done=true;
            if(this==radioPage)radioPage=null;
            if(this==searchPage)searchPage=null;
            root.removeView(view);
            view.stopLoading();
            view.destroy();
            if(!isDestroyed())web.evaluateJavascript("catalogDone("+ticket+","+JSONObject.quote(rows)+","+JSONObject.quote(reason)+")",null);
        }
    }
    private MusicRequest radioPage,searchPage;
    void requestMusic(Uri uri){
        String query=uri.getQueryParameter("q");
        int ticket;
        try{ticket=Integer.parseInt(uri.getQueryParameter("id"));}catch(Exception e){return;}
        if(ticket<=0||query==null||query.length()>160)return;
        if("station".equals(uri.getHost())){
            if(!query.matches("[a-zA-Z0-9_-]{11}"))return;
            if(radioPage!=null)radioPage.finish("[]","");
            radioPage=new MusicRequest(ticket,query);
            radioPage.start(query);
        }else{
            if(searchPage!=null)searchPage.finish("[]","");
            searchPage=new MusicRequest(ticket,"");
            searchPage.start(query);
        }
    }

    WebResourceResponse search(String q) throws IOException {
        if (q==null || q.length()>160) return error("consulta");
        URL url=new URL("https://www.youtube.com/results?hl=es&search_query="+Uri.encode(q));
        for(int attempt=0;attempt<4;attempt++) {
            HttpURLConnection c=(HttpURLConnection)url.openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(7500);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent",agent);
            c.setRequestProperty("Accept-Language","es,en;q=0.7");
            try {
                int code=c.getResponseCode();
                if(code>=300 && code<400 && c.getHeaderField("Location")!=null){
                    url=new URL(url,c.getHeaderField("Location"));
                    if(!youtube(Uri.parse(url.toString())))return error("redireccion");
                    continue;
                }
                if(code!=200)return error("HTTP "+code);
                try(Reader input=new InputStreamReader(c.getInputStream(),StandardCharsets.UTF_8)){
                    char[] block=new char[16384];
                    StringBuilder html=new StringBuilder();
                    int n;
                    while(html.length()<5000000 && (n=input.read(block))!=-1){
                        int offset=Math.max(0,html.length()-10);
                        html.append(block,0,n);
                        if(html.indexOf("</script>",offset)>=0 && html.indexOf("ytInitialData")>=0){
                            String data=initialData(html);
                            if(data!=null)return response(data);
                        }
                    }
                    String data=initialData(html);
                    return data==null?error("formato"):response(data);
                }
            } finally { c.disconnect(); }
        }
        return error("redireccion");
    }

    static final java.util.regex.Pattern INITIAL=java.util.regex.Pattern.compile(
        "(?:window\\s*\\[\\s*['\"]ytInitialData['\"]\\s*\\]|\\bytInitialData)\\s*=\\s*\\{");
    static String initialData(CharSequence html){
        java.util.regex.Matcher m=INITIAL.matcher(html);
        while(m.find()){
            int begin=m.end()-1,depth=0;
            boolean quote=false,escape=false;
            for(int i=begin;i<html.length();i++){
                char ch=html.charAt(i);
                if(escape){escape=false;continue;}
                if(quote&&ch=='\\'){escape=true;continue;}
                if(ch=='"'){quote=!quote;continue;}
                if(quote)continue;
                if(ch=='{')depth++;
                if(ch=='}'&&--depth==0){
                    String data=html.subSequence(begin,i+1).toString();
                    if(data.contains("\"contents\""))return data;
                    break;
                }
            }
        }
        return null;
    }

    // When initial HTML has no catalog, read visible search links after the page renders.
    // No JavaScript interface, credentials or local files are exposed to this page.
    private static final String READ_LINKS="""
        (()=>{
          const rows=[],seen=new Set();
          for(const a of document.querySelectorAll('a[href*="watch?"]')){
            const id=new URL(a.href,location.href).searchParams.get('v');
            if(!/^[a-zA-Z0-9_-]{11}$/.test(id||'')||seen.has(id))continue;
            const card=a.closest('ytm-video-with-context-renderer,ytm-compact-video-renderer,ytd-video-renderer,yt-lockup-view-model,ytm-media-item');
            const title=(card?.querySelector('h3,h4,#video-title')?.textContent||a.title||a.textContent||a.getAttribute('aria-label')||'').trim();
            if(!title||/^[0-9:]+$/.test(title))continue;
            const artist=card?.querySelector('ytd-channel-name,.yt-core-attributed-string--link-inherit-color,a[href^="/@"]')?.textContent||'YouTube';
            rows.push({id,title:title.slice(0,180),artist:artist.trim().slice(0,90)});
            seen.add(id);if(rows.length>=27)break;
          }
          return rows
        })()
        """;

    void renderSearch(Uri request){
        String query=request.getQueryParameter("q");
        int ticket;
        try{ticket=Integer.parseInt(request.getQueryParameter("id"));}catch(Exception e){return;}
        if(query==null||query.length()>160||ticket<=0)return;
        if(catalogView!=null)finishCatalog(catalogTicket,"[]");
        catalogTicket=ticket;
        WebView v=new WebView(this);
        catalogView=v;
        v.getSettings().setJavaScriptEnabled(true);
        v.getSettings().setAllowFileAccess(false);
        v.getSettings().setAllowContentAccess(false);
        v.getSettings().setBlockNetworkImage(true);
        v.getSettings().setMediaPlaybackRequiresUserGesture(true);
        v.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){
                return !youtube(r.getUrl());
            }
            @Override public void onPageFinished(WebView w,String url){
                if(w==catalogView && youtube(Uri.parse(url)))readLinks(w,ticket,0);
            }
        });
        v.loadUrl("https://m.youtube.com/results?hl=es&search_query="+Uri.encode(query));
        handler.postDelayed(()->finishCatalog(ticket,"[]"),10500);
    }
    void readLinks(WebView v,int ticket,int count){
        if(v!=catalogView)return;
        v.evaluateJavascript(READ_LINKS,json->{
            if(v!=catalogView)return;
            if(json!=null&&json.startsWith("[{"))finishCatalog(ticket,json);
            else if(count<5)handler.postDelayed(()->readLinks(v,ticket,count+1),650);
            else finishCatalog(ticket,"[]");
        });
    }
    void finishCatalog(int ticket,String rows){
        if(ticket!=catalogTicket||catalogView==null)return;
        WebView old=catalogView;
        catalogView=null;
        old.stopLoading();
        old.destroy();
        web.evaluateJavascript("catalogDone("+ticket+","+JSONObject.quote(rows)+")",null);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        pending=i.getDataString();
        deliver();
    }
    void deliver() {
        if (ready && pending!=null) {
            ui.link(pending);
            pending=null;
        }
    }
    void control(String c) {
        ui.control(c);
    }
    @Override protected void onPause(){
        if(ready)web.evaluateJavascript("setForeground(false)",null);
        super.onPause();
    }
    @Override protected void onResume(){
        super.onResume();
        if(ready)web.evaluateJavascript("setForeground(true)",null);
    }
    @Override protected void onDestroy() {
        if(radioPage!=null)radioPage.finish("[]","");
        if(searchPage!=null)searchPage.finish("[]","");
        handler.removeCallbacksAndMessages(null);
        if(moodView!=null){root.removeView(moodView);moodView.destroy();moodView=null;}
        if(catalogView!=null){catalogView.destroy();catalogView=null;}
        inst=null;
        stopService(new Intent(this,MusicService.class));
        ui.dispose();
        root.removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
