package local.bookdoctorc;

import org.junit.Test;
import static org.junit.Assert.*;

public class CardGeometryTest {
    @Test public void adaptiveRadiusAndSymmetry() {
        for(float scale:new float[]{1,2.625f,3,4}) {
            for(int h:new int[]{0,64,98,128,182,190,320}) {
                float e=CardGeometry.extent(62*scale,400*scale,h*scale);
                assertEquals(h*62f/402f*1.528665f*scale,e,.001f);
                assertEquals(e,CardGeometry.extent(62*scale,h*scale,400*scale),0);
            }
        }
    }
    @Test public void resizeAcrossCapPreservesStraightEdgesAndDensity() {
        float prev=0;
        for(int h=1;h<=1300;h++){
            float e=CardGeometry.extent(62,h,1500);
            assertTrue(e>=prev && e-prev<.24f && e<=.24f*h && e<=62*CardGeometry.SCALE);
            assertEquals(e*2.625f,CardGeometry.extent(62*2.625f,h*2.625f,1500*2.625f),.001f);
            prev=e;
        }
        assertEquals(62*CardGeometry.SCALE,prev,0);
        assertEquals(0,CardGeometry.extent(0,100,100),0);
    }
    @Test public void previewHandlesPreserveDiagonalTangent() {
        assertEquals(.62f,CardGeometry.HANDLE,0);
        assertEquals(.19f,CardGeometry.MID,0);
        assertEquals(2*CardGeometry.MID,CardGeometry.INNER,0);
    }
}
