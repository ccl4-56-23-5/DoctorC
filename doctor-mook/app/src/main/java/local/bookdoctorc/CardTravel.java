package local.bookdoctorc;

/** Start a new curve at the visible offset whenever the direction changes. */
final class CardTravel {
    private float last, bend, start, initial;
    private int direction;
    float offset(float p) {
        int next = Float.compare(p,last);
        if(next==0) return bend;
        if(next!=direction){
            direction=next;
            start=last;
            initial=bend;
        }
        float span=next>0 ? 1-start : start;
        float t=Math.abs(p-start)/span;
        last=p;
        return bend=(1-t)*(initial+next*4*t*span);
    }
    static float opacity(float p){
        float t=Math.min(1,p/.24f);
        return t*t*(3-2*t);
    }
}
