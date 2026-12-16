import { devices, expect, test } from '@playwright/test';

test('pairs a phone with a laptop, survives a reload, shows when the phone leaves, and unpairs', async ({ browser }) => {
  const laptopCtx = await browser.newContext();
  const phoneCtx = await browser.newContext(devices['Pixel 7']); // Android user agent, so it counts as a phone
  const laptop = await laptopCtx.newPage();
  const phone = await phoneCtx.newPage();
  const laptopStatus = laptop.getByRole('status').first();

  // Laptop makes a pairing and shows the QR link; nobody is on the other end yet.
  await laptop.goto('/');
  const link = await laptop.getByLabel('Pairing link').inputValue();
  expect(link).toMatch(/\/pair#k=[\w-]{22}$/);
  await expect(laptop.getByText('Hub connected')).toBeVisible();
  await expect(laptopStatus).toHaveText(/Paired with Phone\s*offline/);

  // Phone opens the link: it saves the key and removes it from the address bar.
  await phone.goto(link);
  await expect(phone.getByRole('status')).toHaveText('Paired ✓');
  expect(phone.url()).not.toContain('#k=');

  await phone.getByRole('link', { name: 'continue here' }).click();
  await expect(phone.getByRole('status').first()).toHaveText(/Paired with Laptop\s*online/);
  await expect(laptopStatus).toHaveText(/Paired with Phone\s*online/);
  await expect(laptop.getByLabel('Pairing link')).toBeHidden(); // QR only shows while the phone is away

  // Still paired after closing and reopening both.
  await Promise.all([laptop.reload(), phone.reload()]);
  await expect(phone.getByRole('status').first()).toHaveText(/Paired with Laptop\s*online/);
  await expect(laptopStatus).toHaveText(/Paired with Phone\s*online/);

  // The phone going away turns the laptop's dot off.
  await phoneCtx.close();
  await expect(laptopStatus).toHaveText(/Paired with Phone\s*offline/);

  // A link with a different key must not silently replace an existing pairing.
  const phone2 = await (await browser.newContext(devices['Pixel 7'])).newPage();
  await phone2.goto(link);
  await phone2.getByRole('link', { name: 'continue here' }).click();
  await phone2.goto('/pair#k=' + 'B'.repeat(22)); // someone else's key
  await expect(phone2.getByRole('alert')).toContainText('already paired');
  expect(phone2.url()).not.toContain('#k='); // scrubbed on every path, not just after saving
  await phone2.getByRole('link', { name: 'Keep current' }).click();
  await expect(phone2.getByRole('status').first()).toHaveText(/Paired with Laptop/); // still the original pairing
  await phone2.goto('/pair#k=' + 'B'.repeat(22));
  await phone2.getByRole('button', { name: 'Replace pairing' }).click();
  await expect(phone2.getByRole('status')).toHaveText('Paired ✓');

  // Unpair makes a new key.
  await laptop.getByRole('button', { name: 'Unpair' }).click();
  await expect(laptop.getByLabel('Pairing link')).not.toHaveValue(link);
});

test('an unpaired phone, a bad link, and the PWA files', async ({ browser, request }) => {
  const phoneCtx = await browser.newContext(devices['Pixel 7']);
  const phone = await phoneCtx.newPage();
  await phone.goto('/');
  await expect(phone.getByText('Not paired yet')).toBeVisible();

  await phone.goto('/pair#k=nope');
  await expect(phone.getByRole('alert')).toContainText('not valid');

  const manifest = await (await request.get('/manifest.webmanifest')).json();
  expect(manifest.name).toBe('MyFileShare');
  expect((await request.get('/sw.js')).ok()).toBe(true);

  // The service worker is active, and it answers page navigations offline (from the cached index.html).
  await phone.evaluate(() => navigator.serviceWorker.ready.then(() => undefined));
  await phone.reload(); // now controlled by the worker
  await phoneCtx.setOffline(true);
  await phone.goto('/pair#k=nope');
  await expect(phone.getByRole('alert')).toContainText('not valid');
});

test('a pairing saved by the old (version 1) database survives the upgrade', async ({ browser }) => {
  const page = await (await browser.newContext()).newPage();
  await page.goto('/pair#k=nope'); // any page on the origin; an invalid key never touches the database
  const key = 'A'.repeat(22);
  await page.evaluate(
    ([key]) =>
      new Promise<void>((resolve, reject) => {
        const req = indexedDB.open('myfileshare', 1); // what M1/M2 created
        req.onupgradeneeded = () => req.result.createObjectStore('kv');
        req.onsuccess = () => {
          const tx = req.result.transaction('kv', 'readwrite');
          tx.objectStore('kv').put({ key, roomId: 'a'.repeat(64), deviceId: 'old', kind: 'laptop', name: 'Laptop' }, 'pairing');
          tx.oncomplete = () => (req.result.close(), resolve());
          tx.onerror = () => reject(tx.error);
        };
      }),
    [key],
  );
  await page.goto('/');
  await expect(page.getByLabel('Pairing link')).toHaveValue(new RegExp(`#k=${key}$`)); // same key, not a new one
});
