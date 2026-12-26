package local.bookdoctorc;

import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;

/** One tangent-continuous profile shared by surfaces, strokes, outlines and moving masks. */
final class ContinuousShape extends GradientDrawable {
    private final Path contour = new Path();
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float radius;
    private boolean card;
    static ContinuousShape card(int color,float radius) {
        ContinuousShape shape=new ContinuousShape();
        shape.adaptive(radius);
        shape.setColor(color);
        return shape;
    }
    void adaptive(float limit) {
        card=true;
        setCornerRadius(limit);
    }
    static float cardExtent(android.view.View view) {
        if(view==null || !(view.getBackground() instanceof ContinuousShape shape) || !shape.card) return 0;
        return CardGeometry.extent(shape.radius,view.getWidth(),view.getHeight());
    }
    // The now-playing strip keeps a circular thumbnail. Interpolate both
    // controls of each half arc to the destination card, including the tangent.
    static void fromRoundCover(Path path,RectF b,float start,float end,float p){
        float circle=start*(1-p), card=end*p;
        float e=circle+card;
        float a=circle*.734784f+card*CardGeometry.HANDLE;
        float m=circle*.29289322f+card*CardGeometry.MID;
        float near=circle*.105357f;
        path.moveTo(b.centerX(),b.top);
        bend(path,b.right,b.top,-1,0,e,a,m,near);
        bend(path,b.right,b.bottom,0,-1,e,a,m,near);
        bend(path,b.left,b.bottom,1,0,e,a,m,near);
        bend(path,b.left,b.top,0,1,e,a,m,near);
        path.close();
    }
    private static void bend(Path p,float x,float y,float u,float v,float e){
        bend(p,x,y,u,v,e,e*CardGeometry.HANDLE,e*CardGeometry.MID,0);
    }
    private static void bend(Path p,float x,float y,float u,float v,float e,float a,float m,float near){
        float b=2*m-near;
        p.lineTo(x+e*u,y+e*v);
        p.cubicTo(x+a*u,y+a*v,x+b*u+near*v,y+b*v-near*u,x+m*(u+v),y+m*(v-u));
        p.cubicTo(x+b*v+near*u,y-b*u+near*v,x+a*v,y-a*u,x+e*v,y-e*u);
    }
    static void cardPath(Path path,RectF box,float extent){
        cardPath(path,box.left,box.top,box.right,box.bottom,extent);
    }
    static void cardPath(Path path,float l,float t,float r,float b,float e){
        if(r<=l || b<=t) return;
        e=Math.min(e,.5f*Math.min(r-l,b-t));
        path.moveTo((l+r)*.5f,t);
        bend(path,r,t,-1,0,e);
        bend(path,r,b,0,-1,e);
        bend(path,l,b,1,0,e);
        bend(path,l,t,0,1,e);
        path.close();
    }
    static void topCardPath(Path path,float l,float t,float r,float b,float e){
        path.moveTo((l+r)*.5f,t);
        bend(path,r,t,-1,0,e);
        path.lineTo(r,b);
        path.lineTo(l,b);
        bend(path,l,t,0,1,e);
        path.close();
    }
    private int border, weight;
    private boolean dirty = true;
    ContinuousShape() { super(); }
    ContinuousShape(Orientation orientation, int[] colors) { super(orientation, colors); }

    @Override public void setCornerRadius(float value) {
        radius = value;
        dirty = true;
        invalidateSelf();
    }
    @Override public float getCornerRadius() { return radius; }
    @Override public void setStroke(int width, int color) {
        weight = width;
        border = color;
        invalidateSelf();
    }
    @Override protected void onBoundsChange(Rect r) {
        super.onBoundsChange(r);
        dirty = true;
    }
    private void update() {
        if (!dirty) return;
        Rect b = getBounds();
        contour.rewind();
        if(card) cardPath(contour,b.left,b.top,b.right,b.bottom,CardGeometry.extent(radius,b.width(),b.height()));
        else add(contour,b.left,b.top,b.right,b.bottom,radius);
        dirty = false;
    }
    @Override public void draw(Canvas c) {
        if (radius <= 0 && weight == 0) { super.draw(c); return; }
        update();
        int save=c.save();
        c.clipPath(contour);
        super.draw(c);
        if (weight > 0) {
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(2f*weight);
            ink.setColor(border);
            ink.setAlpha(Color.alpha(border)*getAlpha()/255);
            c.drawPath(contour,ink);
        }
        c.restoreToCount(save);
    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public void getOutline(Outline out) {
        update();
        if (Build.VERSION.SDK_INT>=33) out.setPath(contour);
        else {
            Rect b=getBounds();
            out.setRoundRect(b,card ? CardGeometry.extent(radius,b.width(),b.height())/CardGeometry.SCALE : radius);
        }
        out.setAlpha(getAlpha()/255f);
    }

    // Two mirrored cubics. Both initial handles lie on the straight edge, so curvature
    // starts at zero. Blend to a true circle only where the shoulders run out of space.
    private static void corner(Path p,float x,float y,float dx,float dy,float d,float cap) {
        float r=Math.min(d,cap);
        if (r<=0) { p.lineTo(x,y);return; }
        float extra=Math.min(.25f*r,cap-r);
        float extent=r+extra;
        float blend=extra*4/r;
        float m=r*(.29289322f+.014f*blend);
        float near=.105357f*r*(1-blend);
        float far=2*m-near;
        float handle=r*(.734784f+.065f*blend);
        p.lineTo(x+extent*dx,y+extent*dy);
        p.cubicTo(x+handle*dx,y+handle*dy,
                x+far*dx+near*dy,y+far*dy-near*dx,
                x+m*dx+m*dy,y+m*dy-m*dx);
        p.cubicTo(x+near*dx+far*dy,y+near*dy-far*dx,
                x+handle*dy,y-handle*dx,x+extent*dy,y-extent*dx);
    }
    static void add(Path p,RectF box,float radius){
        add(p,box.left,box.top,box.right,box.bottom,radius);
    }
    static void add(Path p,float l,float t,float r,float b,float d){
        add(p,l,t,r,b,d,d,d,d);
    }
    static void add(Path p,float l,float t,float r,float b,float tl,float tr,float br,float bl){
        if (r<=l || b<=t) return;
        float cap=.5f*Math.min(r-l,b-t);
        if (tl==tr && tr==br && br==bl && (tl>=cap || tl<=0)) {
            p.addRoundRect(l,t,r,b,Math.max(0,tl),Math.max(0,tl),Path.Direction.CW);
            return;
        }
        p.moveTo((l+r)*.5f,t);
        corner(p,r,t,-1,0,tr,cap);
        corner(p,r,b,0,-1,br,cap);
        corner(p,l,b,1,0,bl,cap);
        corner(p,l,t,0,1,tl,cap);
        p.close();
    }
    private static final ThreadLocal<Path> buffer=ThreadLocal.withInitial(Path::new);
    static void videoOutline(Outline out, float l, float t, float r, float b, float radius) {
        outline(out, l, t, r, b, radius, true);
    }
    static void outline(Outline out,int l,int t,int r,int b,float d){
        outline(out, l, t, r, b, d, false);
    }
    private static void outline(Outline out, float l, float t, float r, float b, float radius, boolean video) {
        if (r <= l || b <= t) { out.setEmpty(); return; }
        if (Build.VERSION.SDK_INT < 33) {
            out.setRoundRect(Math.round(l), Math.round(t), Math.round(r), Math.round(b), radius);
            return;
        }
        Path path = buffer.get();
        path.rewind();
        if (video) cardPath(path, l, t, r, b, CardGeometry.videoExtent(radius));
        else add(path, l, t, r, b, radius);
        out.setPath(path);
    }
    static void outline(Outline out,Rect b,float d){outline(out,b.left,b.top,b.right,b.bottom,d);}
    static void draw(Canvas canvas,RectF box,float radius,Paint paint){
        draw(canvas,box.left,box.top,box.right,box.bottom,radius,paint);
    }
    static void draw(Canvas canvas,float l,float t,float r,float b,float d,Paint paint){
        Path path=buffer.get();path.rewind();add(path,l,t,r,b,d);canvas.drawPath(path,paint);
    }
}
