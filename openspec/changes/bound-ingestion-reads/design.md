## Decisions
- One budget in the per-tree read cache, so inventory, vetter, comparison and MCP index share the bound. Exceeding it throws; the vetter chain turns that into a blocking ERROR, the comparison into a changed surface.
- Fixed limits, not settings: they are far above real marketplaces and a knob would only reopen the hole.
- YAML keys are checked on the composed node graph, before construction.

## Risks / Trade-offs
- Limits bound one read, not concurrent reads.
- A declared hooks or server file that repeats a default one is now listed once.
