# TimeWalk development

TimeWalk targets Minecraft 1.12.2 with Cleanroom first. Read the architecture, roadmap and testing notes before changing tick hooks or history. Check the current Cleanroom template and the selected build's mappings before changing the development toolchain.

- Preserve normal activating-player movement and ordinary player actions during Stop. The exemption is mandatory and has no toggle.
- Keep Slow and Rewind player immunity independently configurable. Keep networking, controls and rendering responsive.
- Record at the forward server tick cadence. Rewind applies complete history frames sequentially. Limit timeline retention to ten seconds and at most 200 frames.
- Check transaction coverage when adding rewind support. Cross a state change only when the resource on each side can be restored together. Invalidate history on incomplete or unsupported changes.
- Keep authoritative world reads and writes on the server thread. Record loaded state with zero recording-related forced chunk loads.
- Document observed limitations and verification results. Batch related changes into a single CI run. Check the build and relevant behavior before making compatibility or performance claims.
- The current watch texture is temporary. Use the user's chosen artwork when replacing it.
