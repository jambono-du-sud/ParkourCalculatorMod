package de.legoshi.parkourcalc.core.ui;

import de.legoshi.parkourcalc.core.ports.BoxRenderer;
import de.legoshi.parkourcalc.core.sim.AABB;
import de.legoshi.parkourcalc.core.sim.TickState;
import de.legoshi.parkourcalc.core.sim.Vec3dCore;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

public class PlayerKeyframeOverlayTest {

    @Test
    public void drawsHitboxesAndFacesArrowUsingTheOutgoingYawAndPitch() {
        BoxController boxes = new BoxController();
        boxes.add(state(1.0, 2.0, 3.0, 0.0f));
        boxes.add(state(4.0, 2.0, 6.0, 90.0f));
        boxes.setPitches(new float[]{0.0f, 30.0f});
        RecordingRenderer renderer = new RecordingRenderer();

        boxes.renderPlayerKeyframeOverlay(renderer, 0xFFFFFFFF, 0xFF00FF00);

        assertTrue(renderer.boxes > 0);
        assertTrue(renderer.triangles > 0);
        assertTrue("90-degree yaw should point the first arrow toward negative X; minX=" + renderer.minTriangleX,
                renderer.minTriangleX < 1.0 - 0.2);
        assertTrue("positive pitch should angle the arrow downward; minY=" + renderer.minTriangleY,
                renderer.minTriangleY < 2.9 - 0.1);
    }

    private static TickState state(double x, double y, double z, float yaw) {
        return new TickState(new Vec3dCore(x, y, z), true, false, false, yaw,
                null, Vec3dCore.ZERO, false, Double.NaN);
    }

    private static final class RecordingRenderer implements BoxRenderer {
        int boxes;
        int triangles;
        double minTriangleX = Double.POSITIVE_INFINITY;
        double minTriangleY = Double.POSITIVE_INFINITY;

        @Override
        public void drawBox(AABB box, int argb) {
            boxes++;
        }

        @Override
        public void drawLine(double x1, double y1, double z1, double x2, double y2, double z2, int argb) {
        }

        @Override
        public void drawTriangle(double x1, double y1, double z1, double x2, double y2, double z2,
                                 double x3, double y3, double z3, int argb) {
            triangles++;
            minTriangleX = Math.min(minTriangleX, Math.min(x1, Math.min(x2, x3)));
            minTriangleY = Math.min(minTriangleY, Math.min(y1, Math.min(y2, y3)));
        }
    }
}
