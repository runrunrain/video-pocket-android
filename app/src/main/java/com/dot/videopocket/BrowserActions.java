package com.dot.videopocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputFilter;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.Toast;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Local bookmarks and foreground gesture actions. No WebView bridge or network scraping. */
final class BrowserActions {
    interface Save { void confirm(URI url, String mime, boolean firstPartyGrant, String title); }
    static final String HLS_MIME="application/vnd.apple.mpegurl";
    private static final String BOOKMARKS = "pages";
    private static final int MAX_BOOKMARKS = 150;
    private static final int MAX_SOURCES = 12;
    private final Activity activity;
    private final SharedPreferences prefs;
    private WebView installed;
    private android.app.Dialog videoMenu;
    private float downX;
    private float downY;
    private long gesture;
    private boolean retainedTouch;
    private boolean destroyed;

    BrowserActions(Activity activity) {
        this.activity = activity;
        prefs = activity.getSharedPreferences("browser_actions", Context.MODE_PRIVATE);
    }

    void install(WebView web, Save save) {
        if (installed != null && installed != web) detach(installed);
        installed = web;
        GestureDetector detector = new GestureDetector(activity,
            new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public void onLongPress(MotionEvent e) {
                    if (retainedTouch) inspectVideo(web, save, e.getX(), e.getY(), gesture);
                }
            });
        final int slop = android.view.ViewConfiguration.get(activity).getScaledTouchSlop();
        web.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                gesture++;
                retainedTouch = true;
                downX = event.getX();
                downY = event.getY();
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN ||
                    (action == MotionEvent.ACTION_MOVE &&
                        Math.hypot(event.getX() - downX, event.getY() - downY) > slop)) {
                if (retainedTouch) gesture++;
                retainedTouch = false;
            }
            detector.onTouchEvent(event);
            // Keep WebView-native text selection, controls, scrolling and zoom behavior.
            return false;
        });
    }

    void detach(WebView web) {
        if (web == null || installed != web) return;
        installed = null;
        gesture++;
        retainedTouch = false;
        if (videoMenu != null) videoMenu.dismiss();
        videoMenu = null;
        web.setOnTouchListener(null);
    }

    void destroy() {
        destroyed = true;
        detach(installed);
    }

    private boolean active(WebView view) {
        return !destroyed && !activity.isFinishing() && !activity.isDestroyed() &&
            installed == view && view.isShown() && view.getWindowVisibility() == View.VISIBLE;
    }

    /** Long press at a point on the page: the element under the finger decides what is offered. */
    void inspectVideo(WebView view, Save save, float x, float y, long ticket) {
        if (!active(view) || view.getWidth() <= 0) return;
        evaluate(view, save, BrowserActionPolicy.inspectScript(x / view.getWidth(), y / view.getWidth()), ticket,false);
    }

    /** Page-wide: the visible player and the definitions the page published for it. */
    void inspectPage(WebView view, Save save) {
        if (!active(view)) return;
        evaluate(view, save, BrowserActionPolicy.inspectScript(-1f, -1f), gesture,true);
    }

    private void evaluate(WebView view, Save save, String script, long ticket,boolean manual) {
        String page = view.getUrl();
        if (!active(view) || Policy.https(page) == null || "null".equals(script)) return;
        view.evaluateJavascript("JSON.stringify(" + script + ")", value -> {
            if (!active(view) || ticket != gesture || !Objects.equals(page, view.getUrl()) ||
                (videoMenu != null && videoMenu.isShowing())) return;
            try {
                if (value == null || value.length() > 110000 || "null".equals(value)) {
                    if(manual)toast("无法读取页面视频信息，请刷新页面后重试");
                    return;
                }
                Object decoded = new JSONTokener(value).nextValue();
                // An explicitly stringified response avoids engine differences in object serialization.
                if (!(decoded instanceof String) || "null".equals(decoded)) {
                    if(manual)toast("未识别到播放器，请先播放视频或长按目标视频");
                    return;
                }
                JSONObject result = new JSONObject((String) decoded);
                if (!result.optBoolean("video")) return;
                if(result.optBoolean("protectedMedia")){
                    toast("该播放器使用受保护的媒体，无法离线保存");return;
                }
                String pageTitle = BrowserActionPolicy.label(result.optString("title", null));
                if(result.has("offline")){
                    URI endpoint=AuthorizedFile.sameOrigin(page,result.optString("offline",null));
                    if(endpoint==null){toast("站点授权接口无效，需使用与页面同源的 HTTPS 地址");return;}
                    videoMenu=new AlertDialog.Builder(activity).setTitle("保存到片库")
                        .setMessage("使用当前网站的登录状态申请离线授权。")
                        .setPositiveButton("继续",(d,i)->{
                            if(active(view)&&Objects.equals(page,view.getUrl()))save.confirm(endpoint,null,true,pageTitle);
                        }).setNegativeButton("取消",null).show();
                    return;
                }
                Map<URI, Source> sources = new LinkedHashMap<>();
                JSONArray candidates = result.optJSONArray("sources");
                if (candidates != null) for (int i = 0; i < Math.min(candidates.length(), MAX_SOURCES); i++) {
                    JSONObject item = candidates.optJSONObject(i);
                    if (item == null) continue;
                    URI uri = BrowserActionPolicy.media(item.optString("url"), item.optString("mime"));
                    String mime = uri==null?null:BrowserActionPolicy.format(uri,item.optString("mime"));
                    if(uri==null){
                        uri=BrowserActionPolicy.playlist(item.optString("url"),item.optString("mime"));
                        if(uri!=null)mime=HLS_MIME;
                    }
                    if(uri==null||mime==null||sources.containsKey(uri))continue;
                    String label = BrowserActionPolicy.label(item.optString("label"));
                    boolean current = item.optBoolean("current");
                    boolean hls=HLS_MIME.equals(mime);
                    String title=label.isEmpty()?(hls?"查看可用画质":"原始文件") : label;
                    sources.put(uri,new Source(uri,mime,title,current));
                }
                if (sources.isEmpty()) {
                    boolean blob=false;
                    if(candidates!=null)for(int i=0;i<candidates.length();i++){
                        JSONObject item=candidates.optJSONObject(i);
                        if(item!=null&&item.optString("url").startsWith("blob:"))blob=true;
                    }
                    videoMenu = new AlertDialog.Builder(activity)
                        .setTitle("未识别到可保存的来源")
                        .setMessage((blob?"检测到浏览器临时地址（blob），无法直接下载。":
                            candidates==null||candidates.length()==0?"播放器尚未提供视频地址。":"未识别到支持的 HTTPS MP4、WebM 或 HLS 地址。")
                            +"\n当前播放器也未检测到站点离线授权接口。请先播放视频，再长按目标播放器。")
                        .setPositiveButton("知道了", null).show();
                    return;
                }
                List<Source> options = new ArrayList<>(sources.values());
                videoMenu=new PocketSheet(activity,"保存视频",options.size()+" 个可用来源  ·  选择版本后确认分类")
                    .present(options.size(),(row,i)->{
                        Source source=options.get(i);
                        String format=HLS_MIME.equals(source.mime)?"HLS":"video/webm".equals(source.mime)?"WebM":"MP4";
                        String detail=(source.current?"正在播放  ·  ":"")+source.url.getHost();
                        row.fill(format,source.label, "来源 "+(i+1)+"  ·  "+detail,source.current?0xff75e2c4:PocketSheet.tint(format));
                        if(source.current)row.detail.setTextColor(0xff75e2c4);
                        else row.detail.setTextColor(MainActivity.MUTE);
                        row.tail.setText("↓");row.tail.setTextColor(MainActivity.ACCENT);
                    },i->{
                        Source source=options.get(i);
                        if(active(view)&&Objects.equals(page,view.getUrl()))save.confirm(source.url,source.mime,false,pageTitle);
                    });
            } catch (JSONException ignored) {
                if(manual)toast("页面视频信息解析失败，请刷新后重试");
            }
        });
    }
    boolean isFavorite(String rawUrl) {
        String url = BrowserActionPolicy.bookmarkUrl(rawUrl);
        return url != null && readBookmarks().containsKey(url);
    }

    void toggleFavorite(String rawUrl, String rawTitle, Runnable changed) {
        String url = BrowserActionPolicy.bookmarkUrl(rawUrl);
        if (url == null) { toast("先打开一个 HTTPS 网页"); return; }
        Map<String, String> items = readBookmarks();
        boolean removing = items.containsKey(url);
        if (removing) items.remove(url);
        else {
            if (items.size() >= MAX_BOOKMARKS) { toast("收藏已满，请先移除不需要的网址"); return; }
            String title = BrowserActionPolicy.label(rawTitle);
            items.put(url, title.isEmpty() ? URI.create(url).getHost() : title);
        }
        writeBookmarks(items);
        toast(removing ? "已取消收藏" : "已收藏当前网页");
        changed.run();
    }

    void showFavorites(Consumer<String> open, Runnable changed) {
        Map<String, String> items = readBookmarks();
        if (items.isEmpty()) {
            new AlertDialog.Builder(activity).setTitle("网址收藏").setMessage("打开网页后，点星标即可收藏当前网址。")
                .setPositiveButton("好", null).show();
            return;
        }
        List<String> urls = new ArrayList<>(items.keySet());
        java.util.Collections.reverse(urls);
        new PocketSheet(activity,"网址收藏",urls.size()+" 个网址  ·  最近添加优先")
            .present(urls.size(),(row,i)->{
                String url=urls.get(i),host=URI.create(url).getHost();
                String shortHost=host.startsWith("www.")?host.substring(4):host;
                row.fill(shortHost.substring(0,1).toUpperCase(java.util.Locale.ROOT),items.get(url),host,PocketSheet.tint(host));
                row.more(()->favoriteActions(url,items.get(url),open,changed));
            },i->open.accept(urls.get(i)));
    }

    private void favoriteActions(String url, String name, Consumer<String> open, Runnable changed) {
        PocketSheet.choices(activity,name,URI.create(url).getHost(),new String[]{"打开网址", "重命名收藏", "移除收藏"},-1,
            index -> {
                if (index == 0) open.accept(url);
                else if (index == 1) renameFavorite(url, name, changed);
                else new AlertDialog.Builder(activity).setTitle("移除收藏？")
                    .setMessage(name)
                    .setPositiveButton("移除", (d, i) -> {
                        Map<String, String> items = readBookmarks();
                        items.remove(url);
                        writeBookmarks(items);
                        changed.run();
                    }).setNegativeButton("取消", null).show();
            });
    }

    private void renameFavorite(String url, String name, Runnable changed) {
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        input.setHint("收藏名称");
        input.setText(name);
        input.setSelectAllOnFocus(true);
        final AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("重命名收藏").setView(input)
            .setPositiveButton("保存", null).setNegativeButton("取消", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String label = BrowserActionPolicy.label(input.getText().toString());
            if (label.isEmpty()) { input.setError("请输入名称"); return; }
            Map<String, String> items = readBookmarks();
            if (items.containsKey(url)) {
                items.put(url, label);
                writeBookmarks(items);
                changed.run();
                toast("收藏名称已更新");
            }
            dialog.dismiss();
        }));
        dialog.show();
    }

    private Map<String, String> readBookmarks() {
        Map<String, String> result = new LinkedHashMap<>();
        try {
            JSONArray values = new JSONArray(prefs.getString(BOOKMARKS, "[]"));
            for (int i = 0; i < Math.min(values.length(), MAX_BOOKMARKS); i++) {
                JSONObject entry = values.optJSONObject(i);
                if (entry == null) continue;
                String url = BrowserActionPolicy.bookmarkUrl(entry.optString("url"));
                if (url == null) continue;
                String label = BrowserActionPolicy.label(entry.optString("title"));
                result.put(url, label.isEmpty() ? URI.create(url).getHost() : label);
            }
        } catch (JSONException ignored) { }
        return result;
    }

    private void writeBookmarks(Map<String, String> bookmarks) {
        JSONArray values = new JSONArray();
        try {
            for (Map.Entry<String, String> item : bookmarks.entrySet()) {
                values.put(new JSONObject().put("url", item.getKey()).put("title", item.getValue()));
            }
            prefs.edit().putString(BOOKMARKS, values.toString()).apply();
        } catch (JSONException ignored) { }
    }

    private void toast(String message) { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show(); }

    private static final class Source {
        final URI url;
        final String mime;
        final String label;
        final boolean current;
        Source(URI url, String mime, String label,boolean current) { this.current=current; this.url = url; this.mime = mime; this.label = label; }
    }
}

/** Deterministic browser-only trust rules. No Android dependency for tests. */
final class BrowserActionPolicy {
    private BrowserActionPolicy() {}

    static String bookmarkUrl(String raw) {
        URI u = Policy.https(raw);
        if (u == null || Policy.isAd(u.getHost())) return null;
        return "https://" + u.getHost().toLowerCase(Locale.ROOT) +
            (u.getRawPath().isEmpty() ? "/" : u.getRawPath()) +
            (u.getRawQuery() == null ? "" : "?" + u.getRawQuery()) +
            (u.getRawFragment() == null ? "" : "#" + u.getRawFragment());
    }

    static URI media(String raw, String declared) {
        URI u = Policy.https(raw);
        if (u == null || Policy.isAd(u.getHost()) || format(u, declared) == null) return null;
        String s = u.toString();
        if (u.getRawFragment() != null) s = s.substring(0, s.lastIndexOf('#'));
        // Normalize for Android DownloadManager without decoding or touching signed query parameters.
        return URI.create("https" + s.substring(s.indexOf(':')));
    }

    static URI playlist(String raw,String mime){
        URI url=Policy.https(raw);
        if(url==null||Policy.isAd(url.getHost()))return null;
        String value=url.toASCIIString();
        if(url.getRawFragment()!=null)value=value.substring(0,value.lastIndexOf('#'));
        URI normalized=Policy.https("https"+value.substring(value.indexOf(':')));
        return ClearHls.isManifest(normalized,mime)?normalized:null;
    }

    static String format(URI u, String declared) {
        String path = u.getPath().toLowerCase(Locale.ROOT);
        String mime = declared == null ? "" : declared.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (path.matches(".*[.](m3u8?|mpd|m4s|ism[lv]?|ts|f4m)(/.*)?$") ||
            mime.contains("mpegurl") || mime.contains("dash") || mime.contains("smoothstream")) return null;
        boolean unspecified = mime.isEmpty() || mime.equals("application/octet-stream");
        if (path.endsWith(".mp4")) return unspecified || mime.equals("video/mp4") ? "video/mp4" : null;
        if (path.endsWith(".webm")) return unspecified || mime.equals("video/webm") ? "video/webm" : null;
        return mime.equals("video/mp4") || mime.equals("video/webm") ? mime : null;
    }

    static String label(String value) {
        if (value == null) return "";
        String safe = value.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").replaceAll("\\s+", " ").trim();
        int n = safe.codePointCount(0, safe.length());
        return n <= 80 ? safe : safe.substring(0, safe.offsetByCodePoints(0, 80));
    }

    /** Coordinates are relative to the WebView width, then projected to the visual viewport.
     * Negative coordinates request page-wide inspection: the visible player and the declared
     * definitions are used without hit testing. */
    static String inspectScript(float horizontal, float vertical) {
        boolean page=horizontal<0&&vertical<0;
        if (!page&&(Float.isNaN(horizontal)||Float.isNaN(vertical)||
            horizontal < 0 || horizontal > 1 || vertical < 0 || vertical > 20)) return "null";
        return "(function(){'use strict';"
            + (page?"":"const vv=window.visualViewport,w=vv?vv.width:window.innerWidth;"
            + "const x=" + horizontal + "*w+(vv?vv.offsetLeft:0),y=" + vertical + "*w+(vv?vv.offsetTop:0);")
            + "const t=" + (page?"null":"document.elementFromPoint(x,y)") + ";"
            + "if(t&&t.closest('input,textarea,select,[contenteditable=true]'))return null;"
            + "const anchor=t?t.closest('a[href]'):null;"
            + "let v=t?t.closest('video'):null;"
            + "if(!v&&anchor){const within=anchor.querySelectorAll('video');"
            + "if(within.length===1)v=within[0];}"
            // Players overlay chrome on the element, so a press on the player area may miss it.
            + "if(!v){const visible=Array.from(document.querySelectorAll('video')).filter(e=>{"
            + "if(!(e.currentSrc||e.getAttribute('src')||e.getAttribute('data-offline-endpoint')!=null||e.querySelectorAll('source[src]').length))return false;"
            + "const r=e.getBoundingClientRect();return r.width>=160&&r.height>=90&&r.bottom>0&&r.top<window.innerHeight;});"
            + "visible.sort((a,b)=>{const p=a.getBoundingClientRect(),q=b.getBoundingClientRect();"
            + (page?"":"const hit=r=>x>=r.left&&x<=r.right&&y>=r.top&&y<=r.bottom;"
                + "if(hit(p)!==hit(q))return hit(p)?-1:1;")
            + "return q.width*q.height-p.width*p.height;});v=visible[0]||null;}"
            + "let mediaLink=false;"
            + "if(anchor)try{mediaLink=/\\.(mp4|webm|m3u8)$/i.test(new URL(anchor.href).pathname)||"
            + "/^(video\\/(mp4|webm)|application\\/(vnd\\.apple\\.|x-)mpegurl)(;|$)/i.test(anchor.getAttribute('type')||'');}catch(e){};"
            + "const hint=t?t.closest('[itemprop=video],[itemtype$=VideoObject],[data-video-id]'):null;"
            + "function height(item){const h=parseInt(item.height,10);if(h>=100)return h+'p';"
            + "const q=String(item.quality==null?'':item.quality);return /^\\d{3,4}$/.test(q)?q+'p':'';}"
            + "function path(url){try{return new URL(url).pathname;}catch(e){return '';}}"
            // Player definitions the page already loaded for its own playback, e.g. flashvars_123.mediaDefinitions.
            + "function definitions(){const list=[];try{for(const key of Object.keys(window)){"
            + "if(!/^flashvars_\\d+$/i.test(key))continue;const defs=window[key]&&window[key].mediaDefinitions;"
            + "if(!Array.isArray(defs))continue;for(const item of defs){if(!item||typeof item!=='object')continue;"
            + "const url=typeof item.videoUrl==='string'?item.videoUrl:'',format=String(item.format||'').toLowerCase();"
            + "if(!/^https:\\/\\//i.test(url))continue;"
            + "if(format==='hls')list.push({url:url,mime:'application/vnd.apple.mpegurl',label:height(item),current:item.defaultQuality===true});"
            + "else if(format==='mp4'&&/\\.mp4$/i.test(path(url)))list.push({url:url,mime:'video/mp4',label:height(item),current:item.defaultQuality===true});}}}"
            + "catch(e){}list.sort((a,b)=>parseInt(b.label,10)-parseInt(a.label,10));return list;}"
            + "const declared=definitions();"
            + "if(!v&&!mediaLink&&!hint&&declared.length===0)return null;"
            + "if(v&&v.mediaKeys)return {video:true,protectedMedia:true,sources:[]};"
            + "const offline=v?v.getAttribute('data-offline-endpoint'):null;"
            + "if(offline!==null)return {video:true,offline:String(offline||'').slice(0,8193)};"
            + "const out=[],seen=new Set();"
            + "function add(url,mime,label,current){if(!url||url.length>8192||mime.length>128||seen.has(url)||out.length>=12)return;"
            + "seen.add(url);out.push({url:url,mime:mime,label:String(label||'').slice(0,160),current:current});}"
            + "function quality(el){const h=(el.getAttribute('data-height')||'').trim();"
            + "return /^\\d{2,4}$/.test(h)?h+'p':(el.getAttribute('label')||el.getAttribute('data-quality')||'');}"
            + "if(v){const all=Array.from(v.querySelectorAll('source[src]')).slice(0,12);"
            + "const selected=all.find(s=>s.src===v.currentSrc);"
            + "if(v.currentSrc){const rendered=v.readyState>=1&&v.videoHeight?v.videoHeight+'p':'';"
            + "add(v.currentSrc,selected?(selected.type||''):(v.src===v.currentSrc?(v.getAttribute('type')||''):''),"
            + "rendered||(selected?quality(selected):quality(v)),true);}"
            + "if(v.getAttribute('src'))add(v.src,v.getAttribute('type')||'',quality(v),false);"
            + "all.forEach(s=>add(s.src,s.type||'',quality(s),false));}"
            + "if(mediaLink)add(anchor.href,anchor.getAttribute('type')||'',quality(anchor),!v);"
            + "declared.forEach(d=>add(d.url,d.mime,d.label,d.current));"
            + "const meta=document.querySelector('meta[property=\"og:title\"]');"
            + "return {video:true,title:String((meta&&meta.content)||document.title||'').slice(0,300),sources:out};})()";
    }
}
