import assert from 'node:assert/strict';
import { test } from 'node:test';
import { detail, isLink, size, title, toRows, waitsForWifi, type Item } from './items.ts';

const item = (change: Partial<Item>): Item => ({
  id: crypto.randomUUID(), sent: true, text: null, name: 'a.jpg', size: 1000, batch: null, count: null, state: 'done', why: null,
  moved: 1000, time: Date.now(), force: false, ...change,
});

test('files sent together are one row that shows the most urgent state', () => {
  const batch = { batch: 'b', count: 3 };
  const rows = toRows([
    item({ ...batch, state: 'done' }), item({ ...batch, state: 'moving', moved: 500 }), item({ ...batch, state: 'waiting', moved: 0 }), item({ name: 'other.txt' }),
  ]);
  assert.equal(rows.length, 2);
  assert.equal(rows[0].state, 'moving');
  assert.equal(title(rows[0]), '3 files');
  assert.equal(detail(rows[0], 'wifi', false), '1.5 KB of 3.0 KB, 1 of 3 sent');
  assert.equal(title(rows[1]), 'other.txt');
});

test('every state says something a person understands', () => {
  const say = (change: Partial<Item>, link: 'wifi' | 'away' = 'wifi', metered = false) => detail(toRows([item(change)])[0], link, metered);
  assert.equal(say({ state: 'waiting' }, 'away'), 'Waiting for your phone');
  assert.equal(say({ state: 'waiting', size: 90_000_000 }, 'wifi', true), '90 MB, waiting for Wi-Fi to save your mobile data');
  assert.equal(say({ state: 'waiting', sent: false, size: 90_000_000 }, 'wifi', true), '90 MB, waiting for Wi-Fi to save your mobile data');
  assert.equal(say({ state: 'waiting', sent: false }, 'away'), 'Paused. Continues when your phone is back.');
  assert.match(say({ state: 'done' }), /^1\.0 KB, sent, \d/);
  assert.match(say({ state: 'done', sent: false, text: 'hi', name: '' }), /^From your phone, \d/);
  assert.match(say({ state: 'failed', why: 'no space' }), /space on your phone/);
  assert.match(say({ state: 'failed', why: null }), /Try again/);
});

test('sizes, links and the mobile data limit', () => {
  assert.deepEqual([0, 999, 1000, 9_949_999, 25_000_000, 3_200_000_000].map(size), ['0 bytes', '999 bytes', '1.0 KB', '9.9 MB', '25 MB', '3.2 GB']);
  assert.ok(isLink(' https://a.b/c \n') && !isLink('see https://a.b') && !isLink('ftp://a.b'));
  const big = { size: 30_000_000, state: 'waiting' as const };
  assert.ok(waitsForWifi(toRows([item(big)])[0], true));
  assert.ok(!waitsForWifi(toRows([item({ ...big, force: true })])[0], true));
  assert.ok(!waitsForWifi(toRows([item(big)])[0], false));
});
