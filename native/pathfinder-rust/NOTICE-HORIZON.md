# Horizon attribution

The Rust movement primitives in `src/lib.rs` are a limited port/adaptation of
Minecraft 26.3 movement behavior implemented by the Horizon project.

- Project: https://github.com/horizon-rust/horizon
- Relevant source: `crates/horizon-world/src/living_motion.rs`
- Relevant source: `crates/horizon-world/src/living_air.rs`
- Relevant source: `crates/horizon-world/src/player_travel.rs`
- Relevant source: `crates/horizon-core/src/geometry/trig.rs`
- Upstream license: GNU Lesser General Public License, version 3 or later
- Upstream copyright: Horizon contributors

The port currently covers isolated jump, jump-boost, sprint impulse, gravity,
Slow Falling gravity, input rotation, friction-influenced speed, climbable
velocity constraints, post-movement air drag, and selected player swimming
and flight calculations. It does not include Horizon's complete world,
collision, fluid simulation, player travel, or entity tick engine. Collision
resolution and final route verification remain outside this module.

This project preserves the upstream license notice and provides the
LGPL-3.0-or-later text in `COPYING.LESSER`. Consult that file and the upstream
repository when redistributing modified or linked binaries.
