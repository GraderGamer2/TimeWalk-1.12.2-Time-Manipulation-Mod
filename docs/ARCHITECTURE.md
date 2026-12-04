# TimeWalk architecture

## Target toolchain

CleanroomGradle 0.22.0 follows the current official template. The alpha pins Cleanroom 0.7.17-alpha and Java 25. Cleanroom supplies CleanMix and MixinExtras. The build generates an SRG refmap and reobfuscates the mod for distribution.

- [CleanroomModTemplate](https://github.com/CleanroomMC/CleanroomModTemplate)
- [CleanroomGradle](https://github.com/CleanroomMC/CleanroomGradle)
- [CleanMix](https://github.com/CleanroomMC/CleanMix)
- [Forge 1.12 SimpleImpl documentation](https://docs.minecraftforge.net/en/1.12.x/networking/simpleimpl/)

## Simulation

A server-tick event advances the simulation clock. Time Stop skips world ticks and always exempts the activator. Time Slow and Time Speed Up share an integer percentage accumulator. It schedules zero, one or two world steps per game tick. A second step advances world and entity logic and dispatches the Forge world-tick events. Player and vehicle ticks, entity tracking, networking and chunk servicing stay on the regular cadence. The client advances world updates and particles on its corresponding steps.

The watch sends one control request on each use press. The server verifies the held item, stores each player's selected mode and multipliers, and checks permissions before applying a selection to the world. The HUD shows the running effect as active and the prepared selection as ready. A timed Stop sends the countdown when the displayed second changes. The server sends the chime to the watch user on a successful activation. Rewind ends when history is exhausted, the owner activates the same setting again, or the owner disconnects.

The world queues retain scheduled ticks and block events during Stop. Direct player actions still run. Chunk servicing and terrain population run their initialization callbacks immediately. Deferred neighbors and optional attacks run in order when simulation advances. At capacity, TimeWalk settles existing neighbor callbacks for that world and keeps the active mode. The attack deferral limit still applies when the pending attacks exhaust the available space. The server thread owns TimeWalk state for registered dimensions. The launcher and other mods' independent threads use their own clocks.

## Rewind

The server watches loaded chunks across active dimensions. Chunk block edits record the first old state, even when several writes touch the same block. End-of-tick checkpoints compare loaded vanilla entity and tile state, both player inventories, the player's cursor and supported stats, world clocks, pending scheduled ticks, block events and deferred neighbor updates. The ring retains frame deltas with both sides for applying history and attempting rollback. Scheduled ticks preserve identity and queue ordering. The maximum time window and maximum frame count apply independently. Capture and retained data use conservative payload weights. The alpha does not have measured whole-JVM memory bounds.

Playback consumes one stored frame per server tick at 1×. Each step verifies world and entity dependencies, checks that required chunks are loaded, and finds a landing clear of the restored blocks. Blocks restore with ordinary drop and placement callbacks suppressed. Tile and entity state follows, then queues, world clocks and player state. Input that would mutate the world or transfer items is gated during playback. The client interpolates restored entity poses and keeps the native movement-packet coordinates synchronized. It receives the recorded item age and living death timer for animation. A non-immune player's restored position and view use the same interpolation. The active hotbar slot stays available for watch controls. Inventory packets are sent when the contents change. Applied frames are removed from the history. Forward simulation starts a new branch from the restored state.

The recorder includes stored resources when chunks arrive and drops unchanged resources from the comparison when chunks depart. It recognizes initial terrain and scheduled updates introduced by population, including changes that reach already populated neighbors. Newly generated block entities become part of the baseline. Terrain changes can invalidate prior history for the positions they touch. Forward capture runs after normal-priority server tick work. Distant Horizons 3.4.0 can finish essential cleanup during playback and resumes its deferrable generation jobs afterward. The recorder preserves pending updates for unloaded terrain. Chunk snapshots use a read-only lookup that leaves pending unload flags intact. Before applying a frame, Rewind checks the loaded identity and the affected blocks, block entities, and queues.

The chunk provider keeps normal unload requests pending for up to 256 chunks that the stored history needs. Each request can wait up to ten seconds during forward time. During playback, the remaining frames determine which requests continue waiting. A player returning to a chunk or Forge taking responsibility for it cancels the delayed request. The normal provider saves and unloads the chunk when the delay ends. If a chunk unloads outside that mechanism, the recorder discards history through the latest frame that needs it and keeps the newer complete frames.

The recorder stores a vanilla mount and each passenger in the same frame and validates their riding links before applying changes. It interrupts history when a riding link changes or a mount or passenger cannot be captured. World and player lifecycle changes and incomplete transactions also interrupt history. Rewind is limited to a session with one local player. The recorder accepts supported world state with other mods installed and breaks the history at unsupported world state, open workbenches, transient crafting slots, player riding or sleeping, weather entities, and pending deferred damage. Entity AI path caches, village data, world RNG, advancement state, arbitrary mod capabilities and external I/O still need dedicated treatment. Take backups before using an alpha build on an existing world.

## Artwork

The inventory and held Magic Pocket Watch models use the supplied 32×32 transparent PNG in `assets/timewalk/textures/items/temporal_watch.png`. The activation sound is an original synthesized clock strike in `assets/timewalk/sounds/watch/chime.ogg`.
