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
