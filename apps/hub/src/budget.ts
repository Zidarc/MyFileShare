/** How many more messages a pair may send through the relay, and when that was worked out. */
export type Budget = { left: number; at: number };

const DAY = 24 * 60 * 60 * 1000;

/** What was used comes back evenly over a day, up to `perDay`. */
export const refill = ({ left, at }: Budget, perDay: number, now: number): Budget => ({
  left: Math.min(perDay, left + (Math.max(0, now - at) * perDay) / DAY),
  at: now,
});
