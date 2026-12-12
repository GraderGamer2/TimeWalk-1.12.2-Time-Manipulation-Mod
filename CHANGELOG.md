# Changelog

## 0.5.0-alpha

- Record registered modded blocks, tiles and mobs in observed chunks. Preserve player capability data and keep in-place item and entity tag changes out of earlier frames.
- Detect shared ledger, pet, research and wireless data changes. Restart local history after incompatible transactions. Retry after a temporary serialization failure.
- Skip empty activation frames. Keep the preparation pause and sequential 1× playback.
- Reuse unchanged save data, compare scheduled updates in order and reduce repeated checks during normal play. Protect pickup rendering during camera initialization.
- Separate capture, comparison, player state and playback. Add regression tests, a queue benchmark and an optional integrated-server test mod.

## 0.4.6-alpha

- Freeze gameplay and display **Preparing rewind…** while validating recorded frames in batches. Show **Rewinding time (1×)** when playback starts.
- Record recently watched chunks in the player's dimension and let distant terrain generate during both preparation and playback.
- Restore fire blocks, fire age and pending fire ticks along with the burn state of the player and mobs. Pause and reverse the vanilla flame textures.

## 0.4.5-alpha

- Pause Distant Horizons background generation jobs during Rewind and let them continue when playback ends.
- Keep initial terrain updates out of gameplay history, including writes into neighboring chunks.
- Interpolate the player's position and view, preserve hotbar selection, and sync changed inventory data.
- Restore dropped-item animation and the native death state of living entities during playback.

## 0.4.4-alpha

- Delay unloading chunks needed by recent Rewind frames and release them through the normal chunk queue.
- Preserve the newest complete history when a chunk becomes unavailable outside that protection.
- Identify the affected chunk or resource in Rewind’s debug log when playback stops early.

## 0.4.3-alpha

- Fixed Rewind stopping when a still-loaded chunk finished initial terrain generation.
- Check affected block entities before restoring a frame that changes them.
- Record Rewind requests and failed playback checks in the debug log.

## 0.4.2-alpha

- Kept Rewind history through staged terrain generation and scheduled block updates in newly loaded chunks.
- Limited the scheduled updates recorded by Rewind to loaded terrain. Rewind checks pending queues before restoring a frame.
- Made the recorder inspect chunks without clearing their pending unload flags.
- Enabled Rewind for vanilla mobs that keep the same riding relationship across a frame.

## 0.4.1-alpha

- Kept Stop and Slow active under large batches of neighbor updates. Chunk initialization runs its own callbacks, and a full queue settles pending neighbor updates while retaining the selected rate.
- Preserved Rewind history through routine chunk streaming and checked the loaded chunk instance before restoring affected resources.
- Restricted world hooks to the active server worlds on the server thread.

## 0.4.0-alpha

- Renamed the item Magic Pocket Watch and added a clock chime for successful activations.
- Removed the hotbar text panel. The running effect is labeled **active** in green and the next selection is labeled **ready** in yellow.
- Displayed the time remaining when a Time Stop limit is configured.
- Enabled single-player Rewind with other mods installed while retaining history boundaries for unsupported world state.

## 0.3.0-alpha

- Moved time controls onto the Temporal Watch. Shift + right-click cycles abilities, Ctrl + right-click cycles the selected speed, and an unmodified right-click activates the selection.
- Added a hotbar readout for the selected ability and multiplier, plus the active setting when they differ.
- Made the two selected multipliers independent and saved each player's choices with the world.
- Made Rewind a watch toggle at 1×. It ends on a second activation or when recorded history runs out.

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
