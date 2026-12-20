# Horizon attribution

The Rust movement and collision code in `src/lib.rs` contains limited
ports/adaptations of Minecraft 26.3 behavior implemented by the Horizon project.

Pinned upstream reference:
- Repository: https://github.com/horizon-rust/horizon
- Minecraft version: 26.3
- Upstream commit: `7ec3f5b46c2cd06bff377e8080bffef3e7edff19`
- Preserved source tag: `nightly-source/2026-12-13-7ec3f5b`

Relevant upstream files at that pinned commit:
- `crates/horizon-world/src/living_motion.rs`
- `crates/horizon-world/src/living_air.rs`
- `crates/horizon-world/src/living_fluid.rs`
- `crates/horizon-world/src/player_travel.rs`
- `crates/horizon-world/src/entity_move.rs`
- `crates/horizon-world/src/movement_restitution.rs`
- `crates/horizon-core/src/geometry/trig.rs`
- `crates/horizon-core/src/geometry/movement.rs`
- `crates/horizon-core/src/geometry/shape.rs`

Upstream license: GNU Lesser General Public License, version 3 or later.
Upstream copyright: Horizon contributors.

The current port includes a first integrated dry-air tick predictor with jump
takeoff, relative input rotation, friction-influenced movement speed, climbable
velocity constraints, swept AABB collision, bounded step-up with a second
collision query, horizontal/vertical restitution, block-speed scaling,
post-collision climb/powder-snow impulse, gravity/levitation and air drag.
Additional isolated helpers cover Slow Falling, selected player swimming and
flight behavior, selected water/lava travel calculations, fluid falling
correction and exit impulses, and ridden-vehicle buoyancy.

The predictor requires the caller to supply world-dependent values and
rectangular collision boxes; it does not query Minecraft's world itself. It is
exposed through the optional JNI `RustPhysicsShadow` diagnostic API, but is
not wired into live SimulatorEntity ticks or Pathfinder search. The full VoxelShape geometry/semantics,
vanilla block and entity collision collectors, contextual block shapes,
complete fluid simulation, complete player travel orchestration, world
callbacks and full entity tick are not included. Final route verification
remains with the Java simulator.

This project preserves the upstream license notice and provides the
LGPL-3.0-or-later text in `COPYING.LESSER`. Consult that file and the pinned
upstream source when redistributing modified or linked binaries.
