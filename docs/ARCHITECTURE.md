# TimeWalk architecture

## Target toolchain

CleanroomGradle 0.22.0 follows the current official template. The alpha pins Cleanroom 0.7.17-alpha and Java 25. Cleanroom supplies CleanMix and MixinExtras. The build generates an SRG refmap and reobfuscates the mod for distribution.

- [CleanroomModTemplate](https://github.com/CleanroomMC/CleanroomModTemplate)
- [CleanroomGradle](https://github.com/CleanroomMC/CleanroomGradle)
- [CleanMix](https://github.com/CleanroomMC/CleanMix)
- [Forge 1.12 SimpleImpl documentation](https://docs.minecraftforge.net/en/1.12.x/networking/simpleimpl/)

## Simulation

A server-tick event advances the simulation clock. Time Stop skips world ticks and always exempts the activator. Time Slow advances world ticks with an integer percentage accumulator. Player ticking, entity and machine updates, networking, chunk servicing, and client render interpolation have independent gates. Authorized client requests are dispatched on the server thread and processed against one active owner. A rewind hold lease expires if the release or client connection is lost.

The world queues retain scheduled ticks and block events during Stop. Direct player actions still run. Deferred neighbor updates and optional attacks have a bounded queue and run in order when simulation advances. Hitting the queue limit resumes regular simulation. The launcher and other mods' independent threads use their own clocks. Server-tick listeners outside the world phase, asynchronous machines, renderer replacements and mod-specific actions need separate testing.

## Rewind

The server watches loaded chunks across active dimensions. Chunk block edits record the first old state, even when several writes touch the same block. End-of-tick checkpoints compare loaded vanilla entity and tile state, both player inventories, the player's cursor and supported stats, world clocks, pending scheduled ticks, block events and deferred neighbor updates. The ring retains frame deltas with both sides for applying history and attempting rollback. Scheduled ticks preserve identity and queue ordering. The maximum time window and maximum frame count apply independently. Capture and retained data use conservative payload weights. The alpha does not have measured whole-JVM memory bounds.

Each playback step verifies world and entity dependencies, checks that required chunks are loaded, and finds a landing clear of the restored blocks. Blocks restore with ordinary drop and placement callbacks suppressed. Tile and entity state follows, then queues, world clocks and player state. Input that would mutate the world or transfer items is gated during playback. The server sends restored entity poses to interpolate on the client. Applied frames are removed from the history. Forward simulation starts a new branch from the restored state.

World, chunk and player lifecycle changes invalidate an incomplete history window. Rewind is limited to one local player and an audited base loader set. Open workbenches, transient crafting slots, entity mounts, weather entities, and pending deferred damage also interrupt history. The alpha stores usable vanilla NBT state rather than every transient component. Entity AI path caches, village data, world RNG, advancement state, arbitrary mod capabilities and external I/O still need dedicated treatment. Take backups before using an alpha build on an existing world.

## Artwork

The temporary Temporal Watch sprite is an original gold pocket watch with a teal face, exported as a 32×32 transparent PNG. The item's inventory and held model use the same texture in `assets/timewalk/textures/items/temporal_watch.png`.
