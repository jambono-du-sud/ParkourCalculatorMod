package de.legoshi.parkourcalc.core;

import de.legoshi.parkourcalc.core.ports.MinecraftAccess;
import de.legoshi.parkourcalc.core.ports.Simulator;
import de.legoshi.parkourcalc.core.sim.AABB;
import de.legoshi.parkourcalc.core.sim.BlockPatch;
import de.legoshi.parkourcalc.core.sim.Checkpoint;
import de.legoshi.parkourcalc.core.sim.SimulationRunner;
import de.legoshi.parkourcalc.core.sim.Vec3dCore;
import de.legoshi.parkourcalc.core.ui.InputData;
import de.legoshi.parkourcalc.core.ui.InputRow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

public final class PathfinderController {

    private static final int BEAM_WIDTH = 24;
    private static final int EXPANSIONS_PER_FRAME = 96;
    private static final double SOURCE_Y_TOLERANCE = 0.12;
    private static final double LANDING_Y_TOLERANCE = 0.075;

    private final Simulator simulator;
    private final SimulationRunner runner;
    private final InputData inputData;
    private final MinecraftAccess mc;
    private final IntConsumer onInputsChanged;

    private final int[] startBlock = {-1, -1, -1};
    private final int[] targetBlock = {-1, -1, -1};
    private List<Node> beam = Collections.emptyList();
    private final List<Node> nextLayer = new ArrayList<>();
    private Checkpoint originalState;
    private int startRow;
    private int deadlineRow;
    private int depth;
    private long startedAt;
    private long budgetNanos;
    private boolean unlimited;
    private boolean busy;
    private PathfinderAccelerator.Scorer scorer;
    private AABB sourceSurface;
    private AABB targetSurface;
    private String acceleratorWarning;
    private String status = "Choose a start block, target block, and tick range.";
    private String stage = "";
    private int expanded;
    private int bestRowCount;

    public PathfinderController(Simulator simulator, SimulationRunner runner, InputData inputData,
                                MinecraftAccess mc, IntConsumer onInputsChanged) {
        this.simulator = simulator;
        this.runner = runner;
        this.inputData = inputData;
        this.mc = mc;
        this.onInputsChanged = onInputsChanged;
    }

    public boolean captureStartBlock() {
        int[] picked = lookedAtBlock();
        if (picked == null) {
            status = "No block is currently under the crosshair.";
            return false;
        }
        System.arraycopy(picked, 0, startBlock, 0, 3);
        status = "Start block: " + formatBlock(startBlock);
        return true;
    }

    public boolean captureTargetBlock() {
        int[] picked = lookedAtBlock();
        if (picked == null) {
            status = "No block is currently under the crosshair.";
            return false;
        }
        System.arraycopy(picked, 0, targetBlock, 0, 3);
        status = "Target block: " + formatBlock(targetBlock);
        return true;
    }

    private int[] lookedAtBlock() {
        if (!mc.isReady()) return null;
        de.legoshi.parkourcalc.core.sim.BlockHit hit = mc.getLookedAtHit();
        return hit == null ? null : new int[]{hit.x, hit.y, hit.z};
    }

    public String startBlockLabel() {
        return startBlock[0] < 0 ? "Not set" : formatBlock(startBlock);
    }

    public String targetBlockLabel() {
        return targetBlock[0] < 0 ? "Not set" : formatBlock(targetBlock);
    }

    private static String formatBlock(int[] block) {
        return block[0] + ", " + block[1] + ", " + block[2];
    }

    public void start(int firstTick, int lastTick, boolean unlimitedBudget, int budgetSeconds,
                      boolean useGpu) {
        if (busy) return;
        if (!mc.isReady()) {
            status = "Load into a world before starting Pathfinder.";
            return;
        }
        if (startBlock[0] < 0 || targetBlock[0] < 0) {
            status = "Set both blocks by looking at them and using the capture buttons.";
            return;
        }
        if (firstTick < 1 || lastTick < firstTick || lastTick > inputData.size()) {
            status = "Tick range must be within the TAS rows, with the end tick after the start tick.";
            return;
        }

        startRow = firstTick - 1;
        deadlineRow = lastTick - 1;
        Checkpoint source = runner.getCheckpoint(startRow);
        if (source == null) {
            status = "Run the TAS simulation first so Pathfinder can use its start-tick checkpoint.";
            return;
        }
        if (containsTeleport(startRow, deadlineRow)) {
            status = "Pathfinder cannot search an interval containing teleport keyframes.";
            return;
        }
        if (containsBlockClicks(startRow, deadlineRow)) {
            status = "Pathfinder cannot simulate left- or right-click keyframes in the selected interval.";
            return;
        }
        if (!mc.isChunkLoaded(startBlock[0] >> 4, startBlock[2] >> 4)
                || !mc.isChunkLoaded(targetBlock[0] >> 4, targetBlock[2] >> 4)) {
            status = "Load the chunks containing both selected blocks before searching.";
            return;
        }

        sourceSurface = topSurfaceOfBlock(startBlock);
        targetSurface = topSurfaceOfBlock(targetBlock);
        if (sourceSurface == null || targetSurface == null) {
            status = "The selected start or target block has no collision surface.";
            return;
        }

        InitialState initialState = mc.runOnServerThread(() -> {
            Checkpoint current = simulator.saveCheckpoint();
            try {
                simulator.restoreCheckpoint(source);
                return new InitialState(current, simulator.getCurrentPosition(), simulator.getCurrentVelocity(),
                        simulator.isCurrentOnGround(), simulator.isCurrentSprinting(),
                        simulator.isCurrentSneaking(), simulator.getCurrentYaw());
            } finally {
                simulator.restoreCheckpoint(current);
            }
        });
        Vec3dCore initialPosition = initialState.position;
        if (!initialState.onGround || !isOverSurface(initialPosition, sourceSurface)
                || Math.abs(initialPosition.y - sourceSurface.max.y) > SOURCE_Y_TOLERANCE) {
            status = "The selected start block must be the surface directly under the player at the start tick.";
            return;
        }

        originalState = initialState.liveCheckpoint;
        List<Vec3dCore> initialPositions = new ArrayList<>();
        initialPositions.add(initialPosition);
        Node initial = new Node(source, new ArrayList<InputRow>(), initialPositions, initialPosition,
                initialState.velocity, initialState.onGround, initialState.sprinting,
                initialState.sneaking, initialState.yaw);
        beam = Collections.singletonList(initial);
        nextLayer.clear();
        depth = 0;
        expanded = 0;
        bestLanding = null;
        bestRowCount = Math.max(1, lastTick - firstTick + 1);
        unlimited = unlimitedBudget;
        budgetNanos = Math.max(1, budgetSeconds) * 1_000_000_000L;
        startedAt = System.nanoTime();
        scorer = useGpu ? PathfinderAccelerator.open() : null;
        acceleratorWarning = useGpu && scorer == null ? PathfinderAccelerator.status() : null;
        busy = true;
        stage = "Preparing search";
        status = useGpu && scorer == null
                ? PathfinderAccelerator.status()
                : "Full-physics search running; candidate ranking is "
                        + (scorer == null ? "on CPU." : PathfinderAccelerator.status() + ".");
    }

    private boolean containsTeleport(int from, int to) {
        for (int i = from; i <= to; i++) {
            if (inputData.get(i).isTeleportEnabled()) return true;
        }
        return false;
    }

    private boolean containsBlockClicks(int from, int to) {
        for (int i = from; i <= to; i++) {
            InputRow row = inputData.get(i);
            if (row.isKeyActive(InputRow.Key.LEFT_CLICK) || row.isKeyActive(InputRow.Key.RIGHT_CLICK)) return true;
        }
        return false;
    }

    private AABB topSurfaceOfBlock(int[] block) {
        List<AABB> boxes = mc.getBlockCollisionBoxes(block[0], block[1], block[2]);
        if (boxes == null || boxes.isEmpty()) return null;
        AABB highest = null;
        for (AABB box : boxes) {
            if (box != null && (highest == null || box.max.y > highest.max.y)) highest = box;
        }
        return highest;
    }

    private static boolean isOverSurface(Vec3dCore position, AABB surface) {
        return position.x + 0.3 > surface.min.x && position.x - 0.3 < surface.max.x
                && position.z + 0.3 > surface.min.z && position.z - 0.3 < surface.max.z;
    }

    public void tick() {
        if (!busy) return;
        if (!unlimited && System.nanoTime() - startedAt >= budgetNanos) {
            finishFailure("Time budget expired before a landing was found.");
            return;
        }

        long stopAt = System.nanoTime() + 2_500_000L;
        int work = 0;
        while (busy && work < EXPANSIONS_PER_FRAME && System.nanoTime() < stopAt) {
            if (beam.isEmpty()) {
                finishFailure("No viable physics states remain before the landing deadline.");
                return;
            }
            if (depth >= bestRowCount) {
                finishFailure("No landing on the target block within the selected tick range.");
                return;
            }
            stage = "Tick " + (startRow + depth + 1) + " / " + (deadlineRow + 1)
                    + " — expanded " + expanded + " candidates";

            Node parent = beam.get(0);
            if (parent.actions == null) parent.actions = actionsFor(parent);
            List<Action> actions = parent.actions;
            int actionIndex = parent.nextAction++;
            if (actionIndex >= actions.size()) {
                parent.nextAction = 0;
                beam = beam.subList(1, beam.size());
                if (beam.isEmpty()) finishLayer();
                continue;
            }
            try {
                simulateChild(parent, actions.get(actionIndex));
            } catch (RuntimeException e) {
                finishFailure("Physics simulation failed: "
                        + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                return;
            }
            expanded++;
            work++;
            if (beam.isEmpty() && busy) finishLayer();
        }
    }

    private void simulateChild(Node parent, Action action) {
        int rowIndex = startRow + depth;
        InputRow row = createInput(action, rowIndex);
        Node child = mc.runOnServerThread(() -> {
            simulator.restoreCheckpoint(parent.checkpoint);
            simulator.setBlockPatches(inputData.getBlockOverrides().patchesAtRow(rowIndex));
            try {
                simulator.applyInput(row);
                simulator.tick();
            } finally {
                simulator.setBlockPatches(Collections.<BlockPatch>emptyList());
            }
            simulator.takeServerSimEvents();

            Vec3dCore position = simulator.getCurrentPosition();
            return new Node(simulator.saveCheckpoint(), append(parent.sequence, row),
                    appendPosition(parent.positions, position), position, simulator.getCurrentVelocity(),
                    simulator.isCurrentOnGround(), simulator.isCurrentSprinting(), simulator.isCurrentSneaking(),
                    simulator.getCurrentYaw());
        });
        child.score = scorer == null ? score(child) : 0.0f;
        child.landing = child.onGround && isOverSurface(child.position, targetSurface)
                && Math.abs(child.position.y - targetSurface.max.y) <= LANDING_Y_TOLERANCE;
        nextLayer.add(child);
    }

    private Node bestLanding;

    private static List<InputRow> append(List<InputRow> source, InputRow row) {
        List<InputRow> result = new ArrayList<>(source.size() + 1);
        result.addAll(source);
        result.add(row);
        return result;
    }

    private static List<Vec3dCore> appendPosition(List<Vec3dCore> source, Vec3dCore position) {
        List<Vec3dCore> result = new ArrayList<>(source.size() + 1);
        result.addAll(source);
        result.add(position);
        return result;
    }

    private InputRow createInput(Action action, int rowIndex) {
        InputRow row = inputData.get(rowIndex).copy();
        row.setKeyActive(InputRow.Key.W, action.forward > 0);
        row.setKeyActive(InputRow.Key.S, action.forward < 0);
        row.setKeyActive(InputRow.Key.D, action.strafe > 0);
        row.setKeyActive(InputRow.Key.A, action.strafe < 0);
        row.setKeyActive(InputRow.Key.SPRINT, action.sprint);
        row.setKeyActive(InputRow.Key.SNEAK, action.sneak);
        row.setKeyActive(InputRow.Key.JUMP, action.jump);
        row.setYaw(action.yaw);
        row.setYawLocked(true);
        row.setPitch(action.pitch);
        row.setPitchLocked(true);
        return row;
    }

    private List<Action> actionsFor(Node node) {
        double dx = targetBlock[0] + 0.5 - node.position.x;
        double dz = targetBlock[2] + 0.5 - node.position.z;
        double dy = targetSurface.max.y + 0.5 - (node.position.y + mc.getEyeHeight(node.sneaking));
        float aimYaw = wrapYaw((float) StrictMath.toDegrees(StrictMath.atan2(-dx, dz)));
        float aimPitch = clampPitch((float) -StrictMath.toDegrees(StrictMath.atan2(dy, StrictMath.sqrt(dx * dx + dz * dz))));
        float[] yaws = {node.yaw, aimYaw, wrapYaw(aimYaw - 35.0f), wrapYaw(aimYaw + 35.0f)};
        int[][] movement = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1},
                {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
        List<Action> result = new ArrayList<>(264);
        for (int[] move : movement) {
            for (int sprint = 0; sprint <= (move[0] == 0 && move[1] == 0 ? 0 : 1); sprint++) {
                for (int sneak = 0; sneak <= (move[0] == 0 && move[1] == 0 ? 0 : 1); sneak++) {
                    for (int jump = 0; jump <= (node.onGround ? 1 : 0); jump++) {
                        for (float yaw : yaws) {
                            result.add(new Action(move[0], move[1], sprint != 0, sneak != 0, jump != 0,
                                    yaw, aimPitch));
                        }
                    }
                }
            }
        }
        return result;
    }

    private static float wrapYaw(float yaw) {
        while (yaw > 180.0f) yaw -= 360.0f;
        while (yaw < -180.0f) yaw += 360.0f;
        return yaw;
    }

    private static float clampPitch(float pitch) {
        return Math.max(-90.0f, Math.min(90.0f, pitch));
    }

    private float score(Node node) {
        double dx = targetBlock[0] + 0.5 - node.position.x;
        double dy = targetSurface.max.y + 0.5 - node.position.y;
        double dz = targetBlock[2] + 0.5 - node.position.z;
        double horizontal = StrictMath.sqrt(dx * dx + dz * dz);
        double toward = horizontal < 1.0e-6 ? 0.0 : (node.velocity.x * dx + node.velocity.z * dz) / horizontal;
        return (float) (dx * dx + 2.0 * dy * dy + dz * dz - 0.35 * toward);
    }

    private void finishLayer() {
        scoreAndFindLanding(nextLayer);
        if (bestLanding != null) {
            finishFound(bestLanding);
            return;
        }
        deduplicateAndRank();
        depth++;
        if (depth >= bestRowCount) {
            finishFailure("No landing on the target block within the selected tick range.");
        }
    }

    private void deduplicateAndRank() {
        Map<String, Node> unique = new HashMap<>();
        for (Node node : nextLayer) {
            String key = stateKey(node);
            Node previous = unique.get(key);
            if (previous == null || node.score < previous.score) unique.put(key, node);
        }
        nextLayer.clear();
        nextLayer.addAll(unique.values());
        nextLayer.sort(Comparator.comparingDouble(node -> node.score));
        if (nextLayer.size() > BEAM_WIDTH) {
            nextLayer.subList(BEAM_WIDTH, nextLayer.size()).clear();
        }
        beam = new ArrayList<>(nextLayer);
        nextLayer.clear();
        if (beam.isEmpty()) return;
        for (Node node : beam) node.nextAction = 0;
        for (Node node : beam) node.actions = null;
    }

    private void scoreAndFindLanding(List<Node> candidates) {
        bestLanding = null;
        if (scorer != null && !candidates.isEmpty()) {
            try {
                float[] features = new float[candidates.size() * 5];
                float[] scores = new float[candidates.size()];
                for (int i = 0; i < candidates.size(); i++) {
                    Node node = candidates.get(i);
                    features[i * 5] = (float) (targetBlock[0] + 0.5 - node.position.x);
                    features[i * 5 + 1] = (float) (targetSurface.max.y + 0.5 - node.position.y);
                    features[i * 5 + 2] = (float) (targetBlock[2] + 0.5 - node.position.z);
                    features[i * 5 + 3] = (float) node.velocity.x;
                    features[i * 5 + 4] = (float) node.velocity.z;
                }
                scorer.score(features, scores);
                for (int i = 0; i < candidates.size(); i++) candidates.get(i).score = scores[i];
            } catch (RuntimeException | LinkageError e) {
                PathfinderAccelerator.recordFailure(e);
                closeScorer();
                acceleratorWarning = PathfinderAccelerator.status();
                for (Node node : candidates) node.score = score(node);
            }
        }
        for (Node node : candidates) {
            if (node.landing && (bestLanding == null || node.score < bestLanding.score)) bestLanding = node;
        }
    }

    private static String stateKey(Node node) {
        return Math.round(node.position.x * 10) + ":" + Math.round(node.position.y * 10) + ":"
                + Math.round(node.position.z * 10) + ":" + Math.round(node.velocity.x * 20) + ":"
                + Math.round(node.velocity.y * 20) + ":" + Math.round(node.velocity.z * 20) + ":"
                + Math.round(node.yaw / 15.0f) + ":" + node.onGround + ":" + node.sprinting + ":"
                + node.sneaking;
    }

    private void finishFound(Node result) {
        restoreOriginal();
        float[] pitches = optimizePitches(result);
        for (int i = 0; i < result.sequence.size(); i++) {
            InputRow destination = inputData.get(startRow + i);
            InputRow generated = result.sequence.get(i);
            for (InputRow.Key key : new InputRow.Key[]{InputRow.Key.W, InputRow.Key.A, InputRow.Key.S,
                    InputRow.Key.D, InputRow.Key.SPRINT, InputRow.Key.SNEAK, InputRow.Key.JUMP}) {
                destination.setKeyActive(key, generated.isKeyActive(key));
            }
            destination.setYaw(generated.getYaw());
            destination.setYawLocked(true);
            destination.setPitch(pitches[i]);
            destination.setPitchLocked(true);
        }
        closeScorer();
        busy = false;
        stage = "";
        beam = Collections.emptyList();
        nextLayer.clear();
        originalState = null;
        onInputsChanged.accept(startRow);
        status = withAcceleratorWarning(String.format(java.util.Locale.ROOT,
                "Landing found in %d tick(s); inputs and angles written to the TAS.", result.sequence.size()));
    }

    private float[] optimizePitches(Node result) {
        int ticks = result.sequence.size();
        float[][] candidates = new float[ticks][7];
        double[][] costs = new double[ticks][7];
        int[][] previous = new int[ticks][7];
        float[] offsets = {-20f, -10f, -5f, 0f, 5f, 10f, 20f};
        for (int tick = 0; tick < ticks; tick++) {
            InputRow row = result.sequence.get(tick);
            Vec3dCore position = result.positions.get(tick + 1);
            double dx = targetBlock[0] + 0.5 - position.x;
            double dz = targetBlock[2] + 0.5 - position.z;
            double dy = targetSurface.max.y + 0.5
                    - (position.y + mc.getEyeHeight(row.isKeyActive(InputRow.Key.SNEAK)));
            float aim = clampPitch((float) -StrictMath.toDegrees(StrictMath.atan2(dy, StrictMath.sqrt(dx * dx + dz * dz))));
            for (int choice = 0; choice < offsets.length; choice++) {
                candidates[tick][choice] = clampPitch(aim + offsets[choice]);
                double error = candidates[tick][choice] - aim;
                double ownCost = error * error;
                if (tick == 0) {
                    costs[tick][choice] = ownCost;
                    previous[tick][choice] = -1;
                    continue;
                }
                double bestCost = Double.POSITIVE_INFINITY;
                int bestPrevious = 0;
                for (int prior = 0; prior < offsets.length; prior++) {
                    double delta = candidates[tick][choice] - candidates[tick - 1][prior];
                    double cost = costs[tick - 1][prior] + ownCost + 0.12 * delta * delta;
                    if (cost < bestCost) {
                        bestCost = cost;
                        bestPrevious = prior;
                    }
                }
                costs[tick][choice] = bestCost;
                previous[tick][choice] = bestPrevious;
            }
        }
        float[] pitches = new float[ticks];
        if (ticks == 0) return pitches;
        int best = 0;
        for (int choice = 1; choice < offsets.length; choice++) {
            if (costs[ticks - 1][choice] < costs[ticks - 1][best]) best = choice;
        }
        for (int tick = ticks - 1; tick >= 0; tick--) {
            pitches[tick] = candidates[tick][best];
            best = previous[tick][best];
        }
        return pitches;
    }

    private void finishFailure(String message) {
        restoreOriginal();
        finish(message);
    }

    public void cancel() {
        if (!busy) return;
        restoreOriginal();
        finish("Search cancelled.");
    }

    private void restoreOriginal() {
        if (originalState != null && mc.isReady()) {
            Checkpoint state = originalState;
            mc.runOnServerThread(() -> {
                simulator.setBlockPatches(Collections.<BlockPatch>emptyList());
                simulator.restoreCheckpoint(state);
                simulator.takeServerSimEvents();
                return null;
            });
        }
    }

    private void finish(String message) {
        closeScorer();
        busy = false;
        stage = "";
        status = withAcceleratorWarning(message);
        beam = Collections.emptyList();
        nextLayer.clear();
        originalState = null;
        sourceSurface = null;
        targetSurface = null;
        acceleratorWarning = null;
    }

    private String withAcceleratorWarning(String message) {
        return acceleratorWarning == null ? message : message + " " + acceleratorWarning + ".";
    }

    private void closeScorer() {
        if (scorer == null) return;
        try {
            scorer.close();
        } finally {
            scorer = null;
        }
    }

    public boolean isBusy() {
        return busy;
    }

    public String status() {
        return status;
    }

    public String stage() {
        return stage;
    }

    public double progress() {
        return bestRowCount <= 0 ? 0.0 : Math.min(1.0, (double) depth / bestRowCount);
    }

    public double elapsedSeconds() {
        return startedAt == 0 ? 0.0 : (System.nanoTime() - startedAt) / 1_000_000_000.0;
    }

    private static final class Node {
        final Checkpoint checkpoint;
        final List<InputRow> sequence;
        final List<Vec3dCore> positions;
        final Vec3dCore position;
        final Vec3dCore velocity;
        final boolean onGround;
        final boolean sprinting;
        final boolean sneaking;
        final float yaw;
        float score;
        boolean landing;
        int nextAction;
        List<Action> actions;

        Node(Checkpoint checkpoint, List<InputRow> sequence, List<Vec3dCore> positions,
             Vec3dCore position, Vec3dCore velocity,
             boolean onGround, boolean sprinting, boolean sneaking, float yaw) {
            this.checkpoint = checkpoint;
            this.sequence = sequence;
            this.positions = positions;
            this.position = position;
            this.velocity = velocity;
            this.onGround = onGround;
            this.sprinting = sprinting;
            this.sneaking = sneaking;
            this.yaw = yaw;
        }

        private static final class InitialState {
            final Checkpoint liveCheckpoint;
            final Vec3dCore position;
            final Vec3dCore velocity;
            final boolean onGround;
            final boolean sprinting;
            final boolean sneaking;
            final float yaw;

            InitialState(Checkpoint liveCheckpoint, Vec3dCore position, Vec3dCore velocity,
                         boolean onGround, boolean sprinting, boolean sneaking, float yaw) {
                this.liveCheckpoint = liveCheckpoint;
                this.position = position;
                this.velocity = velocity;
                this.onGround = onGround;
                this.sprinting = sprinting;
                this.sneaking = sneaking;
                this.yaw = yaw;
            }
        }
    }

    private static final class InitialState {
        final Checkpoint liveCheckpoint;
        final Vec3dCore position;
        final Vec3dCore velocity;
        final boolean onGround;
        final boolean sprinting;
        final boolean sneaking;
        final float yaw;

        InitialState(Checkpoint liveCheckpoint, Vec3dCore position, Vec3dCore velocity,
                     boolean onGround, boolean sprinting, boolean sneaking, float yaw) {
            this.liveCheckpoint = liveCheckpoint;
            this.position = position;
            this.velocity = velocity;
            this.onGround = onGround;
            this.sprinting = sprinting;
            this.sneaking = sneaking;
            this.yaw = yaw;
        }
    }

    private static final class Action {
        final int forward;
        final int strafe;
        final boolean sprint;
        final boolean sneak;
        final boolean jump;
        final float yaw;
        final float pitch;

        Action(int forward, int strafe, boolean sprint, boolean sneak, boolean jump, float yaw, float pitch) {
            this.forward = forward;
            this.strafe = strafe;
            this.sprint = sprint;
            this.sneak = sneak;
            this.jump = jump;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }
}
