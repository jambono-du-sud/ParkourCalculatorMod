# Horizon attribution

The Rust movement primitives in `src/lib.rs` are a limited port/adaptation of
Minecraft 26.3 movement behavior implemented by the Horizon project.

- Project: https://github.com/horizon-rust/horizon
- Relevant source: `crates/horizon-world/src/living_motion.rs`
- Relevant upstream architecture: `crates/horizon-client/src/motion.rs`
- Upstream license: GNU Lesser General Public License, version 3 or later
- Upstream copyright: Horizon contributors

The port is intentionally scoped to dry-air jump, jump-boost, sprint impulse,
gravity and horizontal air-drag primitives. It is not a copy of the complete
Horizon motion engine. See the upstream repository for its complete source and
license. This project must preserve this notice and provide the applicable
LGPL-3.0-or-later license text when distributing derivative portions.
