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

    private static final int EXPANSIONS_PER_FRAME = 96;
    private static final double SOURCE_Y_TOLERANCE = 0.12;
    private static final double LANDING_Y_TOLERANCE = 0.075;
    private static final float[] YAW_OFFSETS = {
            -90.0f, -60.0f, -45.0f, -30.0f, -20.0f, -10.0f,
            0.0f, 10.0f, 20.0f, 30.0f, 45.0f, 60.0f, 90.0f, 180.0f
    };

    private final Simulator simulator;
    private final SimulationRunner runner;
    private final InputData inputData;
    private final MinecraftAccess mc;
    private final IntConsumer onInputsChanged;

    private final int[] startBlock = {-1, -1, -1};
    private final int[] targetBlock = {-1, -1, -1};
    private List<Node> beam = Collections.emptyList();
    private final List<Node> nextLayer = new ArrayList<>();
    private int beamWidth = PathfinderSearchProfile.BALANCED.beamWidth();
    private int maxCandidatesPerLayer = PathfinderSearchProfile.BALANCED.maxCandidatesPerLayer();
    private int beamCursor;
    private int finishedParents;
    private int candidateLimitLayers;
    private Checkpoint originalState;
    private int startRow;
    private int deadlineRow;
    private int depth;
    private long startedAt;
    private long budgetNanos;
    private boolean busy;
    private PathfinderAccelerator.Scorer scorer;
    private AABB sourceSurface;
    private AABB targetSurface;
    private String acceleratorWarning;
    private String status = "Choose a start block, target block, and tick range.";
    private String stage = "";
    private int expanded;
    private int bestRowCount;
    private long estimatedExpansionNanos = 1_000_000L;
    private long estimatedDispatchNanos = 500_000L;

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

    public void start(int firstTick, int lastTick, PathfinderSearchProfile profile, int budgetSeconds,
                      boolean useGpu) {
        if (busy) return;
        if (profile == null) {
            status = "Choose a Pathfinder search profile before starting.";
            return;
        }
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
        Node initial = new Node(source, null, null, initialPosition,
                initialState.velocity, initialState.onGround, initialState.sprinting,
                initialState.sneaking, initialState.yaw, false);
        beam = Collections.singletonList(initial);
        nextLayer.clear();
        beamWidth = profile.beamWidth();
        maxCandidatesPerLayer = profile.maxCandidatesPerLayer();
        beamCursor = 0;
        finishedParents = 0;
        candidateLimitLayers = 0;
        depth = 0;
        expanded = 0;
        bestLanding = null;
        bestRowCount = Math.max(1, lastTick - firstTick + 1);
        int boundedBudgetSeconds = Math.max(PathfinderSearchProfile.MIN_BUDGET_SECONDS,
                Math.min(PathfinderSearchProfile.MAX_BUDGET_SECONDS, budgetSeconds));
        budgetNanos = boundedBudgetSeconds * 1_000_000_000L;
        startedAt = System.nanoTime();
        scorer = useGpu ? PathfinderAccelerator.open() : null;
        acceleratorWarning = useGpu && scorer == null ? PathfinderAccelerator.status() : null;
        busy = true;
        stage = "Preparing search";
        status = useGpu && scorer == null
                ? PathfinderAccelerator.status()
                : "Full-physics " + profile.label().toLowerCase(java.util.Locale.ROOT)
                        + " search running; candidate ranking is "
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
        if (System.nanoTime() - startedAt >= budgetNanos) {
            finishFailure("Time budget expired before a landing was found.");
            return;
        }

        long stopAt = System.nanoTime() + 2_500_000L;
        int work = 0;
        int workLimit = estimatedWorkLimit(stopAt);
        List<Expansion> expansions = new ArrayList<>();
        while (busy && work < workLimit && System.nanoTime() < stopAt) {
            if (beam.isEmpty()) {
                if (expansions.isEmpty()) finishFailure(
                        "No route found within the bounded search. Beam pruning and candidate caps can miss valid routes.");
                break;
            }
            if (depth >= bestRowCount) {
                if (expansions.isEmpty()) {
                    finishFailure("No landing found before the deadline. The bounded search can miss valid routes.");
                }
                break;
            }
            stage = "Tick " + (startRow + depth + 1) + " / " + (deadlineRow + 1)
                    + " - expanded " + expanded + " candidates, retained "
                    + nextLayer.size() + " / " + maxCandidatesPerLayer;

            Node parent = beam.get(beamCursor);
            if (parent.layerComplete) {
                beamCursor = (beamCursor + 1) % beam.size();
                continue;
            }
            if (parent.actions == null) parent.actions = actionsFor(parent);
            List<Action> actions = parent.actions;
            int actionIndex = parent.nextAction++;
            if (actionIndex >= actions.size()) {
                parent.layerComplete = true;
                finishedParents++;
                beamCursor = (beamCursor + 1) % beam.size();
                if (finishedParents >= beam.size()) {
                    if (expansions.isEmpty()) finishLayer();
                    break;
                }
                continue;
            }
            expansions.add(new Expansion(parent, createInput(actions.get(actionIndex), startRow + depth),
                    startRow + depth));
            work++;
            beamCursor = (beamCursor + 1) % beam.size();
            if (nextLayer.size() + expansions.size() >= maxCandidatesPerLayer) break;
        }

        if (!expansions.isEmpty()) {
            SimulationBatch batch;
            long dispatchStarted = System.nanoTime();
            try {
                batch = mc.runOnServerThread(() -> simulateChildren(expansions));
            } catch (RuntimeException e) {
                finishFailure("Physics simulation failed: "
                        + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                return;
            }
            long elapsed = System.nanoTime() - dispatchStarted;
            long count = batch.children.size();
            if (count > 0) {
                estimatedExpansionNanos = smoothedEstimate(estimatedExpansionNanos,
                        batch.physicsNanos / count);
                estimatedDispatchNanos = smoothedEstimate(estimatedDispatchNanos,
                        Math.max(0L, elapsed - batch.physicsNanos));
            }
            for (Node child : batch.children) {
                child.score = scorer == null ? score(child) : 0.0f;
                child.landing = child.onGround && isOverSurface(child.position, targetSurface)
                        && Math.abs(child.position.y - targetSurface.max.y) <= LANDING_Y_TOLERANCE;
                nextLayer.add(child);
                expanded++;
            }
            if (nextLayer.size() >= maxCandidatesPerLayer) {
                candidateLimitLayers++;
                stage = "Candidate cap reached at tick " + (startRow + depth + 1);
                finishLayer();
            } else if (busy && finishedParents >= beam.size()) {
                finishLayer();
            }
        }
    }

    private int estimatedWorkLimit(long stopAt) {
        long remaining = Math.max(0L, stopAt - System.nanoTime() - estimatedDispatchNanos);
        long estimatedCount = remaining * 3L / 4L / Math.max(1L, estimatedExpansionNanos);
        return (int) Math.max(1L, Math.min(EXPANSIONS_PER_FRAME, estimatedCount));
    }

    private static long smoothedEstimate(long previous, long observed) {
        return Math.max(1L, (previous + observed) / 2L);
    }

    private SimulationBatch simulateChildren(List<Expansion> expansions) {
        List<Node> children = new ArrayList<>(expansions.size());
        long physicsNanos = 0L;
        for (Expansion expansion : expansions) {
            long started = System.nanoTime();
            simulator.restoreCheckpoint(expansion.parent.checkpoint);
            simulator.setBlockPatches(inputData.getBlockOverrides().patchesAtRow(expansion.rowIndex));
            try {
                simulator.applyInput(expansion.input);
                simulator.tick();
            } finally {
                simulator.setBlockPatches(Collections.<BlockPatch>emptyList());
            }
            simulator.takeServerSimEvents();

            Vec3dCore position = simulator.getCurrentPosition();
            Vec3dCore velocity = simulator.getCurrentVelocity();
            boolean jumpTaken = expansion.parent.onGround && expansion.input.isKeyActive(InputRow.Key.JUMP)
                    && velocity.y > expansion.parent.velocity.y + 1.0e-4;
            children.add(new Node(simulator.saveCheckpoint(), expansion.parent, expansion.input, position,
                    velocity, simulator.isCurrentOnGround(), simulator.isCurrentSprinting(),
                    simulator.isCurrentSneaking(), simulator.getCurrentYaw(),
                    expansion.parent.jumpUsed || jumpTaken));
            physicsNanos += System.nanoTime() - started;
        }
        return new SimulationBatch(children, physicsNanos);
    }

    private Node bestLanding;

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
        float aimYaw = wrapYaw((float) StrictMath.toDegrees(StrictMath.atan2(-dx, dz)));
        float velocityYaw = node.velocity.x * node.velocity.x + node.velocity.z * node.velocity.z < 1.0e-5
                ? node.yaw
                : wrapYaw((float) StrictMath.toDegrees(StrictMath.atan2(-node.velocity.x, node.velocity.z)));
        List<Float> yaws = new ArrayList<>(YAW_OFFSETS.length + 2);
        addYaw(yaws, node.yaw);
        addYaw(yaws, velocityYaw);
        for (float offset : YAW_OFFSETS) addYaw(yaws, wrapYaw(aimYaw + offset));

        int[][] movement = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        List<Action> result = new ArrayList<>(yaws.size() * movement.length * 3);
        double targetDistance = StrictMath.sqrt(dx * dx + dz * dz);
        boolean allowSneak = node.onGround && targetDistance < 2.0;
        for (int[] move : movement) {
            boolean movingForward = move[0] > 0;
            boolean moving = move[0] != 0 || move[1] != 0;
            int sprintOptions = movingForward ? 2 : 1;
            int jumpOptions = node.onGround && !node.jumpUsed ? 2 : 1;
            int sneakOptions = allowSneak && moving ? 2 : 1;
            List<Float> actionYaws = movingForward ? yaws : limitedYaws(node.yaw, velocityYaw, aimYaw);
            for (float yaw : actionYaws) {
                for (int sprint = 0; sprint < sprintOptions; sprint++) {
                    for (int sneak = 0; sneak < sneakOptions; sneak++) {
                        if (sprint != 0 && sneak != 0) continue;
                        for (int jump = 0; jump < jumpOptions; jump++) {
                            result.add(new Action(move[0], move[1], sprint != 0, sneak != 0, jump != 0,
                                    yaw, aimPitch(node.position, sneak != 0)));
                        }
                    }
                }
            }
        }
        return result;
    }

    private static List<Float> limitedYaws(float currentYaw, float velocityYaw, float aimYaw) {
        List<Float> yaws = new ArrayList<>(5);
        addYaw(yaws, currentYaw);
        addYaw(yaws, velocityYaw);
        addYaw(yaws, aimYaw);
        addYaw(yaws, wrapYaw(aimYaw - 30.0f));
        addYaw(yaws, wrapYaw(aimYaw + 30.0f));
        return yaws;
    }

    private float aimPitch(Vec3dCore position, boolean sneaking) {
        double dx = targetBlock[0] + 0.5 - position.x;
        double dz = targetBlock[2] + 0.5 - position.z;
        double dy = targetSurface.max.y + 0.5 - (position.y + mc.getEyeHeight(sneaking));
        return clampPitch((float) -StrictMath.toDegrees(
                StrictMath.atan2(dy, StrictMath.sqrt(dx * dx + dz * dz))));
    }

    private static void addYaw(List<Float> yaws, float yaw) {
        float wrapped = wrapYaw(yaw);
        for (float existing : yaws) {
            if (Math.abs(wrapYaw(existing - wrapped)) < 0.01f) return;
        }
        yaws.add(wrapped);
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
        double lookahead = Math.min(3.0, Math.max(0, bestRowCount - depth - 1));
        double projectedX = dx - node.velocity.x * lookahead;
        double projectedZ = dz - node.velocity.z * lookahead;
        return (float) (0.35 * (dx * dx + 2.0 * dy * dy + dz * dz)
                + 0.65 * (projectedX * projectedX + 2.0 * dy * dy + projectedZ * projectedZ)
                - 0.6 * toward);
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
            finishFailure("No landing found before the deadline. The bounded search can miss valid routes.");
        }
    }

    private void deduplicateAndRank() {
        Map<SearchKey, Node> unique = new HashMap<>();
        for (Node node : nextLayer) {
            SearchKey key = stateKey(node);
            Node previous = unique.get(key);
            if (previous == null || node.score < previous.score) unique.put(key, node);
        }
        List<Node> ranked = new ArrayList<>(unique.values());
        ranked.sort(Comparator.comparingDouble(node -> node.score));
        nextLayer.clear();
        Map<SearchKey, Integer> bucketCounts = new HashMap<>();
        List<Node> deferred = new ArrayList<>();
        for (Node node : ranked) {
            SearchKey bucket = diversityBucket(node);
            int count = bucketCounts.containsKey(bucket) ? bucketCounts.get(bucket) : 0;
            if (count < 2 && nextLayer.size() < beamWidth) {
                nextLayer.add(node);
                bucketCounts.put(bucket, count + 1);
            } else {
                deferred.add(node);
            }
        }
        for (Node node : deferred) {
            if (nextLayer.size() >= beamWidth) break;
            nextLayer.add(node);
        }
        beam = new ArrayList<>(nextLayer);
        nextLayer.clear();
        beamCursor = 0;
        finishedParents = 0;
        if (beam.isEmpty()) return;
        for (Node node : beam) node.nextAction = 0;
        for (Node node : beam) node.actions = null;
    }

    private void scoreAndFindLanding(List<Node> candidates) {
        bestLanding = null;
        if (scorer != null && !candidates.isEmpty()) {
            try {
                float[] features = new float[candidates.size() * 6];
                float[] scores = new float[candidates.size()];
                float lookahead = (float) Math.min(3.0, Math.max(0, bestRowCount - depth - 1));
                for (int i = 0; i < candidates.size(); i++) {
                    Node node = candidates.get(i);
                    features[i * 6] = (float) (targetBlock[0] + 0.5 - node.position.x);
                    features[i * 6 + 1] = (float) (targetSurface.max.y + 0.5 - node.position.y);
                    features[i * 6 + 2] = (float) (targetBlock[2] + 0.5 - node.position.z);
                    features[i * 6 + 3] = (float) node.velocity.x;
                    features[i * 6 + 4] = (float) node.velocity.z;
                    features[i * 6 + 5] = lookahead;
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

    private static SearchKey stateKey(Node node) {
        return new SearchKey(Math.round(node.position.x * 20.0), Math.round(node.position.y * 20.0),
                Math.round(node.position.z * 20.0), Math.round(node.velocity.x * 40.0),
                Math.round(node.velocity.y * 40.0), Math.round(node.velocity.z * 40.0),
                Math.round(node.yaw / 5.0f), 0L, stateFlags(node));
    }

    private static SearchKey diversityBucket(Node node) {
        double speed = StrictMath.sqrt(node.velocity.x * node.velocity.x + node.velocity.z * node.velocity.z);
        int velocityHeading = speed < 0.02 ? 0
                : Math.round(wrapYaw((float) StrictMath.toDegrees(
                        StrictMath.atan2(-node.velocity.x, node.velocity.z))) / 30.0f);
        int velocitySpeed = Math.round((float) speed * 4.0f);
        return new SearchKey(Math.round(node.position.x * 2.0), Math.round(node.position.y * 2.0),
                Math.round(node.position.z * 2.0), velocityHeading, velocitySpeed,
                Math.round(node.yaw / 45.0f), 0L, 0L, stateFlags(node));
    }

    private static int stateFlags(Node node) {
        return (node.onGround ? 1 : 0) | (node.sprinting ? 2 : 0)
                | (node.sneaking ? 4 : 0) | (node.jumpUsed ? 8 : 0);
    }

    private void finishFound(Node result) {
        SearchPath path = reconstructPath(result);
        if (!verifyPath(result, path)) {
            finishFailure("Candidate rejected: authoritative simulator replay did not reproduce the target landing.");
            return;
        }
        restoreOriginal();
        float[] pitches = optimizePitches(path.sequence, path.positions);
        for (int i = 0; i < path.sequence.size(); i++) {
            InputRow destination = inputData.get(startRow + i);
            InputRow generated = path.sequence.get(i);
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
        status = withAcceleratorWarning(withCandidateLimit(String.format(java.util.Locale.ROOT,
                "Landing found in %d tick(s); inputs and angles written to the TAS.", path.sequence.size())));
    }

    private boolean verifyPath(Node result, SearchPath path) {
        Node root = result;
        while (root.parent != null) root = root.parent;
        final Checkpoint rootCheckpoint = root.checkpoint;
        Checkpoint live = originalState;
        return mc.runOnServerThread(() -> {
            try {
                simulator.restoreCheckpoint(rootCheckpoint);
                for (int i = 0; i < path.sequence.size(); i++) {
                    int rowIndex = startRow + i;
                    simulator.setBlockPatches(inputData.getBlockOverrides().patchesAtRow(rowIndex));
                    try {
                        simulator.applyInput(path.sequence.get(i));
                        simulator.tick();
                    } finally {
                        simulator.setBlockPatches(Collections.<BlockPatch>emptyList());
                    }
                    simulator.takeServerSimEvents();
                }
                Vec3dCore finalPosition = simulator.getCurrentPosition();
                return simulator.isCurrentOnGround() && isOverSurface(finalPosition, targetSurface)
                        && Math.abs(finalPosition.y - targetSurface.max.y) <= LANDING_Y_TOLERANCE;
            } finally {
                simulator.setBlockPatches(Collections.<BlockPatch>emptyList());
                simulator.restoreCheckpoint(live);
                simulator.takeServerSimEvents();
            }
        });
    }

    private static SearchPath reconstructPath(Node result) {
        List<Node> reversed = new ArrayList<>();
        for (Node node = result; node != null; node = node.parent) reversed.add(node);
        Collections.reverse(reversed);
        List<InputRow> sequence = new ArrayList<>(Math.max(0, reversed.size() - 1));
        List<Vec3dCore> positions = new ArrayList<>(reversed.size());
        for (Node node : reversed) {
            positions.add(node.position);
            if (node.input != null) sequence.add(node.input);
        }
        return new SearchPath(sequence, positions);
    }

    private float[] optimizePitches(List<InputRow> sequence, List<Vec3dCore> positions) {
        int ticks = sequence.size();
        float[][] candidates = new float[ticks][7];
        double[][] costs = new double[ticks][7];
        int[][] previous = new int[ticks][7];
        float[] offsets = {-20f, -10f, -5f, 0f, 5f, 10f, 20f};
        for (int tick = 0; tick < ticks; tick++) {
            InputRow row = sequence.get(tick);
            Vec3dCore position = positions.get(tick + 1);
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
        status = withAcceleratorWarning(withCandidateLimit(message));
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

    private String withCandidateLimit(String message) {
        return candidateLimitLayers == 0 ? message
                : message + " Candidate cap reached on " + candidateLimitLayers + " tick layer(s).";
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

    private static final class SearchKey {
        final long a;
        final long b;
        final long c;
        final long d;
        final long e;
        final long f;
        final long g;
        final long h;
        final int flags;

        SearchKey(long a, long b, long c, long d, long e, long f, long g, long h, int flags) {
            this.a = a;
            this.b = b;
            this.c = c;
            this.d = d;
            this.e = e;
            this.f = f;
            this.g = g;
            this.h = h;
            this.flags = flags;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof SearchKey)) return false;
            SearchKey key = (SearchKey) other;
            return a == key.a && b == key.b && c == key.c && d == key.d
                    && e == key.e && f == key.f && g == key.g && h == key.h && flags == key.flags;
        }

        @Override
        public int hashCode() {
            int result = hashLong(a);
            result = 31 * result + hashLong(b);
            result = 31 * result + hashLong(c);
            result = 31 * result + hashLong(d);
            result = 31 * result + hashLong(e);
            result = 31 * result + hashLong(f);
            result = 31 * result + hashLong(g);
            result = 31 * result + hashLong(h);
            return 31 * result + flags;
        }

        private static int hashLong(long value) {
            return (int) (value ^ (value >>> 32));
        }
    }

    private static final class Node {
        final Checkpoint checkpoint;
        final Node parent;
        final InputRow input;
        final Vec3dCore position;
        final Vec3dCore velocity;
        final boolean onGround;
        final boolean sprinting;
        final boolean sneaking;
        final boolean jumpUsed;
        final float yaw;
        float score;
        boolean landing;
        boolean layerComplete;
        int nextAction;
        List<Action> actions;

        Node(Checkpoint checkpoint, Node parent, InputRow input, Vec3dCore position, Vec3dCore velocity,
             boolean onGround, boolean sprinting, boolean sneaking, float yaw, boolean jumpUsed) {
            this.checkpoint = checkpoint;
            this.parent = parent;
            this.input = input;
            this.position = position;
            this.velocity = velocity;
            this.onGround = onGround;
            this.sprinting = sprinting;
            this.sneaking = sneaking;
            this.yaw = yaw;
            this.jumpUsed = jumpUsed;
        }

    }

    private static final class SearchPath {
        final List<InputRow> sequence;
        final List<Vec3dCore> positions;

        SearchPath(List<InputRow> sequence, List<Vec3dCore> positions) {
            this.sequence = sequence;
            this.positions = positions;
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

    private static final class Expansion {
        final Node parent;
        final InputRow input;
        final int rowIndex;

        Expansion(Node parent, InputRow input, int rowIndex) {
            this.parent = parent;
            this.input = input;
            this.rowIndex = rowIndex;
        }
    }

    private static final class SimulationBatch {
        final List<Node> children;
        final long physicsNanos;

        SimulationBatch(List<Node> children, long physicsNanos) {
            this.children = children;
            this.physicsNanos = physicsNanos;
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
