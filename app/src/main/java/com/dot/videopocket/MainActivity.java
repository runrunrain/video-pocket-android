package com.dot.videopocket;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    static final int BG=0xff17191d, CARD=0xff22252b, BORDER=0xff353941, FG=0xfff1f3f6, MUTE=0xffb6beca, ACCENT=0xffa8c9ff;
    static final String[] QUALITIES={"360p","720p","1080p"};
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final AtomicInteger blocked=new AtomicInteger();
    private LinearLayout root, body;
    private TextView status;
    private EditText address;
    private ProgressBar webProgress;
    private Button back, forward, reload;
    private LinearLayout chrome, dock;
    private FrameLayout pageArea;
    private View welcome, errorPanel;
    private boolean loading, failedLoad, resetHistory;
    private String currentAddress="", failedAddress="";
    private AppUpdater updater;
    private BrowserActions browserActions;
    private final OfflineAuthorization offlineAuthorization=new OfflineAuthorization(ui);
    private SharedPreferences historyPrefs;
    private BrowserHistory browserHistory;
    private final HistoryNavigation historyNavigation=new HistoryNavigation();
    private BaseAdapter historyAdapter;
    private List<BrowserHistory.Entry> displayedHistory=Collections.emptyList();
    private Button clearHistoryButton;
    private Button favoriteToggle;
    private ScrollView offlineScroll;
    private boolean localFullscreen, prepared, seeking;
    private LinearLayout playerControls;
    private Button playbackButton, fullscreenButton, rewindButton, fastForwardButton;
    private SeekBar seek;
    private TextView playerTime;
    private final Runnable playbackTick=new Runnable() {
        @Override public void run() {
            if (player==null || isFinishing()) return;
            updatePlayback();
            ui.postDelayed(this,250);
        }
    };
    private WebView web;
    private VideoView player;
    private Button savePageButton;
    /** Everything offered from the current page shares one trust path into the catalog. */
    private final BrowserActions.Save pageSave=(url,mime,grant,title)->{
        if(grant)proposeAuthorized(url);else proposeDownload(url,mime,web==null?null:web.getUrl(),title);
    };
    private volatile boolean blockAds=true;
    private volatile String scope;
    private DownloadManager dm;
    private SharedPreferences prefs;
    private VideoCatalog catalog;
    private String screen="";
    private boolean savingSample;
    private AtomicBoolean localSaveJob;
    private final AtomicInteger localSaveProgress=new AtomicInteger();
    private View customVideo;
    private WebChromeClient.CustomViewCallback customCallback;
    private final Runnable refresh=new Runnable() {
        @Override public void run() {
            if (!isFinishing() && "offline".equals(screen) && player==null && customVideo==null) {
                showOffline();
            }
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs=getSharedPreferences("video_pocket", MODE_PRIVATE);
        catalog=new VideoCatalog(prefs);
        historyPrefs=getSharedPreferences("browser_history",MODE_PRIVATE);
        browserHistory=new BrowserHistory(historyPrefs.getString("visits",null));
        dm=(DownloadManager)getSystemService(DOWNLOAD_SERVICE);
        blockAds=prefs.getBoolean("blockAds",true);
        root=column(); root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            if (Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets safe=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(safe.left,safe.top,safe.right,safe.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        setContentView(root);
        browserActions=new BrowserActions(this);
        showBrowser();
        updater=new AppUpdater(this);
        updater.check(false);
    }

    private int dp(float x){return (int)(getResources().getDisplayMetrics().density*x+0.5f);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    private TextView label(String s,int size,int color){
        TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);return v;
    }
    private GradientDrawable surface(int color,int stroke,int radius){
        GradientDrawable shape=new GradientDrawable();
        shape.setColor(color);shape.setCornerRadius(dp(radius));
        if(stroke!=0)shape.setStroke(dp(1),stroke);
        return shape;
    }
    private Button action(String s,int color,int fill,int border,Runnable f){
        Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setTextColor(color);b.setTextSize(14);
        b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));
        b.setMinWidth(dp(48));b.setMinimumWidth(dp(48));b.setPadding(dp(10),0,dp(10),0);
        b.setStateListAnimator(null);b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33a8c9ff),
            surface(fill,border,11),surface(Color.WHITE,0,11)));
        b.setOnClickListener(v->f.run());return b;
    }
    private void weight(LinearLayout parent,View child){parent.addView(child,new LinearLayout.LayoutParams(0,-2,1));}
    private void add(LinearLayout parent, View child){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(8);parent.addView(child,p);
    }
    private void gap(LinearLayout layout,int width){layout.addView(new View(this),new LinearLayout.LayoutParams(dp(width),1));}
    private void space(LinearLayout layout,int height){layout.addView(new View(this),new LinearLayout.LayoutParams(1,dp(height)));}
    private void detach(View v){if(v!=null && v.getParent() instanceof ViewGroup) ((ViewGroup)v.getParent()).removeView(v);}
    private TextView title(String s,int sp){TextView t=label(s,sp,FG);t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return t;}
    private LinearLayout card(){
        LinearLayout panel=column();panel.setBackground(surface(CARD,BORDER,16));panel.setPadding(dp(16),dp(14),dp(16),dp(10));return panel;
    }
    private LinearLayout scrollContent(){
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);scroll.setClipToPadding(false);
        LinearLayout list=column();list.setPadding(dp(18),dp(6),dp(18),dp(20));scroll.addView(list);
        body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if("offline".equals(screen))offlineScroll=scroll;
        return list;
    }
    private void startScreen(String page,String heading){
        ui.removeCallbacks(refresh); ui.removeCallbacks(playbackTick);
        if(customVideo!=null)exitFullScreen();
        if(localFullscreen)setLocalFullscreen(false);
        if(web!=null){web.onPause();detach(web);}
        if(player!=null){player.stopPlayback();player=null;}
        screen=page;root.removeAllViews();root.setBackgroundColor(BG);
        historyAdapter=null;clearHistoryButton=null;favoriteToggle=null;savePageButton=null;displayedHistory=Collections.emptyList();
        root.setFocusableInTouchMode(true);root.requestFocus();
        chrome=column();chrome.setPadding(dp(18),dp(7),dp(18),dp(7));
        LinearLayout bar=row();
        if("play".equals(page)){
            Button done=action("‹  完成",ACCENT,CARD,0,this::showOffline);bar.addView(done);gap(bar,12);
        }
        if("history".equals(page)){
            bar.addView(action("‹  浏览",ACCENT,CARD,0,this::showBrowser));gap(bar,12);
        }
        TextView name=title("browser".equals(page)?"视频口袋":heading,"play".equals(page)?18:23);
        name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(name,new LinearLayout.LayoutParams(0,dp(44),1));name.setGravity(Gravity.CENTER_VERTICAL);
        if("browser".equals(page)){
            favoriteToggle=browserAction("☆","收藏当前网址",this::toggleCurrentFavorite);
            bar.addView(favoriteToggle);
            savePageButton=action("保存视频",ACCENT,Color.TRANSPARENT,0,this::saveFromPage);
            bar.addView(savePageButton);
            bar.addView(action("收藏",ACCENT,Color.TRANSPARENT,0,
                ()->browserActions.showFavorites(this::loadSite,this::refreshBrowser)));
            bar.addView(action("历史",ACCENT,Color.TRANSPARENT,0,this::showHistory));
        }
        if("history".equals(page)){
            clearHistoryButton=action("清空",MUTE,Color.TRANSPARENT,0,this::confirmClearHistory);
            clearHistoryButton.setContentDescription("清空浏览历史");bar.addView(clearHistoryButton);
        }
        chrome.addView(bar);root.addView(chrome);
        body=column();root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        dock=row();dock.setPadding(dp(12),dp(5),dp(12),dp(7));dock.setBackgroundColor(BG);
        if(!"play".equals(page)){
            nav("浏览","browser",this::showBrowser);gap(dock,6);
            nav("片库","offline",this::showOffline);gap(dock,6);
            nav("设置","settings",this::showSettings);
        }
        root.addView(dock);
    }
    private void nav(String title,String page,Runnable f){
        boolean selected=page.equals(screen)||("browser".equals(page)&&"history".equals(screen));
        Button b=action(title,selected?ACCENT:MUTE,selected?CARD:Color.TRANSPARENT,selected?BORDER:0,f);
        b.setSelected(selected);b.setContentDescription(title+(selected?"，已选中":""));
        weight(dock,b);
    }
    private void showBrowser(){
        if("browser".equals(screen)&&web!=null&&web.getParent()!=null)return;
        startScreen("browser","浏览");
        LinearLayout controls=column();controls.setPadding(dp(14),0,dp(14),dp(5));
        LinearLayout field=row();field.setPadding(dp(10),0,dp(4),0);field.setBackground(surface(CARD,BORDER,13));
        address=new EditText(this);address.setSingleLine();address.setTextSize(15);address.setHint("输入 HTTPS 网址");
        address.setTextColor(FG);address.setHintTextColor(MUTE);address.setBackgroundColor(Color.TRANSPARENT);
        address.setPadding(dp(3),0,dp(3),0);address.setSelectAllOnFocus(true);
        address.setContentDescription("网站地址");
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        address.setText(currentAddress);
        address.setOnEditorActionListener((v,id,event)->{
            if(id==EditorInfo.IME_ACTION_GO||(event!=null&&event.getAction()==KeyEvent.ACTION_DOWN&&event.getKeyCode()==KeyEvent.KEYCODE_ENTER)){
                loadSite(address.getText().toString());return true;
            }return false;
        });
        field.addView(address,new LinearLayout.LayoutParams(0,dp(48),1));
        field.addView(action("前往",ACCENT,Color.TRANSPARENT,0,()->loadSite(address.getText().toString())));
        add(controls,field);
        LinearLayout options=row();
        back=browserAction("‹","后退",()->moveHistory(-1));options.addView(back);gap(options,4);
        forward=browserAction("›","前进",()->moveHistory(1));options.addView(forward);gap(options,4);
        reload=browserAction("↻","重新加载",this::reloadPage);options.addView(reload);
        status=label("",12,MUTE);status.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);status.setPadding(dp(8),0,0,0);
        options.addView(status,new LinearLayout.LayoutParams(0,dp(48),1));controls.addView(options);
        webProgress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);webProgress.setMax(100);
        webProgress.setProgressTintList(ColorStateList.valueOf(ACCENT));
        controls.addView(webProgress,new LinearLayout.LayoutParams(-1,dp(3)));body.addView(controls);
        pageArea=new FrameLayout(this);body.addView(pageArea,new LinearLayout.LayoutParams(-1,0,1));
        if(web==null)makeWeb();
        pageArea.addView(web,new FrameLayout.LayoutParams(-1,-1));web.onResume();
        welcome=browserPanel("打开一个网站","在地址栏输入网址。浏览器不会自动打开外部应用。","输入网址",()->{
            address.requestFocus();((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(address,InputMethodManager.SHOW_IMPLICIT);
        });
        errorPanel=browserPanel("页面未能加载","检查网络、网址或站点可用性，然后重试。","重试",this::reloadPage);
        pageArea.addView(welcome,new FrameLayout.LayoutParams(-1,-1));pageArea.addView(errorPanel,new FrameLayout.LayoutParams(-1,-1));
        refreshBrowser();
    }
    private View browserPanel(String heading,String detail,String cta,Runnable f){
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(BG);
        LinearLayout shell=column();shell.setGravity(Gravity.CENTER);shell.setPadding(dp(22),dp(16),dp(22),dp(20));
        LinearLayout panel=card();add(panel,title(heading,20));add(panel,label(detail,14,MUTE));
        add(panel,action(cta,ACCENT,CARD,BORDER,f));shell.addView(panel,new LinearLayout.LayoutParams(-1,-2));scroll.addView(shell);
        return scroll;
    }
    private Button browserAction(String symbol,String description,Runnable f){
        Button b=action(symbol,FG,Color.TRANSPARENT,0,f);b.setTextSize(23);b.setContentDescription(description);return b;
    }
    private void loadSite(String input){
        String entered=input.trim();
        if(!entered.contains("://"))entered="https://"+entered;
        URI url=Policy.https(entered);
        if(url==null || Policy.isAd(url.getHost())){toast("请输入有效的 HTTPS 网站地址");return;}
        String next=Policy.siteScope(url);
        historyNavigation.leaving();
        resetHistory=scope!=null&&!scope.equals(next);
        scope=next;blocked.set(0);currentAddress=url.toString();failedAddress="";failedLoad=false;loading=true;
        address.setText(currentAddress);
        ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(address.getWindowToken(),0);
        root.requestFocus();
        web.loadUrl(currentAddress);refreshBrowser();
    }
    private boolean canMove(int offset){
        if(web==null||resetHistory||scope==null)return false;
        WebBackForwardList history=web.copyBackForwardList();
        int index=history.getCurrentIndex()+offset;
        if(index<0||index>=history.getSize())return false;
        URI target=Policy.https(history.getItemAtIndex(index).getUrl());
        return target!=null&&Policy.within(target.getHost(),scope);
    }
    private void moveHistory(int offset){
        if(canMove(offset)){blocked.set(0);loading=true;failedLoad=false;web.goBackOrForward(offset);refreshBrowser();}
    }
    private void reloadPage(){
        if(web==null||scope==null)return;
        if(loading){historyNavigation.leaving();web.stopLoading();loading=false;refreshBrowser();return;}
        if(failedLoad){loadSite(failedAddress.isEmpty()?currentAddress:failedAddress);return;}
        historyNavigation.leaving();blocked.set(0);failedLoad=false;loading=true;web.reload();refreshBrowser();
    }
    private void refreshBrowser(){
        if(!"browser".equals(screen)||web==null||webProgress==null)return;
        back.setEnabled(canMove(-1));back.setAlpha(back.isEnabled()?1f:0.35f);
        forward.setEnabled(canMove(1));forward.setAlpha(forward.isEnabled()?1f:0.35f);
        reload.setEnabled(scope!=null);reload.setAlpha(reload.isEnabled()?1f:0.35f);
        reload.setText(loading?"×":"↻");reload.setContentDescription(loading?"停止加载":"重新加载");
        webProgress.setVisibility(loading?View.VISIBLE:View.INVISIBLE);webProgress.setProgress(Math.max(3,web.getProgress()));
        boolean showPage=scope!=null&&!failedLoad;
        if(welcome!=null)welcome.setVisibility(scope==null?View.VISIBLE:View.GONE);
        if(errorPanel!=null)errorPanel.setVisibility(failedLoad?View.VISIBLE:View.GONE);
        if(web.getParent()==pageArea)web.setVisibility(showPage?View.VISIBLE:View.INVISIBLE);
        updateCounter();
        String url=favoritePageUrl();
        favoriteToggle.setEnabled(url!=null);favoriteToggle.setAlpha(url==null?0.4f:1f);
        boolean saved=browserActions.isFavorite(url);
        favoriteToggle.setText(saved?"★":"☆");
        favoriteToggle.setContentDescription(saved?"取消收藏当前网址":"收藏当前网址");
        if(savePageButton!=null){
            savePageButton.setEnabled(scope!=null&&!loading);
            savePageButton.setAlpha(savePageButton.isEnabled()?1f:0.4f);
        }
    }
    private String favoritePageUrl(){
        if(web==null||loading||failedLoad)return null;
        URI page=Policy.https(web.getUrl());
        return page!=null&&Policy.within(page.getHost(),scope)?page.toString():null;
    }
    private void toggleCurrentFavorite(){
        String page=favoritePageUrl();
        if(page!=null)browserActions.toggleFavorite(page,web.getTitle(),this::refreshBrowser);
    }
    /** Lists every quality the page exposes for its player, regardless of what is playing now. */
    private void saveFromPage(){
        if(web==null||!"browser".equals(screen))return;
        if(localSaveJob!=null){toast("已有本地保存任务正在进行");return;}
        browserActions.inspectPage(web,pageSave);
    }
    private void updateCounter(){
        if(status!=null && "browser".equals(screen))status.setText(blockAds?
            "拦截已开 · "+blocked.get()+" 个请求" : "广告拦截已关");
    }
    private void recordHistory(String url,String pageTitle){
        if(url!=null&&browserHistory.record(url,pageTitle,System.currentTimeMillis(),scope)){
            historyPrefs.edit().putString("visits",browserHistory.encode()).apply();
            refreshHistory();
        }
    }
    private void showHistory(){
        if("history".equals(screen))return;
        startScreen("history","浏览历史");
        TextView detail=label("最近访问的 "+BrowserHistory.LIMIT+" 个网址 · 仅保存在本机",13,MUTE);
        detail.setPadding(dp(18),dp(4),dp(18),dp(10));body.addView(detail);
        FrameLayout frames=new FrameLayout(this);
        body.addView(frames,new LinearLayout.LayoutParams(-1,0,1));
        TextView empty=label("还没有浏览记录",16,MUTE);empty.setGravity(Gravity.CENTER);
        frames.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        ListView list=new ListView(this);
        list.setPadding(dp(14),0,dp(14),dp(10));list.setClipToPadding(false);
        list.setDivider(null);
        frames.addView(list,new FrameLayout.LayoutParams(-1,-1));list.setEmptyView(empty);
        historyAdapter=new BaseAdapter(){
            @Override public int getCount(){return displayedHistory.size();}
            @Override public BrowserHistory.Entry getItem(int position){return displayedHistory.get(position);}
            @Override public long getItemId(int position){return position;}
            @Override public View getView(int position,View convert,ViewGroup parent){
                HistoryRow view=convert instanceof HistoryRow?(HistoryRow)convert:new HistoryRow();
                view.bind(getItem(position));return view;
            }
        };
        list.setAdapter(historyAdapter);refreshHistory();
    }
    private void refreshHistory(){
        if(historyAdapter==null)return;
        displayedHistory=browserHistory.recent();historyAdapter.notifyDataSetChanged();
        clearHistoryButton.setEnabled(!displayedHistory.isEmpty());
        clearHistoryButton.setAlpha(displayedHistory.isEmpty()?0.4f:1f);
    }
    private final class HistoryRow extends LinearLayout {
        private final TextView name,url,time;
        private final LinearLayout link;
        private final Button remove;
        HistoryRow(){
            super(MainActivity.this);setOrientation(VERTICAL);
            LinearLayout line=card();line.setOrientation(HORIZONTAL);line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(12),dp(5),dp(4),dp(5));
            link=column();link.setPadding(dp(5),dp(7),dp(5),dp(7));link.setMinimumHeight(dp(48));
            link.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33a8c9ff),null,surface(Color.WHITE,0,8)));
            link.setFocusable(true);
            name=title("",16);url=label("",13,MUTE);time=label("",12,MUTE);
            for(TextView text:new TextView[]{name,url,time}){
                text.setSingleLine();text.setEllipsize(TextUtils.TruncateAt.END);link.addView(text);
                text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            }
            line.addView(link,new LinearLayout.LayoutParams(0,-2,1));
            remove=action("移除",MUTE,Color.TRANSPARENT,0,()->{});
            line.addView(remove);add(this,line);
        }
        void bind(BrowserHistory.Entry entry){
            String displayName=entry.title.isEmpty()?URI.create(entry.url).getHost():entry.title;
            Date visit=new Date(entry.time);
            String stamp=android.text.format.DateFormat.getMediumDateFormat(MainActivity.this).format(visit)+" "+
                android.text.format.DateFormat.getTimeFormat(MainActivity.this).format(visit);
            name.setText(displayName);url.setText(entry.url);time.setText(stamp);
            link.setContentDescription("打开 "+displayName+"，"+entry.url+"，"+stamp);
            link.setOnClickListener(v->{showBrowser();loadSite(entry.url);});
            remove.setContentDescription("移除 "+displayName+" 的浏览记录");
            remove.setOnClickListener(v->{
                if(browserHistory.remove(entry.url)){
                    historyPrefs.edit().putString("visits",browserHistory.encode()).apply();
                    refreshHistory();
                }
            });
        }
    }
    private void confirmClearHistory(){
        if(displayedHistory.isEmpty())return;
        new AlertDialog.Builder(this).setTitle("清空浏览历史？")
            .setMessage("这只会删除浏览历史，不影响收藏、视频或当前网页。")
            .setNegativeButton("取消",null)
            .setPositiveButton("清空",(dialog,which)->{
                browserHistory.clear();historyNavigation.clear();
                historyPrefs.edit().remove("visits").apply();
                refreshHistory();
            }).show();
    }
    private void showSettings(){
        if("settings".equals(screen))return;
        startScreen("settings","设置");
        LinearLayout list=scrollContent();
        LinearLayout browsing=card();add(browsing,title("浏览",18));
        Switch toggle=new Switch(this);toggle.setText("拦截已知广告");toggle.setTextColor(FG);toggle.setMinHeight(dp(48));
        toggle.setShowText(false);toggle.setChecked(blockAds);add(browsing,toggle);
        add(browsing,label("仅拦截可识别的广告请求，不改变视频内容。",13,MUTE));
        add(browsing,label("在网页内长按视频，再选保存；用浏览页的星标收藏网址。",13,MUTE));
        toggle.setOnCheckedChangeListener((view,on)->{
            blockAds=on;prefs.edit().putBoolean("blockAds",on).apply();blocked.set(0);
            if(web!=null&&scope!=null){historyNavigation.leaving();loading=true;failedLoad=false;web.reload();}
        });add(list,browsing);space(list,3);
        LinearLayout updates=card();add(updates,title("应用更新",18));
        try{add(updates,label("版本 "+getPackageManager().getPackageInfo(getPackageName(),0).versionName,14,MUTE));}
        catch(android.content.pm.PackageManager.NameNotFoundException ignored){}
        add(updates,action("检查更新",ACCENT,CARD,BORDER,()->{if(updater!=null)updater.check(true);}));
        add(list,updates);space(list,3);
        LinearLayout storage=card();add(storage,title("本地存储",18));
        add(storage,label("视频只保存在应用内。卸载应用会删除这些文件。",14,MUTE));add(list,storage);
    }

    @SuppressWarnings("SetJavaScriptEnabled") private void makeWeb(){
        web=new WebView(this);web.setBackgroundColor(BG);
        browserActions.install(web,pageSave);
        WebSettings ws=web.getSettings();
        ws.setJavaScriptEnabled(true);ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(false);ws.setAllowContentAccess(false);
        ws.setJavaScriptCanOpenWindowsAutomatically(false);ws.setSupportMultipleWindows(true);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        ws.setMediaPlaybackRequiresUserGesture(true);
        ws.setSafeBrowsingEnabled(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setWebChromeClient(new WebChromeClient(){
            @Override public void onProgressChanged(WebView view,int progress){
                if(progress==100)loading=false;
                refreshBrowser();
            }
            @Override public void onShowCustomView(View v,CustomViewCallback c){
                if(!"browser".equals(screen)||customVideo!=null){c.onCustomViewHidden();return;}
                customVideo=v;customCallback=c;
                for(int i=0;i<root.getChildCount();i++)root.getChildAt(i).setVisibility(View.GONE);
                root.addView(v,new LinearLayout.LayoutParams(-1,-1));
                immersive(true);
            }
            @Override public void onHideCustomView(){exitFullScreen();}
            @Override public boolean onCreateWindow(WebView w,boolean d,boolean g,Message result){return false;}
        });
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r){
                if(!r.isForMainFrame()) return false;
                URI u=Policy.https(r.getUrl().toString());
                if(u!=null && Policy.within(u.getHost(),scope))return false;
                toast("已阻止跳转到站外；可在地址栏主动打开");return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView w, WebResourceRequest r){
                if(r.isForMainFrame()){
                    URI requested=Policy.https(r.getUrl().toString());
                    if(requested==null||!Policy.within(requested.getHost(),scope)){
                        return new WebResourceResponse("text/plain","UTF-8",403,"Blocked",
                            Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
                    }
                }
                if(!r.isForMainFrame()&&blockAds&&Policy.isAd(r.getUrl().getHost())){
                    blocked.incrementAndGet();
                    ui.removeCallbacks(counterUpdate);ui.postDelayed(counterUpdate,50);
                    return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
                }
                return null;
            }
            @Override public void onPageStarted(WebView w,String url,android.graphics.Bitmap icon){
                if(w!=web)return;
                offlineAuthorization.cancel();
                cancelPendingAuthorization();
                historyNavigation.started(url,scope);
                URI u=Policy.https(url);
                if(u==null||!Policy.within(u.getHost(),scope)){
                    w.stopLoading();loading=false;refreshBrowser();return;
                }
                loading=true;failedLoad=false;currentAddress=url;
                if(address!=null&&!address.hasFocus())address.setText(url);
                refreshBrowser();
            }
            @Override public void doUpdateVisitedHistory(WebView w,String url,boolean isReload){
                if(w!=web)return;
                URI u=Policy.https(url);
                if(u!=null && Policy.within(u.getHost(),scope)){
                    currentAddress=url;
                    if(address!=null&&!address.hasFocus())address.setText(url);
                    if(resetHistory){resetHistory=false;w.clearHistory();}
                    recordHistory(historyNavigation.updated(url,w.getUrl(),scope,isReload),null);
                }
                refreshBrowser();
            }
            @Override public void onPageFinished(WebView w,String url){
                if(w!=web)return;
                if(Objects.equals(url,w.getUrl()))loading=false;
                recordHistory(historyNavigation.finish(url,w.getUrl(),scope),w.getTitle());
                refreshBrowser();
            }
            @Override public void onReceivedHttpError(WebView w,WebResourceRequest r,WebResourceResponse e){
                if(w!=web||!r.isForMainFrame()||e.getStatusCode()<400)return;
                String url=r.getUrl().toString();
                historyNavigation.failed(url);
                if(e.getStatusCode()!=401&&e.getStatusCode()!=403)showLoadError(url);
            }
            @Override public void onReceivedError(WebView w,WebResourceRequest r,WebResourceError e){
                if(w!=web||!r.isForMainFrame())return;
                String url=r.getUrl().toString();
                historyNavigation.failed(url);
                showLoadError(url);
            }
            @Override public boolean onRenderProcessGone(WebView w,RenderProcessGoneDetail detail){
                if(web==w){
                    offlineAuthorization.cancel();cancelPendingAuthorization();
                    historyNavigation.leaving();
                    browserActions.detach(w);detach(w);w.destroy();web=null;loading=false;
                    failedLoad=scope!=null;failedAddress=currentAddress;
                    if("browser".equals(screen))showBrowser();
                }
                return true;
            }
        });
        web.setDownloadListener((url,agent,disposition,mime,len)->{
            URI u=Policy.https(url);
            proposeDownload(u,mime,web==null?null:web.getUrl(),null);
        });
    }
    private final Runnable counterUpdate=this::updateCounter;
    private void showLoadError(String url){
        URI u=Policy.https(url);
        if(u==null||!Policy.within(u.getHost(),scope))return;
        failedAddress=url;loading=false;failedLoad=true;refreshBrowser();
    }
    private void immersive(boolean on){
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController controller=getWindow().getInsetsController();
            if(controller==null)return;
            if(on){
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.systemBars());
            }else controller.show(WindowInsets.Type.systemBars());
        }else{
            getWindow().getDecorView().setSystemUiVisibility(on?
                View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY:0);
        }
    }
    private void exitFullScreen(){
        View v=customVideo;
        if(v==null)return;
        customVideo=null;detach(v);
        for(int i=0;i<root.getChildCount();i++)root.getChildAt(i).setVisibility(View.VISIBLE);
        WebChromeClient.CustomViewCallback c=customCallback;customCallback=null;
        immersive(false);
        if(c!=null)c.onCustomViewHidden();
    }

    private void proposeDownload(URI u,String mime,String pageUrl,String title){
        URI manifest=BrowserActionPolicy.playlist(u==null?null:u.toString(),mime);
        if(manifest!=null){offerHls(manifest,pageUrl,title);return;}
        if(!Policy.isDirectVideo(u,mime)){toast("此链接不是可直接保存的视频");return;}
        chooseCategory("保存授权视频","文件来源："+u.getHost()+"\n清晰度由源文件决定。只保存你有权下载的视频。",
            currentSaveCategory(),"保存",category->enqueue(u,mime,pageUrl,category));
    }
    private boolean requestingAuthorization;
    private void cancelPendingAuthorization(){
        if(!requestingAuthorization)return;
        requestingAuthorization=false;
        if(localSaveJob!=null)finishLocalSave(localSaveJob);
    }
    private void proposeAuthorized(URI endpoint){
        WebView view=web;
        String page=view==null?null:view.getUrl();
        if(failedLoad||AuthorizedFile.sameOrigin(page,endpoint.toString())==null)return;
        if(localSaveJob!=null){toast("已有本地保存任务正在进行");return;}
        chooseCategory("保存站点授权视频","使用你在此网站的登录状态申请离线权限；文件保存在本机。",
            currentSaveCategory(),"开始保存",category->{
                if(localSaveJob!=null||view!=web||!"browser".equals(screen)||!Objects.equals(page,view.getUrl())){
                    toast("当前页面已变更或已有保存任务");return;
                }
                AtomicBoolean job=new AtomicBoolean();localSaveJob=job;localSaveProgress.set(-2);
                requestingAuthorization=true;
                toast("正在请求网站离线授权");
                offlineAuthorization.request(view,page,endpoint,grant->{
                    requestingAuthorization=false;
                    if(localSaveJob==job&&!job.get())saveAuthorized(grant,category,job);
                },error->{
                    requestingAuthorization=false;
                    if(finishLocalSave(job)&&!job.get())toast(error);
                });
            });
    }
    private void saveAuthorized(AuthorizedFile.Grant grant,String category,AtomicBoolean job){
        localSaveProgress.set(0);
        File dir=getFilesDir(),cacheDir=getCacheDir();
        worker.execute(()->{
            File partial=null,output=null;
            boolean saved=false;
            try{
                partial=File.createTempFile("site-offline-", ".part",cacheDir);
                AuthorizedFile.download(grant,partial,job::get,localSaveProgress::set);
                validateClearVideo(partial,job);
                if(!job.get()){
                    String suffix="video/webm".equals(grant.mime)?".webm":".mp4";
                    output=new File(dir,"offline-"+UUID.randomUUID()+suffix);
                    if(!partial.renameTo(output))throw new IOException("Move");
                    String key="hls:"+output.getName();
                    catalog.move(key,category);
                    if(grant.title!=null&&!grant.title.isEmpty())catalog.renameVideo(key,grant.title);
                    saved=true;
                }
            }catch(IOException|RuntimeException ignored){}
            finally{
                if(partial!=null&&partial.exists())partial.delete();
                if(!saved&&output!=null&&output.exists())output.delete();
            }
            final boolean ok=saved;
            ui.post(()->{if(finishLocalSave(job))toast(ok?"站点授权视频已保存":job.get()?"已取消保存":"保存失败，可能是授权过期、网络错误或媒体格式不支持");});
        });
    }
    private void offerHls(URI manifest,String pageUrl,String title){
        if(localSaveJob!=null){toast("已有缓存任务正在进行");return;}
        inspectHls(manifest,pageUrl,title);
    }
    private void inspectHls(URI manifest,String pageUrl,String title){
        if(localSaveJob!=null)return;
        AtomicBoolean job=new AtomicBoolean();localSaveJob=job;localSaveProgress.set(-1);
        toast("正在读取视频清单");if("offline".equals(screen))showOffline();
        worker.execute(()->{
            try{
                String text=HlsCache.playlist(manifest,pageUrl,job::get);
                List<ClearHls.Variant> variants=ClearHls.variants(manifest,text);
                ClearHls.Plan direct=variants.isEmpty()?ClearHls.media(manifest,text):null;
                ui.post(()->{
                    if(!finishLocalSave(job)||job.get())return;
                    if(direct!=null){chooseHlsCategory(manifest,direct,"源清晰度",0,pageUrl,title);return;}
                    if(variants.size()==1){inspectVariant(variants.get(0),pageUrl,title);return;}
                    String[] labels=new String[variants.size()];
                    for(int i=0;i<labels.length;i++)labels[i]=variants.get(i).label;
                    new AlertDialog.Builder(this).setTitle("选择源站提供的清晰度")
                        .setItems(labels,(d,i)->inspectVariant(variants.get(i),pageUrl,title))
                        .setNegativeButton("取消",null).show();
                });
            }catch(IOException|RuntimeException ignored){
                ui.post(()->{if(finishLocalSave(job)&&!job.get())toast("无法缓存：来源不可公开读取，或不是受支持的无加密点播");});
            }
        });
    }
    /** Reads the chosen quality's media playlist so the confirmation can state its length and size. */
    private void inspectVariant(ClearHls.Variant variant,String pageUrl,String title){
        if(localSaveJob!=null){toast("已有缓存任务正在进行");return;}
        AtomicBoolean job=new AtomicBoolean();localSaveJob=job;localSaveProgress.set(-1);
        if("offline".equals(screen))showOffline();
        worker.execute(()->{
            try{
                ClearHls.Plan plan=ClearHls.media(variant.uri,HlsCache.playlist(variant.uri,pageUrl,job::get));
                ui.post(()->{
                    if(!finishLocalSave(job)||job.get())return;
                    chooseHlsCategory(variant.uri,plan,variant.label,variant.bandwidth,pageUrl,title);
                });
            }catch(IOException|RuntimeException ignored){
                ui.post(()->{if(finishLocalSave(job)&&!job.get())toast("无法缓存：来源不可公开读取，或不是受支持的无加密点播");});
            }
        });
    }
    private void chooseHlsCategory(URI uri,ClearHls.Plan plan,String quality,long bitrate,String pageUrl,String title){
        boolean ts=ClearHls.TS.equals(plan.container);
        chooseCategory("缓存 · "+quality,estimate(plan.durationSeconds,bitrate)+(ts?
            "将无损封装为本地 MP4，不重新编码。请保持应用运行，单个视频上限为 512 MiB。":
            "保存为本地 MP4，不重新编码。请保持应用运行，单个视频上限为 512 MiB。"),
            currentSaveCategory(),"开始缓存",category->cacheHls(uri,plan,quality,category,pageUrl,title));
    }
    /** Bitrate × duration is only an estimate; playlists carry no byte sizes. */
    private String estimate(double seconds,long bitrate){
        if(seconds<=0)return "";
        String line="时长 "+time((int)(seconds*1000));
        return bitrate>0?line+" · 预估约 "+size((long)(bitrate*seconds/8))+"\n":line+"\n";
    }
    private void cacheHls(URI uri,ClearHls.Plan plan,String quality,String category,String pageUrl,String title){
        if(localSaveJob!=null){toast("已有缓存任务正在进行");return;}
        AtomicBoolean job=new AtomicBoolean();localSaveJob=job;localSaveProgress.set(0);
        toast("正在缓存，可在片库查看");if("offline".equals(screen))showOffline();
        File dir=getFilesDir(), cacheDir=getCacheDir();
        worker.execute(()->{
            File temp=null,mp4=null,output=null;
            boolean saved=false;
            try{
                ClearHls.Plan chosen=plan!=null?plan:ClearHls.media(uri,HlsCache.playlist(uri,pageUrl,job::get));
                temp=File.createTempFile("hls-cache-", ".part",cacheDir);
                HlsCache.download(chosen,temp,pageUrl,job::get,localSaveProgress::set);
                localSaveProgress.set(101);
                validateClearVideo(temp,job);
                if(!job.get()){
                    if(ClearHls.TS.equals(chosen.container)){
                        mp4=File.createTempFile("hls-remux-", ".part",cacheDir);
                        try{TsRemux.toMp4(temp,mp4,job::get);validateClearVideo(mp4,job);}
                        catch(IOException|RuntimeException ex){
                            mp4.delete();mp4=null;
                            // A cancelled remux is not a remux failure: never keep a stream the user stopped.
                            if(job.get())throw new IOException("Cancelled");
                        }
                    }
                    boolean remuxed=mp4!=null;
                    output=new File(dir,"hls-"+UUID.randomUUID()+(remuxed?".mp4":".ts"));
                    if(!(remuxed?mp4:temp).renameTo(output))throw new IOException("Move");
                    String key="hls:"+output.getName();
                    catalog.move(key,category);
                    catalog.renameVideo(key,title==null||title.isEmpty()?"网页视频 · "+quality:title);
                    saved=true;
                }
            }catch(IOException|RuntimeException ignored){}
            finally{
                if(temp!=null&&temp.exists())temp.delete();
                if(mp4!=null&&mp4.exists())mp4.delete();
                if(!saved&&output!=null&&output.exists())output.delete();
            }
            final boolean ok=saved, transport=output!=null&&output.getName().endsWith(".ts");
            ui.post(()->{if(finishLocalSave(job))toast(ok?(transport?"已缓存到片库（TS 封装）":"已缓存到片库"):job.get()?"已取消缓存":"缓存失败：视频格式、网络或存储不符合要求");});
        });
    }
    private boolean finishLocalSave(AtomicBoolean job){
        if(isDestroyed()||isFinishing()||localSaveJob!=job)return false;
        localSaveJob=null;
        if("offline".equals(screen))showOffline();
        return true;
    }
    private static void validateClearVideo(File file,AtomicBoolean job)throws IOException{
        android.media.MediaExtractor media=new android.media.MediaExtractor();
        try{
            media.setDataSource(file.getAbsolutePath());
            if(media.getDrmInitData()!=null)throw new IOException("Protected stream");
            boolean video=false;
            for(int i=0;i<media.getTrackCount();i++){
                android.media.MediaFormat track=media.getTrackFormat(i);
                String mime=track.getString(android.media.MediaFormat.KEY_MIME);
                if(Arrays.asList("video/avc","video/hevc","video/x-vnd.on2.vp8","video/x-vnd.on2.vp9","video/av01").contains(mime)){
                    video=true;media.selectTrack(i);
                }else if(Arrays.asList("audio/mp4a-latm","audio/opus","audio/vorbis").contains(mime))media.selectTrack(i);
                // Timed metadata (application/*, e.g. application/id3) and text tracks ride along in
                // transport streams; they are never saved and must not fail the video.
                else if(mime==null||mime.startsWith("application/")||mime.startsWith("text/"))continue;
                else throw new IOException("Unsupported track");
            }
            if(!video)throw new IOException("Missing video");
            boolean sawSample=false;
            while(media.getSampleTrackIndex()>=0){
                if(job.get()||(media.getSampleFlags()&android.media.MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)
                    throw new IOException("Cannot cache");
                sawSample=true;if(!media.advance())break;
            }
            if(!sawSample)throw new IOException("Missing samples");
        }finally{media.release();}
    }
    private interface CategoryChoice { void choose(String id); }
    private String currentSaveCategory(){
        String filter=catalog.filter(catalog.categories());
        return VideoCatalog.ALL.equals(filter)?VideoCatalog.NONE:filter;
    }
    private void chooseCategory(String heading,String message,String initial,String confirm,CategoryChoice done){
        List<VideoCatalog.Category> categories=catalog.categories();
        List<String> ids=new ArrayList<>(), names=new ArrayList<>();
        ids.add(VideoCatalog.NONE);names.add("未分类");
        for(VideoCatalog.Category c:categories){ids.add(c.id);names.add(c.name);}
        LinearLayout content=column();content.setPadding(dp(20),0,dp(20),dp(8));
        Spinner spinner=new Spinner(this);
        ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);spinner.setContentDescription("视频分类");
        spinner.setSelection(Math.max(0,ids.indexOf(initial)));
        content.addView(spinner,new LinearLayout.LayoutParams(-1,dp(50)));
        Button create=action("＋  新建分类",ACCENT,CARD,BORDER,()->{});
        add(content,create);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(heading)
            .setMessage(message).setView(content).setNegativeButton("取消",null)
            .setPositiveButton(confirm,(d,w)->done.choose(ids.get(Math.max(0,spinner.getSelectedItemPosition())))).create();
        create.setOnClickListener(v->editCategory(null,id->{
            dialog.dismiss();
            chooseCategory(heading,message,id,confirm,done);
        }));
        dialog.show();
    }
    private interface NameChange { boolean save(String value); }
    private void nameDialog(String heading,String value,int max,NameChange change){
        EditText input=new EditText(this);input.setSingleLine();
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(max)});
        input.setText(value);input.setSelectAllOnFocus(true);
        LinearLayout container=column();container.setPadding(dp(20),dp(8),dp(20),0);
        container.addView(input,new LinearLayout.LayoutParams(-1,dp(52)));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(heading).setView(container)
            .setNegativeButton("取消",null).setPositiveButton("确定",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(change.save(input.getText().toString()))dialog.dismiss();
            else input.setError("名称不能为空、含控制符或与已有分类重名");
        }));
        dialog.show();
    }
    private void editCategory(VideoCatalog.Category category,CategoryChoice success){
        nameDialog(category==null?"新建分类":"重命名分类",category==null?"":category.name,24,name->{
            if(category==null){
                String id=catalog.create(name);
                if(id==null)return false;
                success.choose(id);
            }else{
                if(!catalog.rename(category.id,name))return false;
                success.choose(category.id);
            }
            return true;
        });
    }
    private void filterCatalog(){
        List<VideoCatalog.Category> categories=catalog.categories();
        List<String> ids=new ArrayList<>(), labels=new ArrayList<>();
        ids.add(VideoCatalog.ALL);labels.add("全部");
        ids.add(VideoCatalog.NONE);labels.add("未分类");
        for(VideoCatalog.Category c:categories){ids.add(c.id);labels.add(c.name);}
        new AlertDialog.Builder(this).setTitle("按分类查看")
            .setSingleChoiceItems(labels.toArray(new String[0]),ids.indexOf(catalog.filter(categories)),(d,i)->{
                catalog.setFilter(ids.get(i));d.dismiss();offlineScroll=null;showOffline();
            }).setNegativeButton("取消",null).show();
    }
    private void manageCategories(){
        List<VideoCatalog.Category> categories=catalog.categories();
        String[] rows=new String[categories.size()+1];
        rows[0]="＋  新建分类";
        for(int i=0;i<categories.size();i++)rows[i+1]=categories.get(i).name;
        new AlertDialog.Builder(this).setTitle("管理分类").setItems(rows,(d,i)->{
            if(i==0){editCategory(null,id->{showOffline();manageCategories();});return;}
            VideoCatalog.Category category=categories.get(i-1);
            new AlertDialog.Builder(this).setTitle(category.name)
                .setItems(new String[]{"重命名分类","删除分类"},(item,action)->{
                    if(action==0)editCategory(category,id->{showOffline();manageCategories();});
                    else new AlertDialog.Builder(this).setTitle("删除分类？")
                        .setMessage("「"+category.name+"」的视频会移到未分类，文件不会删除。")
                        .setNegativeButton("取消",null).setPositiveButton("删除分类",(confirm,which)->{
                            catalog.removeCategory(category.id);showOffline();manageCategories();
                        }).show();
                }).setNegativeButton("取消",null).show();
        }).setNegativeButton("完成",null).show();
    }
    private void enterDownload(){
        EditText input=new EditText(this);input.setHint("https://…/video.mp4 或 .m3u8");input.setSingleLine();
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout inputContainer=column();inputContainer.setPadding(dp(20),dp(8),dp(20),0);
        inputContainer.addView(input,new LinearLayout.LayoutParams(-1,dp(52)));
        new AlertDialog.Builder(this).setTitle("添加授权视频直链").setMessage("使用公开的 HTTPS MP4、WebM 或无加密 HLS 点播清单，不导入登录信息。")
            .setView(inputContainer).setNegativeButton("取消",null).setPositiveButton("继续",(d,w)->{
                URI u=Policy.https(input.getText().toString());
                if(!Policy.isDirectVideo(u,null)&&BrowserActionPolicy.playlist(input.getText().toString(),null)==null){
                    toast("请使用有效的 MP4、WebM 或 HLS 清单地址");return;
                }
                proposeDownload(u,null,null,null);
            }).show();
    }
    private void enqueue(URI u,String mime,String pageUrl,String category){
        String name=Policy.safeName(u,mime);
        try{
            DownloadManager.Request req=new DownloadManager.Request(Uri.parse(u.toString()));
            String referer=HlsCache.refererOrigin(pageUrl);
            if(referer!=null)req.addRequestHeader("Referer",referer);
            req.setTitle(name).setDescription("视频口袋 • 授权视频")
                .setMimeType(name.endsWith(".webm")?"video/webm":"video/mp4")
                .setAllowedOverRoaming(false)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(this,Environment.DIRECTORY_MOVIES,System.currentTimeMillis()+"-"+name);
            long id=dm.enqueue(req);
            catalog.addDownload("download:"+id,name,category);
            if("offline".equals(screen))showOffline();
            toast("已加入后台下载");
        }catch(RuntimeException ex){toast("无法启动下载");}
    }

    private void showOffline(){
        int previous="offline".equals(screen)&&offlineScroll!=null?offlineScroll.getScrollY():0;
        startScreen("offline","片库");
        LinearLayout list=scrollContent();
        LinearLayout intro=card();
        add(intro,title("离线视频",20));
        add(intro,label("保存授权文件，没网也能继续看。",14,MUTE));
        Button link=action("＋  添加视频直链",ACCENT,CARD,BORDER,this::enterDownload);add(intro,link);
        Button sample=action(savingSample?"正在保存样片…":"选择样片清晰度",MUTE,CARD,0,this::pickSample);
        sample.setEnabled(!savingSample);add(intro,sample);add(list,intro);
        List<VideoCatalog.Category> categories=catalog.categories();
        String filter=catalog.filter(categories);
        space(list,4);add(list,title("本地视频",18));
        LinearLayout filters=row();
        Button filterButton=action("分类 · "+catalog.categoryLabel(filter,categories),ACCENT,CARD,BORDER,this::filterCatalog);
        filterButton.setSingleLine();filterButton.setEllipsize(TextUtils.TruncateAt.END);
        weight(filters,filterButton);gap(filters,8);
        weight(filters,action("管理分类",MUTE,CARD,BORDER,this::manageCategories));
        add(list,filters);
        File[] samples=getFilesDir().listFiles((d,n)->n.matches("sample-(360p|720p|1080p)\\.mp4"));
        boolean any=false,pending=false;
        if(samples!=null){
            Arrays.sort(samples);
            for(File f:samples){
                String key="sample:"+f.getName();
                String category=catalog.category(key,categories);
                if(!VideoCatalog.includes(filter,category))continue;
                any=true;
                String name=catalog.title(key,"授权测试样片 · "+f.getName().substring(7,f.getName().length()-4));
                item(list,key,name,size(f.length()),category,categories,()->play(Uri.fromFile(f),name),()->{
                    if(!f.delete())toast("文件未能删除");
                    else catalog.removeVideo(key);
                    showOffline();
                },"删除");
            }
        }
        if(localSaveJob!=null){
            boolean cancelled=localSaveJob.get();
            int progress=localSaveProgress.get();
            String status=cancelled?"正在取消…":progress==-2?"正在请求网站离线授权…":progress<0?"正在读取视频清单…":progress>=101?
                "正在封装为 MP4 文件…":progress>=100?"正在检查离线文件…":"正在缓存网页视频 · "+progress+"%";
            LinearLayout job=card();
            add(job,label(status,14,FG));
            if(!cancelled)add(job,action("取消",MUTE,CARD,0,()->{
                if(localSaveJob==null)return;
                localSaveJob.set(true);
                if(requestingAuthorization){offlineAuthorization.cancel();cancelPendingAuthorization();}
                else showOffline();
            }));
            add(list,job);any=true;pending=true;
        }
        File[] cached=getFilesDir().listFiles((d,n)->n.matches("(hls-[0-9a-f-]{36}\\.(mp4|ts)|offline-[0-9a-f-]{36}\\.(mp4|webm))"));
        if(cached!=null){
            Arrays.sort(cached,Comparator.comparingLong(File::lastModified).reversed());
            for(File file:cached){
                String key="hls:"+file.getName(), category=catalog.category(key,categories);
                if(!VideoCatalog.includes(filter,category))continue;
                any=true;
                String name=catalog.title(key,file.getName().startsWith("offline-")?"站点授权视频":"网页视频");
                item(list,key,name,"已缓存 · "+size(file.length()),category,categories,()->play(Uri.fromFile(file),name),()->{
                    if(file.delete())catalog.removeVideo(key);else toast("文件未能删除");
                    showOffline();
                },"删除");
            }
        }
        TreeMap<Long,String> downloads=new TreeMap<>(Collections.reverseOrder());
        for(Map.Entry<String,?> p:prefs.getAll().entrySet()){
            if(p.getKey().startsWith("download:") && p.getValue() instanceof String){
                try{downloads.put(Long.parseLong(p.getKey().substring(9)),(String)p.getValue());}
                catch(NumberFormatException ignored){}
            }
        }
        for(Map.Entry<Long,String> entry:downloads.entrySet()){
            long id=entry.getKey();String key="download:"+id;
            String category=catalog.category(key,categories);
            if(!VideoCatalog.includes(filter,category))continue;
            String name=catalog.title(key,entry.getValue());
            try(Cursor c=dm.query(new DownloadManager.Query().setFilterById(id))){
                if(c==null)continue;
                if(!c.moveToFirst()){
                    catalog.removeVideo(key);continue;
                }
                any=true;
                int state=c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                long done=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                long total=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                Runnable open=null;String note;String remove="删除";
                if(state==DownloadManager.STATUS_SUCCESSFUL){
                    Uri saved=dm.getUriForDownloadedFile(id);
                    note="已保存 · "+size(done);
                    if(saved!=null)open=()->play(saved,name);
                }else if(state==DownloadManager.STATUS_FAILED){
                    note="下载失败";
                }else{
                    pending=true;remove="取消下载";
                    note=(state==DownloadManager.STATUS_PAUSED?"等待中":"下载中")+" · "+size(done)+(total>0?" / "+size(total):"");
                }
                item(list,key,name,note,category,categories,open,()->{
                    try{dm.remove(id);catalog.removeVideo(key);}
                    catch(RuntimeException ex){toast("未能移除该下载");}
                    showOffline();
                },remove);
            }catch(RuntimeException ex){any=true;add(list,label(name+" · 无法查询",14,MUTE));}
        }
        if(!any)add(list,label(VideoCatalog.ALL.equals(filter)?"还没有本地视频。可以先保存一份样片。":"此分类暂时没有视频。",14,MUTE));
        add(list,label("文件保存在本应用的本地目录，卸载应用会删除。",12,MUTE));
        ScrollView restore=offlineScroll; if(previous>0)restore.post(()->restore.scrollTo(0,previous));
        if(pending && !isFinishing())ui.postDelayed(refresh,2500);
    }
    private void item(LinearLayout list,String key,String name,String detail,String category,List<VideoCatalog.Category> categories,
                      Runnable open,Runnable remove,String removeLabel){
        LinearLayout panel=card();
        TextView nameView=title(name,15);nameView.setMaxLines(2);nameView.setEllipsize(TextUtils.TruncateAt.END);
        add(panel,nameView);add(panel,label(detail+"  ·  "+catalog.categoryLabel(category,categories),13,MUTE));
        LinearLayout actions=row();
        if(open!=null){weight(actions,action("播放",ACCENT,CARD,BORDER,open));gap(actions,8);}
        weight(actions,action("管理",MUTE,CARD,0,()->new AlertDialog.Builder(this).setTitle(name)
            .setItems(new String[]{"移动分类","重命名视频",removeLabel},(d,choice)->{
                if(choice==0)chooseCategory("移动分类","选择「"+name+"」的新分类。",category,"移动",id->{
                    catalog.move(key,id);showOffline();
                });
                else if(choice==1)nameDialog("重命名视频",name,80,updated->{
                    if(!catalog.renameVideo(key,updated))return false;
                    showOffline();return true;
                });
                else askDelete(name,remove);
            }).setNegativeButton("取消",null).show()));add(panel,actions);add(list,panel);
    }
    private void askDelete(String name,Runnable remove){
        new AlertDialog.Builder(this).setTitle("移除本地项目？").setMessage(name)
            .setNegativeButton("保留",null).setPositiveButton("移除",(d,w)->remove.run()).show();
    }
    private void pickSample(){
        if(savingSample)return;
        new AlertDialog.Builder(this).setTitle("选择要保存的清晰度").setItems(QUALITIES,(d,i)->{
            String quality=QUALITIES[i];
            chooseCategory("保存 "+quality+" 样片","选择分类后将样片保存到本地，无需联网。",
                currentSaveCategory(),"保存",id->copySample(quality,id));
        }).show();
    }
    private void copySample(String quality,String category){
        savingSample=true;showOffline();
        worker.execute(()->{
            String name="sample-"+quality+".mp4";
            File out=new File(getFilesDir(),name);
            File temp=null;boolean ok=false;
            try{
                temp=File.createTempFile("sample-", ".part",getFilesDir());
                try(InputStream in=getAssets().open(name);FileOutputStream dest=new FileOutputStream(temp)){
                    byte[] buffer=new byte[32768];int n;
                    while((n=in.read(buffer))!=-1)dest.write(buffer,0,n);
                    dest.getFD().sync();
                }
                ok=temp.renameTo(out);
            }catch(IOException ignored){}finally{if(temp!=null && temp.exists())temp.delete();}
            final boolean saved=ok;
            if(saved)catalog.move("sample:"+name,category);
            ui.post(()->{
                if(isDestroyed())return;
                savingSample=false;
                toast(saved?quality+" 样片已保存":"样片保存失败");
                if("offline".equals(screen))showOffline();
            });
        });
    }
    private void play(Uri uri,String name){
        startScreen("play",name);
        prepared=false;seeking=false;
        FrameLayout frame=new FrameLayout(this);frame.setBackgroundColor(Color.BLACK);
        player=new VideoView(this);
        frame.addView(player,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        body.addView(frame,new LinearLayout.LayoutParams(-1,0,1));
        playerControls=column();playerControls.setPadding(dp(14),dp(7),dp(14),dp(7));
        seek=new SeekBar(this);seek.setContentDescription("播放进度");seek.setProgressTintList(ColorStateList.valueOf(ACCENT));
        seek.setThumbTintList(ColorStateList.valueOf(ACCENT));seek.setPadding(dp(6),0,dp(6),0);
        playerControls.addView(seek,new LinearLayout.LayoutParams(-1,dp(44)));
        playerTime=label("正在打开…",12,MUTE);playerTime.setTypeface(Typeface.MONOSPACE);
        playerControls.addView(playerTime);
        LinearLayout actions=row();
        rewindButton=action("−10 秒",MUTE,Color.TRANSPARENT,0,()->jump(-10000));
        rewindButton.setContentDescription("后退十秒");weight(actions,rewindButton);
        playbackButton=action("暂停",ACCENT,CARD,BORDER,this::togglePlayback);weight(actions,playbackButton);
        fastForwardButton=action("+10 秒",MUTE,Color.TRANSPARENT,0,()->jump(10000));
        fastForwardButton.setContentDescription("前进十秒");weight(actions,fastForwardButton);
        fullscreenButton=action("全屏",MUTE,Color.TRANSPARENT,0,()->setLocalFullscreen(!localFullscreen));weight(actions,fullscreenButton);
        add(playerControls,actions);body.addView(playerControls);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onStartTrackingTouch(SeekBar b){seeking=true;}
            @Override public void onProgressChanged(SeekBar b,int value,boolean fromUser){
                if(fromUser&&player!=null&&prepared){
                    if(seeking)playerTime.setText(time(value)+" / "+time(player.getDuration()));
                    else player.seekTo(value);
                }
            }
            @Override public void onStopTrackingTouch(SeekBar b){
                if(player!=null&&prepared)player.seekTo(b.getProgress());seeking=false;updatePlayback();
            }
        });
        player.setOnPreparedListener(mp->{prepared=true;updatePlayback();});
        player.setOnCompletionListener(mp->updatePlayback());
        player.setOnErrorListener((m,w,x)->{
            prepared=false;updatePlayback();playerTime.setText("无法播放该文件");toast("这个视频文件无法播放");return true;
        });
        player.setOnClickListener(v->togglePlayback());
        player.setVideoURI(uri);player.start();updatePlayback();ui.post(playbackTick);
    }
    private void togglePlayback(){
        if(player==null||!prepared)return;
        if(player.isPlaying())player.pause();
        else{if(player.getCurrentPosition()>=player.getDuration()-250)player.seekTo(0);player.start();}
        updatePlayback();
    }
    private void jump(int delta){
        if(player==null||!prepared)return;
        player.seekTo(Math.max(0,Math.min(player.getDuration(),player.getCurrentPosition()+delta)));
        updatePlayback();
    }
    private static String time(int milliseconds){
        int secs=Math.max(0,milliseconds)/1000;
        return secs>=3600?String.format(Locale.ROOT,"%d:%02d:%02d",secs/3600,(secs/60)%60,secs%60):
            String.format(Locale.ROOT,"%02d:%02d",secs/60,secs%60);
    }
    private void updatePlayback(){
        if(player==null||seek==null)return;
        int total=prepared?player.getDuration():0;
        seek.setEnabled(prepared&&total>0);rewindButton.setEnabled(seek.isEnabled());fastForwardButton.setEnabled(seek.isEnabled());
        playbackButton.setEnabled(prepared);
        if(prepared){
            int position=player.getCurrentPosition();
            if(!seeking){seek.setMax(total);seek.setProgress(position);playerTime.setText(time(position)+" / "+time(total));}
            playbackButton.setText(player.isPlaying()?"暂停":position>=total-250?"重播":"播放");
        }
    }
    private void setLocalFullscreen(boolean on){
        localFullscreen=on;
        if(chrome!=null)chrome.setVisibility(on?View.GONE:View.VISIBLE);
        if(fullscreenButton!=null)fullscreenButton.setText(on?"退出全屏":"全屏");
        immersive(on);
    }
    private String size(long n){return n>=1024*1024?String.format(Locale.ROOT,"%.1f MB",n/1048576.0):String.format(Locale.ROOT,"%.0f KB",n/1024.0);}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    @Override public void onBackPressed(){
        if(customVideo!=null){exitFullScreen();return;}
        if(localFullscreen){setLocalFullscreen(false);return;}
        if("play".equals(screen)){showOffline();return;}
        if("browser".equals(screen)&&canMove(-1)){moveHistory(-1);return;}
        if(!"browser".equals(screen)){showBrowser();return;}
        super.onBackPressed();
    }
    @Override protected void onPause(){if(web!=null)web.onPause();if(player!=null)player.pause();super.onPause();}
    @Override protected void onResume(){super.onResume();if(web!=null&&"browser".equals(screen))web.onResume();}
    @Override protected void onDestroy(){
        offlineAuthorization.cancel();
        if(localSaveJob!=null)localSaveJob.set(true);
        if(browserActions!=null)browserActions.destroy();
        if(updater!=null)updater.destroy();
        ui.removeCallbacksAndMessages(null);worker.shutdown();
        if(player!=null)player.stopPlayback();if(web!=null){detach(web);web.destroy();}
        super.onDestroy();
    }
}
