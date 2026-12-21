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
    static final int BG=0xff10151e, CARD=0xff1c2431, BORDER=0xff2a3647, FG=0xfff3f7ff, MUTE=0xffacbbcf, ACCENT=0xff9ac8ff;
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
    private FrameLayout playbackFrame;
    private int videoAspect,previousOrientation,fullscreenSession;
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
    private AtomicBoolean preparation;
    private final ExecutorService transfers=Executors.newFixedThreadPool(CacheQueue.MAX);
    private CacheQueue queue;
    private Button libraryTab;
    private final List<Runnable> meters=new ArrayList<>();
    private final Runnable tick=new Runnable(){
        public void run(){
            for(Runnable update:meters)update.run();
            if(!meters.isEmpty())ui.postDelayed(this,500);
        }
    };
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
        queue=new CacheQueue(prefs.getInt("parallel",CacheQueue.DEFAULT));
        restoreDownloads();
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
        if(UpdatePolicy.PACKAGE.equals(getPackageName())){
            updater=new AppUpdater(this);
            updater.check(false);
        }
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
        LinearLayout panel=column();panel.setBackground(surface(CARD,BORDER,20));panel.setPadding(dp(16),dp(14),dp(16),dp(10));return panel;
    }
    private LinearLayout scrollContent(){
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);scroll.setClipToPadding(false);
        LinearLayout list=column();list.setPadding(dp(18),dp(6),dp(18),dp(20));scroll.addView(list);
        body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if("offline".equals(screen))offlineScroll=scroll;
        return list;
    }
    private void startScreen(String page,String heading){
        ui.removeCallbacks(tick);meters.clear();libraryTab=null;
        ui.removeCallbacks(refresh); ui.removeCallbacks(playbackTick);
        if(customVideo!=null)exitFullScreen();
        if(localFullscreen)setLocalFullscreen(false);
        if(web!=null){web.onPause();detach(web);}
        if(player!=null){brightness(originalBrightness);player.stopPlayback();player=null;}
        boolean transition=!screen.equals(page);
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
            name.setTextSize(18);
            favoriteToggle=browserAction("☆","收藏当前网址",this::toggleCurrentFavorite);
            // Star sits next to the URL so the title fits compact screens.
            savePageButton=action("保存视频",BG,ACCENT,0,this::saveFromPage);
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
        if(transition&&!"play".equals(page)){
            body.setAlpha(.4f);body.setTranslationY(dp(8));
            body.animate().translationY(0).alpha(1).setDuration(180).start();
        }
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
        Button b=action(title,selected?BG:MUTE,selected?ACCENT:Color.TRANSPARENT,0,f);
        b.setSelected(selected);b.setContentDescription(title+(selected?"，已选中":""));
        b.setTextSize(12);b.setPadding(dp(4),dp(6),dp(4),dp(5));b.setSingleLine();
        b.setCompoundDrawables(null,new TabIcon(page,selected?BG:MUTE,dp(21)),null,null);
        b.setCompoundDrawablePadding(dp(2));
        if("offline".equals(page)){libraryTab=b;updateBadge();}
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
        field.addView(favoriteToggle);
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
    private void hero(LinearLayout panel){
        GradientDrawable gradient=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{0xff263e59,0xff1b293b,0xff192733});
        gradient.setCornerRadius(dp(22));panel.setBackground(gradient);
    }
    private View browserPanel(String heading,String detail,String cta,Runnable f){
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(BG);
        LinearLayout shell=column();shell.setGravity(Gravity.CENTER);shell.setPadding(dp(22),dp(16),dp(22),dp(20));
        LinearLayout panel=card();hero(panel);add(panel,title(heading,20));add(panel,label(detail,14,MUTE));
        add(panel,action(cta,BG,ACCENT,0,f));shell.addView(panel,new LinearLayout.LayoutParams(-1,-2));scroll.addView(shell);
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
    private static final String LIMIT_KEY="cacheLimitBytes";
    private static final long MIB=1024L*1024;
    private static final long[] LIMITS={Long.MAX_VALUE,512*MIB,1024*MIB,2048*MIB,4096*MIB,8192*MIB};
    private static final String[] LIMIT_NAMES={"不限大小","512 MiB","1 GiB","2 GiB","4 GiB","8 GiB"};
    private int limitIndex(){
        long value=prefs.getLong(LIMIT_KEY,Long.MAX_VALUE);
        for(int i=0;i<LIMITS.length;i++)if(LIMITS[i]==value)return i;
        return 0;
    }
    private String limitSummary(){return "单个视频 · "+LIMIT_NAMES[limitIndex()];}
    private static final String PROFILE_KEY="hlsProfile";
    private LinearLayout profileSettings(){
        LinearLayout panel=card();
        add(panel,title("HLS 请求特征",18));
        HlsProfile.Id current=HlsProfile.parse(prefs.getString(PROFILE_KEY,null)).id;
        Button select=action(current.label+"  ›",ACCENT,CARD,BORDER,()->{});
        select.setOnClickListener(v->{
            HlsProfile.Id[] ids=HlsProfile.Id.values();
            String[] names=new String[ids.length];
            for(int i=0;i<ids.length;i++)names[i]=ids[i].label+" · "+ids[i].detail;
            PocketSheet.choices(this,"HLS 客户端特征","用于验证服务端对客户端的识别，只影响请求形态。按缓冲节奏取片时，缓存耗时接近视频时长。只有「完全伪装」会像浏览器一样携带网页会话的 Cookie。",
                names,current.ordinal(),i->{
                    prefs.edit().putString(PROFILE_KEY,ids[i].name()).apply();
                    select.setText(ids[i].label+"  ›");
                });
        });
        add(panel,select);
        add(panel,label("只改变清单与分段请求的头、连接和节奏，不改变可保存的来源范围。「完全伪装」会向所请求的主机发送当前网页会话的 Cookie。",13,MUTE));
        return panel;
    }
    private LinearLayout sizeSettings(){
        LinearLayout panel=card();
        add(panel,title("缓存大小",18));
        Button select=action(limitSummary()+"  ›",ACCENT,CARD,BORDER,()->{});
        select.setOnClickListener(v->PocketSheet.choices(this,"单个视频大小上限","仅对新加入的缓存任务生效",LIMIT_NAMES,limitIndex(),i->{
            prefs.edit().putLong(LIMIT_KEY,LIMITS[i]).apply();
            select.setText(limitSummary()+"  ›");
        }));
        add(panel,select);
        add(panel,label("适用于 HLS 和站点授权视频。系统直链下载不受此设置影响。大文件转封装需要额外空间。",13,MUTE));
        return panel;
    }
    private void showSettings(){
        if("settings".equals(screen))return;
        startScreen("settings","设置");
        LinearLayout list=scrollContent();
        add(list,parallelSettings());
        add(list,sizeSettings());
        add(list,profileSettings());
        LinearLayout tips=card();add(tips,title("播放手势",18));
        add(tips,label("横滑预览进度，松开跳转。左侧上下滑调亮度，右侧上下滑调音量。",14,MUTE));add(list,tips);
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
        if(updater!=null)add(updates,action("检查更新",ACCENT,CARD,BORDER,()->updater.check(true)));
        else add(updates,label("独立测试版 · 不接收正式版更新",13,MUTE));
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
                beginFullscreen();
                int session=fullscreenSession;
                String dimensions="(function(){var f=document.fullscreenElement||document.webkitFullscreenElement,"
                    +"v=f&&(f.tagName==='VIDEO'?f:f.querySelector('video'));"
                    +"if(!v)v=Array.from(document.querySelectorAll('video')).find(x=>!x.paused&&!x.ended);"
                    +"return v&&v.videoWidth&&v.videoHeight?Math.sign(v.videoWidth-v.videoHeight):null})()";
                web.evaluateJavascript(dimensions,result->{
                    if(customVideo==v&&session==fullscreenSession)
                        orientVideo("-1".equals(result)?-1:"0".equals(result)?0:1);
                });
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
    private void beginFullscreen(){
        fullscreenSession++;
        previousOrientation=getRequestedOrientation();
        immersive(true);
    }
    private void orientVideo(int aspect){
        if(aspect!=0)setRequestedOrientation(aspect>0?
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
    }
    private void endFullscreen(){
        immersive(false);
        setRequestedOrientation(previousOrientation);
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
        endFullscreen();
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
        if(preparation!=null)finishLocalSave(preparation);
    }
    private void proposeAuthorized(URI endpoint){
        WebView view=web;
        String page=view==null?null:view.getUrl();
        if(failedLoad||AuthorizedFile.sameOrigin(page,endpoint.toString())==null)return;
        if(preparation!=null){toast("请等待当前视频解析完成");return;}
        chooseCategory("保存站点授权视频","使用你在此网站的登录状态申请离线权限；文件保存在本机。\n"+limitSummary(),
            currentSaveCategory(),"开始保存",category->{
                if(preparation!=null||view!=web||!"browser".equals(screen)||!Objects.equals(page,view.getUrl())){
                    toast("当前页面已变更或正在解析视频");return;
                }
                AtomicBoolean job=new AtomicBoolean();preparation=job;
                requestingAuthorization=true;
                toast("正在请求网站离线授权");
                offlineAuthorization.request(view,page,endpoint,grant->{
                    requestingAuthorization=false;
                    if(finishLocalSave(job)&&!job.get()){
                        if(grant.bytes>LIMITS[limitIndex()]){
                            toast("视频超过 "+LIMIT_NAMES[limitIndex()]+"，可在设置中调整缓存大小");return;
                        }
                        submit(grant.title,"站点授权",task->saveAuthorized(grant,category,task));
                    }
                },error->{
                    requestingAuthorization=false;
                    if(finishLocalSave(job)&&!job.get())downloadError("站点离线授权",error);
                });
            });
    }
    private void saveAuthorized(AuthorizedFile.Grant grant,String category,CacheQueue.Task task){
        AtomicBoolean job=task.cancelled;
        File dir=getFilesDir(),cacheDir=getCacheDir();
        transfers.execute(()->{
            File partial=null,output=null;
            boolean saved=false;
            String failure="";
            String stage="授权文件下载";
            try{
                partial=File.createTempFile("site-offline-", ".part",cacheDir);
                AuthorizedFile.download(grant,partial,job::get,task.progress::set);
                stage="授权文件校验";
                validateClearVideo(partial,job);
                if(task.beginCommit()){
                    stage="授权文件保存";
                    String suffix="video/webm".equals(grant.mime)?".webm":".mp4";
                    output=new File(dir,"offline-"+UUID.randomUUID()+suffix);
                    if(!partial.renameTo(output))throw new IOException("Move");
                    String key="hls:"+output.getName();
                    catalog.move(key,category);
                    if(grant.title!=null&&!grant.title.isEmpty())catalog.renameVideo(key,grant.title);
                    saved=true;
                }
            }catch(IOException|RuntimeException e){failure=stage+" · "+DownloadFailure.describe(e);}
            finally{
                if(partial!=null&&partial.exists())partial.delete();
                if(!saved&&output!=null&&output.exists())output.delete();
            }
            final boolean ok=saved;
            final String detail=failure;
            ui.post(()->{if(complete(task))transferResult(task,ok?"站点授权视频已保存":null,detail);});
        });
    }
    private void downloadError(String stage,String detail){
        if(isDestroyed()||isFinishing())return;
        new AlertDialog.Builder(this).setTitle(stage+"失败").setMessage(detail)
            .setPositiveButton("知道了",null).show();
    }
    private void transferResult(CacheQueue.Task task,String success,String detail){
        if(success!=null)toast(success);
        else if(task.cancelled.get())toast("已取消缓存");
        else Toast.makeText(this,detail,Toast.LENGTH_LONG).show();
    }
    private void offerHls(URI manifest,String pageUrl,String title){
        if(preparation!=null){toast("请等待当前视频解析完成");return;}
        inspectHls(new HlsCache(pageUrl,HlsProfile.parse(prefs.getString(PROFILE_KEY,null)),
            uri->(javax.net.ssl.HttpsURLConnection)uri.toURL().openConnection(),
            (HlsCache.CookieSource)uri->CookieManager.getInstance().getCookie(uri.toString())),manifest,null,title,Collections.emptySet());
    }
    private void inspectHls(HlsCache source,URI manifest,ClearHls.Variant selected,String title,Set<URI> ancestors){
        if(preparation!=null){toast("请等待当前视频解析完成");return;}
        AtomicBoolean job=new AtomicBoolean();preparation=job;
        toast(selected==null?"正在读取视频清单":"正在读取画质清单");
        if("offline".equals(screen))showOffline();
        worker.execute(()->{
            try{
                HlsCache.Playlist result=source.playlist(manifest,ancestors,job::get);
                ui.post(()->{
                    if(!finishLocalSave(job)||job.get())return;
                    if(result.plan!=null){
                        chooseHlsCategory(result.url,result.plan,selected==null?"源清晰度":selected.label,
                            selected==null?0:selected.bandwidth,source,title);
                        return;
                    }
                    Set<URI> path=new HashSet<>(ancestors);
                    path.add(result.url);
                    List<ClearHls.Variant> variants=result.variants;
                    if(variants.size()==1){
                        ClearHls.Variant next=variants.get(0);
                        inspectHls(source,next.uri,selected==null?next:selected,title,path);
                        return;
                    }
                    new PocketSheet(this,"选择清晰度","HLS  ·  "+result.url.getHost()).present(variants.size(),(row,i)->{
                        ClearHls.Variant choice=variants.get(i);
                        row.fill("HLS",choice.label,choice.bandwidth>0?String.format(Locale.ROOT,"%.1f Mbps",choice.bandwidth/1e6):"源站画质",ACCENT);
                    },i->{
                        ClearHls.Variant next=variants.get(i);
                        inspectHls(source,next.uri,next,title,path);
                    });
                });
            }catch(IOException|RuntimeException e){
                ui.post(()->{
                    if(finishLocalSave(job)&&!job.get())downloadError(selected==null?"HLS 视频清单读取":"HLS 画质清单读取",
                        manifest.getHost()+"\n"+DownloadFailure.describe(e));
                });
            }
        });
    }
    private void chooseHlsCategory(URI uri,ClearHls.Plan plan,String quality,long bitrate,HlsCache source,String title){
        boolean ts=ClearHls.TS.equals(plan.container);
        chooseCategory("缓存 · "+quality,estimate(plan.durationSeconds,bitrate)+(ts?
            "将无损封装为本地 MP4，不重新编码。":
            "保存为本地 MP4，不重新编码。")+"请保持应用运行。\n"+limitSummary(),
            currentSaveCategory(),"开始缓存",category->cacheHls(uri,plan,quality,category,source,title));
    }
    /** Bitrate × duration is only an estimate; playlists carry no byte sizes. */
    private String estimate(double seconds,long bitrate){
        if(seconds<=0)return "";
        String line="时长 "+time((int)(seconds*1000));
        return bitrate>0?line+" · 预估约 "+size((long)(bitrate*seconds/8))+"\n":line+"\n";
    }
    private void cacheHls(URI uri,ClearHls.Plan plan,String quality,String category,HlsCache source,String title){
        long limit=LIMITS[limitIndex()];
        submit(TextUtils.isEmpty(title)?uri.getHost():title,"HLS · "+quality,task->downloadHls(uri,plan,quality,category,source,title,limit,task));
    }
    private void downloadHls(URI uri,ClearHls.Plan plan,String quality,String category,HlsCache source,String title,long limit,CacheQueue.Task task){
        AtomicBoolean job=task.cancelled;
        File dir=getFilesDir(), cacheDir=getCacheDir();
        transfers.execute(()->{
            File temp=null,mp4=null,output=null;
            boolean saved=false;
            String stage="HLS 分段下载",failure="";
            try{
                ClearHls.Plan chosen=plan;
                temp=File.createTempFile("hls-cache-", ".part",cacheDir);
                source.download(chosen,temp,limit,job::get,task.progress::set);
                task.progress.set(100);
                stage="HLS 视频校验";
                validateClearVideo(temp,job);
                if(!job.get()){
                    if(ClearHls.TS.equals(chosen.container)){
                        task.progress.set(101);
                        mp4=File.createTempFile("hls-remux-", ".part",cacheDir);
                        try{TsRemux.toMp4(temp,mp4,limit,job::get);validateClearVideo(mp4,job);}
                        catch(IOException|RuntimeException ex){
                            mp4.delete();mp4=null;
                            // A cancelled remux is not a remux failure: never keep a stream the user stopped.
                            if(job.get())throw new IOException("Cancelled");
                        }
                    }
                    if(!task.beginCommit())throw new IOException("Cancelled");
                    stage="HLS 文件保存";
                    boolean remuxed=mp4!=null;
                    boolean tsFallback=!remuxed&&ClearHls.TS.equals(chosen.container);
                    output=new File(dir,"hls-"+UUID.randomUUID()+(tsFallback?".ts":".mp4"));
                    if(!(remuxed?mp4:temp).renameTo(output))throw new IOException("Move");
                    String key="hls:"+output.getName();
                    catalog.move(key,category);
                    catalog.renameVideo(key,title==null||title.isEmpty()?"网页视频 · "+quality:title);
                    saved=true;
                }
            }catch(IOException|RuntimeException e){failure=stage+" · "+DownloadFailure.describe(e);}
            finally{
                if(temp!=null&&temp.exists())temp.delete();
                if(mp4!=null&&mp4.exists())mp4.delete();
                if(!saved&&output!=null&&output.exists())output.delete();
            }
            final boolean ok=saved, transport=output!=null&&output.getName().endsWith(".ts");
            final String detail=failure;
            ui.post(()->{if(complete(task))transferResult(task,ok?(transport?"已缓存到片库（TS 封装）":"已缓存到片库"):null,detail);});
        });
    }
    private boolean finishLocalSave(AtomicBoolean job){
        if(isDestroyed()||isFinishing()||preparation!=job)return false;
        preparation=null;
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
        PocketSheet.choices(this,"按分类查看","片库筛选",labels.toArray(new String[0]),ids.indexOf(catalog.filter(categories)),i->{
            catalog.setFilter(ids.get(i));offlineScroll=null;showOffline();
        });
    }
    private void manageCategories(){
        List<VideoCatalog.Category> categories=catalog.categories();
        String[] rows=new String[categories.size()+1];
        rows[0]="＋  新建分类";
        for(int i=0;i<categories.size();i++)rows[i+1]=categories.get(i).name;
        PocketSheet.choices(this,"管理分类","选择分类以重命名或删除",rows,-1,i->{
            if(i==0){editCategory(null,id->{showOffline();manageCategories();});return;}
            VideoCatalog.Category category=categories.get(i-1);
            PocketSheet.choices(this,category.name,"分类管理",new String[]{"重命名分类","删除分类"},-1,action->{
                    if(action==0)editCategory(category,id->{showOffline();manageCategories();});
                    else new AlertDialog.Builder(this).setTitle("删除分类？")
                        .setMessage("「"+category.name+"」的视频会移到未分类，文件不会删除。")
                        .setNegativeButton("取消",null).setPositiveButton("删除分类",(confirm,which)->{
                            catalog.removeCategory(category.id);showOffline();manageCategories();
                        }).show();
                });
        });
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
    private void submit(String name,String format,java.util.function.Consumer<CacheQueue.Task> start){
        CacheQueue.Task t=new CacheQueue.Task(TextUtils.isEmpty(name)?"网页视频":name,format,start);
        queue.submit(t);
        if(queue.tasks().contains(t))toast(t.waiting()?"已加入等待队列":"已开始下载，可在片库查看");
        queueChanged();
    }
    private boolean complete(CacheQueue.Task task){
        if(isDestroyed()||isFinishing()||!queue.finish(task))return false;
        queueChanged();
        return true;
    }
    private void queueChanged(){
        updateBadge();
        if("offline".equals(screen))showOffline();
    }
    private void updateBadge(){
        int n=queue.tasks().size();
        if(libraryTab!=null){
            libraryTab.setText(n==0?"片库":"片库 · "+n);
            libraryTab.setContentDescription("片库"+(n==0?"":"，"+n+" 个任务"));
        }
    }
    private boolean tracked(long id){
        for(CacheQueue.Task task:queue.tasks())if(task.downloadId==id)return true;
        return false;
    }
    private void restoreDownloads(){
        try(Cursor c=dm.query(new DownloadManager.Query().setFilterByStatus(
                DownloadManager.STATUS_PENDING|DownloadManager.STATUS_RUNNING|DownloadManager.STATUS_PAUSED))){
            while(c!=null&&c.moveToNext()){
                long id=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID));
                String key="download:"+id;
                if(prefs.contains(key))queue.restore(catalog.title(key,prefs.getString(key,"直链视频")),id);
            }
        }catch(RuntimeException ignored){}
        if(queue.active()>0)schedulePoll();
    }
    private final Runnable poll=this::pollDownloads;
    private void schedulePoll(){
        ui.removeCallbacks(poll);
        ui.postDelayed(poll,1200);
    }
    private void pollDownloads(){
        List<CacheQueue.Task> direct=new ArrayList<>();
        for(CacheQueue.Task t:queue.tasks())if(t.downloadId>=0)direct.add(t);
        if(direct.isEmpty())return;
        long[] ids=new long[direct.size()];
        for(int i=0;i<ids.length;i++)ids[i]=direct.get(i).downloadId;
        worker.execute(()->{
            Map<Long,Integer> states=new HashMap<>();
            try(Cursor c=dm.query(new DownloadManager.Query().setFilterById(ids))){
                if(c==null)throw new IllegalStateException();
                while(c.moveToNext()){
                    int state=c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    if(state==DownloadManager.STATUS_FAILED||state==DownloadManager.STATUS_SUCCESSFUL)continue;
                    long done=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                    long total=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                    states.put(c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)),
                        state==DownloadManager.STATUS_PAUSED?-2:total<=0?-1:(int)Math.min(100,done*100/total));
                }
            }catch(RuntimeException e){
                ui.post(()->{if(!isDestroyed())schedulePoll();});return;
            }
            ui.post(()->{
                if(isDestroyed()||isFinishing())return;
                boolean changed=false;
                for(CacheQueue.Task t:direct){
                    Integer value=states.get(t.downloadId);
                    if(value==null)changed|=queue.finish(t);
                    else t.progress.set(value);
                }
                if(changed)queueChanged();
                schedulePoll();
            });
        });
    }
    private LinearLayout parallelSettings(){
        LinearLayout panel=card(),line=row();
        weight(line,title("同时下载",18));
        TextView value=title("",20);value.setTextColor(ACCENT);
        line.addView(value);add(panel,line);
        SeekBar slider=new SeekBar(this);
        slider.setMin(1);slider.setMax(CacheQueue.MAX);slider.setProgress(queue.limit());
        slider.setContentDescription("同时下载任务数");
        value.setText(queue.limit()+" 个");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar v){}
            public void onStopTrackingTouch(SeekBar v){applyLimit(v.getProgress());}
            public void onProgressChanged(SeekBar v,int n,boolean user){
                value.setText(n+" 个");
                if(user&&!v.isPressed())applyLimit(n);
            }
            private void applyLimit(int n){
                queue.setLimit(n);prefs.edit().putInt("parallel",n).apply();updateBadge();
            }
        });
        panel.addView(slider,new LinearLayout.LayoutParams(-1,dp(48)));
        add(panel,label("1 – "+CacheQueue.MAX+" 个，默认 5 个。超出后按添加顺序等待，调低上限不会中断下载。",13,MUTE));
        return panel;
    }
    private void renderQueue(LinearLayout list){
        if(preparation!=null){
            LinearLayout line=row();
            weight(line,label(requestingAuthorization?"正在请求站点授权…":"正在读取视频清单…",14,ACCENT));
            line.addView(action("取消",MUTE,CARD,0,()->{
                if(preparation==null)return;
                preparation.set(true);
                if(requestingAuthorization){offlineAuthorization.cancel();cancelPendingAuthorization();}
                else finishLocalSave(preparation);
            }));
            add(list,line);
        }
        if(queue.tasks().isEmpty())return;
        LinearLayout panel=card(),head=row();
        weight(head,title("下载队列",18));
        head.addView(label(queue.active()+" 进行中  ·  "+(queue.tasks().size()-queue.active())+" 等待",13,ACCENT));
        add(panel,head);
        int position=0;
        for(CacheQueue.Task t:queue.tasks()){
            LinearLayout line=row(),copy=column();
            TextView name=title(t.name,15);name.setSingleLine();name.setEllipsize(TextUtils.TruncateAt.END);
            copy.addView(name);space(copy,4);
            TextView note=label("",12,MUTE);copy.addView(note);weight(line,copy);
            Button cancel=action("取消",MUTE,Color.TRANSPARENT,0,()->{
                if(t.downloadId>=0){
                    try(Cursor c=dm.query(new DownloadManager.Query().setFilterById(t.downloadId))){
                        if(c==null){toast("无法查询任务状态");return;}
                        if(c.moveToFirst()&&c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))!=DownloadManager.STATUS_SUCCESSFUL){
                            dm.remove(t.downloadId);catalog.removeVideo("download:"+t.downloadId);
                        }
                    }
                    catch(RuntimeException ex){toast("无法取消下载");return;}
                    queue.finish(t);
                }else queue.cancel(t);
                queueChanged();
            });
            cancel.setEnabled(!t.cancelled.get());cancel.setContentDescription("取消下载 "+t.name);
            line.addView(cancel);panel.addView(line);
            ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            bar.setProgressTintList(ColorStateList.valueOf(0xff75e2c4));
            panel.addView(bar,new LinearLayout.LayoutParams(-1,dp(8)));space(panel,10);
            if(t.waiting()){
                note.setText(t.format+"  ·  排队第 "+(++position)+" 位");continue;
            }
            note.setTextColor(ACCENT);
            Runnable update=()->{
                int p=t.progress.get();
                String state=t.cancelled.get()?"正在取消…":p==-2?"系统暂停":p<0?"下载中":p>100?"正在封装":p==100?"正在校验":p+"%";
                note.setText(t.format+"  ·  "+state);
                bar.setIndeterminate(p==-1);
                bar.setProgress(Math.max(0,Math.min(100,p)),true);
            };
            meters.add(update);update.run();
        }
        add(panel,label("请保持应用运行，退出后排队任务将清空。",12,MUTE));
        add(list,panel);
        if(!meters.isEmpty())ui.postDelayed(tick,500);
    }
    private void enqueue(URI u,String mime,String pageUrl,String category){
        String name=Policy.safeName(u,mime);
        submit(name,"直链",task->startDirect(task,name,u,pageUrl,category));
    }
    private void startDirect(CacheQueue.Task task,String name,URI u,String pageUrl,String category){
        try{
            DownloadManager.Request req=new DownloadManager.Request(Uri.parse(u.toString()));
            String referer=HlsCache.refererOrigin(pageUrl);
            if(referer!=null)req.addRequestHeader("Referer",referer);
            req.setTitle(name).setDescription("视频口袋 • 授权视频")
                .setMimeType(name.endsWith(".webm")?"video/webm":"video/mp4")
                .setAllowedOverRoaming(false)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(this,Environment.DIRECTORY_MOVIES,UUID.randomUUID()+"-"+name);
            long id=dm.enqueue(req);
            task.downloadId=id;
            catalog.addDownload("download:"+id,name,category);
            schedulePoll();
        }catch(RuntimeException ex){queue.finish(task);toast("无法启动下载");}
    }

    private void showOffline(){
        int previous="offline".equals(screen)&&offlineScroll!=null?offlineScroll.getScrollY():0;
        startScreen("offline","片库");
        LinearLayout list=scrollContent();
        renderQueue(list);
        LinearLayout intro=card();hero(intro);
        add(intro,title("添加到片库",18));
        Button link=action("＋  添加视频直链",BG,ACCENT,0,this::enterDownload);add(intro,link);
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
            long id=entry.getKey();
            if(tracked(id))continue;
            String key="download:"+id;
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
                    int reason=c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
                    note="直链下载失败 · "+(reason>=400&&reason<=599?DownloadFailure.http(reason):
                        reason==DownloadManager.ERROR_INSUFFICIENT_SPACE?"存储空间不足":
                        reason==DownloadManager.ERROR_TOO_MANY_REDIRECTS?"重定向次数过多":
                        reason==DownloadManager.ERROR_CANNOT_RESUME?"系统无法续传，请重新下载":"系统错误 "+reason);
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
        if(!any){
            LinearLayout empty=card();empty.setGravity(Gravity.CENTER);
            TextView hint=label(VideoCatalog.ALL.equals(filter)?"保存完成的视频会出现在这里":"此分类暂时没有视频",14,MUTE);
            hint.setGravity(Gravity.CENTER);hint.setPadding(0,dp(12),0,dp(10));
            hint.setCompoundDrawables(null,new TabIcon("offline",ACCENT,dp(34)),null,null);
            hint.setCompoundDrawablePadding(dp(12));add(empty,hint);add(list,empty);
        }
        add(list,label("文件保存在本应用的本地目录，卸载应用会删除。",12,MUTE));
        ScrollView restore=offlineScroll; if(previous>0)restore.post(()->restore.scrollTo(0,previous));
        if(pending && !isFinishing())ui.postDelayed(refresh,2500);
    }
    private void item(LinearLayout list,String key,String name,String detail,String category,List<VideoCatalog.Category> categories,
                      Runnable open,Runnable remove,String removeLabel){
        LinearLayout panel=card();
        TextView nameView=title(name,15);nameView.setMaxLines(2);nameView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout line=row(),copy=column();
        Button play=action(open==null?"↓":"▶",open==null?MUTE:BG,open==null?BORDER:0xff83e1c7,0,()->{if(open!=null)open.run();});
        play.setEnabled(open!=null);play.setContentDescription((open==null?"未就绪 ":"播放 ")+name);
        line.addView(play,dp(48),dp(48));gap(line,12);
        copy.addView(nameView);space(copy,5);
        copy.addView(label(detail+"  ·  "+catalog.categoryLabel(category,categories),12,MUTE));
        if(open!=null)copy.setOnClickListener(v->open.run());
        weight(line,copy);
        Button more=action("⋯",MUTE,Color.TRANSPARENT,0,()->PocketSheet.choices(this,name,"管理视频",new String[]{"移动分类","重命名视频",removeLabel},-1,choice->{
                if(choice==0)chooseCategory("移动分类","选择「"+name+"」的新分类。",category,"移动",id->{
                    catalog.move(key,id);showOffline();
                });
                else if(choice==1)nameDialog("重命名视频",name,80,updated->{
                    if(!catalog.renameVideo(key,updated))return false;
                    showOffline();return true;
                });
                else askDelete(name,remove);
            }));more.setTextSize(21);more.setContentDescription("管理 "+name);
        line.addView(more);add(panel,line);add(list,panel);
    }
    private void askDelete(String name,Runnable remove){
        new AlertDialog.Builder(this).setTitle("移除本地项目？").setMessage(name)
            .setNegativeButton("保留",null).setPositiveButton("移除",(d,w)->remove.run()).show();
    }
    private void pickSample(){
        if(savingSample)return;
        PocketSheet.choices(this,"样片清晰度","离线样片  ·  MP4",QUALITIES,-1,i->{
            String quality=QUALITIES[i];
            chooseCategory("保存 "+quality+" 样片","选择分类后将样片保存到本地，无需联网。",
                currentSaveCategory(),"保存",id->copySample(quality,id));
        });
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
        playbackFrame=frame;
        videoAspect=0;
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
        player.setOnPreparedListener(mp->{
            videoAspect=mp.getVideoWidth()-mp.getVideoHeight();
            if(localFullscreen)orientVideo(videoAspect);
            prepared=true;updatePlayback();
        });
        player.setOnCompletionListener(mp->updatePlayback());
        player.setOnErrorListener((m,w,x)->{
            prepared=false;updatePlayback();playerTime.setText("无法播放该文件");toast("这个视频文件无法播放");return true;
        });
        installSwipes(frame);
        player.setVideoURI(uri);player.start();updatePlayback();ui.post(playbackTick);
    }
    private float originalBrightness;
    private void brightness(float level){
        WindowManager.LayoutParams p=getWindow().getAttributes();
        p.screenBrightness=level;getWindow().setAttributes(p);
    }
    private void installSwipes(FrameLayout frame){
        originalBrightness=getWindow().getAttributes().screenBrightness;
        android.media.AudioManager audio=getSystemService(android.media.AudioManager.class);
        int stream=android.media.AudioManager.STREAM_MUSIC;
        int slop=ViewConfiguration.get(this).getScaledTouchSlop();
        TextView hud=title("",17);
        hud.setGravity(Gravity.CENTER);hud.setPadding(dp(22),dp(14),dp(22),dp(14));
        hud.setBackground(surface(0xe5222936,0x336f92b6,18));hud.setVisibility(View.INVISIBLE);
        frame.addView(hud,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        View pad=new View(this);frame.addView(pad,new FrameLayout.LayoutParams(-1,-1));
        pad.setContentDescription("播放或暂停，横滑调进度，左侧竖滑调亮度，右侧竖滑调音量");
        pad.setOnClickListener(v->{
            if(localFullscreen)playerControls.setVisibility(playerControls.isShown()?View.GONE:View.VISIBLE);
            else togglePlayback();
        });
        pad.setOnTouchListener(new View.OnTouchListener(){
            float x,y,base;
            int mode,start,target,max;
            boolean tracking;
            final Runnable hide=()->hud.animate().alpha(0f).setDuration(160).start();
            public boolean onTouch(View v,MotionEvent e){
                int event=e.getActionMasked();
                if(event==MotionEvent.ACTION_DOWN){
                    if(!prepared||player==null||seeking)return false;
                    x=e.getX();y=e.getY();mode=PlaybackSwipe.TAP;
                    start=target=player.getCurrentPosition();tracking=true;
                    return true;
                }
                if(!tracking)return true;
                if(event==MotionEvent.ACTION_CANCEL||e.getPointerCount()>1||!prepared||player==null){
                    tracking=false;
                    if(mode==PlaybackSwipe.SEEK)seeking=false;
                    hud.removeCallbacks(hide);hide.run();updatePlayback();return true;
                }
                float dx=e.getX()-x,dy=e.getY()-y;
                if(mode==PlaybackSwipe.TAP){
                    mode=PlaybackSwipe.direction(x,dx,dy,v.getWidth(),slop);
                    if(mode==PlaybackSwipe.SEEK)seeking=true;
                    if(mode==PlaybackSwipe.LIGHT){
                        base=getWindow().getAttributes().screenBrightness;
                        if(base<0)base=android.provider.Settings.System.getInt(getContentResolver(),
                                android.provider.Settings.System.SCREEN_BRIGHTNESS,128)/255f;
                    }
                    if(mode==PlaybackSwipe.SOUND){
                        max=Math.max(1,audio.getStreamMaxVolume(stream));
                        base=audio.getStreamVolume(stream)/(float)max;
                    }
                }
                if(mode!=PlaybackSwipe.TAP){
                    hud.removeCallbacks(hide);hud.animate().cancel();
                    if(hud.getVisibility()!=View.VISIBLE||hud.getAlpha()<1){
                        hud.animate().cancel();hud.setVisibility(View.VISIBLE);hud.setAlpha(1);
                    }
                    if(mode==PlaybackSwipe.SEEK){
                        int total=player.getDuration();
                        target=PlaybackSwipe.target(start,total,dx,v.getWidth());
                        String position=time(target)+" / "+time(total);
                        hud.setText((target>=start?"+":"−")+time(Math.abs(target-start))+"\n"+position);
                        seek.setProgress(target);playerTime.setText(position);
                    }else{
                        float level=PlaybackSwipe.level(base,dy,v.getHeight());
                        if(mode==PlaybackSwipe.LIGHT){
                            level=Math.max(.03f,level);brightness(level);
                            hud.setText("亮度   "+Math.round(level*100)+"%");
                        }else{
                            int value=Math.round(max*level);
                            try{
                                if(audio.getStreamVolume(stream)!=value)audio.setStreamVolume(stream,value,0);
                                hud.setText("音量   "+Math.round(100f*audio.getStreamVolume(stream)/max)+"%");
                            }catch(SecurityException denied){hud.setText("系统限制音量调整");}
                        }
                    }
                }
                if(event==MotionEvent.ACTION_UP){
                    tracking=false;
                    if(mode==PlaybackSwipe.TAP)v.performClick();
                    else{
                        if(mode==PlaybackSwipe.SEEK){
                            seeking=false;
                            if(player.getDuration()>0)player.seekTo(target);
                        }
                        hud.postDelayed(hide,450);
                    }
                }
                return true;
            }
        });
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
        detach(playerControls);
        if(on){
            playbackFrame.addView(playerControls,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
            playerControls.setBackgroundColor(0xcc10141c);
            playerControls.setVisibility(View.GONE);
            beginFullscreen();
            orientVideo(videoAspect);
        }else{
            body.addView(playerControls,new LinearLayout.LayoutParams(-1,-2));
            playerControls.setBackgroundColor(Color.TRANSPARENT);
            playerControls.setVisibility(View.VISIBLE);
            endFullscreen();
        }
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
        if(preparation!=null)preparation.set(true);
        queue.close();transfers.shutdownNow();
        if(browserActions!=null)browserActions.destroy();
        if(updater!=null)updater.destroy();
        ui.removeCallbacksAndMessages(null);worker.shutdown();
        if(player!=null)player.stopPlayback();if(web!=null){detach(web);web.destroy();}
        super.onDestroy();
    }
}
