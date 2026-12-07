import { expect, test } from '@playwright/test';

test('page loads, connects to the hub and is installable', async ({ page, request }) => {
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Hub connected');

  const manifest = await (await request.get('/manifest.webmanifest')).json();
  expect(manifest.name).toBe('MyFileShare');
  expect((await request.get('/sw.js')).ok()).toBe(true);
});
