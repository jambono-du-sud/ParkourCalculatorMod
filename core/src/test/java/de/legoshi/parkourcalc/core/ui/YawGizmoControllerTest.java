package de.legoshi.parkourcalc.core.ui;

import de.legoshi.parkourcalc.core.sim.TickState;
import de.legoshi.parkourcalc.core.sim.Vec3dCore;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class YawGizmoControllerTest {

    @Test
    public void rightDragEditsYawAndPitchFromHeadDirection() {
        BoxController boxes = new BoxController();
        boxes.add(new TickState(new Vec3dCore(0.0, 0.0, 0.0), true, false, false, 0f,
                null, Vec3dCore.ZERO, false, Double.NaN));
        final List<Float> yaws = new ArrayList<>();
        final List<Float> pitches = new ArrayList<>();
        YawGizmoController gizmo = new YawGizmoController(
                boxes, yaws::add, (row, yaw) -> yaws.add(yaw),
                pitches::add, (row, pitch) -> pitches.add(pitch));

        Vec3dCore eye = new Vec3dCore(0.0, 0.05, -2.0);
        gizmo.tick(eye, new Vec3dCore(0.0, 0.0, 1.0), true, false, 0.0, 0.0, false);

        double yaw = Math.toRadians(35.0);
        double pitch = Math.toRadians(20.0);
        double cosPitch = Math.cos(pitch);
        Vec3dCore headDirection = new Vec3dCore(
                -Math.sin(yaw) * cosPitch, -Math.sin(pitch), Math.cos(yaw) * cosPitch);
        gizmo.tick(eye, headDirection, true, false, 3.0, 0.0, false);

        assertEquals(1, yaws.size());
        assertEquals(35.0, yaws.get(0), 1.0e-4);
        assertEquals(1, pitches.size());
        assertEquals(20.0, pitches.get(0), 1.0e-4);
    }
}
