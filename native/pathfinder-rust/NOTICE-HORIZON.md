# Horizon attribution

The Rust movement and collision primitives in `src/lib.rs` are limited
ports/adaptations of Minecraft 26.3 behavior implemented by the Horizon project.

- Project: https://github.com/horizon-rust/horizon
- Relevant source: `crates/horizon-world/src/living_motion.rs`
- Relevant source: `crates/horizon-world/src/living_air.rs`
- Relevant source: `crates/horizon-world/src/player_travel.rs`
- Relevant source: `crates/horizon-core/src/geometry/trig.rs`
- Relevant source: `crates/horizon-core/src/geometry/movement.rs`
- Relevant source: `crates/horizon-core/src/geometry/shape.rs`
- Upstream license: GNU Lesser General Public License, version 3 or later
- Upstream copyright: Horizon contributors

The port currently covers isolated jump, jump-boost, sprint impulse, gravity,
Slow Falling gravity, input rotation, friction-influenced speed, climbable
velocity constraints, post-movement air drag, selected player swimming/flight
calculations, and axis-ordered collision resolution against rectangular AABBs.
It does not include Horizon's complete voxel-shape collision engine, step-up
resolution, world collision collection, fluid simulation, player travel, or
entity tick engine. Final route verification remains with the Java simulator.

This project preserves the upstream license notice and provides the
LGPL-3.0-or-later text in `COPYING.LESSER`. Consult that file and the upstream
repository when redistributing modified or linked binaries.
