import { expect, test } from 'vitest';
import { encode, parse } from './index';

test('round-trips a ping', () => {
  expect(parse(encode({ type: 'ping', t: 42 }))).toEqual({ type: 'ping', t: 42 });
});

test('rejects bad input', () => {
  for (const bad of ['', 'nope', 'null', '[]', '{"type":"ping"}', '{"type":"other","t":1}', '{"type":"ping","t":"1"}']) {
    expect(parse(bad)).toBeNull();
  }
  expect(parse(new ArrayBuffer(4))).toBeNull();
});
