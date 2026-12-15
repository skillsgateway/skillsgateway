/** What a bulk action would do to one marketplace, said as before → after. */
export interface Change {
  marketplace: string;
  before: string;
  after: string;
}

/** "3 marketplaces", "1 marketplace". */
export function marketplaceCount(count: number): string {
  return `${count} ${count === 1 ? "marketplace" : "marketplaces"}`;
}

/**
 * One Change per chosen marketplace, in the order chosen: the shape both bulk editors plan in.
 * `describe` receives the marketplace's current row, or undefined when it has none, and says
 * only the before and after.
 */
export function planChanges<Row>(
  selected: string[],
  rows: Row[],
  nameOf: (row: Row) => string | undefined,
  describe: (marketplace: string, row: Row | undefined) => Pick<Change, "before" | "after">,
): Change[] {
  const byName = new Map<string, Row>();
  for (const row of rows) {
    const name = nameOf(row);
    if (name) byName.set(name, row);
  }
  return selected.map((marketplace) => ({
    marketplace,
    ...describe(marketplace, byName.get(marketplace)),
  }));
}
