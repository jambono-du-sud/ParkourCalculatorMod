//! Rust candidate-ranking kernel for Pathfinder.
//!
//! The Minecraft simulator remains authoritative for collision and movement.
//! This library ranks states already simulated by SimulatorEntity; it never
//! creates or certifies a route. Keeping this boundary explicit prevents a
//! floating-point predictor from silently changing game physics.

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


/// Minecraft 26.3 living-motion primitives, ported from Horizon's
/// `crates/horizon-world/src/living_motion.rs` (LGPL-3.0-or-later).
/// Keep the Java SimulatorEntity authoritative until differential fixtures
/// establish exact parity for a complete movement tick.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct MotionState {
    pub vx: f64,
    pub vy: f64,
    pub vz: f64,
}

#[derive(Clone, Copy, Debug)]
pub struct MotionInput {
    pub gravity: f64,
    pub jump_strength: f32,
    pub jump_boost_amplifier: Option<i32>,
    pub sprinting: bool,
    pub yaw_degrees: f32,
    pub no_gravity: bool,
    pub slow_falling: bool,
    pub air_drag: f32,
    pub grounded: bool,
    pub jump_pressed: bool,
}

#[inline]
pub fn jump_power(strength: f32, block_factor: f32, boost: Option<i32>) -> f32 {
    let boost_power = boost.map_or(0.0, |amplifier| 0.1f32 * (amplifier as f32 + 1.0));
    strength * block_factor + boost_power
}

/// Applies one dry-air living-motion step. Collision resolution is deliberately
/// outside this kernel and must be supplied by the Java world adapter.
pub fn living_motion_step(mut state: MotionState, input: MotionInput) -> MotionState {
    if input.grounded && input.jump_pressed {
        let power = jump_power(input.jump_strength, 1.0, input.jump_boost_amplifier);
        if power > 1.0e-5 {
            state.vy = if power.is_nan() || state.vy.is_nan() {
                f64::NAN
            } else {
                f64::from(power).max(state.vy)
            };
            if input.sprinting {
                let angle = f64::from(input.yaw_degrees.to_radians());
                state.vx += f64::from(-angle.sin() as f32) * 0.2;
                state.vz += f64::from(angle.cos() as f32) * 0.2;
            }
        }
    }

    if !input.no_gravity && input.gravity != 0.0 {
        state.vy -= input.gravity;
    }
    let drag = f64::from(input.air_drag);
    state.vx *= drag;
    state.vz *= drag;
    state
}

#[cfg(test)]
mod tests {
    use super::rank;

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
}
