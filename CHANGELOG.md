# Changelog

## Unreleased



### Fixed



## v1.3.0 - 01-Dec-2026

### Added

- Fade the movable unread widget out during friend login/logout notices and back in when they clear. This setting is on by default.

### Fixed

- Show game and plugin broadcasts immediately, including after all split PMs have faded.
- Apply fading and the split-chat toggle only to player PMs. Update countdowns and friend login/logout notices follow normal RuneLite display behavior.
- Keep friend login/logout notices from resetting the PM fade timer. 
- Show split login/logout notices immediately and fade them out before the game removes them.

## v1.2.0 - 22-Oct-2026

### Added

- Add an optional unread `!` alert for friend login/logout notices. It is off by default and applies to both notification displays.

### Fixed

- Show split chat again when a friend logs in or out, then fade it after the configured display duration.
- Restore fading for private messages while keeping system and game update countdowns visible.
