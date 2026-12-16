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

test('a share POST is caught by the service worker and saved in the outbox', async ({ browser, request }) => {
  const ctx = await browser.newContext(devices['Pixel 7']);
  const page = await ctx.newPage();
  await page.goto('/pair#k=nope');
  await page.evaluate(() => navigator.serviceWorker.ready.then(() => undefined));
  await page.reload(); // now controlled by the worker, like an installed app

  // What Android does: submit a multipart form to /share-target.
  await page.evaluate(() => {
    document.body.insertAdjacentHTML(
      'beforeend',
      '<form id="share" method="post" action="/share-target" enctype="multipart/form-data"><input type="file" name="files" multiple><input name="text" value="hello"></form>',
    );
  });
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==', 'base64');
  await page.locator('#share input[type=file]').setInputFiles({ name: 'pic.png', mimeType: 'image/png', buffer: png });
  await page.locator('#share').evaluate((f: HTMLFormElement) => f.submit());
  await page.waitForURL(/\/send\?id=[\w-]{36}$/);

  const item = await page.evaluate(
    () =>
      new Promise<{ files: { name: string; size: number }[]; text: string }>((resolve) => {
        const req = indexedDB.open('myfileshare', 2);
        req.onsuccess = () => {
          const all = req.result.transaction('outbox').objectStore('outbox').getAll();
          all.onsuccess = () => {
            const { files, text } = all.result[0]; // File objects can't leave the page, so read what we need here
            resolve({ files: files.map((f: File) => ({ name: f.name, size: f.size })), text });
          };
        };
      }),
  );
  expect(item.files.map((f) => [f.name, f.size])).toEqual([['pic.png', png.length]]);
  expect(item.text).toBe('hello');

  // More than 10 files in one share is refused, and nothing is saved.
  await page.evaluate(() => {
    document.body.insertAdjacentHTML('beforeend', '<form id="many" method="post" action="/share-target" enctype="multipart/form-data"><input type="file" name="files" multiple></form>');
  });
  await page.locator('#many input').setInputFiles(Array.from({ length: 11 }, (_, i) => ({ name: `f${i}.txt`, mimeType: 'text/plain', buffer: Buffer.from('x') })));
  await page.locator('#many').evaluate((f: HTMLFormElement) => f.submit());
  await page.waitForURL(/\/send\?error=too-many$/);

  // Without a running service worker the Worker answers instead.
  const res = await request.post('/share-target', { multipart: { text: 'x' }, maxRedirects: 0 });
  expect(res.status()).toBe(303);
  expect(res.headers().location).toMatch(/\/send\?error=retry$/);
});

test('a form on another site cannot push a share into the outbox', async ({ browser }) => {
  const ctx = await browser.newContext(devices['Pixel 7']);
  const page = await ctx.newPage();
  await page.goto('/pair#k=nope');
  await page.evaluate(() => navigator.serviceWorker.ready.then(() => undefined)); // worker is now installed for localhost:8787

  // 127.0.0.1 and localhost are different sites, so this is a real cross-site form POST.
  await page.goto('http://127.0.0.1:8787/pair#k=nope');
  await page.evaluate(() => {
    document.body.insertAdjacentHTML('beforeend', '<form id="evil" method="post" action="http://localhost:8787/share-target"><input name="text" value="click http://evil.example"></form>');
    (document.getElementById('evil') as HTMLFormElement).submit();
  });
  await page.waitForURL(/localhost:8787\/send\?error=blocked$/);
  await expect(page.getByRole('status')).toContainText('share sheet');

  const saved = await page.evaluate(
    () =>
      new Promise<number>((resolve) => {
        const req = indexedDB.open('myfileshare', 2);
        req.onsuccess = () => {
          const count = req.result.transaction('outbox').objectStore('outbox').count();
          count.onsuccess = () => resolve(count.result);
        };
      }),
  );
  expect(saved).toBe(0);
});
