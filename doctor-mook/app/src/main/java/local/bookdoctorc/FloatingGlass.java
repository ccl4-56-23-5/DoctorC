package local.bookdoctorc;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.View;
import java.util.function.Supplier;

final class FloatingGlass extends Drawable implements View.OnAttachStateChangeListener {
    final View owner;
    final ShelfUi ui;
    final HazeDock optics;
    final Supplier<View> source;
    final Paint tint=new Paint(Paint.ANTI_ALIAS_FLAG);

    FloatingGlass(View view,ShelfUi ui,Supplier<View> source,int color,boolean strip){
        this.owner=view;this.ui=ui;this.source=source;
        optics=new HazeDock(view);
        color(color,strip);
        view.addOnAttachStateChangeListener(this);
    }
    void color(int color,boolean strip){
        optics.surface(color);
        tint.setColor((color&0xffffff)|(strip?0x99000000:0x66000000));
        invalidateSelf();
    }
    @Override public void draw(Canvas c){
        int w=getBounds().width(),h=getBounds().height();
        optics.draw(c,owner,source.get(),0,0,w,h,ui,true,-1f);
        c.drawRoundRect(0,0,w,h,h/2f,h/2f,tint);
    }
    public void onViewDetachedFromWindow(View v){optics.release();}
    public void onViewAttachedToWindow(View v){invalidateSelf();}
    public void setAlpha(int a){}
    public void setColorFilter(ColorFilter f){}
    public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
