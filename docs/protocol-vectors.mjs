// Writes protocol-vectors.json, the test data that the Rust and Kotlin engines must both reproduce.
// Run: node docs/protocol-vectors.mjs
import { createCipheriv, createHash, createHmac, hkdfSync } from 'node:crypto';
import { writeFileSync } from 'node:fs';

const sha = (text) => createHash('sha256').update(text).digest();
const bytes = (from, length) => Buffer.from(Array.from({ length }, (_, i) => (from + i) & 0xff));
const u64 = (n) => { const b = Buffer.alloc(8); b.writeBigUInt64BE(BigInt(n)); return b; };
const u16 = (n) => Buffer.from([n >> 8, n & 0xff]);

const key = 'A'.repeat(22);
const phoneNonce = bytes(0x10, 16);
const laptopNonce = bytes(0xa0, 16);
const keys = Buffer.from(hkdfSync('sha256', key, Buffer.concat([phoneNonce, laptopNonce]), 'mfs1', 68));
const phoneToLaptop = keys.subarray(0, 32);
const laptopToPhone = keys.subarray(32, 64);
const tag = keys.subarray(64);

function seal(directionKey, counter, plain) {
  const cipher = createCipheriv('aes-256-gcm', directionKey, Buffer.concat([Buffer.alloc(4), u64(counter)]));
  return Buffer.concat([Buffer.from([1]), tag, cipher.update(plain), cipher.final(), cipher.getAuthTag()]);
}
const json = (value) => Buffer.concat([Buffer.from([0]), Buffer.from(JSON.stringify(value))]);

const id = '00112233-4455-6677-8899-aabbccddeeff';
const chunkData = Buffer.from('hello, phone');
const chunkOffset = 5_000_000_000; // past 4 GB, so 32-bit offsets fail
const chunk = Buffer.concat([Buffer.from([1]), Buffer.from(id.replaceAll('-', ''), 'hex'), u64(chunkOffset), chunkData]);

const probeKey = sha('probe:' + key);
const probeNonce = bytes(0x40, 16);
const port = 47530;
const code = (...parts) => createHmac('sha256', probeKey).update(Buffer.concat(parts)).digest().subarray(0, 16);

const frames = [
  { from: 'phone', counter: 0, plain: json({ t: 'text', id, text: 'سلام, hello' }) },
  { from: 'phone', counter: 1, plain: chunk },
  { from: 'laptop', counter: 0, plain: json({ t: 'done', id }) },
];

const shared = bytes(0x60, 32); // what ECDH would give both sides

const vectors = {
  key,
  room: sha('room:' + key).toString('hex'),
  lanId: sha('lan:' + key).toString('hex').slice(0, 32),
  phoneNonce: phoneNonce.toString('base64url'),
  laptopNonce: laptopNonce.toString('base64url'),
  phoneToLaptop: phoneToLaptop.toString('hex'),
  laptopToPhone: laptopToPhone.toString('hex'),
  tag: tag.toString('hex'),
  frames: frames.map(({ from, counter, plain }) => ({
    from, counter, plain: plain.toString('hex'),
    frame: seal(from === 'phone' ? phoneToLaptop : laptopToPhone, counter, plain).toString('hex'),
  })),
  chunk: { id, offset: chunkOffset, data: chunkData.toString('hex'), bytes: chunk.toString('hex') },
  probe: {
    nonce: probeNonce.toString('hex'), port,
    ask: Buffer.concat([Buffer.from('MFS?'), probeNonce, code(Buffer.from('?'), probeNonce)]).toString('hex'),
    answer: Buffer.concat([Buffer.from('MFS!'), u16(port), code(Buffer.from('!'), probeNonce, u16(port))]).toString('hex'),
  },
  pairing: { shared: shared.toString('hex'), key: Buffer.from(hkdfSync('sha256', shared, key, 'mfs1 pair', 32)).toString('base64url') },
  // [name from the other side, name we save]. Written by hand on purpose: this is the rule, not a copy of the code.
  names: [
    ['photo.jpg', 'photo.jpg'],
    ['تصویر.jpg', 'تصویر.jpg'],
    ['..\\..\\Startup\\x.exe', 'x.exe'],
    ['/etc/passwd', 'passwd'],
    ['folder/', 'file'],
    ['', 'file'],
    ['..', 'file'],
    ['.bashrc', '_bashrc'],
    ['CON.txt', '_CON.txt'],
    ['nul', '_nul'],
    ['com1.tar.gz', '_com1.tar.gz'],
    ['console.log', 'console.log'],
    ['what?.txt', 'what_.txt'],
    ['a:b|c.txt', 'a_b_c.txt'],
    ['tab\there.txt', 'tab_here.txt'],
    ['trailing. . ', 'trailing'],
    ['photo\u202egpj.exe', 'photogpj.exe'],
    ['é'.repeat(300) + '.jpg', 'é'.repeat(98) + '.jpg'],
    ['x'.repeat(300), 'x'.repeat(200)],
    ['a.' + 'b'.repeat(300), 'a.' + 'b'.repeat(198)],
  ],
};
writeFileSync(new URL('protocol-vectors.json', import.meta.url), JSON.stringify(vectors, null, 2) + '\n');
