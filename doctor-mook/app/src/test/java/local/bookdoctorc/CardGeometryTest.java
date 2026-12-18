package local.bookdoctorc;

import org.junit.Test;
import static org.junit.Assert.*;

public class CardGeometryTest {
    @Test public void fixedRadiusAndSymmetry() {
        for(float scale:new float[]{1,2.625f,3,4}) {
            for(int h:new int[]{0,64,98,128,182,190,320}) {
                float e=CardGeometry.extent(62*scale,400*scale,h*scale);
                assertEquals(Math.min(94.77723f,h*.5f)*scale,e,.001f);
                assertEquals(e,CardGeometry.extent(62*scale,h*scale,400*scale),0);
            }
        }
    }
    @Test public void previewHandlesPreserveDiagonalTangent() {
        assertEquals(.62f,CardGeometry.HANDLE,0);
        assertEquals(.19f,CardGeometry.MID,0);
        assertEquals(2*CardGeometry.MID,CardGeometry.INNER,0);
    }
}
