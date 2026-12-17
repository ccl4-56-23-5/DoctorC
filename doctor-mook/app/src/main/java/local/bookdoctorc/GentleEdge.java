package local.bookdoctorc;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.ListView;
import android.widget.ScrollView;

/** A small drawing offset only. Scroll limits and the hit positions of resting rows stay native. */
final class GentleEdge {
    private final View list;
    private final float limit;
    private float last, offset;
    private ValueAnimator returnMotion;
    GentleEdge(View list){
        this.list=list;
        limit=4f*list.getResources().getDisplayMetrics().density;
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
    }
    static float pull(float current,float delta,float limit){
        return Math.max(-limit,Math.min(limit,current+delta*.045f));
    }
    private void set(float y){
        if(offset==y)return;
        offset=y;
        list.invalidate();
    }
    void touch(MotionEvent e){
        float y=e.getY();
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN -> {
                if(returnMotion!=null)returnMotion.cancel();
                last=y;
            }
            case MotionEvent.ACTION_MOVE -> {
                float delta=y-last;
                last=y;
                if(e.getPointerCount()!=1 || !ValueAnimator.areAnimatorsEnabled()){set(0);return;}
                int direction=delta>0?-1:1;
                if(!list.canScrollVertically(direction)&&list.canScrollVertically(-direction))
                    set(pull(offset,delta,limit));
                else set(0);
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release();
        }
    }
    private void release(){
        if(offset==0)return;
        returnMotion=ValueAnimator.ofFloat(offset,0);
        returnMotion.setDuration(145);
        returnMotion.setInterpolator(new DecelerateInterpolator(1.8f));
        returnMotion.addUpdateListener(a->set((float)a.getAnimatedValue()));
        returnMotion.start();
    }
    void reset(){
        if(returnMotion!=null)returnMotion.cancel();
        set(0);
    }
    void translate(Canvas c){c.translate(0,offset);}

    static class Scroll extends ScrollView {
        private final GentleEdge edge=new GentleEdge(this);
        Scroll(Context c){super(c);}
        @Override public boolean dispatchTouchEvent(MotionEvent e){edge.touch(e);return super.dispatchTouchEvent(e);}
        @Override protected void dispatchDraw(Canvas c){
            int saved=c.save();edge.translate(c);super.dispatchDraw(c);c.restoreToCount(saved);
        }
        @Override protected boolean overScrollBy(int dx,int dy,int x,int y,int rangeX,int rangeY,int maxX,int maxY,boolean touch){
            return super.overScrollBy(dx,dy,x,y,rangeX,rangeY,0,0,touch);
        }
        @Override protected void onDetachedFromWindow(){edge.reset();super.onDetachedFromWindow();}
    }
    static final class Rows extends ListView {
        private final GentleEdge edge=new GentleEdge(this);
        Rows(Context c){super(c);}
        @Override public boolean dispatchTouchEvent(MotionEvent e){edge.touch(e);return super.dispatchTouchEvent(e);}
        @Override protected void dispatchDraw(Canvas c){
            int saved=c.save();edge.translate(c);super.dispatchDraw(c);c.restoreToCount(saved);
        }
        @Override protected void onDetachedFromWindow(){edge.reset();super.onDetachedFromWindow();}
    }
}
