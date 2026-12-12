# TimeWalk 0.5.0-alpha test report

Minecraft 1.12.2, Cleanroom 0.7.17-alpha, Java 25. The comparison uses [0.4.6-alpha](https://github.com/GraderGamer2/TimeWalk-1.12.2-Time-Manipulation-Mod/tree/d89fcd89116ed91588f3ccdd146bdc4000790b66) and the packaged 0.5.0-alpha JAR. The supplied pack ran with its original mod and config directories in fresh, disposable instances. The probe creates a new flat world for each launch.

## Results for the recorder

Across all measured launches of the two packaged builds, the median recording call took 37.6% less wall time and allocated 63.2% fewer bytes. Median server thread CPU time fell 28.1%. The median p95 wall time fell 50.7%.

| Version and run | Median wall time | p95 wall time | Median thread CPU | Median bytes allocated |
| --- | ---: | ---: | ---: | ---: |
| 0.4.6 run 1 | 1.817 ms | 9.092 ms | 1.580 ms | 806,384 |
| 0.4.6 run 2 | 2.423 ms | 6.734 ms | 2.290 ms | 793,040 |
| 0.4.6 run 3 | 1.486 ms | 3.224 ms | 1.478 ms | 792,816 |
| **0.4.6 median** | 1.817 ms | 6.734 ms | 1.580 ms | 793,040 |
| 0.5.0 run 1 | 1.134 ms | 3.549 ms | 1.136 ms | 291,488 |
| 0.5.0 run 2 | 1.043 ms | 2.090 ms | 1.041 ms | 290,400 |
| 0.5.0 run 3 | 1.004 ms | 2.811 ms | 1.007 ms | 290,064 |
| 0.5.0 run 4 | 1.551 ms | 4.446 ms | 1.550 ms | 294,392 |
| 0.5.0 run 5 | 1.464 ms | 3.323 ms | 1.467 ms | 292,496 |
| **0.5.0 median** | 1.134 ms | 3.323 ms | 1.136 ms | 291,488 |

The first three launches of each version gave 1.817 ms versus 1.043 ms median wall time. Two further launches of 0.5.0 tested survival mining and chunk loading. Their recorder samples are included above because the timed section was unchanged. Each launch has 800 warmup calls and 1,600 measured calls. The p95 column gives the 95th percentile within each run. The summary uses the median of those percentiles. Shared server load, JIT compilation, garbage collection and changes in spawn position cause variation. In one run the clean-instance check was finishing during the pack measurement. Profiling runs are excluded.

The workload stresses recording during Stop. It has 24 pigs with AI disabled, one player, 32 chests with 12 occupied slots each, 256 scheduled grass updates and a growing queue of deferred neighbors. Before each call the probe advances pig ages, toggles a block and changes a chest slot. It calls the real `RewindEngine.record()` on the integrated server thread 16 times per tick, then rejects samples if recording is unavailable or the loaded chunk count changes during the call. Normal gameplay records once per forward server tick.

The timer covers recording only. Thread allocation counts include temporary objects. They do not measure retained history or total heap. The test ran in a Linux VM on an Intel Xeon Platinum 8573C with six JVM processors, 1 to 4 GiB heap, software rendering, six chunks of view distance and a 512 MiB history budget. These data cannot predict FPS, performance on a particular PC or the cost of replay in a large factory.

## Scheduled updates in isolation

The comparison uses the same Java driver and separate JVMs in old, new, new, old order with a 512 MiB heap and four JVM processors. For each queue, 512 warmup calls precede 1,024 timed calls. The table averages the two run medians. Changed queues reschedule one in 32 entries at the same block and position. The test checks the size of each resulting change list. Unit tests compare the identities and order.

| Entries | Changed | Old CPU | New CPU | Old bytes | New bytes |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 256 | 0 | 3.74 µs | 3.35 µs | 24 | 0 |
| 256 | 8 | 18.22 µs | 9.51 µs | 16,312 | 184 |
| 4,096 | 0 | 2.19 µs | 1.36 µs | 24 | 0 |
| 4,096 | 128 | 687.89 µs | 17.55 µs | 266,168 | 4,168 |
| 16,384 | 0 | 7.59 µs | 6.40 µs | 24 | 0 |
| 16,384 | 512 | 2,913.87 µs | 48.41 µs | 1,062,040 | 13,544 |

The first, smallest cases are especially sensitive to JIT warmup. This test isolates the difference calculation and excludes world scanning. A separate Java Flight Recorder profile during development showed substantial allocation from copying deferred neighbor queues. The final recorder keeps shared, read-only lists and detaches them if chunk membership changes.

## Pack and gameplay

The compatibility scan covered 47,775 class entries across 42 top-level JARs and 13 JARs in the version folder. Forge reported 53 entries with the separate probe, including loader components and TimeWalk. The run included Distant Horizons 3.4.1, Celeritas 2.6.0-dev, Dynamic Lights, Alfheim 1.6, Chibi 5.34, StellarCore 1.6.11, VintageFix 0.7.2, Universal Tweaks 1.21.0 and JourneyMap 6.0.11. Presence in a loaded pack establishes startup coverage only. Each row below describes the specific test performed.

| Test | Observed result |
| --- | --- |
| Time controls | Over 20 server ticks, Stop advanced the world 0 steps, 0.3× Slow advanced 6 and 2× Speed Up advanced 40. A one-second Stop expired. |
| Vanilla Rewind | The pig returned under its UUID. The new drop disappeared. Fire, the pending fire update, grass and three apples returned. The edited item name and the mob's mutable data reverted. The older JAR retained the edits. |
| Mo' Creatures 12.5.1 and Simple Difficulty 0.8.3 | The old build rejected a bunny and a scheduled campfire update. The new build played back the sequence, restored the bunny, returned the player with immunity off and removed both the later campfire and its queued update. |
| Simple Difficulty | The heater returned with its saved test value. Thirst and temperature returned to the recorded levels. The old build rejected the tile. |
| Shared data | Marking the Universal Coins 0.10.2 ledger and isolated Mo' Creatures pet and Advanced Rocketry 2.2.20 wireless records dirty cut history immediately. Recording recovered within five ticks each time. This checks dirty notifications without transacting funds or using a live network. |
| Death and chests | After the pig completed its death animation and disappeared, both client and server found it alive with a zero death timer. A stack reduced from 9 to 5 and a cleared stack of 5 returned to 9 and 5. |
| Survival mining and travel | The player mined stone, moved 48 blocks and loaded 13 new chunks. The tracked cobblestone was present when Rewind began. After 70 playback ticks the stone, durability and player position were restored. No cobblestone remained on the ground or in inventory. |
| Stop to Rewind | Replacing stone during Stop queued 12 neighbor updates. Switching directly to Rewind cleared them during playback and restored the stone. |

All five pack runs reached the modded scenario and spent 10 ticks preparing and 75 in playback. The final run passed the complete [gameplay checker](../tools/benchmark/check.py). Earlier travel checks could not establish whether the mined drop was still present before activation. The final test isolates the mining area from fire and checks the spawned UUID before and after playback.

The same installable JAR also ran the timing and vanilla checks with only the loader and test probe. The pack tests use the watch's server action path. They do not simulate physical key presses, assess visual smoothness by eye or test multiplayer. Independent databases, item and energy networks, modded GUIs, unsaved AI state and every possible combination of mods remain outside the test.

## Build identity

The installable JAR includes the original watch assets and excludes the probe. A second clean build produced the same SHA-256 digest.

| Build | SHA-256 |
| --- | --- |
| 0.4.6-alpha | `53a21cea09b2286aedec44494f5f95bf684bfa096ea44d0ff954fd7b644e4e0d` |
| 0.5.0-alpha | `7ca858a140fa18754d891052753c2144253c7151bfcb07feeaaee891fc26fcd6` |

## Repeat the checks

1. Use JDK 25. Run `./gradlew clean build benchmarkQueue` to build TimeWalk and run the unit suite and queue benchmark. For a comparison, compile the same [queue driver](../src/test/java/timewalk/rewind/QueueBenchmark.java) against each version's development classes.
2. Run `./gradlew -PtimewalkProbe reobfJar` to produce the separate [test mod](../tools/benchmark/Probe.java). Use a disposable client instance. Copy both release JARs from `build/libs/` into its mods folder. Exclude all `-mcp.jar` files. Use one TimeWalk version at a time.
3. Set a vanilla view distance of six, leave the TimeWalk defaults except for 512 MiB history and add `-Dtimewalk.benchmark=true` to the test JVM. The probe creates and modifies a new random save folder using seed `86420312`, then exits the client. Avoid interacting while the test runs. Remove the probe and JVM flag after testing.
4. Save each launch's standard output. Run `python3 tools/benchmark/check.py run1.log run2.log` to check the complete pack scenarios. For older builds, partial packs or timing-only comparisons, add `--measure-only`. The gameplay checker expects all tested content mods and the extended survival checks. The recorder section remained identical while additional checks were added after measurement.
