// What a row in the list says. No React here, so it can be tested on its own.

export type Link = 'wifi' | 'internet' | 'away' | 'offline';
export type State = 'waiting' | 'moving' | 'done' | 'stopped' | 'failed';
export type Why = 'cancelled' | 'no space' | 'gone' | 'changed' | 'failed';

export type Item = {
  id: string;
  sent: boolean;
  text: string | null;
  name: string;
  size: number;
  batch: string | null;
  count: number | null;
  state: State;
  why: Why | null;
  moved: number;
  time: number;
  force: boolean;
};

/** One line in the list: a single item, or files that were sent together. */
export type Row = { items: Item[]; sent: boolean; state: State; size: number; moved: number; done: number };

const METERED_LIMIT = 25_000_000; // the same limit as in the engine

export function toRows(items: Item[]): Row[] {
  const groups = new Map<string, Item[]>();
  for (const item of items) {
    const key = item.batch ?? item.id;
    groups.set(key, [...(groups.get(key) ?? []), item]);
  }
  return [...groups.values()].map((items) => {
    const has = (state: State) => items.some((i) => i.state === state);
    const order: State[] = ['moving', 'waiting', 'failed', 'done', 'stopped'];
    return {
      items,
      sent: items[0].sent,
      state: order.find(has)!, // something still to do comes first, then something that went wrong
      size: items.reduce((sum, i) => sum + i.size, 0),
      moved: items.reduce((sum, i) => sum + i.moved, 0),
      done: items.filter((i) => i.state === 'done').length,
    };
  });
}

export const waitsForWifi = (row: Row, metered: boolean) =>
  metered && row.sent && row.items.some((i) => i.state === 'waiting' && i.size > METERED_LIMIT && !i.force);

export const isLink = (text: string) => /^\s*https?:\/\/\S+\s*$/.test(text);

export function size(bytes: number) {
  const units = ['bytes', 'KB', 'MB', 'GB', 'TB'];
  const unit = bytes < 1000 ? 0 : Math.min(Math.floor(Math.log10(bytes) / 3), units.length - 1);
  const value = bytes / 1000 ** unit;
  return `${unit > 0 && value < 9.95 ? value.toFixed(1) : Math.round(value)} ${units[unit]}`;
}

export function when(time: number, now = new Date()) {
  const date = new Date(time);
  return date.toDateString() === now.toDateString()
    ? date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
    : date.toLocaleDateString([], { day: 'numeric', month: 'short' });
}

export function title(row: Row) {
  const [first] = row.items;
  if (row.items.length > 1) return `${first.count ?? row.items.length} files`;
  return first.text !== null ? first.text.trim() : first.name;
}

const FAILED: Record<Why, { sent: string; received: string }> = {
  'no space': {
    sent: 'Not enough space on your phone. Free some up, then try again.',
    received: 'Not enough space on this computer. Free some up, then send it again.',
  },
  gone: { sent: "The file isn't there any more.", received: "The file isn't on your phone any more." },
  changed: { sent: 'The file was changed after you added it. Try again to send the new version.', received: 'The file was changed on your phone.' },
  cancelled: { sent: 'Cancelled on your phone', received: 'Cancelled' },
  failed: { sent: 'Something went wrong. Try again.', received: 'Something went wrong. Send it again from your phone.' },
};

export function detail(row: Row, link: Link, metered: boolean) {
  const { items, sent, state } = row;
  const many = items.length > 1;
  const isText = items[0].text !== null;
  switch (state) {
    case 'moving':
      return `${size(row.moved)} of ${size(row.size)}${many ? `, ${row.done} of ${items[0].count ?? items.length} ${sent ? 'sent' : 'here'}` : ''}`;
    case 'waiting':
      if (waitsForWifi(row, metered)) return `${size(row.size)}, waiting for Wi-Fi to save your mobile data`;
      if (!sent) return 'Paused. Continues when your phone is back.';
      return link === 'wifi' || link === 'internet' ? 'Next' : 'Waiting for your phone';
    case 'done': {
      const what = isText ? '' : `${size(row.size)}, `;
      return `${what}${sent ? 'sent' : 'from your phone'}, ${when(items[0].time)}`.replace(/^./, (c) => c.toUpperCase());
    }
    case 'stopped':
      return 'Cancelled';
    case 'failed':
      return FAILED[items.find((i) => i.state === 'failed')!.why ?? 'failed'][sent ? 'sent' : 'received'];
  }
}
