package de.legoshi.parkourcalc.core;

import de.legoshi.parkourcalc.core.ports.MinecraftAccess;
import de.legoshi.parkourcalc.core.ports.Simulator;
import de.legoshi.parkourcalc.core.sim.AABB;
import de.legoshi.parkourcalc.core.sim.BlockHit;
import de.legoshi.parkourcalc.core.sim.Checkpoint;
import de.legoshi.parkourcalc.core.sim.SimulationRunner;
import de.legoshi.parkourcalc.core.sim.Vec3dCore;
import de.legoshi.parkourcalc.core.ui.InputData;
import de.legoshi.parkourcalc.core.ui.InputRow;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PathfinderControllerTest {

    @Test
    public void findsLandingAndWritesKeysAndLockedAnglesWithoutMovingLiveSimulator() {
        TestSimulator simulator = new TestSimulator();
        TestMinecraftAccess mc = new TestMinecraftAccess();
        InputData input = new InputData();
        input.addRows(0, 1);
        SimulationRunner runner = new SimulationRunner(simulator);
        runner.simulate(input);

        PathfinderController controller = new PathfinderController(simulator, runner, input, mc, tick -> {});
        mc.hit = new BlockHit(0, 0, 0, de.legoshi.parkourcalc.core.sim.Face.POS_Y, new Vec3dCore(0.5, 1, 0.5));
        assertTrue(controller.captureStartBlock());
        mc.hit = new BlockHit(1, 0, 0, de.legoshi.parkourcalc.core.sim.Face.POS_Y, new Vec3dCore(1.5, 1, 0.5));
        assertTrue(controller.captureTargetBlock());

        controller.start(1, 1, true, 1, false);
        assertTrue(controller.isBusy());
        for (int i = 0; i < 10 && controller.isBusy(); i++) controller.tick();

        assertFalse(controller.isBusy());
        assertTrue(controller.status(), controller.status().startsWith("Landing found in 1 tick"));
        assertTrue(input.get(0).isKeyActive(InputRow.Key.W));
        assertTrue(input.get(0).isYawLocked());
        assertTrue(input.get(0).isPitchLocked());
        assertEquals(0.5, simulator.getCurrentPosition().x, 0.0);
    }

    @Test
    public void reportsDeadlineFailureWithoutChangingRowsOrLiveState() {
        TestSimulator simulator = new TestSimulator();
        TestMinecraftAccess mc = new TestMinecraftAccess();
        InputData input = new InputData();
        input.addRows(0, 1);
        SimulationRunner runner = new SimulationRunner(simulator);
        runner.simulate(input);

        PathfinderController controller = new PathfinderController(simulator, runner, input, mc, tick -> {});
        mc.hit = new BlockHit(0, 0, 0, de.legoshi.parkourcalc.core.sim.Face.POS_Y, new Vec3dCore(0.5, 1, 0.5));
        assertTrue(controller.captureStartBlock());
        mc.hit = new BlockHit(10, 0, 0, de.legoshi.parkourcalc.core.sim.Face.POS_Y, new Vec3dCore(10.5, 1, 0.5));
        assertTrue(controller.captureTargetBlock());

        controller.start(1, 1, true, 1, false);
        for (int i = 0; i < 10 && controller.isBusy(); i++) controller.tick();

        assertFalse(controller.isBusy());
        assertTrue(controller.status(), controller.status().contains("No landing"));
        assertNull(input.get(0).getYaw());
        assertEquals(0.5, simulator.getCurrentPosition().x, 0.0);
    }

    private static final class TestCheckpoint implements Checkpoint {
        final Vec3dCore position;
        final Vec3dCore velocity;
        final float yaw;

        TestCheckpoint(Vec3dCore position, Vec3dCore velocity, float yaw) {
            this.position = position;
            this.velocity = velocity;
            this.yaw = yaw;
        }
    }

    private static final class TestSimulator implements Simulator {
        private final Vec3dCore start = new Vec3dCore(0.5, 1.0, 0.5);
        private Vec3dCore position = start;
        private Vec3dCore velocity = Vec3dCore.ZERO;
        private float yaw;
        private InputRow row = new InputRow();

        @Override public void resetToStart() {
            position = start;
            velocity = Vec3dCore.ZERO;
            yaw = 0.0f;
        }

        @Override public void applyInput(InputRow input) {
            row = input;
            if (input.getYaw() != null) yaw = input.isYawLocked() ? input.getYaw() : yaw + input.getYaw();
        }

        @Override public void tick() {
            double dx = row.isKeyActive(InputRow.Key.W) ? 1.0 : 0.0;
            if (row.isKeyActive(InputRow.Key.S)) dx -= 1.0;
            position = position.add(dx, 0, 0);
            velocity = new Vec3dCore(dx, 0, 0);
        }

        @Override public Vec3dCore getCurrentPosition() { return position; }
        @Override public boolean isCurrentOnGround() { return true; }
        @Override public boolean isCurrentSneaking() { return row.isKeyActive(InputRow.Key.SNEAK); }
        @Override public boolean isCurrentSprinting() { return row.isKeyActive(InputRow.Key.SPRINT); }
        @Override public float getCurrentMoveForward() { return Float.NaN; }
        @Override public float getCurrentMoveStrafe() { return Float.NaN; }
        @Override public boolean isCurrentWallCollision() { return false; }
        @Override public Vec3dCore getCurrentVelocity() { return velocity; }
        @Override public boolean isCurrentSoftCollision() { return false; }
        @Override public double getCurrentCollisionAngleDegrees() { return Double.NaN; }
        @Override public float getCurrentYaw() { return yaw; }
        @Override public List<Vec3dCore> getCurrentSubtickPath() { return Collections.emptyList(); }
        @Override public Vec3dCore getStartPosition() { return start; }
        @Override public void setStartPosition(Vec3dCore position) { }
        @Override public Vec3dCore getStartVelocity() { return Vec3dCore.ZERO; }
        @Override public void setStartVelocity(Vec3dCore velocity) { }
        @Override public float getStartYaw() { return 0.0f; }
        @Override public void setStartYaw(float yaw) { }
        @Override public Checkpoint saveCheckpoint() { return new TestCheckpoint(position, velocity, yaw); }
        @Override public void restoreCheckpoint(Checkpoint checkpoint) {
            TestCheckpoint state = (TestCheckpoint) checkpoint;
            position = state.position;
            velocity = state.velocity;
            yaw = state.yaw;
        }
        @Override public void invalidate() { }
    }

    private static final class TestMinecraftAccess implements MinecraftAccess {
        BlockHit hit;

        @Override public Vec3dCore getPlayerPosition() { return new Vec3dCore(0.5, 1, 0.5); }
        @Override public float getPlayerYaw() { return 0; }
        @Override public float getPlayerPitch() { return 0; }
        @Override public Vec3dCore getEyePosition() { return new Vec3dCore(0.5, 2.62, 0.5); }
        @Override public Vec3dCore getLookDirection() { return new Vec3dCore(0, 0, 1); }
        @Override public double getInsideBlockInset() { return 0.001; }
        @Override public BlockHit getLookedAtHit() { return hit; }
        @Override public List<AABB> getBlockCollisionBoxes(int x, int y, int z) {
            return Collections.singletonList(new AABB(new Vec3dCore(x, y, z), new Vec3dCore(x + 1, y + 1, z + 1)));
        }
        @Override public boolean isMousePressedLeft() { return false; }
        @Override public boolean isMousePressedRight() { return false; }
        @Override public double getCursorScreenX() { return 0; }
        @Override public double getCursorScreenY() { return 0; }
        @Override public boolean isCtrlDown() { return false; }
        @Override public boolean isShiftDown() { return false; }
        @Override public boolean isReady() { return true; }
        @Override public boolean isSinglePlayer() { return true; }
        @Override public <T> T runOnServerThread(Supplier<T> task) { return task.get(); }
    }
}
