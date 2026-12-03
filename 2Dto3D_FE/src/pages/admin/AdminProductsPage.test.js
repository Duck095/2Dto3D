import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

test('Admin product detail loads private image routes through authenticated blob delivery', async () => {
  const page = await readFile(new URL('./AdminProductsPage.jsx', import.meta.url), 'utf8');

  assert.match(page, /detail\.product\.modelImages\.filter\(image =>/);
  assert.match(page, /getAdminProductImage\(imagePath, \{ signal: controller\.signal \}\)/);
  assert.match(page, /URL\.createObjectURL\(blob\)/);
  assert.match(page, /URL\.revokeObjectURL\(objectUrl\)/);
  assert.doesNotMatch(page, /<img[^>]+src=\{image\.imagePath\}/);
  assert.match(page, /image\.imagePath\.startsWith\('\/api\/admin\/products\/media\/images\/'\)/);
});

test('Admin product create guards duplicate submit synchronously while the mutation is in flight', async () => {
  const page = await readFile(new URL('./AdminProductsPage.jsx', import.meta.url), 'utf8');

  assert.match(page, /const createMutationLock = useRef\(false\)/);
  assert.match(page, /if \(createMutationLock\.current\) return;/);
  assert.match(page, /createMutationLock\.current = true;[\s\S]*?finally \{ createMutationLock\.current = false; setCreating\(false\); \}/);
});
