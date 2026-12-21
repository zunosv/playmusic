package com.hector.musicalibre;
import android.content.Context;
import java.io.*;
import java.util.*;
import java.util.Locale;
final class NetworkFilter {
 final Set<String> hosts = new HashSet<>();
 NetworkFilter(Context context) {
 try (BufferedReader br = new BufferedReader(new InputStreamReader(context.getAssets().open("hosts.txt")))) {
 String l; while ((l=br.readLine())!=null) { l=l.trim().toLowerCase(Locale.ROOT); if(!l.isEmpty()&&!l.startsWith("#")) hosts.add(l); }
 } catch(IOException e) { android.util.Log.w("PlayMusic","Filter unavailable",e); }
 }
     boolean isBlocked(String host, String url) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        while (true) {
            if (hosts.contains(h)) return true;
            int i = h.indexOf('.');
            if (i < 0) break;
            h = h.substring(i + 1);
        }
        return url.contains("/pagead/") || url.contains("/api/stats/ads") || url.contains("googleads.");
    }


     // Salta y oculta anuncios de YouTube
    static final String SCRIPT = """
        (()=>{if(window.__mlAd)return;window.__mlAd=1;
        const st=document.createElement('style');
        st.textContent='.ytp-ad-module,.ytp-ad-overlay-container,#masthead-ad,ytd-ad-slot-renderer,ytd-promoted-sparkles-web-renderer,ytd-display-ad-renderer,#player-ads,ytd-banner-promo-renderer,ytm-promoted-sparkles-web-renderer,.ad-container,ytm-companion-slot{display:none!important}';
        document.documentElement.appendChild(st);
        let muted=false;
        function checkPlayer(){
          const v=document.querySelector('video'),ad=document.querySelector('.ad-showing');
          if(ad&&v){muted=true;v.muted=true;if(isFinite(v.duration)&&v.duration>0)v.currentTime=v.duration}
          else if(muted&&v){v.muted=false;muted=false}
          if(ad){
          const b=document.querySelector('.ytp-ad-skip-button,.ytp-skip-ad-button,.ytp-ad-skip-button-modern,.ytp-ad-skip-button-container button');
          if(b)b.click();
          }
          setTimeout(checkPlayer,ad?400:1200);
        }
        checkPlayer()})();
        """;


}