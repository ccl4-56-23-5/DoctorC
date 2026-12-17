package local.bookdoctorc;

import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.Rect;
import android.view.View;
import android.widget.FrameLayout;
import java.util.IdentityHashMap;

/** Break the outgoing page into staggered cells in place. No button geometry or bitmaps. */
final class DissolveLayout extends FrameLayout {
    private final int cell;
    private final Path mask=new Path();
    private final Rect visible=new Rect();
    private final IdentityHashMap<View,Float> start=new IdentityHashMap<>();
    private final IdentityHashMap<View,Boolean> reverse=new IdentityHashMap<>();
    private View incoming;
    private float progress;
    DissolveLayout(android.content.Context context){
        super(context);
        cell=Math.max(1,Math.round(22*getResources().getDisplayMetrics().density));
    }

    void prepare(View target) {
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);
            // Keep each mask's orientation while an in-flight transition is redirected.
            reverse.putIfAbsent(child, child == target);
            start.put(child, incoming==null ? (child==target?0f:1f) : amount(child));
        }
        incoming=target;
        progress=0;
    }
    void pair(View cover, View lyrics, float fraction) {
        cover.setVisibility(fraction < 1 ? VISIBLE : INVISIBLE);
        lyrics.setVisibility(fraction > 0 ? VISIBLE : INVISIBLE);
        if (fraction <= 0 || fraction >= 1) {
            settle();
            return;
        }
        // A single fixed timeline works in both directions, even with repeated taps.
        if (incoming == null) prepare(lyrics);
        frame(fraction);
    }
    void frame(float p){progress=p;invalidate();}
    void settle(){incoming=null;start.clear();reverse.clear();invalidate();}
    private float amount(View child){
        float from=start.getOrDefault(child,0f);
        return from+((child==incoming?1f:0f)-from)*progress;
    }
    @Override protected boolean drawChild(Canvas c,View child,long time){
        if(incoming==null)return super.drawChild(c,child,time);
        float value=amount(child);
        if(value<=0 || !getLocalVisibleRect(visible))return false;
        if(value>=1)return super.drawChild(c,child,time);
        boolean inverted=Boolean.TRUE.equals(reverse.get(child));
        mask.rewind();
        for(int y=visible.top/cell;y*cell<visible.bottom;y++){
            for(int x=visible.left/cell;x*cell<visible.right;x++){
                int seed=x*73856093 ^ y*19349663;
                seed=(seed^(seed>>>13))*1274126177;
                float delay=((seed>>>16)&255)/255f;
                if(inverted)delay=1-delay;
                float t=Math.min(1f,(value-.65f*delay)/.35f);
                if(t<=0)continue;
                float pad=(1-t*t*(3-2*t))*cell*.5f;
                float radius=Math.min(pad,cell*.15f);
                mask.addRoundRect(x*cell+pad,y*cell+pad,(x+1)*cell-pad,(y+1)*cell-pad,
                        radius,radius,Path.Direction.CW);
            }
        }
        int save=c.save();
        c.clipPath(mask);
        boolean result=super.drawChild(c,child,time);
        c.restoreToCount(save);
        return result;
    }
}
