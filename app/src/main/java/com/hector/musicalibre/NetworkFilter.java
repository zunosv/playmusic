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


}
