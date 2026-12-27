## Decisions
- Reuse `PluginComponents.entriesByRoot` and one shared read cache, the same enumeration the vetter uses, so the two cannot disagree about which files exist.
- Command files are read for frontmatter hooks exactly as agent files are. Inline declarations have no file and are skipped.

## Risks / Trade-offs
- The first comparison after upgrade reads both trees with the new rules, so it needs no migration.
- A command file whose path holds a colon is still skipped, as for agents; a separate finding covers it.
