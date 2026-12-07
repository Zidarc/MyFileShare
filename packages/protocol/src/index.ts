// Messages sent over the hub WebSocket. M1 only has the echo ping; later milestones add pairing and file transfer.
export type Msg = { type: 'ping'; t: number };

export const encode = (msg: Msg): string => JSON.stringify(msg);

/** Parse a message from the network. Returns null for anything that is not a valid Msg. */
export function parse(data: unknown): Msg | null {
  if (typeof data !== 'string') return null;
  let m: unknown;
  try {
    m = JSON.parse(data);
  } catch {
    return null;
  }
  if (typeof m !== 'object' || m === null) return null;
  const { type, t } = m as Record<string, unknown>;
  if (type === 'ping' && typeof t === 'number') return { type, t };
  return null;
}
