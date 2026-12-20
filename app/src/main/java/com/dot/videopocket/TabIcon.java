package com.dot.videopocket;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Small line icons in a 24-unit viewport. */
final class TabIcon extends Drawable {
    private final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String page;
    TabIcon(String page,int color,int size){
        this.page=page;
        setBounds(0,0,size,size);
        pen.setColor(color);pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(1.8f);pen.setStrokeCap(Paint.Cap.ROUND);pen.setStrokeJoin(Paint.Join.ROUND);
    }
    @Override public void draw(Canvas c){
        c.save();
        Rect b=getBounds();c.translate(b.left,b.top);c.scale(b.width()/24f,b.height()/24f);
        if("browser".equals(page)){
            c.drawCircle(12,12,9,pen);
            Path pointer=new Path();pointer.moveTo(16,8);pointer.lineTo(13.4f,13.4f);
            pointer.lineTo(8,16);pointer.lineTo(10.6f,10.6f);pointer.close();c.drawPath(pointer,pen);
        }else if("offline".equals(page)){
            c.drawLine(6,3,18,3,pen);c.drawRoundRect(2,6.5f,22,21,4,4,pen);
            Path triangle=new Path();triangle.moveTo(10,11);triangle.lineTo(15,14);
            triangle.lineTo(10,17);triangle.close();c.drawPath(triangle,pen);
        }else{
            for(int i=0;i<3;i++){
                int x=i==1?16:8,y=5+i*7;
                c.drawLine(3,y,x-2.5f,y,pen);c.drawCircle(x,y,2.5f,pen);c.drawLine(x+2.5f,y,21,y,pen);
            }
        }
        c.restore();
    }
    @Override public void setAlpha(int alpha){pen.setAlpha(alpha);invalidateSelf();}
    @Override public void setColorFilter(ColorFilter filter){pen.setColorFilter(filter);invalidateSelf();}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
