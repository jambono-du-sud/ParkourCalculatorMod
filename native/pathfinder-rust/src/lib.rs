//! Rust candidate-ranking kernel for Pathfinder.
//!
//! The Minecraft simulator remains authoritative for collision and movement.
//! This module contains isolated Minecraft 26.3 living-motion calculations
//! adapted from Horizon. It does not yet implement a complete player travel tick.

#[inline]
fn rank(dx: f64, dy: f64, dz: f64, vx: f64, vz: f64, lookahead: f64) -> f32 {
    let horizontal = (dx * dx + dz * dz).sqrt();
    let toward = if horizontal < 1.0e-6 {
        0.0
    } else {
        (vx * dx + vz * dz) / horizontal
    };
    let projected_x = dx - vx * lookahead;
    let projected_z = dz - vz * lookahead;
    (0.35 * (dx * dx + 2.0 * dy * dy + dz * dz)
        + 0.65 * (projected_x * projected_x + 2.0 * dy * dy + projected_z * projected_z)
        - 0.6 * toward) as f32
}

// JNI ABI: static native float scoreNative(double, double, double, double, double, double).
#[no_mangle]
pub extern "system" fn Java_de_legoshi_parkourcalc_gpu_RustPathfinderRanking_scoreNative(
    _env: *mut core::ffi::c_void,
    _class: *mut core::ffi::c_void,
    dx: f64,
    dy: f64,
    dz: f64,
    vx: f64,
    vz: f64,
    lookahead: f64,
) -> f32 {
    rank(dx, dy, dz, vx, vz, lookahead)
}

/// Linear velocity in blocks per tick.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct MotionState {
    pub vx: f64,
    pub vy: f64,
    pub vz: f64,
}

/// Delta passed to Entity.addDeltaMovement.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct MotionDelta {
    pub x: f64,
    pub y: f64,
    pub z: f64,
}

/// LivingEntity.getJumpBoostPower: amplifier zero adds 0.1 blocks/tick.
#[inline]
pub fn jump_boost_power(amplifier: Option<i32>) -> f32 {
    amplifier.map_or(0.0, |level| 0.1f32 * (level as f32 + 1.0))
}

/// LivingEntity.getJumpPower: jump strength is narrowed to f32 before the
/// block factor and Jump Boost are applied, matching the Horizon port.
#[inline]
pub fn jump_power(
    strength: f64,
    scale: f32,
    block_factor: f32,
    boost_amplifier: Option<i32>,
) -> f32 {
    let scaled_strength = (strength as f32) * scale;
    scaled_strength * block_factor + jump_boost_power(boost_amplifier)
}

/// Entity.addDeltaMovement: discard a delta if any component is non-finite.
/// The existing velocity is intentionally not validated.
#[inline]
pub fn add_delta_movement(state: &mut MotionState, delta: MotionDelta) {
    if delta.x.is_finite() && delta.y.is_finite() && delta.z.is_finite() {
        state.vx += delta.x;
        state.vy += delta.y;
        state.vz += delta.z;
    }
}

/// LivingEntity.jumpFromGround, excluding world callbacks and sync bookkeeping.
pub fn jump_from_ground(
    state: &mut MotionState,
    strength: f64,
    block_factor: f32,
    boost_amplifier: Option<i32>,
    sprinting: bool,
    yaw_degrees: f32,
) {
    let power = jump_power(strength, 1.0, block_factor, boost_amplifier);
    if power <= 1.0e-5f32 {
        return;
    }

    state.vy = if power.is_nan() || state.vy.is_nan() {
        f64::NAN
    } else {
        f64::from(power).max(state.vy)
    };

    if sprinting {
        // Horizon uses its native trigonometric helper after multiplying the
        // float yaw by DEG_TO_RAD. f64 sin/cos here retain the same equations;
        // last-bit lookup-table parity is covered by future client fixtures.
        let degree_to_radian = f32::from_bits(0x3c8e_fa35);
        let angle = f64::from(yaw_degrees * degree_to_radian);
        add_delta_movement(
            state,
            MotionDelta {
                x: -f64::from(vanilla_sin(angle)) * 0.2,
                y: 0.0,
                z: f64::from(vanilla_cos(angle)) * 0.2,
            },
        );
    }
}

/// LivingEntity.getGravity: the no-gravity flag overrides the attribute.
#[inline]
pub fn gravity(no_gravity: bool, gravity_attribute: f64) -> f64 {
    if no_gravity { 0.0 } else { gravity_attribute }
}

/// LivingEntity.getEffectiveGravity: Slow Falling caps downward gravity at
/// 0.01 when vertical velocity is non-positive. NaN gravity stays NaN.
#[inline]
pub fn effective_gravity(
    state: MotionState,
    no_gravity: bool,
    gravity_attribute: f64,
    slow_falling: bool,
) -> f64 {
    let value = gravity(no_gravity, gravity_attribute);
    if state.vy <= 0.0 && slow_falling {
        if value.is_nan() { value } else { value.min(0.01) }
    } else {
        value
    }
}

/// Entity.applyGravity writes velocity directly; unlike addDeltaMovement,
/// it does not discard non-finite gravity values.
#[inline]
pub fn apply_gravity(state: &mut MotionState, gravity: f64) {
    if gravity != 0.0 {
        state.vx += 0.0;
        state.vy -= gravity;
        state.vz += 0.0;
    }
}

/// LivingEntity.getFlyingSpeed default implementation.
#[inline]
pub fn default_flying_speed(controlling_passenger_is_player: bool, speed: f32) -> f32 {
    if controlling_passenger_is_player {
        speed * 0.1f32
    } else {
        0.02f32
    }
}

/// LivingEntity.getAirDrag, including the entity's air-drag attribute.
#[inline]
pub fn modified_friction(friction: f32, modifier: f32) -> f32 {
    (1.0 - (1.0 - friction) * modifier).clamp(0.0, 1.0)
}

#[inline]
pub fn air_drag(omnidirectional_air_mover: bool, modifier: f32) -> f32 {
    modified_friction(if omnidirectional_air_mover { 0.91 } else { 0.98 }, modifier)
}


/// Vanilla's quantized Mth sine table used by Horizon's 26.3 movement code.
fn sine_table() -> &'static [f32] {
    use std::sync::OnceLock;
    static SINE: OnceLock<Box<[f32]>> = OnceLock::new();
    const SCALE: f64 = 10430.378350470453;
    SINE.get_or_init(|| {
        (0..65536)
            .map(|index| (index as f64 / SCALE).sin() as f32)
            .collect::<Vec<_>>()
            .into_boxed_slice()
    })
}

/// Minecraft 26.3 Mth.sin: cast the scaled f64 index directly to i64
/// (truncation toward zero), then mask it into the 65,536-entry table.
#[inline]
fn vanilla_sin(angle: f64) -> f32 {
    const SCALE: f64 = 10430.378350470453;
    sine_table()[((angle * SCALE) as i64 & 65535) as usize]
}

/// Minecraft 26.3 Mth.cos uses the same truncating lookup with a quarter-turn offset.
#[inline]
fn vanilla_cos(angle: f64) -> f32 {
    const SCALE: f64 = 10430.378350470453;
    sine_table()[((angle * SCALE + 16384.0) as i64 & 65535) as usize]
}

/// Entity.getInputVector: normalize only above unit length, scale, then rotate.
pub fn input_vector(input: MotionDelta, speed: f32, yaw_degrees: f32) -> MotionDelta {
    let length_squared = input.x * input.x + input.y * input.y + input.z * input.z;
    if length_squared < 1.0e-7 {
        return MotionDelta::default();
    }

    let (x, y, z) = if length_squared > 1.0 {
        let inverse_length = 1.0 / length_squared.sqrt();
        (input.x * inverse_length, input.y * inverse_length, input.z * inverse_length)
    } else {
        (input.x, input.y, input.z)
    };
    let scale = f64::from(speed);
    let x = x * scale;
    let y = y * scale;
    let z = z * scale;
    // Horizon's DEG_TO_RAD is a specific f32 constant, and multiplication
    // occurs in f32 before the result is widened for the sine table.
    let degree_to_radian = f32::from_bits(0x3c8e_fa35);
    let angle = f64::from(yaw_degrees * degree_to_radian);
    let sin = f64::from(vanilla_sin(angle));
    let cos = f64::from(vanilla_cos(angle));
    MotionDelta {
        x: x * cos - z * sin,
        y,
        z: z * cos + x * sin,
    }
}

/// Entity.getInputVector followed by addDeltaMovement. A non-finite input
/// vector is dropped as one delta, rather than partially updating velocity.
pub fn move_relative(state: &mut MotionState, input: MotionDelta, speed: f32, yaw: f32) {
    let delta = input_vector(input, speed, yaw);
    // LivingAirWorld.move_relative writes the summed velocity directly;
    // unlike jump sprint impulse, it does not use addDeltaMovement's filter.
    state.vx += delta.x;
    state.vy += delta.y;
    state.vz += delta.z;
}

/// LivingEntity.frictionInfluencedSpeed.
#[inline]
pub fn friction_influenced_speed(
    on_ground: bool,
    speed: f32,
    flying_speed: f32,
    friction: f32,
) -> f32 {
    if on_ground {
        if f64::from(friction) > 0.6 {
            speed * (0.21600002f32 / (friction * friction * friction))
        } else {
            speed
        }
    } else {
        flying_speed
    }
}

/// The default LivingEntity.handleOnClimbable velocity clamp. World callbacks
/// (fall-distance reset, scaffolding and player ladder-slide override) are
/// supplied as booleans by the caller.
pub fn handle_on_climbable(
    state: &mut MotionState,
    on_climbable: bool,
    in_scaffolding: bool,
    suppressing_ladder_slide: bool,
    is_player_class: bool,
) {
    if !on_climbable {
        return;
    }
    let horizontal_limit = f64::from(0.15f32);
    let max_fall_speed = f64::from(0.15f32);
    state.vx = state.vx.clamp(-horizontal_limit, horizontal_limit);
    state.vz = state.vz.clamp(-horizontal_limit, horizontal_limit);
    if !state.vy.is_nan() {
        state.vy = state.vy.max(-max_fall_speed);
    }
    if state.vy < 0.0 && !in_scaffolding && suppressing_ladder_slide && is_player_class {
        state.vy = 0.0;
    }
}

/// LivingEntity.relativeFrictionMovement's post-move climb/powder-snow
/// vertical impulse. Call after collision resolution, before air gravity.
#[inline]
pub fn apply_post_collision_climb_boost(
    state: &mut MotionState,
    horizontal_collision: bool,
    jumping: bool,
    on_climbable: bool,
    was_in_powder_snow: bool,
    can_walk_powder_snow: bool,
) {
    if (horizontal_collision || jumping)
        && (on_climbable || (was_in_powder_snow && can_walk_powder_snow))
    {
        state.vy = 0.2;
    }
}

/// Friction factors applied after movement/collision in LivingEntity.travelInAir.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct AirTravelDrag {
    pub horizontal: f32,
    pub vertical: f32,
}

pub fn air_travel_drag(
    friction: f32,
    air_drag_modifier: f32,
    omnidirectional_air_mover: bool,
) -> AirTravelDrag {
    let base_air_drag = modified_friction(0.91, air_drag_modifier);
    AirTravelDrag {
        horizontal: friction * base_air_drag,
        vertical: if omnidirectional_air_mover {
            base_air_drag
        } else {
            modified_friction(0.98, air_drag_modifier)
        },
    }
}

/// Final force and drag phase of LivingEntity.travelInAir. The caller must
/// first apply input and run the authoritative collision/move step.
pub fn finish_air_travel_with_environment(
    state: &mut MotionState,
    effective_gravity: f64,
    levitation_amplifier: Option<i32>,
    client_side: bool,
    has_chunk_at_support: bool,
    player_y: f64,
    minimum_y: f64,
    discard_friction: bool,
    friction: f32,
    air_drag_modifier: f32,
    omnidirectional_air_mover: bool,
) {
    if let Some(amplifier) = levitation_amplifier {
        state.vy += (0.05 * f64::from(amplifier.wrapping_add(1)) - state.vy) * 0.2;
    } else if !client_side || has_chunk_at_support {
        state.vy -= effective_gravity;
    } else {
        state.vy = if player_y > minimum_y { -0.1 } else { 0.0 };
    }

    if !discard_friction {
        let drag = air_travel_drag(friction, air_drag_modifier, omnidirectional_air_mover);
        state.vx *= f64::from(drag.horizontal);
        state.vy *= f64::from(drag.vertical);
        state.vz *= f64::from(drag.horizontal);
    }
}

/// Convenience for worlds where the support chunk is available or the
/// simulation is server-side. Client adapters can pass chunk state explicitly.
pub fn finish_air_travel(
    state: &mut MotionState,
    effective_gravity: f64,
    levitation_amplifier: Option<i32>,
    discard_friction: bool,
    friction: f32,
    air_drag_modifier: f32,
    omnidirectional_air_mover: bool,
) {
    finish_air_travel_with_environment(
        state,
        effective_gravity,
        levitation_amplifier,
        false,
        true,
        0.0,
        0.0,
        discard_friction,
        friction,
        air_drag_modifier,
        omnidirectional_air_mover,
    );
}


/// Player.travel's swimming look-direction steering. The world adapter
/// supplies whether the fluid block above the player's head is occupied.
pub fn apply_swimming_vertical_steering(
    state: &mut MotionState,
    look_y: f64,
    jumping: bool,
    fluid_at_head: bool,
) {
    let scale = if look_y < -0.2 { 0.085 } else { 0.06 };
    let should_apply = look_y <= 0.0 || jumping || fluid_at_head;
    if should_apply {
        let delta_y = (look_y - state.vy) * scale;
        // Player.travel sets the new velocity directly, without the
        // addDeltaMovement finite-delta guard.
        state.vx += 0.0;
        state.vy += delta_y;
        state.vz += 0.0;
    }
}

/// Player.travel's direct swim-up/down contribution.
#[inline]
pub fn swim_vertical(state: &mut MotionState, up: bool) {
    state.vy += if up { 0.04f32 as f64 } else { -0.04f32 as f64 };
}

/// Player.getFlyingSpeed, including the sprint multiplier and passenger path.
#[inline]
pub fn player_flying_speed(
    has_flying_ability: bool,
    is_passenger: bool,
    sprinting: bool,
    ability_flying_speed: f32,
) -> f32 {
    if has_flying_ability && !is_passenger {
        if sprinting { ability_flying_speed * 2.0 } else { ability_flying_speed }
    } else if sprinting {
        0.025999999f32
    } else {
        0.02f32
    }
}

/// After Player.travel delegates to living travel, flight restores a damped
/// version of the pre-travel vertical speed.
#[inline]
pub fn apply_player_flight_vertical_damping(
    state: &mut MotionState,
    has_flying_ability: bool,
    vertical_velocity_before_travel: f64,
) {
    if has_flying_ability {
        state.vy = vertical_velocity_before_travel * 0.6;
    }
}

/// Player.isAffectedByFluids.
#[inline]
pub fn player_affected_by_fluids(has_flying_ability: bool) -> bool {
    !has_flying_ability
}


/// Fluid category used by the living-fluid travel helpers.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TravelFluidTag {
    Lava,
    EntityFloatable,
}

/// Tunable parameters for the post-input fluid travel phase.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct FluidTravelValues {
    pub acceleration: f32,
    pub horizontal_drag: f64,
    pub vertical_drag: f64,
    pub falling_adjustment: bool,
    pub extra_gravity_factor: f64,
    pub climb_impulse: Option<f64>,
}

/// LivingEntity.travelInWater default parameters (before extension hooks).
pub fn water_travel_values(
    sprinting: bool,
    water_slow_down: f32,
    movement_efficiency: f64,
    on_ground: bool,
    movement_speed: f32,
    dolphins_grace: bool,
) -> FluidTravelValues {
    let mut slowdown = if sprinting { 0.9f32 } else { water_slow_down };
    let mut acceleration = 0.02f32;
    let mut efficiency = movement_efficiency as f32;
    if !on_ground {
        efficiency *= 0.5;
    }
    if efficiency > 0.0 {
        slowdown += (0.54600006f32 - slowdown) * efficiency;
        acceleration += (movement_speed - acceleration) * efficiency;
    }
    if dolphins_grace {
        slowdown = 0.96;
    }
    FluidTravelValues {
        acceleration,
        horizontal_drag: f64::from(slowdown),
        vertical_drag: f64::from(0.8f32),
        falling_adjustment: true,
        extra_gravity_factor: 0.0,
        climb_impulse: Some(0.2),
    }
}

/// LivingEntity.travelInLava defaults. Deep lava disables the falling
/// adjustment and uses stronger vertical drag.
pub fn lava_travel_values(deep: bool) -> FluidTravelValues {
    FluidTravelValues {
        acceleration: 0.02,
        horizontal_drag: 0.5,
        vertical_drag: if deep { 0.5 } else { f64::from(0.8f32) },
        falling_adjustment: !deep,
        extra_gravity_factor: 0.25,
        climb_impulse: None,
    }
}

/// Fluid travel's small-fall-speed correction. The sprint branch deliberately
/// skips both the correction and gravity/16 contribution.
pub fn fluid_falling_adjusted_movement(
    state: &mut MotionState,
    gravity: f64,
    falling: bool,
    sprinting: bool,
) {
    if gravity != 0.0 && !sprinting {
        if falling
            && (state.vy - 0.005).abs() >= 0.003
            && (state.vy - gravity / 16.0).abs() < 0.003
        {
            state.vy = -0.003;
        } else {
            state.vy -= gravity / 16.0;
        }
    }
}

/// Fluid travel's drag phase, including water's optional ladder impulse.
pub fn dragged_fluid_velocity(
    state: &mut MotionState,
    values: FluidTravelValues,
    horizontal_collision: bool,
    on_climbable: bool,
) {
    if let Some(impulse) = values.climb_impulse
        && horizontal_collision
        && on_climbable
    {
        state.vy = impulse;
    }
    state.vx *= values.horizontal_drag;
    state.vy *= values.vertical_drag;
    state.vz *= values.horizontal_drag;
}

/// Lava's additional gravity after the normal fluid drag/falling adjustment.
pub fn add_fluid_extra_gravity(state: &mut MotionState, gravity: f64, factor: f64) {
    if factor != 0.0 && gravity != 0.0 {
        state.vx += 0.0;
        state.vy += -gravity * factor;
        state.vz += 0.0;
    }
}

/// LivingEntity.jumpOutOfFluid. The callback evaluates the free-space probe
/// at the requested offset from the entity's current position.
pub fn jump_out_of_fluid(
    state: &mut MotionState,
    horizontal_collision: bool,
    player_y: f64,
    old_y: f64,
    mut is_free: impl FnMut(MotionDelta) -> bool,
) -> bool {
    if !horizontal_collision {
        return false;
    }
    let probe = MotionDelta {
        x: state.vx,
        y: state.vy + f64::from(0.6f32) - player_y + old_y,
        z: state.vz,
    };
    if is_free(probe) {
        state.vy = f64::from(0.3f32);
        true
    } else {
        false
    }
}

/// Vehicle buoyancy while riding a floatable fluid (normally water).
pub fn float_in_liquid_while_ridden(
    state: &mut MotionState,
    is_vehicle: bool,
    can_float_while_ridden: bool,
    fluid_height: f64,
    jump_threshold: f64,
) {
    if is_vehicle && can_float_while_ridden && fluid_height > jump_threshold {
        state.vy += f64::from(0.04f32);
    }
}

/// Axis-aligned collision box in world coordinates. Block state shapes can be
/// decomposed into several boxes; this first resolver accepts that box list.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct AxisAlignedBox {
    pub min: [f64; 3],
    pub max: [f64; 3],
}

impl AxisAlignedBox {
    pub const fn new(min: [f64; 3], max: [f64; 3]) -> Self {
        Self { min, max }
    }

    #[inline]
    pub fn translated(self, delta: [f64; 3]) -> Self {
        Self {
            min: [
                self.min[0] + delta[0],
                self.min[1] + delta[1],
                self.min[2] + delta[2],
            ],
            max: [
                self.max[0] + delta[0],
                self.max[1] + delta[1],
                self.max[2] + delta[2],
            ],
        }
    }

    /// Enclosing swept AABB when the box is translated by a displacement.
    #[inline]
    pub fn expand_towards(self, delta: [f64; 3]) -> Self {
        Self {
            min: [
                if delta[0] < 0.0 { self.min[0] + delta[0] } else { self.min[0] },
                if delta[1] < 0.0 { self.min[1] + delta[1] } else { self.min[1] },
                if delta[2] < 0.0 { self.min[2] + delta[2] } else { self.min[2] },
            ],
            max: [
                if delta[0] > 0.0 { self.max[0] + delta[0] } else { self.max[0] },
                if delta[1] > 0.0 { self.max[1] + delta[1] } else { self.max[1] },
                if delta[2] > 0.0 { self.max[2] + delta[2] } else { self.max[2] },
            ],
        }
    }
}

const COLLISION_EPSILON: f64 = 1.0e-7;

#[inline]
fn java_min(a: f64, b: f64) -> f64 {
    if a.is_nan() || b.is_nan() {
        f64::NAN
    } else if a == b {
        if a == 0.0 && (a.is_sign_negative() || b.is_sign_negative()) {
            -0.0
        } else {
            a
        }
    } else if a < b {
        a
    } else {
        b
    }
}

#[inline]
fn java_max(a: f64, b: f64) -> f64 {
    if a.is_nan() || b.is_nan() {
        f64::NAN
    } else if a == b {
        if a == 0.0 && (!a.is_sign_negative() || !b.is_sign_negative()) {
            0.0
        } else {
            a
        }
    } else if a > b {
        a
    } else {
        b
    }
}

/// Single AABB equivalent of Horizon VoxelShape's single-box axis clip.
fn clip_aabb_axis(
    axis: usize,
    moving: AxisAlignedBox,
    obstacle: AxisAlignedBox,
    amount: f64,
) -> f64 {
    if amount.abs() < COLLISION_EPSILON {
        return 0.0;
    }
    let p = (axis + 1) % 3;
    let q = (axis + 2) % 3;

    // The overlap is strict after applying the native collision epsilon.
    if !(moving.min[p] + COLLISION_EPSILON < obstacle.max[p])
        || moving.max[p] - COLLISION_EPSILON < obstacle.min[p]
    {
        return amount;
    }
    if !(moving.min[q] + COLLISION_EPSILON < obstacle.max[q])
        || moving.max[q] - COLLISION_EPSILON < obstacle.min[q]
    {
        return amount;
    }

    if amount > 0.0 {
        let moving_max = moving.max[axis] - COLLISION_EPSILON;
        if moving_max < obstacle.min[axis] && moving_max < obstacle.max[axis] {
            let distance = obstacle.min[axis] - moving.max[axis];
            if distance >= -COLLISION_EPSILON {
                return java_min(amount, distance);
            }
        }
    } else if amount < 0.0
        && !(moving.min[axis] + COLLISION_EPSILON < obstacle.max[axis])
    {
        let distance = obstacle.max[axis] - moving.min[axis];
        if distance <= COLLISION_EPSILON {
            return java_max(amount, distance);
        }
    }
    amount
}

/// Resolve movement against an ordered list of world-space rectangular
/// collision boxes using Horizon's Y-first, larger-horizontal-axis-first order.
/// This does not collect world shapes or attempt step-up; the caller owns those.
pub fn resolve_aabb_movement(
    movement: MotionDelta,
    moving_box: AxisAlignedBox,
    obstacles: &[AxisAlignedBox],
) -> MotionDelta {
    if obstacles.is_empty() {
        return movement;
    }

    let mut resolved = [0.0f64; 3];
    let axes = if movement.x.abs() < movement.z.abs() {
        [1usize, 2usize, 0usize] // Y, Z, X
    } else {
        [1usize, 0usize, 2usize] // Y, X, Z
    };
    let requested = [movement.x, movement.y, movement.z];

    for axis in axes {
        let mut amount = requested[axis];
        if amount == 0.0 {
            continue;
        }
        let moved_box = moving_box.translated(resolved);
        for obstacle in obstacles {
            if amount.abs() < COLLISION_EPSILON {
                amount = 0.0;
                break;
            }
            amount = clip_aabb_axis(axis, moved_box, *obstacle, amount);
        }
        resolved[axis] = amount;
    }

    MotionDelta {
        x: resolved[0],
        y: resolved[1],
        z: resolved[2],
    }
}


/// Collision flags produced by Entity.move after comparing requested and
/// resolved displacement.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct MovementCollisionFlags {
    pub collided_x: bool,
    pub collided_z: bool,
    pub horizontal: bool,
    pub vertical: bool,
    pub below: bool,
}

#[inline]
fn minecraft_different(requested: f64, resolved: f64) -> bool {
    let delta = (resolved - requested).abs();
    delta >= f64::from(1.0e-5f32) || delta.is_nan()
}

/// Entity.move collision flags: horizontal components use the native 1e-5
/// threshold, while vertical collision uses direct f64 inequality.
pub fn movement_collision_flags(
    requested: MotionDelta,
    resolved: MotionDelta,
) -> MovementCollisionFlags {
    let collided_x = minecraft_different(requested.x, resolved.x);
    let collided_z = minecraft_different(requested.z, resolved.z);
    let vertical = requested.y != resolved.y;
    MovementCollisionFlags {
        collided_x,
        collided_z,
        horizontal: collided_x || collided_z,
        vertical,
        below: vertical && requested.y < 0.0,
    }
}

/// Entity.move's final block-speed scaling (soul sand, honey, etc.).
/// Horizontal velocity is scaled; vertical velocity is left unchanged.
#[inline]
pub fn scale_by_block_speed(state: &mut MotionState, factor: f32) {
    let factor = f64::from(factor);
    state.vx *= factor;
    state.vz *= factor;
}


/// Inputs to the native post-collision restitution phase.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct MovementRestitutionInput {
    pub suppressing_bounce: bool,
    pub entity_bounciness: f64,
    pub collided_x: bool,
    pub collided_z: bool,
    pub vertical_collision: bool,
    pub collision_below: bool,
    pub suppressing_landing_bounce: bool,
    pub block_suppresses_bounce: bool,
    pub block_bounciness: f32,
    pub living_entity: bool,
    pub resolved_y: f64,
    pub effective_gravity: f64,
    pub air_drag: f32,
}

/// Result of Entity.move restitution. The caller owns world effects, events and syncing.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct MovementRestitutionResult {
    pub bounce: f64,
    pub emitted: bool,
}

/// LivingEntity/Entity post-collision restitution, excluding world callbacks.
/// If a bounce is emitted, `bounce_on` is called exactly once and may adjust
/// the resulting velocity before it is stored.
pub fn restitute_movement(
    state: &mut MotionState,
    input: MovementRestitutionInput,
    mut bounce_on: impl FnMut(MotionState) -> MotionState,
) -> MovementRestitutionResult {
    let old = *state;
    let mut bounce = if input.suppressing_bounce {
        0.0
    } else {
        input.entity_bounciness
    };

    let mut velocity = old;
    if input.collided_x {
        velocity.vx = -old.vx * bounce;
    }
    if input.collided_z {
        velocity.vz = -old.vz * bounce;
    }
    let mut emit = bounce > 0.0 && (input.collided_x || input.collided_z);

    if input.vertical_collision {
        if input.collision_below {
            if -old.vy <= input.effective_gravity
                || input.suppressing_landing_bounce
                || input.block_suppresses_bounce
            {
                bounce = 0.0;
            } else {
                let mut block = input.block_bounciness;
                if !input.living_entity {
                    block *= 0.8f32;
                }
                bounce = java_max(bounce, f64::from(block));
            }
        }

        let (gravity, drag) = if bounce > 0.0 {
            let fraction = input.resolved_y / old.vy;
            let gravity = fraction * input.effective_gravity;
            let drag = 1.0 + fraction * (f64::from(input.air_drag) - 1.0);
            emit = true;
            (gravity, drag)
        } else {
            (0.0, 1.0)
        };
        velocity.vy = (gravity - old.vy) * drag * bounce;
    }

    if emit {
        velocity = bounce_on(velocity);
    }
    *state = velocity;
    MovementRestitutionResult { bounce, emitted: emit }
}

/// Step-aware AABB movement with a collision provider queried for each
/// swept region. The provider should return world-space boxes intersecting
/// the supplied bounds, in deterministic order for each query.
pub fn resolve_aabb_movement_with_step_and_collect<E>(
    movement: MotionDelta,
    moving_box: AxisAlignedBox,
    max_step: f32,
    on_ground: bool,
    mut collect: impl FnMut(AxisAlignedBox) -> Result<Vec<AxisAlignedBox>, E>,
) -> Result<MotionDelta, E> {
    let movement_vector = [movement.x, movement.y, movement.z];
    let initial_obstacles = if movement.x * movement.x + movement.y * movement.y
        + movement.z * movement.z
        == 0.0
    {
        Vec::new()
    } else {
        collect(moving_box.expand_towards(movement_vector))?
    };
    let resolved = resolve_aabb_movement(movement, moving_box, &initial_obstacles);
    let landed = movement.y != resolved.y && movement.y < 0.0;
    if !(max_step > 0.0)
        || !(landed || on_ground)
        || (movement.x == resolved.x && movement.z == resolved.z)
    {
        return Ok(resolved);
    }

    let step_box = if landed {
        moving_box.translated([0.0, resolved.y, 0.0])
    } else {
        moving_box
    };
    let mut step_query = step_box.expand_towards([
        movement.x,
        f64::from(max_step),
        movement.z,
    ]);
    if !landed {
        step_query = step_query.expand_towards([0.0, -(1.0e-5_f32 as f64), 0.0]);
    }
    let step_obstacles = collect(step_query)?;
    let current_y = if landed { resolved.y as f32 } else { 0.0f32 };

    // Horizon collects each shape's Y coordinates, narrows relative heights
    // to f32, excludes negative/current heights, then sorts and deduplicates
    // by float bits. For AABB shapes these are min/max Y faces.
    let mut heights = Vec::<f32>::new();
    for obstacle in &step_obstacles {
        for boundary in [obstacle.min[1], obstacle.max[1]] {
            let height = (boundary - step_box.min[1]) as f32;
            if height < 0.0 || height == current_y {
                continue;
            }
            if height > max_step {
                break;
            }
            // Horizon canonicalizes NaN before FloatArraySet bitwise identity.
            let height = if height.is_nan() { f32::NAN } else { height };
            if !heights.iter().any(|existing| existing.to_bits() == height.to_bits()) {
                heights.push(height);
            }
        }
    }
    heights.sort_unstable_by(f32::total_cmp);

    for height in heights {
        let candidate = resolve_aabb_movement(
            MotionDelta {
                x: movement.x,
                y: f64::from(height),
                z: movement.z,
            },
            step_box,
            &step_obstacles,
        );
        let candidate_distance = candidate.x * candidate.x + candidate.z * candidate.z;
        let resolved_distance = resolved.x * resolved.x + resolved.z * resolved.z;
        if candidate_distance > resolved_distance {
            let vertical_adjustment = moving_box.min[1] - step_box.min[1];
            return Ok(MotionDelta {
                x: candidate.x,
                y: candidate.y - vertical_adjustment,
                z: candidate.z,
            });
        }
    }
    Ok(resolved)
}

/// Convenience wrapper for a pre-collected obstacle list. World integrations
/// should use the collecting variant so the step query can fetch additional
/// shapes above the initial swept box.
pub fn resolve_aabb_movement_with_step(
    movement: MotionDelta,
    moving_box: AxisAlignedBox,
    obstacles: &[AxisAlignedBox],
    max_step: f32,
    on_ground: bool,
) -> MotionDelta {
    match resolve_aabb_movement_with_step_and_collect(
        movement,
        moving_box,
        max_step,
        on_ground,
        |_| Ok::<_, std::convert::Infallible>(obstacles.to_vec()),
    ) {
        Ok(result) => result,
        Err(never) => match never {},
    }
}


/// World-dependent values for one dry-air LivingEntity travel tick.
/// The caller provides a swept-region collision collector and vanilla values
/// read from the active entity/world. Fluid travel is intentionally separate.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct DryAirTickInput {
    pub movement_input: MotionDelta,
    pub yaw_degrees: f32,
    pub on_ground: bool,
    pub jump_pressed: bool,
    pub jump_strength: f64,
    pub jump_block_factor: f32,
    pub jump_boost_amplifier: Option<i32>,
    pub sprinting: bool,
    pub movement_speed: f32,
    pub flying_speed: f32,
    pub block_friction: f32,
    pub friction_modifier: f32,
    pub gravity_attribute: f64,
    pub no_gravity: bool,
    pub slow_falling: bool,
    pub air_drag_modifier: f32,
    pub omnidirectional_air_mover: bool,
    pub levitation_amplifier: Option<i32>,
    pub discard_friction: bool,
    pub max_step_height: f32,
    pub on_climbable: bool,
    pub in_scaffolding: bool,
    pub suppressing_ladder_slide: bool,
    pub is_player_class: bool,
    pub jumping: bool,
    pub was_in_powder_snow: bool,
    pub can_walk_powder_snow: bool,
    pub client_side: bool,
    pub has_chunk_at_support: bool,
    pub player_y: f64,
    pub minimum_y: f64,
    pub block_speed_factor: f32,
    pub suppressing_bounce: bool,
    pub entity_bounciness: f64,
    pub suppressing_landing_bounce: bool,
    pub block_suppresses_bounce: bool,
    pub block_bounciness: f32,
    pub living_entity: bool,
}

/// Observable parts of a dry-air travel tick, useful for differential checks.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct DryAirTickResult {
    pub velocity: MotionState,
    pub requested_movement: MotionDelta,
    pub resolved_movement: MotionDelta,
    pub collisions: MovementCollisionFlags,
    pub restitution: MovementRestitutionResult,
    /// Entity.handleOnClimbable resets fall distance whenever the entity climbs.
    pub reset_fall_distance: bool,
    pub friction: f32,
    pub movement_speed: f32,
}

/// Runs one dry-air movement tick through relative input, climbable handling,
/// swept AABB collision/step-up, Entity.move restitution and block speed,
/// post-collision climb/powder-snow impulse, gravity/levitation and air drag.
///
/// Collision collection remains the caller's responsibility. The provider is
/// queried once for the initial swept box and again when a step-up is eligible.
/// The callback models block-specific bounceOn effects. Entity/world callbacks
/// such as fall-distance resets, movement emissions and fluid travel are not
/// part of this pure shadow predictor.
pub fn simulate_dry_air_tick<E>(
    mut state: MotionState,
    moving_box: AxisAlignedBox,
    input: DryAirTickInput,
    mut collect: impl FnMut(AxisAlignedBox) -> Result<Vec<AxisAlignedBox>, E>,
    mut bounce_on: impl FnMut(MotionState) -> MotionState,
) -> Result<DryAirTickResult, E> {
    if input.on_ground && input.jump_pressed {
        jump_from_ground(
            &mut state,
            input.jump_strength,
            input.jump_block_factor,
            input.jump_boost_amplifier,
            input.sprinting,
            input.yaw_degrees,
        );
    }

    let friction = if input.on_ground {
        modified_friction(input.block_friction, input.friction_modifier)
    } else {
        1.0
    };
    let movement_speed = friction_influenced_speed(
        input.on_ground,
        input.movement_speed,
        input.flying_speed,
        friction,
    );

    move_relative(
        &mut state,
        input.movement_input,
        movement_speed,
        input.yaw_degrees,
    );
    handle_on_climbable(
        &mut state,
        input.on_climbable,
        input.in_scaffolding,
        input.suppressing_ladder_slide,
        input.is_player_class,
    );

    let requested_movement = MotionDelta {
        x: state.vx,
        y: state.vy,
        z: state.vz,
    };
    let resolved_movement = resolve_aabb_movement_with_step_and_collect(
        requested_movement,
        moving_box,
        input.max_step_height,
        input.on_ground,
        |bounds| collect(bounds),
    )?;
    let collisions = movement_collision_flags(requested_movement, resolved_movement);
    let restitution = restitute_movement(
        &mut state,
        MovementRestitutionInput {
            suppressing_bounce: input.suppressing_bounce,
            entity_bounciness: input.entity_bounciness,
            collided_x: collisions.collided_x,
            collided_z: collisions.collided_z,
            vertical_collision: collisions.vertical,
            collision_below: collisions.below,
            suppressing_landing_bounce: input.suppressing_landing_bounce,
            block_suppresses_bounce: input.block_suppresses_bounce,
            block_bounciness: input.block_bounciness,
            living_entity: input.living_entity,
            resolved_y: resolved_movement.y,
            effective_gravity: effective_gravity(
                state,
                input.no_gravity,
                input.gravity_attribute,
                input.slow_falling,
            ),
            air_drag: air_drag(input.omnidirectional_air_mover, input.air_drag_modifier),
        },
        |velocity| bounce_on(velocity),
    );

    scale_by_block_speed(&mut state, input.block_speed_factor);
    apply_post_collision_climb_boost(
        &mut state,
        collisions.horizontal,
        input.jumping,
        input.on_climbable,
        input.was_in_powder_snow,
        input.can_walk_powder_snow,
    );

    let gravity = effective_gravity(
        state,
        input.no_gravity,
        input.gravity_attribute,
        input.slow_falling,
    );
    finish_air_travel_with_environment(
        &mut state,
        gravity,
        input.levitation_amplifier,
        input.client_side,
        input.has_chunk_at_support,
        input.player_y,
        input.minimum_y,
        input.discard_friction,
        friction,
        input.air_drag_modifier,
        input.omnidirectional_air_mover,
    );

    Ok(DryAirTickResult {
        velocity: state,
        requested_movement,
        resolved_movement,
        collisions,
        restitution,
        reset_fall_distance: input.on_climbable,
        friction,
        movement_speed,
    })
}


// JNI bridge for RustPhysicsShadow.predictDryAirTick. The Java API performs
// the same layout checks, but lengths are revalidated here before indexing.
use jni::objects::JClass;
use jni::sys::jdoubleArray;
use jni::JNIEnv;

fn read_java_double_array(
    env: &mut JNIEnv<'_>,
    array: jdoubleArray,
) -> Result<Vec<f64>, jni::errors::Error> {
    let len = env.get_array_length(array)? as usize;
    let mut values = vec![0.0f64; len];
    env.get_double_array_region(array, 0, &mut values)?;
    Ok(values)
}

#[inline]
fn jni_flag(value: f64) -> bool {
    value != 0.0
}

#[inline]
fn jni_amplifier(value: f64) -> Option<i32> {
    if value < 0.0 { None } else { Some(value as i32) }
}

#[inline]
fn jni_bool(value: bool) -> f64 {
    if value { 1.0 } else { 0.0 }
}

/// Java: RustPhysicsShadow.simulateDryAirTickNative(state, options, boxes).
#[no_mangle]
pub extern "system" fn Java_de_legoshi_parkourcalc_gpu_RustPhysicsShadow_simulateDryAirTickNative(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    state_array: jdoubleArray,
    options_array: jdoubleArray,
    initial_collision_array: jdoubleArray,
    step_collision_array: jdoubleArray,
) -> jdoubleArray {
    let state_values = match read_java_double_array(&mut env, state_array) {
        Ok(values) => values,
        Err(_) => return std::ptr::null_mut(),
    };
    let option_values = match read_java_double_array(&mut env, options_array) {
        Ok(values) => values,
        Err(_) => return std::ptr::null_mut(),
    };
    let initial_collision_values = match read_java_double_array(&mut env, initial_collision_array) {
        Ok(values) => values,
        Err(_) => return std::ptr::null_mut(),
    };
    let step_collision_values = match read_java_double_array(&mut env, step_collision_array) {
        Ok(values) => values,
        Err(_) => return std::ptr::null_mut(),
    };

    if state_values.len() != 9 {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            "RustPhysicsShadow state must contain 9 doubles",
        );
        return std::ptr::null_mut();
    }
    if option_values.len() != 40 {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            "RustPhysicsShadow options must contain 40 doubles",
        );
        return std::ptr::null_mut();
    }
    if initial_collision_values.len() % 6 != 0 || step_collision_values.len() % 6 != 0 {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            "RustPhysicsShadow collision boxes must be groups of 6 doubles",
        );
        return std::ptr::null_mut();
    }

    let state = MotionState {
        vx: state_values[0],
        vy: state_values[1],
        vz: state_values[2],
    };
    let moving_box = AxisAlignedBox::new(
        [state_values[3], state_values[4], state_values[5]],
        [state_values[6], state_values[7], state_values[8]],
    );
    let o = &option_values;
    let input = DryAirTickInput {
        movement_input: MotionDelta { x: o[0], y: o[1], z: o[2] },
        yaw_degrees: o[3] as f32,
        on_ground: jni_flag(o[4]),
        jump_pressed: jni_flag(o[5]),
        jump_strength: o[6],
        jump_block_factor: o[7] as f32,
        jump_boost_amplifier: jni_amplifier(o[8]),
        sprinting: jni_flag(o[9]),
        movement_speed: o[10] as f32,
        flying_speed: o[11] as f32,
        block_friction: o[12] as f32,
        friction_modifier: o[13] as f32,
        gravity_attribute: o[14],
        no_gravity: jni_flag(o[15]),
        slow_falling: jni_flag(o[16]),
        air_drag_modifier: o[17] as f32,
        omnidirectional_air_mover: jni_flag(o[18]),
        levitation_amplifier: jni_amplifier(o[19]),
        discard_friction: jni_flag(o[20]),
        max_step_height: o[21] as f32,
        on_climbable: jni_flag(o[22]),
        in_scaffolding: jni_flag(o[23]),
        suppressing_ladder_slide: jni_flag(o[24]),
        is_player_class: jni_flag(o[25]),
        jumping: jni_flag(o[26]),
        was_in_powder_snow: jni_flag(o[27]),
        can_walk_powder_snow: jni_flag(o[28]),
        client_side: jni_flag(o[29]),
        has_chunk_at_support: jni_flag(o[30]),
        player_y: o[31],
        minimum_y: o[32],
        block_speed_factor: o[33] as f32,
        suppressing_bounce: jni_flag(o[34]),
        entity_bounciness: o[35],
        suppressing_landing_bounce: jni_flag(o[36]),
        block_suppresses_bounce: jni_flag(o[37]),
        block_bounciness: o[38] as f32,
        living_entity: jni_flag(o[39]),
    };

    let initial_obstacles: Vec<AxisAlignedBox> = initial_collision_values
        .chunks_exact(6)
        .map(|b| AxisAlignedBox::new([b[0], b[1], b[2]], [b[3], b[4], b[5]]))
        .collect();
    let step_obstacles: Vec<AxisAlignedBox> = step_collision_values
        .chunks_exact(6)
        .map(|b| AxisAlignedBox::new([b[0], b[1], b[2]], [b[3], b[4], b[5]]))
        .collect();

    let mut query_index = 0usize;
    let result = match simulate_dry_air_tick(
        state,
        moving_box,
        input,
        |_| {
            let selected = if query_index == 0 {
                &initial_obstacles
            } else {
                &step_obstacles
            };
            query_index += 1;
            Ok::<_, ()>(selected.clone())
        },
        |velocity| velocity,
    ) {
        Ok(result) => result,
        Err(()) => return std::ptr::null_mut(),
    };

    let output_values = [
        result.velocity.vx,
        result.velocity.vy,
        result.velocity.vz,
        result.requested_movement.x,
        result.requested_movement.y,
        result.requested_movement.z,
        result.resolved_movement.x,
        result.resolved_movement.y,
        result.resolved_movement.z,
        jni_bool(result.collisions.collided_x),
        jni_bool(result.collisions.collided_z),
        jni_bool(result.collisions.horizontal),
        jni_bool(result.collisions.vertical),
        jni_bool(result.collisions.below),
        jni_bool(result.reset_fall_distance),
        result.restitution.bounce,
        jni_bool(result.restitution.emitted),
        f64::from(result.friction),
        f64::from(result.movement_speed),
    ];

    let output_array = match env.new_double_array(output_values.len() as i32) {
        Ok(array) => array,
        Err(_) => return std::ptr::null_mut(),
    };
    if env.set_double_array_region(output_array, 0, &output_values).is_err() {
        return std::ptr::null_mut();
    }
    output_array
}


/// Validation failures for a discrete Minecraft-style voxel collision grid.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VoxelShapeError {
    InvalidCoordinates,
    InvalidOccupancy,
    TooLarge,
}

/// A compact, immutable occupancy grid with exact world-space coordinate
/// boundaries. Occupancy is x-major, then y, then z, matching Horizon's index.
#[derive(Clone, Debug, PartialEq)]
pub struct VoxelShapeGrid {
    coordinates: [Vec<f64>; 3],
    sizes: [usize; 3],
    occupied: Vec<bool>,
    cube: bool,
}

impl VoxelShapeGrid {
    /// Build a non-uniform voxel shape. Every axis must have strictly
    /// increasing, non-NaN boundaries; an axis with one boundary is empty.
    pub fn from_grid(
        coordinates: [Vec<f64>; 3],
        occupied: &[bool],
    ) -> Result<Self, VoxelShapeError> {
        Self::build(coordinates, occupied, false)
    }

    /// Build a regular [0,1] grid with Horizon's arithmetic cube lookup.
    pub fn from_cube(
        sizes: [usize; 3],
        occupied: &[bool],
    ) -> Result<Self, VoxelShapeError> {
        if sizes.contains(&0) {
            return Err(VoxelShapeError::InvalidCoordinates);
        }
        let volume = sizes
            .into_iter()
            .try_fold(1usize, usize::checked_mul)
            .ok_or(VoxelShapeError::TooLarge)?;
        if volume > 1_048_576 {
            return Err(VoxelShapeError::TooLarge);
        }
        let coordinates = sizes.map(|size| {
            (0..=size)
                .map(|index| index as f64 / size as f64)
                .collect::<Vec<_>>()
        });
        Self::build(coordinates, occupied, true)
    }

    fn build(
        coordinates: [Vec<f64>; 3],
        occupied: &[bool],
        cube: bool,
    ) -> Result<Self, VoxelShapeError> {
        if coordinates.iter().any(|axis| {
            axis.is_empty()
                || axis.len() > 1_048_577
                || axis.iter().any(|value| value.is_nan())
                || axis.windows(2).any(|pair| pair[0] >= pair[1])
        }) {
            return Err(VoxelShapeError::InvalidCoordinates);
        }

        let sizes = [
            coordinates[0].len() - 1,
            coordinates[1].len() - 1,
            coordinates[2].len() - 1,
        ];
        let volume = sizes
            .into_iter()
            .try_fold(1usize, usize::checked_mul)
            .ok_or(VoxelShapeError::TooLarge)?;
        if volume > 1_048_576 {
            return Err(VoxelShapeError::TooLarge);
        }
        if occupied.len() != volume {
            return Err(VoxelShapeError::InvalidOccupancy);
        }

        Ok(Self {
            coordinates,
            sizes,
            occupied: occupied.to_vec(),
            cube,
        })
    }

    #[inline]
    pub fn sizes(&self) -> [usize; 3] {
        self.sizes
    }

    #[inline]
    pub fn is_empty(&self) -> bool {
        !self.occupied.iter().any(|cell| *cell)
    }

    #[inline]
    pub fn coordinates(&self, axis: usize) -> &[f64] {
        &self.coordinates[axis]
    }

    /// Return a translated copy. The input coordinates are already in world
    /// space; use this when moving a local block-state shape to its block pos.
    pub fn translated(&self, offset: [f64; 3]) -> Self {
        let coordinates = std::array::from_fn(|axis| {
            self.coordinates[axis]
                .iter()
                .map(|value| *value + offset[axis])
                .collect()
        });
        Self {
            coordinates,
            sizes: self.sizes,
            occupied: self.occupied.clone(),
            cube: false,
        }
    }

    #[inline]
    fn index(&self, x: usize, y: usize, z: usize) -> usize {
        (x * self.sizes[1] + y) * self.sizes[2] + z
    }

    #[inline]
    fn is_full(&self, x: i32, y: i32, z: i32) -> bool {
        if x < 0
            || y < 0
            || z < 0
            || x as usize >= self.sizes[0]
            || y as usize >= self.sizes[1]
            || z as usize >= self.sizes[2]
        {
            return false;
        }
        self.occupied[self.index(x as usize, y as usize, z as usize)]
    }

    #[inline]
    fn find_index(&self, axis: usize, value: f64) -> i32 {
        if self.cube {
            let scaled_value = value * self.sizes[axis] as f64;
            let scaled = if scaled_value < -1.0 {
                -1.0
            } else {
                java_min(scaled_value, self.sizes[axis] as f64)
            };
            return scaled.floor() as i32;
        }

        // Upper-bound search, including the final outside cell index.
        let coordinates = &self.coordinates[axis];
        let mut start = 0usize;
        let mut end = coordinates.len();
        while start < end {
            let middle = (start + end) / 2;
            if value < coordinates[middle] {
                end = middle;
            } else {
                start = middle + 1;
            }
        }
        start as i32 - 1
    }

    /// Clip one movement component against this shape using Horizon's 26.3
    /// discrete-grid collision walk (not a decomposition into coarse AABBs).
    pub fn collide(&self, axis: usize, moving: AxisAlignedBox, amount: f64) -> f64 {
        if self.is_empty() {
            return amount;
        }
        if amount.abs() < COLLISION_EPSILON {
            return 0.0;
        }

        let perpendicular_a = (axis + 1) % 3;
        let perpendicular_b = (axis + 2) % 3;
        let p_start = self.find_index(
            perpendicular_a,
            moving.min[perpendicular_a] + COLLISION_EPSILON,
        ).max(0);
        let p_end = (self.find_index(
            perpendicular_a,
            moving.max[perpendicular_a] - COLLISION_EPSILON,
        ) + 1).min(self.sizes[perpendicular_a] as i32);
        let q_start = self.find_index(
            perpendicular_b,
            moving.min[perpendicular_b] + COLLISION_EPSILON,
        ).max(0);
        let q_end = (self.find_index(
            perpendicular_b,
            moving.max[perpendicular_b] - COLLISION_EPSILON,
        ) + 1).min(self.sizes[perpendicular_b] as i32);

        let occupied_layer = |layer: i32| {
            (p_start..p_end).any(|u| {
                (q_start..q_end).any(|v| {
                    let mut cell = [0i32; 3];
                    cell[axis] = layer;
                    cell[perpendicular_a] = u;
                    cell[perpendicular_b] = v;
                    self.is_full(cell[0], cell[1], cell[2])
                })
            })
        };

        if amount > 0.0 {
            let start = self.find_index(
                axis,
                moving.max[axis] - COLLISION_EPSILON,
            ) + 1;
            for layer in start..self.sizes[axis] as i32 {
                if occupied_layer(layer) {
                    let distance = self.coordinates[axis][layer as usize] - moving.max[axis];
                    return if distance >= -COLLISION_EPSILON {
                        java_min(amount, distance)
                    } else {
                        amount
                    };
                }
            }
        } else if amount < 0.0 {
            let start = self.find_index(
                axis,
                moving.min[axis] + COLLISION_EPSILON,
            );
            for layer in (0..start).rev() {
                if occupied_layer(layer) {
                    let distance =
                        self.coordinates[axis][layer as usize + 1] - moving.min[axis];
                    return if distance <= COLLISION_EPSILON {
                        java_max(amount, distance)
                    } else {
                        amount
                    };
                }
            }
        }
        amount
    }
}

/// Resolve against composed discrete voxel shapes without converting them to
/// a union of rectangular AABBs first.
pub fn resolve_voxel_shape_movement(
    movement: MotionDelta,
    moving_box: AxisAlignedBox,
    shapes: &[VoxelShapeGrid],
) -> MotionDelta {
    if shapes.is_empty() {
        return movement;
    }

    let mut resolved = [0.0f64; 3];
    let axes = if movement.x.abs() < movement.z.abs() {
        [1usize, 2usize, 0usize]
    } else {
        [1usize, 0usize, 2usize]
    };
    let requested = [movement.x, movement.y, movement.z];

    for axis in axes {
        let mut amount = requested[axis];
        if amount == 0.0 {
            continue;
        }
        let moved_box = moving_box.translated(resolved);
        for shape in shapes {
            if amount.abs() < COLLISION_EPSILON {
                amount = 0.0;
                break;
            }
            amount = shape.collide(axis, moved_box, amount);
        }
        resolved[axis] = amount;
    }

    MotionDelta {
        x: resolved[0],
        y: resolved[1],
        z: resolved[2],
    }
}

/// Step-up movement over discrete voxel shapes, with a second world-query
/// callback for the expanded step region. Shapes must use world-space coords.
pub fn resolve_voxel_step_movement_with_collect<E>(
    movement: MotionDelta,
    moving_box: AxisAlignedBox,
    max_step: f32,
    on_ground: bool,
    mut collect: impl FnMut(AxisAlignedBox) -> Result<Vec<VoxelShapeGrid>, E>,
) -> Result<MotionDelta, E> {
    let movement_vector = [movement.x, movement.y, movement.z];
    let initial_shapes = if movement.x * movement.x + movement.y * movement.y
        + movement.z * movement.z
        == 0.0
    {
        Vec::new()
    } else {
        collect(moving_box.expand_towards(movement_vector))?
    };
    let resolved = resolve_voxel_shape_movement(movement, moving_box, &initial_shapes);
    let landed = movement.y != resolved.y && movement.y < 0.0;
    if !(max_step > 0.0)
        || !(landed || on_ground)
        || (movement.x == resolved.x && movement.z == resolved.z)
    {
        return Ok(resolved);
    }

    let step_box = if landed {
        moving_box.translated([0.0, resolved.y, 0.0])
    } else {
        moving_box
    };
    let mut step_query = step_box.expand_towards([
        movement.x,
        f64::from(max_step),
        movement.z,
    ]);
    if !landed {
        step_query = step_query.expand_towards([0.0, -(1.0e-5_f32 as f64), 0.0]);
    }
    let step_shapes = collect(step_query)?;
    let current_y = if landed { resolved.y as f32 } else { 0.0f32 };

    let mut heights = Vec::<f32>::new();
    for shape in &step_shapes {
        for coordinate in shape.coordinates(1) {
            let height = (*coordinate - step_box.min[1]) as f32;
            if height < 0.0 || height == current_y {
                continue;
            }
            if height > max_step {
                break;
            }
            let height = if height.is_nan() { f32::NAN } else { height };
            if !heights.iter().any(|existing| existing.to_bits() == height.to_bits()) {
                heights.push(height);
            }
        }
    }
    heights.sort_unstable_by(f32::total_cmp);

    for height in heights {
        let candidate = resolve_voxel_shape_movement(
            MotionDelta {
                x: movement.x,
                y: f64::from(height),
                z: movement.z,
            },
            step_box,
            &step_shapes,
        );
        let candidate_distance = candidate.x * candidate.x + candidate.z * candidate.z;
        let resolved_distance = resolved.x * resolved.x + resolved.z * resolved.z;
        if candidate_distance > resolved_distance {
            let vertical_adjustment = moving_box.min[1] - step_box.min[1];
            return Ok(MotionDelta {
                x: candidate.x,
                y: candidate.y - vertical_adjustment,
                z: candidate.z,
            });
        }
    }
    Ok(resolved)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zero_distance_has_zero_score() {
        assert_eq!(rank(0.0, 0.0, 0.0, 0.0, 0.0, 3.0), 0.0);
    }

    #[test]
    fn forward_velocity_improves_rank() {
        let stopped = rank(4.0, 0.0, 0.0, 0.0, 0.0, 2.0);
        let moving = rank(4.0, 0.0, 0.0, 1.0, 0.0, 2.0);
        assert!(moving < stopped);
    }

    #[test]
    fn all_outputs_are_finite_for_finite_inputs() {
        assert!(rank(1.0, 2.0, 3.0, 0.4, -0.2, 3.0).is_finite());
    }

    #[test]
    fn vanilla_jump_strength_is_narrowed_to_f32() {
        let mut state = MotionState::default();
        jump_from_ground(&mut state, 0.42, 1.0, None, false, 0.0);
        assert_eq!(state.vy, f64::from(0.42f32));
        assert_eq!(state.vx, 0.0);
        assert_eq!(state.vz, 0.0);
    }

    #[test]
    fn jump_boost_scales_with_amplifier_plus_one() {
        assert_eq!(jump_boost_power(None), 0.0);
        assert!((jump_boost_power(Some(0)) - 0.1).abs() < 1.0e-7);
        assert!((jump_boost_power(Some(1)) - 0.2).abs() < 1.0e-7);
    }

    #[test]
    fn sprint_jump_adds_look_direction_impulse() {
        let mut state = MotionState { vx: 0.13, vy: -0.08, vz: -0.05 };
        jump_from_ground(&mut state, 0.42, 1.0, None, true, 90.0);
        assert!((state.vx - (0.13 - 0.2)).abs() < 1.0e-7);
        assert!((state.vz + 0.05).abs() < 1.0e-7);
        assert_eq!(state.vy, f64::from(0.42f32));
    }

    #[test]
    fn jump_never_reduces_an_existing_upward_velocity() {
        let mut state = MotionState { vx: 0.0, vy: 0.7, vz: 0.0 };
        jump_from_ground(&mut state, 0.42, 1.0, None, false, 0.0);
        assert_eq!(state.vy, 0.7);
    }

    #[test]
    fn non_finite_delta_is_discarded_atomically() {
        let mut state = MotionState { vx: 1.0, vy: 2.0, vz: 3.0 };
        add_delta_movement(
            &mut state,
            MotionDelta { x: 4.0, y: f64::NAN, z: 6.0 },
        );
        assert_eq!(state, MotionState { vx: 1.0, vy: 2.0, vz: 3.0 });
    }

    #[test]
    fn gravity_respects_no_gravity_and_slow_falling() {
        let falling = MotionState { vx: 0.0, vy: -0.2, vz: 0.0 };
        assert_eq!(gravity(true, 0.08), 0.0);
        assert_eq!(gravity(false, 0.08), 0.08);
        assert_eq!(effective_gravity(falling, false, 0.08, true), 0.01);
        assert_eq!(effective_gravity(falling, false, 0.005, true), 0.005);
        assert_eq!(effective_gravity(falling, false, 0.08, false), 0.08);
    }

    #[test]
    fn slow_falling_only_applies_while_not_rising() {
        let rising = MotionState { vx: 0.0, vy: 0.1, vz: 0.0 };
        assert_eq!(effective_gravity(rising, false, 0.08, true), 0.08);
    }

    #[test]
    fn apply_gravity_changes_only_vertical_velocity() {
        let mut state = MotionState { vx: 0.2, vy: 0.0, vz: -0.3 };
        apply_gravity(&mut state, 0.08);
        assert_eq!(state, MotionState { vx: 0.2, vy: -0.08, vz: -0.3 });
    }

    #[test]
    fn non_finite_gravity_propagates_through_direct_velocity_write() {
        let mut state = MotionState { vx: 0.0, vy: 1.0, vz: 0.0 };
        apply_gravity(&mut state, f64::NAN);
        assert!(state.vy.is_nan());

        let mut infinite = MotionState { vx: 0.0, vy: 1.0, vz: 0.0 };
        apply_gravity(&mut infinite, f64::INFINITY);
        assert_eq!(infinite.vy, f64::NEG_INFINITY);
    }

    #[test]
    fn vanilla_26_3_trig_uses_truncating_indices() {
        const SCALE: f64 = 10430.378350470453;
        let angle = 0.00005f64;
        let sine_index = (angle * SCALE) as i64 & 65535;
        let cosine_index = (angle * SCALE + 16384.0) as i64 & 65535;
        assert_eq!(vanilla_sin(angle), sine_table()[sine_index as usize]);
        assert_eq!(vanilla_cos(angle), sine_table()[cosine_index as usize]);

        // This small positive angle scales below 1.0: 26.3 truncates to index
        // zero, unlike the +0.5 nearest-entry rule in the later 26.4 port.
        assert_eq!(sine_index, 0);
        assert_eq!(vanilla_sin(angle), 0.0);
    }

    #[test]
    fn vanilla_26_3_negative_trig_uses_java_signed_cast_before_masking() {
        const SCALE: f64 = 10430.378350470453;
        let angle = -0.00005f64;
        let index = (angle * SCALE) as i64 & 65535;
        assert_eq!(vanilla_sin(angle), sine_table()[index as usize]);
    }

    #[test]
    fn vanilla_air_drag_uses_entity_directionality() {
        assert_eq!(air_drag(false, 1.0), 0.98);
        assert_eq!(air_drag(true, 1.0), 0.91);
        assert_eq!(air_drag(false, 0.0), 1.0);
        assert_eq!(air_drag(true, 0.0), 1.0);
    }

    #[test]
    fn input_vector_uses_vanilla_yaw_orientation() {
        let forward = input_vector(MotionDelta { x: 0.0, y: 0.0, z: 1.0 }, 1.0, 0.0);
        assert!(forward.x.abs() < 1.0e-6);
        assert!((forward.z - 1.0).abs() < 1.0e-6);

        let turned = input_vector(MotionDelta { x: 0.0, y: 0.0, z: 1.0 }, 1.0, 90.0);
        assert!((turned.x + 1.0).abs() < 1.0e-6);
        assert!(turned.z.abs() < 1.0e-6);
    }

    #[test]
    fn negative_yaw_uses_the_mirrored_sine_table_entry() {
        let positive = input_vector(
            MotionDelta { x: 0.0, y: 0.0, z: 1.0 },
            1.0,
            90.0,
        );
        let negative = input_vector(
            MotionDelta { x: 0.0, y: 0.0, z: 1.0 },
            1.0,
            -90.0,
        );
        assert!((positive.x + negative.x).abs() < 1.0e-6);
        assert!((positive.z - negative.z).abs() < 1.0e-6);
    }

    #[test]
    fn input_vector_normalizes_only_when_length_exceeds_one() {
        let diagonal = input_vector(
            MotionDelta { x: 1.0, y: 0.0, z: 1.0 },
            1.0,
            0.0,
        );
        assert!((diagonal.x - std::f64::consts::FRAC_1_SQRT_2).abs() < 1.0e-6);
        assert!((diagonal.z - std::f64::consts::FRAC_1_SQRT_2).abs() < 1.0e-6);

        let sub_unit = input_vector(
            MotionDelta { x: 0.25, y: 0.0, z: 0.25 },
            1.0,
            0.0,
        );
        assert_eq!(sub_unit.x, 0.25);
        assert_eq!(sub_unit.z, 0.25);
    }

    #[test]
    fn tiny_input_is_positive_zero() {
        let result = input_vector(
            MotionDelta { x: 1.0e-5, y: 0.0, z: 0.0 },
            1.0,
            45.0,
        );
        assert_eq!(result, MotionDelta::default());
        assert_eq!(result.x.to_bits(), 0.0f64.to_bits());
    }
    #[test]
    fn move_relative_propagates_non_finite_input_like_horizon() {
        let mut state = MotionState { vx: 0.0, vy: 0.0, vz: 0.0 };
        move_relative(
            &mut state,
            MotionDelta { x: f64::NAN, y: 0.0, z: 0.0 },
            0.1,
            0.0,
        );
        assert!(state.vx.is_nan());
    }


    #[test]
    fn relative_movement_adds_to_existing_velocity() {
        let mut state = MotionState { vx: 0.2, vy: -0.1, vz: 0.3 };
        move_relative(
            &mut state,
            MotionDelta { x: 0.0, y: 0.0, z: 1.0 },
            0.1,
            0.0,
        );
        assert!((state.vx - 0.2).abs() < 1.0e-8);
        assert!((state.vy + 0.1).abs() < 1.0e-8);
        assert!((state.vz - 0.4).abs() < 1.0e-8);
    }

    #[test]
    fn ground_speed_uses_f64_friction_threshold_and_flying_speed_in_air() {
        assert_eq!(friction_influenced_speed(false, 0.1, 0.02, 0.6), 0.02);

        // 0.6f32 widens to a value slightly greater than the f64 literal 0.6;
        // Horizon's 26.3 implementation therefore takes the friction-cubed path.
        let threshold = 0.6f32;
        assert!(f64::from(threshold) > 0.6);
        let expected_threshold =
            0.1f32 * (0.21600002f32 / (threshold * threshold * threshold));
        assert_eq!(friction_influenced_speed(true, 0.1, 0.02, threshold), expected_threshold);

        let speed = friction_influenced_speed(true, 0.1, 0.02, 0.8);
        let expected = 0.1f32 * (0.21600002f32 / (0.8 * 0.8 * 0.8));
        assert_eq!(speed, expected);

        let below = f32::from_bits(threshold.to_bits() - 1);
        assert_eq!(friction_influenced_speed(true, 0.1, 0.02, below), 0.1);
    }

    #[test]
    fn climbable_caps_horizontal_speed_and_fall_speed() {
        let mut state = MotionState { vx: 0.8, vy: -0.8, vz: -0.7 };
        handle_on_climbable(&mut state, true, false, false, true);
        assert_eq!(state.vx, f64::from(0.15f32));
        assert_eq!(state.vz, -f64::from(0.15f32));
        assert_eq!(state.vy, -f64::from(0.15f32));
    }

    #[test]
    fn ladder_slide_suppression_is_player_specific_and_not_scaffolding() {
        let mut player = MotionState { vx: 0.0, vy: -0.1, vz: 0.0 };
        handle_on_climbable(&mut player, true, false, true, true);
        assert_eq!(player.vy, 0.0);

        let mut mob = MotionState { vx: 0.0, vy: -0.1, vz: 0.0 };
        handle_on_climbable(&mut mob, true, false, true, false);
        assert_eq!(mob.vy, -0.1);

        let mut scaffold = MotionState { vx: 0.0, vy: -0.1, vz: 0.0 };
        handle_on_climbable(&mut scaffold, true, true, true, true);
        assert_eq!(scaffold.vy, -0.1);
    }

    #[test]
    fn post_collision_climb_boost_requires_horizontal_collision_or_jump() {
        let mut state = MotionState { vx: 0.0, vy: -0.4, vz: 0.0 };
        apply_post_collision_climb_boost(&mut state, true, false, true, false, false);
        assert_eq!(state.vy, 0.2);

        state.vy = -0.4;
        apply_post_collision_climb_boost(&mut state, false, true, false, true, true);
        assert_eq!(state.vy, 0.2);

        state.vy = -0.4;
        apply_post_collision_climb_boost(&mut state, false, false, true, false, false);
        assert_eq!(state.vy, -0.4);
    }

    #[test]
    fn powder_snow_boost_requires_the_ability_to_walk_on_it() {
        let mut state = MotionState { vx: 0.0, vy: -0.4, vz: 0.0 };
        apply_post_collision_climb_boost(&mut state, true, false, false, true, false);
        assert_eq!(state.vy, -0.4);

        apply_post_collision_climb_boost(&mut state, true, false, false, true, true);
        assert_eq!(state.vy, 0.2);
    }

    #[test]
    fn unloaded_client_chunk_uses_vanilla_fallback_vertical_velocity() {
        let mut above_minimum = MotionState { vx: 0.1, vy: 0.7, vz: -0.1 };
        finish_air_travel_with_environment(
            &mut above_minimum, 0.08, None, true, false,
            64.0, -64.0, true, 1.0, 1.0, false,
        );
        assert_eq!(above_minimum.vy, -0.1);

        let mut at_minimum = MotionState { vx: 0.1, vy: 0.7, vz: -0.1 };
        finish_air_travel_with_environment(
            &mut at_minimum, 0.08, None, true, false,
            -64.0, -64.0, true, 1.0, 1.0, false,
        );
        assert_eq!(at_minimum.vy, 0.0);
    }

    #[test]
    fn loaded_client_chunk_still_applies_gravity() {
        let mut state = MotionState { vx: 0.0, vy: 0.0, vz: 0.0 };
        finish_air_travel_with_environment(
            &mut state, 0.08, None, true, true,
            64.0, -64.0, true, 1.0, 1.0, false,
        );
        assert_eq!(state.vy, -0.08);
    }

    #[test]
    fn air_travel_drag_matches_horizon_horizontal_and_vertical_factors() {
        let drag = air_travel_drag(0.6, 1.0, false);
        assert!((drag.horizontal - (0.6 * 0.91)).abs() < 1.0e-6);
        assert_eq!(drag.vertical, 0.98);

        let omni = air_travel_drag(0.6, 1.0, true);
        assert_eq!(omni.vertical, 0.91);
    }

    #[test]
    fn levitation_replaces_gravity_and_friction_can_be_discarded() {
        let mut state = MotionState { vx: 0.1, vy: 0.0, vz: -0.1 };
        finish_air_travel(&mut state, 0.08, Some(0), true, 1.0, 1.0, false);
        assert!((state.vy - 0.01).abs() < 1.0e-12);
        assert_eq!(state.vx, 0.1);
        assert_eq!(state.vz, -0.1);
    }

    #[test]
    fn travel_without_levitation_applies_gravity_then_drag() {
        let mut state = MotionState { vx: 0.1, vy: 0.0, vz: -0.1 };
        finish_air_travel(&mut state, 0.08, None, false, 1.0, 1.0, false);
        assert!((state.vy - (-0.08 * 0.98)).abs() < 1.0e-8);
        assert!((state.vx - 0.1).abs() < 1.0e-8);
        assert!((state.vz + 0.1).abs() < 1.0e-8);
    }

    #[test]
    fn swimming_steering_uses_look_and_fluid_gate() {
        let mut looking_down = MotionState { vx: 0.0, vy: 0.0, vz: 0.0 };
        apply_swimming_vertical_steering(&mut looking_down, -0.5, false, false);
        assert!((looking_down.vy - (-0.5 * 0.085)).abs() < 1.0e-12);

        let mut looking_up_without_fluid = MotionState { vx: 0.0, vy: 0.0, vz: 0.0 };
        apply_swimming_vertical_steering(&mut looking_up_without_fluid, 0.5, false, false);
        assert_eq!(looking_up_without_fluid.vy, 0.0);

        let mut looking_up_with_fluid = MotionState { vx: 0.0, vy: 0.0, vz: 0.0 };
        apply_swimming_vertical_steering(&mut looking_up_with_fluid, 0.5, false, true);
        assert!((looking_up_with_fluid.vy - 0.5 * 0.06).abs() < 1.0e-12);
    }
    #[test]
    fn swimming_steering_uses_direct_velocity_write_for_non_finite_input() {
        let mut state = MotionState { vx: 0.0, vy: 0.0, vz: 0.0 };
        apply_swimming_vertical_steering(&mut state, f64::INFINITY, true, false);
        assert!(state.vy.is_infinite());
    }


    #[test]
    fn jumping_enables_swimming_steering_even_when_looking_up() {
        let mut state = MotionState::default();
        apply_swimming_vertical_steering(&mut state, 0.5, true, false);
        assert!((state.vy - 0.03).abs() < 1.0e-12);
    }

    #[test]
    fn swimming_steering_does_not_overwrite_existing_velocity() {
        let mut state = MotionState { vx: 0.1, vy: -0.2, vz: 0.3 };
        apply_swimming_vertical_steering(&mut state, -0.5, false, false);
        assert!((state.vy - (-0.2 + (-0.5 + 0.2) * 0.085)).abs() < 1.0e-12);
        assert_eq!(state.vx, 0.1);
        assert_eq!(state.vz, 0.3);
    }

    #[test]
    fn player_flying_speed_obeys_ability_passenger_and_sprint_rules() {
        assert_eq!(player_flying_speed(true, false, false, 0.05), 0.05);
        assert_eq!(player_flying_speed(true, false, true, 0.05), 0.1);
        assert_eq!(player_flying_speed(true, true, false, 0.05), 0.02);
        assert_eq!(player_flying_speed(false, false, true, 0.05), 0.025999999f32);
    }

    #[test]
    fn flight_damps_pre_travel_vertical_velocity_only_with_ability() {
        let mut flying = MotionState { vx: 0.0, vy: 0.8, vz: 0.0 };
        apply_player_flight_vertical_damping(&mut flying, true, -0.2);
        assert_eq!(flying.vy, -0.12);

        let mut not_flying = MotionState { vx: 0.0, vy: 0.8, vz: 0.0 };
        apply_player_flight_vertical_damping(&mut not_flying, false, -0.2);
        assert_eq!(not_flying.vy, 0.8);
    }

    #[test]
    fn player_is_affected_by_fluids_unless_flying() {
        assert!(player_affected_by_fluids(false));
        assert!(!player_affected_by_fluids(true));
    }

    #[test]
    fn swim_vertical_adds_the_vanilla_constant() {
        let mut state = MotionState::default();
        swim_vertical(&mut state, true);
        assert_eq!(state.vy, 0.04f32 as f64);
        swim_vertical(&mut state, false);
        assert_eq!(state.vy, 0.0);
    }

    #[test]
    fn aabb_collision_stops_at_full_block_face() {
        let player = AxisAlignedBox::new([-0.6, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let wall = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 1.0, 1.0]);
        let result = resolve_aabb_movement(
            MotionDelta { x: 1.0, y: 0.0, z: 0.0 },
            player,
            &[wall],
        );
        assert!((result.x - 0.2).abs() < 1.0e-12);
        assert_eq!(result.y, 0.0);
        assert_eq!(result.z, 0.0);
    }

    #[test]
    fn aabb_collision_slides_along_wall_without_losing_parallel_motion() {
        let player = AxisAlignedBox::new([-0.6, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let wall = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 1.0, 1.0]);
        let result = resolve_aabb_movement(
            MotionDelta { x: 1.0, y: 0.0, z: 0.1 },
            player,
            &[wall],
        );
        assert!((result.x - 0.2).abs() < 1.0e-12);
        assert!((result.z - 0.1).abs() < 1.0e-12);
    }

    #[test]
    fn aabb_collision_supports_partial_height_slab() {
        let player = AxisAlignedBox::new([0.1, 0.6, 0.1], [0.9, 2.4, 0.9]);
        let slab = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 0.5, 1.0]);
        let result = resolve_aabb_movement(
            MotionDelta { x: 0.0, y: -1.0, z: 0.0 },
            player,
            &[slab],
        );
        assert!((result.y + 0.1).abs() < 1.0e-12);
    }

    #[test]
    fn aabb_collision_uses_y_first_then_larger_horizontal_component() {
        let player = AxisAlignedBox::new([-1.0, 0.0, -0.5], [0.0, 1.0, 0.5]);
        let obstacles = [
            AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 1.0, 1.0]),
        ];
        let result = resolve_aabb_movement(
            MotionDelta { x: 1.0, y: 0.0, z: 0.25 },
            player,
            &obstacles,
        );
        assert_eq!(result.x, 0.0);
        assert_eq!(result.z, 0.25);
    }

    #[test]
    fn aabb_collision_keeps_requested_movement_when_boxes_do_not_overlap() {
        let player = AxisAlignedBox::new([0.0, 0.0, 0.0], [0.6, 1.8, 0.6]);
        let far_wall = AxisAlignedBox::new([4.0, 0.0, 0.0], [5.0, 1.0, 1.0]);
        let requested = MotionDelta { x: 0.2, y: 0.0, z: 0.1 };
        assert_eq!(resolve_aabb_movement(requested, player, &[far_wall]), requested);
    }

    #[test]
    fn aabb_collision_no_obstacles_is_bit_preserving() {
        let requested = MotionDelta { x: -0.0, y: 0.0, z: -0.0 };
        let player = AxisAlignedBox::new([0.0; 3], [1.0; 3]);
        let result = resolve_aabb_movement(requested, player, &[]);
        assert_eq!(result.x.to_bits(), requested.x.to_bits());
        assert_eq!(result.y.to_bits(), requested.y.to_bits());
        assert_eq!(result.z.to_bits(), requested.z.to_bits());
    }

    #[test]
    fn step_up_can_clear_a_half_block_slab() {
        let player = AxisAlignedBox::new([-0.8, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let slab = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 0.5, 1.0]);
        let movement = MotionDelta { x: 1.0, y: 0.0, z: 0.0 };

        let without_step = resolve_aabb_movement(movement, player, &[slab]);
        assert!((without_step.x - 0.2).abs() < 1.0e-12);

        let with_step =
            resolve_aabb_movement_with_step(movement, player, &[slab], 0.6, true);
        assert!((with_step.x - 1.0).abs() < 1.0e-12);
        assert!((with_step.y - 0.5).abs() < 1.0e-12);
        assert_eq!(with_step.z, 0.0);
    }

    #[test]
    fn step_up_is_not_attempted_when_airborne_without_landing() {
        let player = AxisAlignedBox::new([-0.8, 2.0, 0.2], [-0.2, 3.8, 0.8]);
        let slab = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 0.5, 1.0]);
        let movement = MotionDelta { x: 1.0, y: 0.0, z: 0.0 };
        let result =
            resolve_aabb_movement_with_step(movement, player, &[slab], 0.6, false);
        assert_eq!(result.x, 1.0);
        assert_eq!(result.y, 0.0);
    }

    #[test]
    fn nan_step_height_disables_step_up() {
        let player = AxisAlignedBox::new([-0.8, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let slab = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 0.5, 1.0]);
        let movement = MotionDelta { x: 1.0, y: 0.0, z: 0.0 };
        let result = resolve_aabb_movement_with_step(
            movement,
            player,
            &[slab],
            f32::NAN,
            true,
        );
        assert!((result.x - 0.2).abs() < 1.0e-12);
        assert_eq!(result.y, 0.0);
    }


    #[test]
    fn step_up_respects_maximum_step_height() {
        let player = AxisAlignedBox::new([-0.8, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let high_block = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 0.75, 1.0]);
        let movement = MotionDelta { x: 1.0, y: 0.0, z: 0.0 };
        let result =
            resolve_aabb_movement_with_step(movement, player, &[high_block], 0.6, true);
        assert!((result.x - 0.2).abs() < 1.0e-12);
        assert_eq!(result.y, 0.0);
    }

    #[test]
    fn step_up_recollects_collisions_for_the_expanded_step_query() {
        let player = AxisAlignedBox::new([-0.8, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let slab = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 0.5, 1.0]);
        let overhead = AxisAlignedBox::new([0.0, 0.5, 0.0], [1.0, 2.0, 1.0]);
        let movement = MotionDelta { x: 1.0, y: 0.0, z: 0.0 };
        let mut queries = Vec::new();

        let result = resolve_aabb_movement_with_step_and_collect(
            movement,
            player,
            0.6,
            true,
            |bounds| {
                queries.push(bounds);
                if bounds.max[1] > 2.0 {
                    Ok::<_, ()>(vec![slab, overhead])
                } else {
                    Ok::<_, ()>(vec![slab])
                }
            },
        )
        .unwrap();

        assert_eq!(queries.len(), 2);
        assert!(queries[0].max[1] < 2.0);
        assert!(queries[1].max[1] > 2.0);
        assert!((result.x - 0.2).abs() < 1.0e-12);
        assert_eq!(result.y, 0.0);
    }

    #[test]
    fn step_collision_provider_is_not_called_when_no_step_is_eligible() {
        let player = AxisAlignedBox::new([0.0, 2.0, 0.0], [0.6, 3.8, 0.6]);
        let floor = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 0.5, 1.0]);
        let mut calls = 0usize;
        let _ = resolve_aabb_movement_with_step_and_collect(
            MotionDelta { x: 0.2, y: 0.0, z: 0.0 },
            player,
            0.6,
            false,
            |_| {
                calls += 1;
                Ok::<_, ()>(vec![floor])
            },
        )
        .unwrap();
        assert_eq!(calls, 1);
    }


    #[test]
    fn movement_collision_flags_use_native_axis_specific_comparisons() {
        let flags = movement_collision_flags(
            MotionDelta { x: 1.0, y: -0.5, z: 0.0 },
            MotionDelta { x: 0.9, y: 0.0, z: 0.000002 },
        );
        assert_eq!(flags.horizontal, true);
        assert_eq!(flags.vertical, true);
        assert_eq!(flags.below, true);
    }

    #[test]
    fn horizontal_collision_threshold_is_one_e_minus_five() {
        let under = movement_collision_flags(
            MotionDelta { x: 0.0, y: 0.0, z: 0.0 },
            MotionDelta { x: 0.000009, y: 0.0, z: 0.0 },
        );
        assert!(!under.horizontal);

        let at = movement_collision_flags(
            MotionDelta { x: 0.0, y: 0.0, z: 0.0 },
            MotionDelta { x: f64::from(1.0e-5f32), y: 0.0, z: 0.0 },
        );
        assert!(at.horizontal);
    }

    #[test]
    fn vertical_collision_uses_direct_inequality() {
        let flags = movement_collision_flags(
            MotionDelta { x: 0.0, y: 1.0, z: 0.0 },
            MotionDelta { x: 0.0, y: 1.0 - 1.0e-12, z: 0.0 },
        );
        assert!(flags.vertical);
        assert!(!flags.below);
    }

    #[test]
    fn collision_flag_comparison_marks_nan_as_different() {
        let flags = movement_collision_flags(
            MotionDelta { x: f64::NAN, y: 0.0, z: 0.0 },
            MotionDelta { x: f64::NAN, y: 0.0, z: 0.0 },
        );
        assert!(flags.horizontal);
    }

    #[test]
    fn block_speed_factor_scales_only_horizontal_velocity() {
        let mut state = MotionState { vx: 0.4, vy: -0.3, vz: 0.8 };
        scale_by_block_speed(&mut state, 0.5);
        assert_eq!(state, MotionState { vx: 0.2, vy: -0.3, vz: 0.4 });
    }

    #[test]
    fn water_travel_values_blend_speed_and_slowdown_by_efficiency() {
        let values = water_travel_values(false, 0.8, 0.5, true, 0.1, false);
        assert_eq!(values.acceleration, 0.06);
        assert!((values.horizontal_drag - f64::from(0.67300004f32)).abs() < 1.0e-7);
        assert_eq!(values.vertical_drag, f64::from(0.8f32));
        assert!(values.falling_adjustment);
        assert_eq!(values.extra_gravity_factor, 0.0);
        assert_eq!(values.climb_impulse, Some(0.2));

        let airborne = water_travel_values(false, 0.8, 0.5, false, 0.1, false);
        assert_eq!(airborne.acceleration, 0.04);
        let dolphin = water_travel_values(false, 0.8, 0.5, true, 0.1, true);
        assert_eq!(dolphin.horizontal_drag, f64::from(0.96f32));
    }

    #[test]
    fn water_sprinting_starts_with_nine_tenths_drag() {
        let values = water_travel_values(true, 0.7, 0.0, true, 0.1, false);
        assert_eq!(values.acceleration, 0.02);
        assert_eq!(values.horizontal_drag, f64::from(0.9f32));
    }

    #[test]
    fn lava_travel_values_distinguish_shallow_and_deep_lava() {
        let shallow = lava_travel_values(false);
        assert_eq!(shallow.acceleration, 0.02);
        assert_eq!(shallow.horizontal_drag, 0.5);
        assert_eq!(shallow.vertical_drag, f64::from(0.8f32));
        assert!(shallow.falling_adjustment);
        assert_eq!(shallow.extra_gravity_factor, 0.25);
        assert_eq!(shallow.climb_impulse, None);

        let deep = lava_travel_values(true);
        assert_eq!(deep.vertical_drag, 0.5);
        assert!(!deep.falling_adjustment);
    }

    #[test]
    fn fluid_falling_adjustment_matches_the_gravity_sixteenth_rule() {
        let mut state = MotionState { vx: 0.0, vy: 0.01, vz: 0.0 };
        fluid_falling_adjusted_movement(&mut state, 0.16, true, false);
        assert_eq!(state.vy, -0.003);

        let mut ordinary = MotionState { vx: 0.0, vy: 0.0, vz: 0.0 };
        fluid_falling_adjusted_movement(&mut ordinary, 0.08, false, false);
        assert_eq!(ordinary.vy, -0.005);

        let mut sprinting = MotionState { vx: 0.0, vy: 0.01, vz: 0.0 };
        fluid_falling_adjusted_movement(&mut sprinting, 0.16, true, true);
        assert_eq!(sprinting.vy, 0.01);
    }

    #[test]
    fn water_drag_applies_climb_impulse_before_vertical_drag() {
        let values = water_travel_values(false, 0.8, 0.0, true, 0.1, false);
        let mut state = MotionState { vx: 0.2, vy: -0.5, vz: -0.4 };
        dragged_fluid_velocity(&mut state, values, true, true);
        assert_eq!(state.vy, 0.2 * f64::from(0.8f32));
        assert_eq!(state.vx, 0.2 * f64::from(0.8f32));
        assert_eq!(state.vz, -0.4 * f64::from(0.8f32));
    }

    #[test]
    fn fluid_drag_does_not_apply_climb_impulse_without_both_conditions() {
        let values = water_travel_values(false, 0.8, 0.0, true, 0.1, false);
        let mut state = MotionState { vx: 0.0, vy: -0.5, vz: 0.0 };
        dragged_fluid_velocity(&mut state, values, false, true);
        assert_eq!(state.vy, -0.4);
    }

    #[test]
    fn lava_extra_gravity_is_applied_after_normal_fluid_motion() {
        let mut state = MotionState { vx: 0.2, vy: 0.0, vz: -0.2 };
        add_fluid_extra_gravity(&mut state, 0.08, 0.25);
        assert_eq!(state.vy, -0.02);
        assert_eq!(state.vx, 0.2);
        assert_eq!(state.vz, -0.2);
    }

    #[test]
    fn jump_out_of_fluid_requires_a_horizontal_collision_and_free_probe() {
        let mut state = MotionState { vx: 0.1, vy: -0.2, vz: 0.3 };
        let mut seen = None;
        let jumped = jump_out_of_fluid(&mut state, true, 64.0, 63.5, |probe| {
            seen = Some(probe);
            true
        });
        assert!(jumped);
        assert_eq!(state.vy, f64::from(0.3f32));
        let expected_probe_y = -0.2 + f64::from(0.6f32) - 64.0 + 63.5;
        assert_eq!(seen, Some(MotionDelta { x: 0.1, y: expected_probe_y, z: 0.3 }));

        let mut blocked = MotionState { vx: 0.1, vy: -0.2, vz: 0.3 };
        assert!(!jump_out_of_fluid(&mut blocked, true, 64.0, 63.5, |_| false));
        assert_eq!(blocked.vy, -0.2);
    }

    #[test]
    fn ridden_vehicle_floats_only_above_the_fluid_threshold() {
        let mut state = MotionState::default();
        float_in_liquid_while_ridden(&mut state, true, true, 0.9, 0.8);
        assert_eq!(state.vy, f64::from(0.04f32));

        float_in_liquid_while_ridden(&mut state, true, true, 0.8, 0.8);
        assert_eq!(state.vy, f64::from(0.04f32));

        float_in_liquid_while_ridden(&mut state, false, true, 1.0, 0.8);
        float_in_liquid_while_ridden(&mut state, true, false, 1.0, 0.8);
        assert_eq!(state.vy, f64::from(0.04f32));
    }




    fn dry_air_tick_input() -> DryAirTickInput {
        DryAirTickInput {
            movement_input: MotionDelta { x: 0.0, y: 0.0, z: 1.0 },
            yaw_degrees: 0.0,
            on_ground: false,
            jump_pressed: false,
            jump_strength: 0.42,
            jump_block_factor: 1.0,
            jump_boost_amplifier: None,
            sprinting: false,
            movement_speed: 0.1,
            flying_speed: 0.02,
            block_friction: 0.6,
            friction_modifier: 1.0,
            gravity_attribute: 0.08,
            no_gravity: false,
            slow_falling: false,
            air_drag_modifier: 1.0,
            omnidirectional_air_mover: false,
            levitation_amplifier: None,
            discard_friction: false,
            max_step_height: 0.6,
            on_climbable: false,
            in_scaffolding: false,
            suppressing_ladder_slide: false,
            is_player_class: true,
            jumping: false,
            was_in_powder_snow: false,
            can_walk_powder_snow: false,
            client_side: false,
            has_chunk_at_support: true,
            player_y: 64.0,
            minimum_y: -64.0,
            block_speed_factor: 1.0,
            suppressing_bounce: false,
            entity_bounciness: 0.0,
            suppressing_landing_bounce: false,
            block_suppresses_bounce: false,
            block_bounciness: 0.0,
            living_entity: true,
        }
    }

    fn player_box() -> AxisAlignedBox {
        AxisAlignedBox::new([-0.3, 0.0, -0.3], [0.3, 1.8, 0.3])
    }

    #[test]
    fn dry_air_tick_predicts_free_flight_with_gravity_and_drag() {
        let input = dry_air_tick_input();
        let result = simulate_dry_air_tick(
            MotionState::default(),
            player_box(),
            input,
            |_| Ok::<_, ()>(Vec::new()),
            |velocity| velocity,
        )
        .unwrap();

        assert!((result.requested_movement.z - 0.02).abs() < 1.0e-12);
        assert_eq!(result.resolved_movement, result.requested_movement);
        assert!(!result.collisions.horizontal);
        assert!(!result.collisions.vertical);
        assert!((result.velocity.vz - 0.02 * 0.91).abs() < 1.0e-10);
        assert!((result.velocity.vy - (-0.08 * f64::from(0.98f32))).abs() < 1.0e-10);
        assert_eq!(result.movement_speed, 0.02);
        assert_eq!(result.friction, 1.0);
    }

    #[test]
    fn dry_air_tick_applies_ground_jump_boost_and_sprint_impulse_before_move() {
        let mut input = dry_air_tick_input();
        input.on_ground = true;
        input.jump_pressed = true;
        input.jump_strength = 0.42;
        input.jump_boost_amplifier = Some(0);
        input.sprinting = true;
        input.yaw_degrees = 90.0;
        input.movement_input = MotionDelta::default();
        input.movement_speed = 0.1;
        input.block_friction = 0.6;
        input.gravity_attribute = 0.0;
        input.discard_friction = true;

        let result = simulate_dry_air_tick(
            MotionState::default(),
            player_box(),
            input,
            |_| Ok::<_, ()>(Vec::new()),
            |velocity| velocity,
        )
        .unwrap();

        // Jump power is 0.42 + Jump Boost I (0.1); sprint adds -0.2 on X
        // for a 90 degree yaw. Gravity and drag are disabled in this fixture.
        assert_eq!(result.requested_movement.y, f64::from(0.52f32));
        assert!((result.requested_movement.x + 0.2).abs() < 1.0e-7);
        assert_eq!(result.resolved_movement, result.requested_movement);
        assert_eq!(result.velocity.vy, f64::from(0.52f32));
    }

    #[test]
    fn dry_air_tick_applies_ground_friction_before_move_and_after_it() {
        let mut input = dry_air_tick_input();
        input.on_ground = true;
        input.movement_input = MotionDelta { x: 0.0, y: 0.0, z: 1.0 };
        input.movement_speed = 0.1;
        input.block_friction = 0.6;

        let result = simulate_dry_air_tick(
            MotionState::default(),
            player_box(),
            input,
            |_| Ok::<_, ()>(Vec::new()),
            |velocity| velocity,
        )
        .unwrap();

        let expected_speed =
            0.1f32 * (0.21600002f32 / (0.6f32 * 0.6f32 * 0.6f32));
        assert_eq!(result.movement_speed, expected_speed);
        assert_eq!(result.friction, 0.6);
        assert!((result.resolved_movement.z - f64::from(expected_speed)).abs() < 1.0e-12);
        assert!((result.velocity.vz - f64::from(expected_speed) * f64::from(0.6f32 * 0.91f32)).abs() < 1.0e-9);
    }

    #[test]
    fn dry_air_tick_recollects_collision_for_step_and_returns_step_height() {
        let mut input = dry_air_tick_input();
        input.on_ground = true;
        input.movement_input = MotionDelta { x: 1.0, y: 0.0, z: 0.0 };
        input.movement_speed = 1.0;
        input.block_friction = 0.6;
        let moving = AxisAlignedBox::new([-0.8, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let slab = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 0.5, 1.0]);
        let mut queries = 0;

        let result = simulate_dry_air_tick(
            MotionState::default(),
            moving,
            input,
            |_| {
                queries += 1;
                Ok::<_, ()>(vec![slab])
            },
            |velocity| velocity,
        )
        .unwrap();

        assert_eq!(queries, 2);
        assert!((result.resolved_movement.x - 1.0).abs() < 1.0e-12);
        assert!((result.resolved_movement.y - 0.5).abs() < 1.0e-12);
        assert!(!result.collisions.horizontal);
    }

    #[test]
    fn dry_air_tick_uses_omnidirectional_air_drag_for_vertical_restitution() {
        let mut input = dry_air_tick_input();
        input.omnidirectional_air_mover = true;
        input.entity_bounciness = 0.8;
        input.block_bounciness = 0.0;
        let moving = AxisAlignedBox::new([-0.3, 0.0, -0.3], [0.3, 1.8, 0.3]);
        let floor = AxisAlignedBox::new([-1.0, -1.0, -1.0], [1.0, 0.0, 1.0]);

        let result = simulate_dry_air_tick(
            MotionState { vx: 0.0, vy: -1.0, vz: 0.0 },
            moving,
            input,
            |_| Ok::<_, ()>(vec![floor]),
            |velocity| velocity,
        )
        .unwrap();

        assert!(result.collisions.vertical);
        assert!(result.collisions.below);
        assert!(result.restitution.emitted);
        // Vertical bounce is resolved first, then gravity, then omni .91 drag.
        let expected = ((-1.0 * 0.0 + 1.0) * 0.8 - 0.08) * f64::from(0.91f32);
        assert!((result.velocity.vy - expected).abs() < 1.0e-9);
    }

    #[test]
    fn dry_air_tick_reports_climb_fall_distance_reset() {
        let mut input = dry_air_tick_input();
        input.on_climbable = true;
        input.suppressing_ladder_slide = true;
        let result = simulate_dry_air_tick(
            MotionState { vx: 0.0, vy: -0.4, vz: 0.0 },
            player_box(),
            input,
            |_| Ok::<_, ()>(Vec::new()),
            |velocity| velocity,
        )
        .unwrap();

        assert!(result.reset_fall_distance);
        assert_eq!(result.requested_movement.vy, 0.0);
    }

    #[test]
    fn dry_air_tick_applies_horizontal_wall_restitution_before_air_drag() {
        let mut input = dry_air_tick_input();
        input.movement_input = MotionDelta { x: 1.0, y: 0.0, z: 0.0 };
        input.flying_speed = 1.0;
        input.entity_bounciness = 0.8;
        let moving = AxisAlignedBox::new([-0.6, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let wall = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 3.0, 1.0]);

        let result = simulate_dry_air_tick(
            MotionState::default(),
            moving,
            input,
            |_| Ok::<_, ()>(vec![wall]),
            |velocity| velocity,
        )
        .unwrap();

        assert!(result.collisions.collided_x);
        assert!(result.collisions.horizontal);
        assert!((result.resolved_movement.x - 0.2).abs() < 1.0e-12);
        let after_bounce = -0.8f64;
        assert!((result.velocity.vx - after_bounce * f64::from(0.91f32)).abs() < 1.0e-9);
        assert!(result.restitution.emitted);
    }

    fn restitution_input() -> MovementRestitutionInput {
        MovementRestitutionInput {
            suppressing_bounce: false,
            entity_bounciness: 0.8,
            collided_x: false,
            collided_z: false,
            vertical_collision: false,
            collision_below: false,
            suppressing_landing_bounce: false,
            block_suppresses_bounce: false,
            block_bounciness: 0.6,
            living_entity: true,
            resolved_y: -0.5,
            effective_gravity: 0.08,
            air_drag: 0.91,
        }
    }

    #[test]
    fn horizontal_restitution_reverses_only_collided_axes() {
        let mut state = MotionState { vx: 0.4, vy: -0.2, vz: -0.6 };
        let mut called = false;
        let mut input = restitution_input();
        input.collided_x = true;

        let result = restitute_movement(&mut state, input, |velocity| {
            called = true;
            velocity
        });

        assert!((state.vx - (-0.4f64 * 0.8f64)).abs() < 1.0e-15);
        assert_eq!(state.vy, -0.2);
        assert_eq!(state.vz, -0.6);
        assert!(result.emitted);
        assert_eq!(result.bounce, 0.8f64);
        assert!(called);
    }

    #[test]
    fn vertical_landing_restitution_uses_resolved_fraction_gravity_and_drag() {
        let mut state = MotionState { vx: 0.0, vy: -1.0, vz: 0.0 };
        let mut input = restitution_input();
        input.vertical_collision = true;
        input.collision_below = true;
        input.resolved_y = -0.5;

        let result = restitute_movement(&mut state, input, |velocity| velocity);
        let fraction = 0.5f64;
        let gravity = fraction * 0.08;
        let drag = 1.0 + fraction * (f64::from(0.91f32) - 1.0);
        let expected = (gravity - (-1.0)) * drag * 0.8;
        assert!((state.vy - expected).abs() < 1.0e-12);
        assert!(result.emitted);
        assert_eq!(result.bounce, 0.8);
    }

    #[test]
    fn block_bounciness_can_raise_entity_bounciness() {
        let mut state = MotionState { vx: 0.0, vy: -1.0, vz: 0.0 };
        let mut input = restitution_input();
        input.vertical_collision = true;
        input.collision_below = true;
        input.resolved_y = -0.5;
        input.block_bounciness = 1.2;

        let result = restitute_movement(&mut state, input, |velocity| velocity);
        assert_eq!(result.bounce, f64::from(1.2f32));
        assert!(state.vy > 1.0);
    }

    #[test]
    fn non_living_entities_scale_block_restitution_by_point_eight() {
        let mut state = MotionState { vx: 0.0, vy: -1.0, vz: 0.0 };
        let mut input = restitution_input();
        input.vertical_collision = true;
        input.collision_below = true;
        input.resolved_y = -0.5;
        input.living_entity = false;
        input.block_bounciness = 1.0;

        let result = restitute_movement(&mut state, input, |velocity| velocity);
        assert_eq!(result.bounce, f64::from(0.8f32));
    }

    #[test]
    fn landing_bounce_is_disabled_by_gravity_or_suppression() {
        for (gravity, landing_suppression, block_suppression) in [
            (0.08, true, false),
            (0.08, false, true),
            (2.0, false, false),
        ] {
            let mut state = MotionState { vx: 0.0, vy: -1.0, vz: 0.0 };
            let mut input = restitution_input();
            input.vertical_collision = true;
            input.collision_below = true;
            input.resolved_y = -0.5;
            input.effective_gravity = gravity;
            input.suppressing_landing_bounce = landing_suppression;
            input.block_suppresses_bounce = block_suppression;

            let result = restitute_movement(&mut state, input, |velocity| velocity);
            assert_eq!(result.bounce, 0.0);
            assert!(!result.emitted);
            assert_eq!(state.vy, 0.0);
        }
    }

    #[test]
    fn vertical_collision_without_landing_uses_entity_bounciness() {
        let mut state = MotionState { vx: 0.0, vy: -1.0, vz: 0.0 };
        let mut input = restitution_input();
        input.vertical_collision = true;
        input.collision_below = false;
        input.resolved_y = -0.5;

        let result = restitute_movement(&mut state, input, |velocity| velocity);
        assert_eq!(result.bounce, 0.8);
        assert!(result.emitted);
        assert!(state.vy > 0.0);
    }

    #[test]
    fn horizontal_collision_emits_only_when_bounce_is_positive() {
        let mut state = MotionState { vx: 0.4, vy: 0.0, vz: 0.0 };
        let mut input = restitution_input();
        input.collided_x = true;
        input.suppressing_bounce = true;
        let mut calls = 0;

        let result = restitute_movement(&mut state, input, |velocity| {
            calls += 1;
            velocity
        });
        assert!(!result.emitted);
        assert_eq!(calls, 0);
        assert_eq!(state.vx, -0.0);
    }

    #[test]
    fn bounce_callback_can_adjust_velocity_and_runs_once() {
        let mut state = MotionState { vx: 0.4, vy: -0.2, vz: 0.0 };
        let mut input = restitution_input();
        input.collided_x = true;
        let mut calls = 0;

        let result = restitute_movement(&mut state, input, |mut velocity| {
            calls += 1;
            velocity.vx *= 0.5;
            velocity.vy = 0.123;
            velocity
        });

        assert!(result.emitted);
        assert_eq!(calls, 1);
        assert!((state.vx - (-0.4f64 * 0.8f64 * 0.5)).abs() < 1.0e-15);
        assert_eq!(state.vy, 0.123);
    }

    fn half_slab_shape() -> VoxelShapeGrid {
        VoxelShapeGrid::from_grid(
            [vec![0.0, 1.0], vec![0.0, 0.5], vec![0.0, 1.0]],
            &[true],
        ).unwrap()
    }

    #[test]
    fn voxel_shape_grid_validates_coordinates_and_occupancy() {
        assert_eq!(
            VoxelShapeGrid::from_grid(
                [vec![0.0, 1.0], vec![0.0, 1.0], vec![0.0, 1.0]],
                &[],
            ).unwrap_err(),
            VoxelShapeError::InvalidOccupancy
        );
        assert_eq!(
            VoxelShapeGrid::from_grid(
                [vec![0.0, f64::NAN], vec![0.0, 1.0], vec![0.0, 1.0]],
                &[true],
            ).unwrap_err(),
            VoxelShapeError::InvalidCoordinates
        );
        assert_eq!(
            VoxelShapeGrid::from_cube([0, 1, 1], &[]).unwrap_err(),
            VoxelShapeError::InvalidCoordinates
        );
    }

    #[test]
    fn voxel_shape_grid_supports_empty_and_translated_shapes() {
        let empty = VoxelShapeGrid::from_grid(
            [vec![0.0], vec![0.0], vec![0.0]],
            &[],
        ).unwrap();
        assert!(empty.is_empty());
        assert_eq!(empty.sizes(), [0, 0, 0]);

        let slab = half_slab_shape().translated([10.0, 64.0, -3.0]);
        assert_eq!(slab.coordinates(0), &[10.0, 11.0]);
        assert_eq!(slab.coordinates(1), &[64.0, 64.5]);
        assert_eq!(slab.coordinates(2), &[-3.0, -2.0]);
        assert!(!slab.is_empty());
    }

    #[test]
    fn discrete_voxel_shape_clips_movement_to_partial_slab() {
        let slab = half_slab_shape();
        let moving = AxisAlignedBox::new([-0.6, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let result = resolve_voxel_shape_movement(
            MotionDelta { x: 1.0, y: 0.0, z: 0.1 },
            moving,
            &[slab],
        );
        assert!((result.x - 0.2).abs() < 1.0e-12);
        assert_eq!(result.y, 0.0);
        assert!((result.z - 0.1).abs() < 1.0e-12);
    }

    #[test]
    fn discrete_voxel_shape_preserves_gaps_between_occupied_cells() {
        // Only the upper half of the unit block is occupied. An entity below
        // it must move under the empty lower half without a false collision.
        let upper_half = VoxelShapeGrid::from_grid(
            [vec![0.0, 1.0], vec![0.0, 0.5, 1.0], vec![0.0, 1.0]],
            &[false, true],
        ).unwrap();
        let moving = AxisAlignedBox::new([-0.6, 0.0, 0.1], [-0.2, 0.4, 0.9]);
        let result = resolve_voxel_shape_movement(
            MotionDelta { x: 1.0, y: 0.0, z: 0.0 },
            moving,
            &[upper_half],
        );
        assert_eq!(result.x, 1.0);
    }

    #[test]
    fn single_cell_voxel_shape_matches_aabb_clipping_in_both_directions() {
        let cube = VoxelShapeGrid::from_grid(
            [vec![0.0, 1.0], vec![0.0, 1.0], vec![0.0, 1.0]],
            &[true],
        ).unwrap();
        let aabb = AxisAlignedBox::new([0.0, 0.0, 0.0], [1.0, 1.0, 1.0]);

        let left_box = AxisAlignedBox::new([-0.5, 0.1, 0.1], [-0.1, 0.9, 0.9]);
        let positive = cube.collide(0, left_box, 1.0);
        let positive_aabb = clip_aabb_axis(0, left_box, aabb, 1.0);
        assert_eq!(positive, positive_aabb);
        assert_eq!(positive, 0.1);

        let right_box = AxisAlignedBox::new([1.1, 0.1, 0.1], [1.5, 0.9, 0.9]);
        let negative = cube.collide(0, right_box, -1.0);
        let negative_aabb = clip_aabb_axis(0, right_box, aabb, -1.0);
        assert_eq!(negative, negative_aabb);
        assert_eq!(negative, -0.1);
    }

    #[test]
    fn voxel_cube_uses_horizon_arithmetic_cell_indexing() {
        let cube = VoxelShapeGrid::from_cube([2, 2, 2], &[true; 8]).unwrap();
        assert_eq!(cube.find_index(0, -1.0), -1);
        assert_eq!(cube.find_index(0, -0.5), -1);
        assert_eq!(cube.find_index(0, 0.0), 0);
        assert_eq!(cube.find_index(0, 0.5), 1);
        assert_eq!(cube.find_index(0, 1.0), 2);
    }

    #[test]
    fn voxel_shape_step_up_uses_internal_grid_height_for_stair_tread() {
        // Lower half is solid across X; upper half is solid only on the far
        // half, creating a two-level composed stair shape.
        let stair = VoxelShapeGrid::from_grid(
            [
                vec![0.0, 0.5, 1.0],
                vec![0.0, 0.5, 1.0],
                vec![0.0, 1.0],
            ],
            &[true, false, true, true],
        ).unwrap();
        let moving = AxisAlignedBox::new([-0.8, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let result = resolve_voxel_shape_movement(
            MotionDelta { x: 1.0, y: 0.0, z: 0.0 },
            moving,
            &[stair.clone()],
        );
        assert!((result.x - 0.2).abs() < 1.0e-12);

        let stepped = resolve_voxel_step_movement_with_collect(
            MotionDelta { x: 1.0, y: 0.0, z: 0.0 },
            moving,
            0.6,
            true,
            |_| Ok::<_, ()>(vec![stair.clone()]),
        ).unwrap();
        assert!((stepped.x - 0.7).abs() < 1.0e-12);
        assert_eq!(stepped.y, 0.5);
    }

    #[test]
    fn voxel_step_second_query_can_discover_overhead_shape() {
        let slab = half_slab_shape();
        let ceiling = VoxelShapeGrid::from_grid(
            [vec![0.0, 1.0], vec![2.0, 2.5], vec![0.0, 1.0]],
            &[true],
        ).unwrap();
        let moving = AxisAlignedBox::new([-0.8, 0.0, 0.2], [-0.2, 1.8, 0.8]);
        let mut queries = 0usize;

        let result = resolve_voxel_step_movement_with_collect(
            MotionDelta { x: 1.0, y: 0.0, z: 0.0 },
            moving,
            0.6,
            true,
            |_| {
                queries += 1;
                if queries == 1 {
                    Ok::<_, ()>(vec![slab.clone()])
                } else {
                    Ok::<_, ()>(vec![slab.clone(), ceiling.clone()])
                }
            },
        ).unwrap();

        assert_eq!(queries, 2);
        assert!((result.x - 0.2).abs() < 1.0e-12);
        assert_eq!(result.y, 0.0);
    }


    #[test]
    fn default_flying_speed_matches_living_entity() {
        assert_eq!(default_flying_speed(false, 0.1), 0.02);
        assert_eq!(default_flying_speed(true, 0.1), 0.01);
    }
}
