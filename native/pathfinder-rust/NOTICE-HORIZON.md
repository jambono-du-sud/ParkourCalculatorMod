# Horizon attribution

The Rust movement and collision primitives in `src/lib.rs` are limited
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

The port currently covers isolated jump, jump-boost, sprint impulse, gravity,
Slow Falling gravity, input rotation, friction-influenced speed, climbable
velocity constraints, post-movement air drag, selected player swimming/flight
calculations, selected water/lava travel parameters and velocity updates,
fluid falling correction and exit impulses, ridden-vehicle buoyancy, the
unloaded-client-chunk vertical fallback, post-collision climb/powder-snow
impulse, Entity.move collision flags and block-speed scaling, horizontal and
vertical bounce restitution with block-specific multipliers, axis-ordered
collision resolution against rectangular AABBs, and a bounded
step-up attempt that recollects AABBs for its expanded query.

It does not include Horizon's complete voxel-shape collision engine, vanilla
world/block/entity collision collectors, contextual block shapes, fluid
simulation, full player travel orchestration, or complete entity tick engine. Final route
verification remains with the Java simulator. The Rust movement primitives
are not yet wired into JNI path simulation.

This project preserves the upstream license notice and provides the
LGPL-3.0-or-later text in `COPYING.LESSER`. Consult that file and the pinned
upstream source when redistributing modified or linked binaries.
