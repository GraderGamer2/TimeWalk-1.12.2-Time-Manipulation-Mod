# Changelog

## 0.2.0-alpha

- Replaced the temporary Temporal Watch texture with the supplied 32×32 pocket-watch artwork.
- Added nine Time Slow multipliers from 0.1× to 0.9× and migrated existing settings to the nearest supported option.
- Added Time Speed Up with ten multipliers from 1.1× to 2.0×, a rebindable K shortcut and the `/timewalk fast` command. The extra simulation steps keep player movement, network input and chunk servicing on their usual cadence.
- Fixed rewind playback at 1× and removed the old speed setting.

## 0.1.0-alpha

- Set up the Cleanroom 1.12.2 build, reobfuscation, server-authoritative control messages and unit tests.
- Added Time Stop with exempt activator movement and interactions, bounded deferred world callbacks, and configurable projectile and damage rules.
- Added Time Slow with a fractional world scheduler and independent player immunity.
- Added bounded vanilla single-player rewind with block deltas, entity and inventory restoration, scheduled ticks, weather and forward-timeline branching.
- Added the Temporal Watch, its temporary pocket-watch texture, vanilla recipe and rebindable controls.
