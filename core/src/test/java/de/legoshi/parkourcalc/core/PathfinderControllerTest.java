package de.legoshi.parkourcalc.core;

import de.legoshi.parkourcalc.core.ports.MinecraftAccess;
import de.legoshi.parkourcalc.core.ports.Simulator;
import de.legoshi.parkourcalc.core.sim.AABB;
import de.legoshi.parkourcalc.core.sim.BlockHit;
import de.legoshi.parkourcalc.core.sim.Checkpoint;
import de.legoshi.parkourcalc.core.sim.SimulationRunner;
import de.legoshi.parkourcalc.core.sim.TickState;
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

        controller.start(1, 1, PathfinderSearchProfile.BALANCED, 1, false);
        assertTrue(controller.isBusy());
        for (int i = 0; i < 1000 && controller.isBusy(); i++) controller.tick();

        assertFalse(controller.isBusy());
        assertTrue(controller.status(), controller.status().startsWith("Landing found in 1 tick"));
        assertTrue(input.get(0).isKeyActive(InputRow.Key.W));
        assertTrue(input.get(0).isYawLocked());
        assertTrue(input.get(0).isPitchLocked());
        assertEquals(0.5, simulator.getCurrentPosition().x, 0.0);
        boolean replayLanded = false;
        for (TickState state : runner.simulate(input)) {
            if (state.onGround && state.position.x + 0.3 > 1.0 && state.position.x - 0.3 < 2.0
                    && state.position.z + 0.3 > 0.0 && state.position.z - 0.3 < 1.0) {
                replayLanded = true;
                break;
            }
        }
        assertTrue("The generated TAS rows must replay to the target surface.", replayLanded);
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

        controller.start(1, 1, PathfinderSearchProfile.BALANCED, 1, false);
        int callsBeforeFirstBatch = mc.serverThreadCalls;
        controller.tick();
        assertEquals("Candidate physics should be dispatched once per search frame.",
                callsBeforeFirstBatch + 1, mc.serverThreadCalls);
        for (int i = 0; i < 1000 && controller.isBusy(); i++) controller.tick();

        assertFalse(controller.isBusy());
        assertTrue(controller.status(), controller.status().contains("No landing"));
        assertNull(input.get(0).getYaw());
        assertEquals(0.5, simulator.getCurrentPosition().x, 0.0);
    }

    @Test
    public void fallsBackToCpuRankingWhenGpuScorerFails() {
        final int[] scoreCalls = {0};
        final boolean[] scorerClosed = {false};
        PathfinderAccelerator.register(new PathfinderAccelerator.Factory() {
            @Override
            public PathfinderAccelerator.Scorer open() {
                return new PathfinderAccelerator.Scorer() {
                    @Override
                    public void score(float[] features, float[] scores) {
                        scoreCalls[0]++;
                        throw new IllegalStateException("test GPU failure");
                    }

                    @Override
                    public void close() {
                        scorerClosed[0] = true;
                    }
                };
            }

            @Override
            public String describe() {
                return "test GPU scorer";
            }
        });

        PathfinderController controller = null;
        try {
            TestSimulator simulator = new TestSimulator();
            TestMinecraftAccess mc = new TestMinecraftAccess();
            InputData input = new InputData();
            input.addRows(0, 1);
            SimulationRunner runner = new SimulationRunner(simulator);
            runner.simulate(input);

            controller = new PathfinderController(simulator, runner, input, mc, tick -> {});
            mc.hit = new BlockHit(0, 0, 0, de.legoshi.parkourcalc.core.sim.Face.POS_Y,
                    new Vec3dCore(0.5, 1, 0.5));
            assertTrue(controller.captureStartBlock());
            mc.hit = new BlockHit(10, 0, 0, de.legoshi.parkourcalc.core.sim.Face.POS_Y,
                    new Vec3dCore(10.5, 1, 0.5));
            assertTrue(controller.captureTargetBlock());

            controller.start(1, 1, PathfinderSearchProfile.BALANCED, 1, true);
            for (int i = 0; i < 1000 && controller.isBusy(); i++) controller.tick();

            assertFalse(controller.isBusy());
            assertTrue(scoreCalls[0] > 0);
            assertTrue(scorerClosed[0]);
            assertTrue(controller.status(), controller.status().contains("ranking on CPU"));
            assertTrue(controller.status(), controller.status().contains("test GPU failure"));
        } finally {
            if (controller != null && controller.isBusy()) controller.cancel();
            PathfinderAccelerator.register(null);
        }
    }

    @Test
    public void findsAJumpAcrossOneBlockGapWithMovementPhysics() {
        TestSimulator simulator = new TestSimulator(true);
        TestMinecraftAccess mc = new TestMinecraftAccess();
        InputData input = new InputData();
        input.addRows(0, 16);
        SimulationRunner runner = new SimulationRunner(simulator);
        runner.simulate(input);

        PathfinderController controller = new PathfinderController(simulator, runner, input, mc, tick -> {});
        mc.hit = new BlockHit(0, 0, 0, de.legoshi.parkourcalc.core.sim.Face.POS_Y, new Vec3dCore(0.5, 1, 0.5));
        assertTrue(controller.captureStartBlock());
        mc.hit = new BlockHit(2, 0, 0, de.legoshi.parkourcalc.core.sim.Face.POS_Y, new Vec3dCore(2.5, 1, 0.5));
        assertTrue(controller.captureTargetBlock());

        controller.start(1, 16, PathfinderSearchProfile.BALANCED, 1, false);
        for (int i = 0; i < 5000 && controller.isBusy(); i++) controller.tick();

        assertFalse("The search did not finish within the test budget.", controller.isBusy());
        assertTrue(controller.status(), controller.status().startsWith("Landing found"));
        int jumpPressTicks = 0;
        for (int i = 0; i < 16; i++) {
            if (input.get(i).isKeyActive(InputRow.Key.JUMP)) jumpPressTicks++;
        }
        assertEquals("A single-jump search must never schedule a second jump.", 1, jumpPressTicks);
        assertTrue(input.get(0).isYawLocked());
        assertTrue(input.get(0).isPitchLocked());
        assertEquals(0.5, simulator.getCurrentPosition().x, 0.0);
        boolean replayLanded = false;
        for (TickState state : runner.simulate(input)) {
            if (state.onGround && state.position.x + 0.3 > 2.0 && state.position.x - 0.3 < 3.0
                    && state.position.z + 0.3 > 0.0 && state.position.z - 0.3 < 1.0) {
                replayLanded = true;
                break;
            }
        }
        assertTrue("The generated jump must replay onto the target surface.", replayLanded);
    }

    private static final class TestCheckpoint implements Checkpoint {
        final Vec3dCore position;
        final Vec3dCore velocity;
        final float yaw;
        final boolean onGround;
        final boolean sprinting;
        final boolean sneaking;

        TestCheckpoint(Vec3dCore position, Vec3dCore velocity, float yaw,
                       boolean onGround, boolean sprinting, boolean sneaking) {
            this.position = position;
            this.velocity = velocity;
            this.yaw = yaw;
            this.onGround = onGround;
            this.sprinting = sprinting;
            this.sneaking = sneaking;
        }
    }

    private static final class TestSimulator implements Simulator {
        private final Vec3dCore start = new Vec3dCore(0.5, 1.0, 0.5);
        private final boolean movementPhysics;
        private Vec3dCore position = start;
        private Vec3dCore velocity = Vec3dCore.ZERO;
        private float yaw;
        private InputRow row = new InputRow();
        private boolean onGround = true;
        private boolean sprinting;
        private boolean sneaking;

        TestSimulator() {
            this(false);
        }

        TestSimulator(boolean movementPhysics) {
            this.movementPhysics = movementPhysics;
        }

        @Override public void resetToStart() {
            position = start;
            velocity = Vec3dCore.ZERO;
            yaw = 0.0f;
            onGround = true;
            sprinting = false;
            sneaking = false;
        }

        @Override public void applyInput(InputRow input) {
            row = input;
            if (input.getYaw() != null) yaw = input.isYawLocked() ? input.getYaw() : yaw + input.getYaw();
            sprinting = input.isKeyActive(InputRow.Key.SPRINT);
            sneaking = input.isKeyActive(InputRow.Key.SNEAK);
        }

        @Override public void tick() {
            if (movementPhysics) {
                tickMovementPhysics();
                return;
            }
            double dx = row.isKeyActive(InputRow.Key.W) ? 1.0 : 0.0;
            if (row.isKeyActive(InputRow.Key.S)) dx -= 1.0;
            position = position.add(dx, 0, 0);
            velocity = new Vec3dCore(dx, 0, 0);
        }

        private void tickMovementPhysics() {
            if (onGround && row.isKeyActive(InputRow.Key.JUMP)) {
                velocity = new Vec3dCore(velocity.x, 0.42, velocity.z);
                onGround = false;
            }
            double forward = (row.isKeyActive(InputRow.Key.W) ? 1.0 : 0.0)
                    - (row.isKeyActive(InputRow.Key.S) ? 1.0 : 0.0);
            double strafe = (row.isKeyActive(InputRow.Key.D) ? 1.0 : 0.0)
                    - (row.isKeyActive(InputRow.Key.A) ? 1.0 : 0.0);
            double length = StrictMath.sqrt(forward * forward + strafe * strafe);
            if (length > 1.0) {
                forward /= length;
                strafe /= length;
            }
            double yawRadians = StrictMath.toRadians(yaw);
            double worldX = strafe * StrictMath.cos(yawRadians) - forward * StrictMath.sin(yawRadians);
            double worldZ = forward * StrictMath.cos(yawRadians) + strafe * StrictMath.sin(yawRadians);
            double acceleration = onGround ? (sprinting ? 0.13 : 0.10) : 0.02;
            double nextX = position.x + velocity.x + worldX * acceleration;
            double nextZ = position.z + velocity.z + worldZ * acceleration;
            double nextY = position.y + velocity.y;
            double nextVelocityY = velocity.y - 0.08;
            boolean supported = overlapsPlatform(nextX, 0, 0) || overlapsPlatform(nextX, 2, 0);
            if (supported && nextY <= 1.0 && position.y >= 1.0 && velocity.y <= 0.0) {
                nextY = 1.0;
                nextVelocityY = 0.0;
                onGround = true;
            } else {
                onGround = false;
            }
            position = new Vec3dCore(nextX, nextY, nextZ);
            double friction = onGround ? 0.6 : 0.91;
            velocity = new Vec3dCore((velocity.x + worldX * acceleration) * friction,
                    nextVelocityY, (velocity.z + worldZ * acceleration) * friction);
        }

        private static boolean overlapsPlatform(double x, int blockX, int blockZ) {
            return x + 0.3 > blockX && x - 0.3 < blockX + 1
                    && 0.5 + 0.3 > blockZ && 0.5 - 0.3 < blockZ + 1;
        }

        @Override public Vec3dCore getCurrentPosition() { return position; }
        @Override public boolean isCurrentOnGround() { return onGround; }
        @Override public boolean isCurrentSneaking() { return sneaking; }
        @Override public boolean isCurrentSprinting() { return sprinting; }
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
        @Override public Checkpoint saveCheckpoint() {
            return new TestCheckpoint(position, velocity, yaw, onGround, sprinting, sneaking);
        }
        @Override public void restoreCheckpoint(Checkpoint checkpoint) {
            TestCheckpoint state = (TestCheckpoint) checkpoint;
            position = state.position;
            velocity = state.velocity;
            yaw = state.yaw;
            onGround = state.onGround;
            sprinting = state.sprinting;
            sneaking = state.sneaking;
        }
        @Override public void invalidate() { }
    }

    private static final class TestMinecraftAccess implements MinecraftAccess {
        BlockHit hit;
        int serverThreadCalls;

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
        @Override public <T> T runOnServerThread(Supplier<T> task) {
            serverThreadCalls++;
            return task.get();
        }
    }
}
