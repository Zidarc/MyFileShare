import { createHash } from 'node:crypto';
import { devices, expect, type Browser, type Page } from '@playwright/test';
import { test } from '@playwright/test';

const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==', 'base64');
const big = Buffer.from(Uint8Array.from({ length: 600_000 }, (_, i) => (i * 7 + 3) & 255)); // 3 chunks of 256 KB

/** A laptop and a phone, paired and both online. */
async function pair(browser: Browser) {
  const laptopCtx = await browser.newContext();
  const phoneCtx = await browser.newContext(devices['Pixel 7']);
  const laptop = await laptopCtx.newPage();
  const phone = await phoneCtx.newPage();
  await laptop.goto('/');
  await phone.goto(await laptop.getByLabel('Pairing link').inputValue());
  await phone.getByRole('link', { name: 'continue here' }).click();
  await expect(laptop.getByRole('status').first()).toHaveText(/Paired with Phone\s*online/);
  await phone.evaluate(() => navigator.serviceWorker.ready.then(() => undefined)); // the worker must be running to catch the share
  return { laptopCtx, laptop, phone };
}

/** What Android does when you pick the app in the share sheet: POST a multipart form to /share-target. */
async function share(phone: Page, files: { name: string; mimeType: string; buffer: Buffer }[], text: string) {
  await phone.evaluate(() => {
    document.body.insertAdjacentHTML('beforeend', '<form id="share" method="post" action="/share-target" enctype="multipart/form-data"><input type="file" name="files" multiple><textarea name="text"></textarea></form>');
  });
  await phone.locator('#share input[type=file]').setInputFiles(files);
  await phone.locator('#share textarea').fill(text);
  await phone.locator('#share').evaluate((f: HTMLFormElement) => f.submit());
  await phone.waitForURL(/\/send\?id=/);
}

const sha = (b: Buffer) => createHash('sha256').update(b).digest('hex');
const downloadedHash = (page: Page, name: string) =>
  page.getByRole('link', { name: 'Download' }).and(page.locator(`a[download="${name}"]`)).evaluate(async (a: HTMLAnchorElement) => {
    const bytes = await (await fetch(a.href)).arrayBuffer();
    return [...new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))].map((b) => b.toString(16).padStart(2, '0')).join('');
  });

test('a share from the phone arrives on the laptop: image, multi-chunk file, text and links', async ({ browser }) => {
  const { laptop, phone } = await pair(browser);

  await share(phone, [{ name: 'pic.png', mimeType: 'image/png', buffer: png }, { name: 'big.bin', mimeType: 'application/octet-stream', buffer: big }], 'hello from the phone');
  await expect(phone.getByRole('status').first()).toHaveText('Sent ✓');

  const image = laptop.getByRole('img', { name: 'pic.png' });
  await expect(image).toBeVisible();
  expect(await image.evaluate((i: HTMLImageElement) => i.naturalWidth)).toBe(1); // it really decoded as an image
  await expect(laptop.getByText('(70 B)')).toBeVisible();
  await expect(laptop.getByText('hello from the phone')).toBeVisible();
  expect(await downloadedHash(laptop, 'pic.png')).toBe(sha(png));
  expect(await downloadedHash(laptop, 'big.bin')).toBe(sha(big)); // 600 KB came back byte for byte
  await expect(laptop.getByText('(586 KB)')).toBeVisible();

  // Only a line that is a whole http(s) URL becomes a link; javascript: never does.
  await share(phone, [], 'see https://example.com/page\nhttps://example.com/x\njavascript:alert(1)');
  await expect(phone.getByRole('status').first()).toHaveText('Sent ✓');
  await expect(laptop.getByRole('link', { name: 'https://example.com/x' })).toHaveAttribute('rel', 'noopener noreferrer');
  await expect(laptop.getByText('javascript:alert(1)')).toBeVisible();
  await expect(laptop.getByRole('link', { name: /javascript|see https/ })).toHaveCount(0);
});

test('a share made while the laptop is away waits, then arrives when the laptop opens the app', async ({ browser }) => {
  const { laptopCtx, laptop, phone } = await pair(browser);
  await laptop.close(); // the pairing stays in the laptop context's IndexedDB
  await expect(phone.getByRole('status').first()).toHaveText(/Paired with Laptop\s*offline/);

  await share(phone, [{ name: 'later.png', mimeType: 'image/png', buffer: png }], '');
  await expect(phone.getByRole('status').first()).toContainText('Waiting for Laptop');

  const back = await laptopCtx.newPage();
  await back.goto('/');
  await expect(phone.getByRole('status').first()).toHaveText('Sent ✓');
  await expect(back.getByRole('img', { name: 'later.png' })).toBeVisible();
});
