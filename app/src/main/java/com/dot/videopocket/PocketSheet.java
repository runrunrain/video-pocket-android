package com.dot.videopocket;

import android.app.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.function.IntConsumer;
import static com.dot.videopocket.MainActivity.*;

/** One lightweight, scrollable picker for sites, sources and library actions. */
final class PocketSheet extends Dialog {
    private final float density;
    private final LinearLayout panel;
    private final ListView list;
    private final TextView caption;
    private final Activity host;
    private static final int[] COLORS={0xff9ecaff,0xff73e5c1,0xffffc889,0xffc2afff,0xffffadc4};

    private int dp(int value){return Math.round(value*density);}
    private TextView text(String value,int size,int color){
        TextView t=new TextView(getContext());
        t.setText(value);t.setTextSize(size);t.setTextColor(color);
        t.setMaxLines(1);t.setEllipsize(TextUtils.TruncateAt.END);
        if(size>=15)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        return t;
    }
    private GradientDrawable shape(int color,int radius){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;
    }
    private RippleDrawable ripple(int color){
        return new RippleDrawable(ColorStateList.valueOf(0x40a8c9ff),shape(color,16),shape(Color.WHITE,16));
    }
    PocketSheet(Activity activity,String heading,String subtitle){
        super(activity,android.R.style.Theme_Material_Dialog_NoActionBar);
        host=activity;density=activity.getResources().getDisplayMetrics().density;
        Window w=getWindow();w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);w.setDimAmount(.54f);
        setCanceledOnTouchOutside(true);
        panel=new LinearLayout(getContext());panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(shape(0xff161c26,26));panel.setPadding(dp(14),dp(14),dp(14),dp(12));
        LinearLayout header=new LinearLayout(getContext());header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8),0,0,dp(12));
        LinearLayout copy=new LinearLayout(getContext());copy.setOrientation(LinearLayout.VERTICAL);
        copy.addView(text(heading,21,FG));caption=text(subtitle,13,MUTE);
        caption.setPadding(0,dp(3),0,0);copy.addView(caption);
        header.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        TextView close=text("×",24,MUTE);close.setGravity(Gravity.CENTER);
        close.setContentDescription("关闭");close.setBackground(ripple(CARD));close.setOnClickListener(v->dismiss());
        header.addView(close,dp(48),dp(48));panel.addView(header);
        list=new ListView(getContext());list.setDivider(new ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(dp(7));list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setVerticalScrollBarEnabled(false);
        panel.addView(list,new LinearLayout.LayoutParams(-1,-2,1));
        setContentView(panel);
    }
    interface Bind {void bind(Row row,int index);}
    final class Row extends LinearLayout {
        final TextView badge,name,detail,tail;
        Row(){
            super(host);setGravity(Gravity.CENTER_VERTICAL);setMinimumHeight(dp(64));
            setPadding(dp(12),dp(9),dp(4),dp(9));setBackground(ripple(CARD));
            badge=text("",14,ACCENT);badge.setGravity(Gravity.CENTER);
            badge.setTypeface(Typeface.DEFAULT_BOLD);addView(badge,dp(44),dp(42));
            LinearLayout copy=new LinearLayout(host);copy.setOrientation(VERTICAL);
            copy.setPadding(dp(12),0,0,0);
            name=text("",16,FG);name.setMaxLines(2);copy.addView(name);
            detail=text("",12,MUTE);detail.setPadding(0,dp(3),0,0);copy.addView(detail);
            addView(copy,new LayoutParams(0,-2,1));
            tail=text("›",23,MUTE);tail.setGravity(Gravity.CENTER);addView(tail,dp(48),dp(48));
        }
        void fill(String mark,String title,String note,int color){
            badge.setText(mark);badge.setTextSize(mark.length()>2?11:17);
            badge.setTextColor(color);badge.setBackground(shape((color&0xffffff)|0x20000000,13));
            name.setText(title);detail.setText(note);detail.setVisibility(note.isEmpty()?GONE:VISIBLE);
            tail.setText("›");tail.setTextColor(MUTE);
        }
        void more(Runnable action){
            tail.setText("⋯");tail.setBackground(ripple(Color.TRANSPARENT));
            tail.setContentDescription("管理 "+name.getText());
            tail.setOnClickListener(v->{dismiss();action.run();});
        }
    }
    PocketSheet present(int count,Bind bind,IntConsumer select){
        list.setAdapter(new BaseAdapter(){
            public int getCount(){return count;}
            public Object getItem(int i){return i;}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                Row row=recycled==null?new Row():(Row)recycled;
                bind.bind(row,i);
                row.setOnClickListener(v->{dismiss();select.accept(i);});
                return row;
            }
        });
        show();
        android.util.DisplayMetrics metrics=host.getResources().getDisplayMetrics();
        int width=Math.min(dp(540),metrics.widthPixels-dp(16));
        panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((int)(metrics.heightPixels*.78f),View.MeasureSpec.AT_MOST));
        getWindow().setLayout(width,panel.getMeasuredHeight());
        panel.setTranslationY(dp(30));panel.setAlpha(0);
        panel.animate().alpha(1).translationY(0).setDuration(210).setInterpolator(
                new android.view.animation.DecelerateInterpolator()).start();
        return this;
    }
    static int tint(String host){return COLORS[Math.floorMod(host.hashCode(),COLORS.length)];}
    static void choices(Activity a,String title,String subtitle,String[] options,int selected,IntConsumer select){
        new PocketSheet(a,title,subtitle).present(options.length,(row,i)->{
            String name=options[i];
            boolean destructive=name.startsWith("删除")||name.startsWith("移除")||name.equals("取消下载");
            String mark=destructive?"−":i==selected?"✓":name.startsWith("＋")?"＋":String.format(java.util.Locale.ROOT,"%02d",i+1);
            row.fill(mark,name,"",destructive?0xffff9f9f:i==selected?0xff75e2c4:ACCENT);
        },select);
    }
}
