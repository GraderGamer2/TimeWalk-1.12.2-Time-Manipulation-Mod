# Testing

## Automated build

Use `./gradlew build` with Java 25. The tests cover exact fractional tick rates, phase resets, the 200-frame cap, ten-second expiration, eviction by memory budget, oversized frame rejection and retaining the contiguous sequence validated for playback. The build also compiles Mixin injection points, generates the refmap and produces the installable SRG JAR.

## Testing 0.5.0-alpha

The unit suite also covers mutable save trees, the nesting limit, unchanged and partially shared tick lists, replacement ticks at the same position and 150 randomized comparisons against an identity-based reference. Run `./gradlew benchmarkQueue` for a separate timing test. See the [benchmark report](BENCHMARKS.md) for gameplay checks, the newer pack and reproduction steps.

## Earlier reference Cleanroom pack

This pack uses Minecraft 1.12.2, Cleanroom 0.7.17-alpha, Java 25, and a six-chunk vanilla view distance. The recent Rewind reports used a 512 MiB history budget. Use the exact mod versions below when reproducing a report and record the subset that actually ran in each test.

| Mod | Version |
| --- | --- |
| Alfheim | 1.6 |
| Celeritas | 2.6.0-dev |
| Celeritas Dynamic Lights | 1.2.11 |
| Celeritas Extra | 0.11.3-beta |
| Distant Horizons | 3.4.0 |
| Enchantment Descriptions | 1.1.20 |
| Fixeroo | 2.3.7 |
| Fugue | 0.25.5 |
| Gnetum | 1.4.3 |
| Had Enough Items | 4.38.1 |
| JEI Area Fixer | 2.4.0 |
| LemonSkin | 4.0.0 |
| LoliASM (Chibi) | 5.34 |
| OnlyZoom | 1.2.3 |
| Red Core | 0.7.1 |
| Scalar Legacy | 1.0.1 |
| Sound Physics | 1.3.2-beta |
| Stellar Core | 1.6.11 |
| The One Probe CE | 1.12-1.4.1 |
| Universal Tweaks | 1.21.0 |
| VintageFix | 0.7.2 |

## Verified in 0.4.6-alpha

Cleanroom 0.7.17-alpha played the watch test with fifteen reference mods, including Distant Horizons 3.4.0 and Alfheim 1.6, at a six-chunk view distance and a 512 MiB history budget. A real right-click halted world and entity ticks while the client kept ticking. Distant Horizons ran generation work during preparation and playback. Remote block edits and scheduled updates survived.

Playback restored mined blocks, tool durability, player movement and mobs on both sides of their death animation. It also removed newly placed fire, restored extinguished fire and its original scheduled tick, restored the age of an existing fire, and reversed fire spreading onto planks. The client held and then reversed its flame animation. Player and mob burn timers and burning flags returned to the recorded state.

All fifteen rapid-flight attempts restored the latest test block while chunks streamed in. Fourteen also moved the world clock backward. In the shortest attempt, the available frames covered the edit within its current world tick. The travel checks also restored a chest transfer and native scheduled updates, replayed across a forced unload using the newer frames, preserved stable riding links, and restored a block and the clock in the Nether. All eleven unit tests passed.

## Verified in 0.4.5-alpha

An actual watch click on Cleanroom 0.7.17-alpha with fifteen mods from the reference pack and a 512 MiB budget replayed a survival mining sequence. In 0.4.4-alpha, a deferrable Distant Horizons task changed the pending queue and playback stopped after eight reversed ticks. A normal relative movement packet also moved a tracked drop away from its rewind pose. In 0.4.5-alpha the test rewound 62 ticks, restored all three mined blocks and the pickaxe's durability, kept the watch selected, and preserved the recorded drop position. It deferred the conflicting task through playback and ran essential work during playback. A generated block, chest contents, and pending update in an already populated chunk survived the rewind.

The camera interpolated position and view in the updated run. Rewind revived a pig that had already been removed and a pig that was still in its death animation. The client cleared the death rotation when the living state returned. The second pig produced drops when killed again after playback.

All fifteen flight trials reversed the world clock with Distant Horizons loaded. The same JAR also ran with fourteen companion mods and Distant Horizons removed. Both configurations passed the Stop, Slow, Speed Up, chest transfer, scheduled update and forced unload checks. All ten unit tests passed.

## Verified in 0.4.4-alpha

An actual watch click in Cleanroom 0.7.17-alpha with fifteen companion mods, including Distant Horizons 3.4.0 and Alfheim 1.6, tested six block edits and a chest transfer around queued unloads. In 0.4.3-alpha, playback stopped after 14 reversed ticks and left the edits in place. In 0.4.4-alpha, playback reversed 115 ticks, restored five block edits and the transfer, and released all six chunks. The oldest edit fell outside the available history. A chunk queued for unload during playback remained available while it was needed. A normal loaded-chunk lookup preserved the delayed unload request.

A forced unload bypassed retention and left the edit in that chunk intact. Rewind still restored a newer edit in another chunk. All fifteen flight trials moved the world clock backward. The regression also verified scheduled ticks, stable mounted mobs, Stop, 0.5× Slow and 1.5× Speed Up. All ten unit tests passed.

## Verified in 0.4.3-alpha

With Cleanroom 0.7.17-alpha and fifteen companion mods including Distant Horizons 3.4.0 and Alfheim 1.6, Rewind played recorded world ticks backward on all fifteen flight attempts. Two attempts ended early at a genuine unload. A separate forced unload and reload stopped playback before changing a saved block. The same build restored a chest transfer and pending ticks, preserved the riding link on a spider jockey, and passed the Stop, Slow and Speed Up rate checks. All nine unit tests passed.

Real mouse input selected and started Rewind. In the 0.4.2-alpha trace, a chunk finished generation without unloading, and the watch stopped before undoing a block edit in that chunk. In 0.4.3-alpha, the same scenario restored the block and the client displayed Rewind as active. Disabling Rewind immunity also moved the player backward. A separate test changed a chest during playback. Rewind stopped at that frame and preserved the chest, the transferred items, and the block edit together.

## Verified in 0.4.2-alpha

The installable JAR ran in a default-terrain Cleanroom 0.7.17-alpha world with fifteen companion mods, including Distant Horizons 3.4.0, Alfheim 1.6, Fugue 0.25.5 and VintageFix 0.7.2. Four chunks arrived in the same tick as a chest transfer and new block updates. Rewind restored the block and chest, removed the new update in loaded terrain and restored the original timing of a rescheduled update. An update waiting for unloaded terrain stayed queued. The recorder left an unload request intact, and the frame that required the reloaded chunk stopped before changing the saved block.

Rewind restored the health of a spider and its skeleton rider while preserving the pair. A dismount ended the old recording window, and history became available again on the new timeline. Stop, 0.5× Slow and 1.5× Speed Up ran at their expected rates. All nine unit tests passed.

During continuous flight with terrain streaming, all fifteen watch presses started Rewind and twelve moved the world clock backward within the six-tick observation window. Short attempts reported unloaded chunks. The 0.4.3-alpha tests later found that initial population could also trigger that message. The loading or unloading history-reset message from 0.4.1-alpha did not recur.

## Verified in 0.4.1-alpha

Both packaged versions ran the same regression in a default-terrain Cleanroom 0.7.17-alpha world with VintageFix 0.7.2 and Fugue 0.25.5. Each burst of 20,000 neighbor notifications canceled Stop and Slow in 0.4.0-alpha. In 0.4.1-alpha, the world and a dropped item advanced 0 ticks in Stop, 10 at 0.5×, and 30 at 1.5× over 20 server ticks. All activations used the watch's server control path.

TimeWalk 0.4.0-alpha refused Rewind after four new chunks loaded. The updated build removed a placed block and returned three diamonds from the player inventory to the chest across the same chunk loads. A separate case unloaded and reloaded a chunk with a recorded block edit. Rewind stopped at the unavailable frame and preserved the edit. All nine unit tests passed.

## Verified in 0.4.0-alpha

The installable JAR ran on Cleanroom 0.7.17-alpha with VintageFix 0.7.2 and Fugue 0.25.5. The client displayed Magic Pocket Watch, yellow ready, green active, and the chime subtitle. A six-second Time Stop counted down, stayed visible after switching hotbar slots, and expired automatically. Rewind restored the grass area after a gold block was placed while both additional mods were loaded. All nine unit tests passed.

## Verified in 0.3.0-alpha

A Cleanroom 0.7.17-alpha test world accepted the three watch gestures through actual mouse and modifier presses. A held right-click and held modifier clicks each sent one action. The watch selected and applied a new setting during Stop, Slow, and Speed Up while the HUD showed the active setting alongside pending changes. Rewind activated at 1× and a second activation resumed normal time. The unit tests cover the mode cycle and every step and wrap of both multiplier lists.

## Verified in 0.2.0-alpha

A Cleanroom 0.7.17-alpha test world ran Stop, 0.1×, 0.7×, 0.9×, 1.1×, 1.7× and 2.0×. Over twenty server ticks, the measured world, dropped-item and Forge world-tick event counts were 0, 2, 14, 18, 22, 34 and 40 respectively. Player ticks stayed at twenty, including when mounted at 2.0×. Rewind restored a placed block at one recorded frame per tick, including when an older configuration had requested 0.25× rewind. The old 65% slow setting migrated to 0.7×. The built texture is byte-identical to the supplied PNG.

## Verified in 0.1.0-alpha

A disposable flat world on Cleanroom 0.7.17-alpha ran all three modes. The server clock and a dropped item stayed frozen while the Stop activator kept ticking. At 25%, the world advanced exactly 10 ticks over 40 server ticks with the immune player's clock still running. Rewind rolled back a placed block, both sides of a chest-to-player diamond transfer, the creation and removal of dropped item entities, and a scheduled block update. The client registered the watch texture, accepted G and hold-J, and resumed when J was released.

## Gameplay verification matrix

| Area | Check |
| --- | --- |
| Watch | Use Shift + right-click to cycle the four modes. Hold a right-click and verify it sends one activation and plays one chime. Use Ctrl + right-click and verify that the selection shows yellow **ready** and the running effect shows green **active**. Apply the selection with an unmodified click. |
| Stop | Activate Stop using the watch. Verify that mobs, item age, furnace progress, daylight and scheduled redstone stop. Walk, break and place blocks, open a chest and fire a projectile. Resume and check deferred updates apply once. Configure a timer and verify the displayed seconds count down until time resumes. |
| Slow | Verify 0.1×, 0.5× and 0.9× against the normal world clock. Toggle player immunity and check sprinting, jumping, camera and menus. Test beyond one render frame and across multiple worlds. |
| Speed Up | Verify 1.1×, 1.7× and 2.0× against world time, entity age and Forge world-tick events. Check player and vehicle ticks stay regular. Toggle Speed Up with the watch and with `/timewalk fast`. |
| Rewind | Move an item between a chest and a player. Release a projectile, place and break blocks, then activate Rewind. Verify that preparation pauses simulation while the HUD and controls respond. Check that playback consumes one history frame per tick. Compare inventory totals, entity presence, block state and pending ticks to the earlier timeline. |
| Fire | Ignite and extinguish blocks, let fire spread to a flammable block, and light a mob on fire. Check the restored blocks, age, pending ticks, burn state and visible animation. |
| Boundaries | Generate distant chunks during recording, preparation and playback. Verify that nearby edits rewind and the distant generation stays in place. Force an affected chunk to unload and confirm that the newer compatible frames can still replay. Verify that restored blocks cannot trap the player. |
| Multiplayer | Try toggling from an unprivileged account, disconnect the activator during Stop and check operation on host and client. |
| Mod packs | Test loaded factories, pipe networks, mobs and performance-mod combinations against the roadmap. Record exact versions before reporting support. |

Capture normalized server state when possible. Check recovery on a disposable world first and record only scenarios actually completed. The performance targets are below 1–2 ms of typical added server-tick time, below 3% FPS impact, and zero history writes to disk. Confirm with profiling on a representative modpack before claiming these targets.
