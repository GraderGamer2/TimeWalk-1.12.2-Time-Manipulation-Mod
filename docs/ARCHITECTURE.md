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

The server records the player's current dimension and the chunks sent to the player. A recently seen chunk can remain in scope for ten seconds to cover movement through the area. The recorder logs the first old block state for each position even when several writes touch it. End-of-tick checkpoints compare supported entity and tile state, both player inventories, the player's cursor and supported stats, world time and weather, scheduled ticks, block events and deferred neighbor updates. The ring retains both sides of each frame for playback and recovery. The ten-second window and 200-frame cap apply independently. Capture and retention use conservative estimates of memory use.

Activation suspends gameplay for everyone, including the watch owner. Rendering, networking and chunk servicing continue. A read-only projection checks the history from newest to oldest in batches and retains the contiguous sequence that can be replayed. The client shows **Preparing rewind…** until the pause and checks finish, then displays **Rewinding time (1×)**. Playback consumes one frame per server tick. Before applying each frame, the server checks loaded chunk identities and affected state again and finds a landing clear of the restored blocks.

Blocks restore with ordinary drop and placement callbacks suppressed. Tile and entity state follows, then queues, world time and player state. Fire uses the recorded block state and original pending tick entries. The recorder also captures burn timers and the synchronized burning flag. The vanilla fire textures hold during preparation and play backward during Rewind. The client interpolates entity poses and keeps the native movement-packet coordinates synchronized. It receives the recorded item age and living death timer, and applies equivalent interpolation to the position and view of a non-immune player. Inventory packets are sent when contents change. Applied frames are removed, and forward simulation continues from the restored state.

The recorder treats the state present when a chunk first reaches the player as its initial state. It recognizes new terrain and scheduled updates introduced by population, including changes that reach already populated neighbors. Terrain changes can invalidate earlier history at the exact positions they affect. Distant Horizons generation and other chunk servicing continue through preparation and playback. Queue restoration leaves entries outside the affected positions in place. Chunk snapshots use a read-only lookup that preserves pending unload flags.

The chunk provider keeps normal unload requests pending for up to 256 chunks that the stored history needs. Each request can wait up to ten seconds during forward time. During playback, the remaining frames determine which requests continue waiting. A player returning to a chunk or Forge taking responsibility for it cancels the delayed request. The normal provider saves and unloads the chunk when the delay ends. If a chunk unloads outside that mechanism, the recorder discards history through the latest frame that needs it and keeps the newer complete frames.

The recorder stores a registered mount and each passenger in the same frame and validates their riding links before applying changes. It interrupts history when a riding link changes or a mount or passenger cannot be captured. World and player lifecycle changes and incomplete transactions also interrupt history. Rewind is limited to a session with one local player. The recorder accepts supported world state with other mods installed and breaks the history at unsupported world state, open workbenches, transient crafting slots, player riding or sleeping, weather entities, and pending deferred damage. Entity AI path caches, village data, world RNG, advancement state, nonserialized capabilities and external I/O still need dedicated treatment. Take backups before using an alpha build on an existing world.

## Code map

| File under `src/main/java/timewalk` | Responsibility |
| --- | --- |
| `world/TemporalServer.java` | Apply watch requests, schedule ticks, handle the owner and broadcast status. |
| `rewind/RewindEngine.java` | Track observed chunks, world generation, unloads and the recording and playback lifecycle. |
| `rewind/RewindState.java` | Validate registry IDs and save records, capture the world and compare pending ticks. |
| `rewind/RewindFrame.java` | Compute the changes in a single dimension, their chunk dependencies and their budget estimate. |
| `rewind/PlayerSnapshot.java` | Capture and restore player data. Keep watch preferences and the chosen hotbar slot independent. |
| `rewind/RewindPlayback.java` | Project the recorded sequence, validate one frame, find a safe position and apply or roll back. |
| `engine/History.java` | Evict old or oversized frames and keep complete stretches of history. |
| `client/ClientTimeline.java` | Control visual timing, poses and movement interpolation. |

## Save data and compatibility

The recorder accepts registered blocks, entities whose save ID matches their class and UUID, and registered tiles with matching IDs and coordinates. Capture copies changed NBT trees before keeping them. Mod writers and item stacks can reuse mutable tags. Never attach a live tag to a stored frame or give a stored tree directly to a reader that can edit it. Entity age is stored separately so identical save data can be shared.

Plain vanilla chests have a shortcut limited to recorder requests. Every slot must match the saved item, count and damage. Tagged stacks, attached capabilities and custom items go through the normal serializer. Ordinary game saves still use the normal writer. If another mod replaces the chest call site, the optional wrapper can be skipped.

Block events and deferred updates are ordered separately. A completed frame shares a read-only queue with the checkpoint. If a chunk enters or leaves the observed area, `SnapshotQueue` detaches the checkpoint before editing it. Repeated updates at a position retain their order and count.

Scheduled entries arrive in sorted order. A common prefix can be skipped by object identity. The remaining merge checks time, priority and the unique tick ID. Equality by position and block alone loses reschedules. Initial population entries stay outside the reversible changes.

Player capabilities use the Forge dispatcher. Restore only changed keys. A provider appearing or disappearing interrupts the sequence. Data stored elsewhere needs its own guard. The server watches dirty notifications on the known Universal Coins ledger, Mo' Creatures pet data and Advanced Rocketry wireless data. It also compares the player's research marker. A write starts a new timeline. This does not cover third-party databases or every storage network.

On a serializer exception the recorder drops incomplete history and waits 20 ticks before retrying. An application exception triggers a rollback attempt and closes Rewind for that session. Keep restoration on the server thread. Any new support for an inventory, fluid or energy transfer needs a test that accounts for both ends.

## Artwork

The inventory and held Magic Pocket Watch models use the supplied 32×32 transparent PNG in `assets/timewalk/textures/items/temporal_watch.png`. The activation sound is an original synthesized clock strike in `assets/timewalk/sounds/watch/chime.ogg`.
