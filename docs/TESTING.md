# Testing

## Automated build

Use `./gradlew build` with Java 25. The tests cover exact fractional tick rates, phase resets, the 200-frame cap, ten-second expiration, eviction by memory budget and oversized frame rejection. The build also compiles Mixin injection points, generates the refmap and produces the installable SRG JAR.

## Verified in 0.1.0-alpha

A disposable flat world on Cleanroom 0.7.17-alpha ran all three modes. The server clock and a dropped item stayed frozen while the Stop activator kept ticking. At 25%, the world advanced exactly 10 ticks over 40 server ticks with the immune player's clock still running. Rewind rolled back a placed block, both sides of a chest-to-player diamond transfer, the creation and removal of dropped item entities, and a scheduled block update. The client registered the watch texture, accepted G and hold-J, and resumed when J was released.

## Gameplay verification matrix

| Area | Check |
| --- | --- |
| Stop | Trigger with G and with the watch. Verify that mobs, item age, furnace progress, daylight and scheduled redstone stop. Walk, break and place blocks, open a chest and fire a projectile. Release and check queued updates apply once. |
| Slow | Verify 25%, 50% and 75% against the normal world clock. Toggle player immunity and check sprinting, jumping, camera and menus. Test beyond one render frame and across multiple worlds. |
| Rewind | Move an item between a chest and a player. Release a projectile, place and break blocks, then hold J. Compare inventory totals, entity presence, block state and pending ticks to the earlier timeline. Rewind across death and spawning of non-player entities. |
| Boundaries | Move towards an unloaded chunk, cross dimensions, use an unsupported GUI or hit the capture budget. Verify that rewind stops rather than crossing incomplete history. Verify restored blocks cannot trap the player. |
| Multiplayer | Try toggling from an unprivileged account, disconnect the activator during Stop and check operation on host and client. |
| Mod packs | Test loaded factories, pipe networks, mobs and performance-mod combinations against the roadmap. Record exact versions before reporting support. |

Capture normalized server state when possible. Check recovery on a disposable world first and record only scenarios actually completed. The performance targets are below 1–2 ms of typical added server-tick time, below 3% FPS impact, and zero history writes to disk. Confirm with profiling on a representative modpack before claiming these targets.
