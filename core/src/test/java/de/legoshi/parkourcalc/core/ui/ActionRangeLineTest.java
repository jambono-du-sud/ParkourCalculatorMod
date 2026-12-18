package de.legoshi.parkourcalc.core.ui;

import de.legoshi.parkourcalc.core.ports.BoxRenderer;
import de.legoshi.parkourcalc.core.render.ReachProbe;
import de.legoshi.parkourcalc.core.sim.AABB;
import de.legoshi.parkourcalc.core.sim.TickState;
import de.legoshi.parkourcalc.core.sim.Vec3dCore;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ActionRangeLineTest {

    @Test
    public void actionRangeStartsAtNodeHeadAndEndsAtReachLimit() {
        BoxController boxes = new BoxController();
        boxes.add(new TickState(new Vec3dCore(1.0, 2.0, 3.0), true, false, false, 0f,
                null, Vec3dCore.ZERO, false, Double.NaN));
        RecordingRenderer renderer = new RecordingRenderer();
        ReachProbe probe = new ReachProbe() {
            @Override
            public double eyeHeight(boolean sneaking) {
                return sneaking ? 1.5 : 1.62;
            }

            @Override
            public double hitDistance(double x, double y, double z, double dx, double dy, double dz, double max) {
                return -1.0;
            }

            @Override
            public double blockReach() {
                return 5.0;
            }
        };

        boxes.renderActionRangeLineAt(renderer, probe, 0, 90.0, 30.0, 0xFF00FF00);

        assertEquals(1.0, renderer.x1, 0.0);
        assertEquals(3.62, renderer.y1, 1.0e-12);
        assertEquals(3.0, renderer.z1, 0.0);
        assertEquals(5.0, Math.sqrt(
                square(renderer.x2 - renderer.x1)
                        + square(renderer.y2 - renderer.y1)
                        + square(renderer.z2 - renderer.z1)), 1.0e-12);
    }

    private static double square(double value) {
        return value * value;
    }

    private static final class RecordingRenderer implements BoxRenderer {
        double x1;
        double y1;
        double z1;
        double x2;
        double y2;
        double z2;

        @Override
        public void drawBox(AABB box, int argb) {}

        @Override
        public void drawLine(double x1, double y1, double z1, double x2, double y2, double z2, int argb) {
            this.x1 = x1;
            this.y1 = y1;
            this.z1 = z1;
            this.x2 = x2;
            this.y2 = y2;
            this.z2 = z2;
        }

        @Override
        public void drawTriangle(double x1, double y1, double z1, double x2, double y2, double z2,
                                 double x3, double y3, double z3, int argb) {}
    }
}
