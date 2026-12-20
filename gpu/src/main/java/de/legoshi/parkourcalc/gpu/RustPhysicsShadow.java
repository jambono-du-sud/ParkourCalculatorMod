package de.legoshi.parkourcalc.gpu;

/**
 * Optional JNI bridge for the Rust dry-air shadow predictor.
 *
 * <p>This API is diagnostic only: callers must not use its prediction to
 * mutate Pathfinder routes until differential parity against SimulatorEntity
 * is established. The caller supplies Minecraft-derived environment values
 * and the collision AABBs for the swept movement/step query.</p>
 *
 * <h2>State layout</h2>
 * <pre>
 * [vx, vy, vz, boxMinX, boxMinY, boxMinZ, boxMaxX, boxMaxY, boxMaxZ]
 * </pre>
 *
 * <h2>Options layout</h2>
 * <pre>
 *  0 inputX                    20 discardFriction
 *  1 inputY                    21 maxStepHeight
 *  2 inputZ                    22 onClimbable
 *  3 yawDegrees                23 inScaffolding
 *  4 onGround                  24 suppressingLadderSlide
 *  5 jumpPressed               25 isPlayerClass
 *  6 jumpStrength              26 jumping
 *  7 jumpBlockFactor           27 wasInPowderSnow
 *  8 jumpBoostAmplifier        28 canWalkPowderSnow
 *  9 sprinting                 29 clientSide
 * 10 movementSpeed             30 hasChunkAtSupport
 * 11 flyingSpeed               31 playerY
 * 12 blockFriction              32 minimumY
 * 13 frictionModifier           33 blockSpeedFactor
 * 14 gravityAttribute           34 suppressingBounce
 * 15 noGravity                  35 entityBounciness
 * 16 slowFalling                36 suppressingLandingBounce
 * 17 airDragModifier            37 blockSuppressesBounce
 * 18 omnidirectionalAirMover    38 blockBounciness
 * 19 levitationAmplifier        39 livingEntity
 *
 * Boolean values are 0.0 (false) or 1.0 (true). Effect amplifiers are -1.0
 * when absent, otherwise their non-negative integer level.
 * </pre>
 *
 * <h2>Collision box layout</h2>
 * <pre>
 * Repeated groups of [minX, minY, minZ, maxX, maxY, maxZ].
 * </pre>
 *
 * <h2>Result layout</h2>
 * <pre>
 *  0 vx              10 collidedZ
 *  1 vy              11 horizontalCollision
 *  2 vz              12 verticalCollision
 *  3 requestedX      13 collisionBelow
 *  4 requestedY      14 resetFallDistance
 *  5 requestedZ      15 bounceCoefficient
 *  6 resolvedX       16 bounceEmitted
 *  7 resolvedY       17 friction
 *  8 resolvedZ       18 movementSpeed
 *  9 collidedX
 * </pre>
 *
 * <p>Returns {@code null} when the native library is unavailable on this
 * platform. Invalid array layouts throw {@link IllegalArgumentException}.</p>
 */
public final class RustPhysicsShadow {

    public static final int STATE_LENGTH = 9;
    public static final int OPTIONS_LENGTH = 40;
    public static final int COLLISION_BOX_WIDTH = 6;
    public static final int RESULT_LENGTH = 19;

    public static final int RESULT_VX = 0;
    public static final int RESULT_VY = 1;
    public static final int RESULT_VZ = 2;
    public static final int RESULT_REQUESTED_X = 3;
    public static final int RESULT_REQUESTED_Y = 4;
    public static final int RESULT_REQUESTED_Z = 5;
    public static final int RESULT_RESOLVED_X = 6;
    public static final int RESULT_RESOLVED_Y = 7;
    public static final int RESULT_RESOLVED_Z = 8;
    public static final int RESULT_COLLIDED_X = 9;
    public static final int RESULT_COLLIDED_Z = 10;
    public static final int RESULT_HORIZONTAL_COLLISION = 11;
    public static final int RESULT_VERTICAL_COLLISION = 12;
    public static final int RESULT_COLLISION_BELOW = 13;
    public static final int RESULT_RESET_FALL_DISTANCE = 14;
    public static final int RESULT_BOUNCE = 15;
    public static final int RESULT_BOUNCE_EMITTED = 16;
    public static final int RESULT_FRICTION = 17;
    public static final int RESULT_MOVEMENT_SPEED = 18;

    private RustPhysicsShadow() {
    }

    /**
     * Predict one dry-air movement tick without changing the Java simulator.
     *
     * @param state current velocity and player AABB, nine doubles
     * @param options the 40-value options vector described above
     * @param initialCollisionBoxes world-space AABBs for the initial swept query
     * @param stepCollisionBoxes world-space AABBs for the larger step-up query
     * @return the 19-value result vector, or null when the native library is unavailable
     */
    public static double[] predictDryAirTick(
            double[] state,
            double[] options,
            double[] initialCollisionBoxes,
            double[] stepCollisionBoxes) {
        if (state == null || state.length != STATE_LENGTH) {
            throw new IllegalArgumentException("state must contain exactly " + STATE_LENGTH + " values");
        }
        if (options == null || options.length != OPTIONS_LENGTH) {
            throw new IllegalArgumentException("options must contain exactly " + OPTIONS_LENGTH + " values");
        }
        validateCollisionBoxes(initialCollisionBoxes, "initialCollisionBoxes");
        validateCollisionBoxes(stepCollisionBoxes, "stepCollisionBoxes");
        if (!RustPathfinderRanking.ensureNativeLoaded()) {
            return null;
        }
        double[] result = simulateDryAirTickNative(state, options, initialCollisionBoxes, stepCollisionBoxes);
        if (result == null || result.length != RESULT_LENGTH) {
            throw new IllegalStateException("Rust physics bridge returned an invalid result");
        }
        return result;
    }

    /**
     * Convenience overload for callers that intentionally use the same boxes
     * for both sweeps. Prefer the four-argument overload when the step query
     * can discover additional geometry (for example, overhead blocks).
     */
    public static double[] predictDryAirTick(
            double[] state,
            double[] options,
            double[] collisionBoxes) {
        return predictDryAirTick(state, options, collisionBoxes, collisionBoxes);
    }

    private static void validateCollisionBoxes(double[] boxes, String name) {
        if (boxes == null || boxes.length % COLLISION_BOX_WIDTH != 0) {
            throw new IllegalArgumentException(name + " length must be divisible by " + COLLISION_BOX_WIDTH);
        }
    }

    private static native double[] simulateDryAirTickNative(
            double[] state,
            double[] options,
            double[] initialCollisionBoxes,
            double[] stepCollisionBoxes);
}
