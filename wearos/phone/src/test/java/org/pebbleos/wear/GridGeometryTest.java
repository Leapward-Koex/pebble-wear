package org.pebbleos.wear;

import org.junit.Test;
import static org.junit.Assert.*;

public class GridGeometryTest {
    @Test public void bothFeaturedRowsFitInsideRoundScreensAtFullSize() {
        assertEquals(3, GridGeometry.COLUMNS);
        for (int diameter : new int[]{320, 360, 384, 396, 432, 450, 454, 480, 512}) {
            var geometry = new GridGeometry(diameter);
            double radius = diameter / 2.0;
            for (int row = 0; row < 2; row++) {
                float center = geometry.header + (row + 0.5f) * geometry.step;
                for (int column = -1; column <= 1; column++) {
                    assertEquals(1f, geometry.scale(center, diameter, column), 0f);
                    double distance = Math.hypot(column * geometry.step, center - radius);
                    assertTrue(distance + geometry.icon / 2.0 < radius);
                    assertTrue(geometry.step > geometry.icon);
                }
            }
        }
    }

    @Test public void movingTowardsTheEdgeScalesSmoothlyWithoutOverlappingIcons() {
        var geometry = new GridGeometry(480);
        float previous = 1f;
        for (int center = 240; center >= 0; center--) {
            float scale = geometry.scale(center, 480, -1f);
            float middle = geometry.scale(center, 480, 0f);
            assertTrue(scale <= previous && previous - scale < 0.01f);
            assertTrue(scale >= 0.65f && scale <= middle);
            assertEquals(scale, geometry.scale(480 - center, 480, 1f), 0.00001f);
            float offset = geometry.offset(scale, -1f);
            assertEquals(-offset, geometry.offset(scale, 1f), 0f);
            assertTrue(geometry.step - offset >= geometry.icon * (scale + middle) / 2);
            previous = scale;
        }
    }
}
