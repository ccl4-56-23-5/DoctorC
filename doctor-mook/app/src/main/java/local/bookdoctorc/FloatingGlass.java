package local.bookdoctorc;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewTreeObserver;
import java.util.function.Supplier;

final class FloatingGlass extends Drawable implements View.OnAttachStateChangeListener {
    private ViewTreeObserver tree;
    private final ViewTreeObserver.OnScrollChangedListener scrolled=this::refresh;
    private final ViewTreeObserver.OnPreDrawListener preDraw=this::beforeFrame;
    private void refresh(){
        if(owner.isShown())owner.invalidate();
    }
    private boolean beforeFrame(){
        View behind=source.get();
        if(behind!=null && behind.isDirty())refresh();
        return true;
    }
    final View owner;
    private ShelfUi ui;
    final HazeDock optics;
    final Supplier<View> source;
    final Paint tint=new Paint(Paint.ANTI_ALIAS_FLAG);

    FloatingGlass(View view,ShelfUi ui,Supplier<View> source,int color,boolean strip){
        this.owner=view;this.ui=ui;this.source=source;
        optics=new HazeDock(view);
        color(color,strip);
        view.addOnAttachStateChangeListener(this);
        if(view.isAttachedToWindow())onViewAttachedToWindow(view);
    }
    void theme(ShelfUi next) {
        if (ui.dark != next.dark) {
            optics.release();
            invalidateSelf();
        }
        ui = next;
    }
    void color(int color,boolean strip){
        optics.surface(color);
        // The optical layer already applies its 20% tint. Only the text strip needs a second wash.
        tint.setColor(strip ? (color & 0xffffff) | 0x99000000 : Color.TRANSPARENT);
        invalidateSelf();
    }
    @Override public void draw(Canvas c){
        int w=getBounds().width(),h=getBounds().height();
        optics.draw(c,owner,source.get(),0,0,w,h,ui,true,-1f);
        if (tint.getAlpha() != 0) c.drawRoundRect(0,0,w,h,h/2f,h/2f,tint);
    }
    public void onViewDetachedFromWindow(View v){
        if(tree!=null && tree.isAlive()){
            tree.removeOnScrollChangedListener(scrolled);
            tree.removeOnPreDrawListener(preDraw);
        }
        tree=null;
        optics.release();
    }
    public void onViewAttachedToWindow(View v){
        tree=v.getViewTreeObserver();
        tree.addOnScrollChangedListener(scrolled);
        tree.addOnPreDrawListener(preDraw);
        invalidateSelf();
    }
    public void setAlpha(int a){}
    public void setColorFilter(ColorFilter f){}
    public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
