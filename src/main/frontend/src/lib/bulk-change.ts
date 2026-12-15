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
