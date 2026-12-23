## Why
The automatic-approval surface comparison reads only the first manifest entry of each plugin root and keys a hook without its plugin, and no reader reads hooks in a command's frontmatter. A hook can therefore appear without the change being seen.

## What Changes
- The comparison reads every entry of a root that declares components, as the vetter does, and keeps each plugin's hooks apart.
- Command frontmatter hooks are read, so they reach the inventory, the vetter and the comparison.

## Capabilities
### New Capabilities
None.
### Modified Capabilities
- `snapshot-approval`: GW_APPROVAL_0044.8 gains a verification case.
- `snapshot-vetting`: GW_VETTING_0047 covers commands.

## Impact
Snapshots with command hooks gain findings and are no longer approved automatically when those hooks change.
