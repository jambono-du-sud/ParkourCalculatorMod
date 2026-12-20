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
        let angle = f64::from(yaw_degrees * (std::f32::consts::PI / 180.0));
        add_delta_movement(
            state,
            MotionDelta {
                x: -angle.sin() * 0.2,
                y: 0.0,
                z: angle.cos() * 0.2,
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

/// Entity.applyGravity, using the same finite-delta rule as addDeltaMovement.
#[inline]
pub fn apply_gravity(state: &mut MotionState, gravity: f64) {
    if gravity != 0.0 {
        add_delta_movement(
            state,
            MotionDelta {
                x: 0.0,
                y: -gravity,
                z: 0.0,
            },
        );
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
    fn non_finite_gravity_delta_is_ignored() {
        let mut state = MotionState { vx: 0.0, vy: 1.0, vz: 0.0 };
        apply_gravity(&mut state, f64::NAN);
        assert_eq!(state.vy, 1.0);
    }

    #[test]
    fn vanilla_air_drag_uses_entity_directionality() {
        assert_eq!(air_drag(false, 1.0), 0.98);
        assert_eq!(air_drag(true, 1.0), 0.91);
        assert_eq!(air_drag(false, 0.0), 1.0);
        assert_eq!(air_drag(true, 0.0), 1.0);
    }

    #[test]
    fn default_flying_speed_matches_living_entity() {
        assert_eq!(default_flying_speed(false, 0.1), 0.02);
        assert_eq!(default_flying_speed(true, 0.1), 0.01);
    }
}
