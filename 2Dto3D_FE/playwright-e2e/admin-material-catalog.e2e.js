import { expect, test } from '@playwright/test';

function testToken() {
  const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url');
  return `${encode({ alg: 'none', typ: 'JWT' })}.${encode({ exp: Math.floor(Date.now() / 1000) + 3600 })}.test-only`;
}

const runId = process.env.ADMIN_CATALOG_RUN_ID || `QA${Date.now()}`;
const firstColor = { name: `Ocean ${runId}`, hexCode: '#12A4EF' };
const secondColor = { name: `Rose ${runId}`, hexCode: '#D84B78' };
const materialName = `PLA ${runId}`;
const product = { id: 17, sourceType: 'DESIGNER_MODEL', name: 'TEST_ONLY catalog mesh', status: 'PENDING', category: 'Test', description: '' };
const structure = {
  productId: 17, mediaAssetId: 23, structureSnapshotId: '123e4567-e89b-42d3-a456-426614174000', parserVersion: 'test-parser', defaultSceneIndex: 0,
  scenes: [{ sceneIndex: 0, name: 'Scene', rootNodeIndices: [0] }],
  nodes: [{ nodeIndex: 0, nodeName: 'Body node', meshIndex: 4, childNodeIndices: [], sceneIndices: [0] }],
  meshes: [{ meshIndex: 4, meshName: 'Body mesh', primitives: [{ primitiveIndex: 0, materialIndex: 0, attributeNames: ['POSITION'], textureIndices: [] }] }],
  primitiveOccurrences: [{ nodeIndex: 0, meshIndex: 4, primitiveIndex: 0, originalName: 'Body primitive', materialIndex: 0 }],
  materials: [{ materialIndex: 0, name: 'Original', textureIndices: [] }], textures: [], images: [],
};

async function installBrowserSession(page) {
  const token = process.env.ADMIN_CATALOG_JWT || testToken();
  await page.addInitScript(sessionToken => {
    localStorage.setItem('morphia_access_token', sessionToken);
    localStorage.setItem('morphia_user', JSON.stringify({ token: sessionToken, id: 777, name: 'TEST_ONLY admin', contexts: ['CUSTOMER', 'ADMIN'] }));
  }, token);
}

async function mockSpringRoutes(page) {
  let colors = [];
  let materials = [];
  const writes = [];
  let nextColorId = 81;
  let nextMaterialId = 41;
  let meshConfiguration = { productId: 17, mediaAssetId: 23, structureSnapshotId: structure.structureSnapshotId, revision: 0, configured: false, materialId: null, meshes: [] };
  await page.route('**/api/**', async route => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname.replace(/^\/api/, '');
    const backendUrl = process.env.ADMIN_CATALOG_BACKEND_URL;
    if (backendUrl && ['/colors/', '/colors/create', '/materials/', '/materials/create'].includes(path)) {
      return route.continue({ url: `${backendUrl}${url.pathname}${url.search}` });
    }
    if (backendUrl && /^\/materials\/\d+$/.test(path)) {
      return route.continue({ url: `${backendUrl}${url.pathname}${url.search}` });
    }
    const json = body => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/v1/me') return json({ contexts: ['CUSTOMER', 'ADMIN'] });
    if (path === '/colors/' && request.method() === 'GET') return json(colors);
    if (path === '/colors/create' && request.method() === 'POST') {
      const value = request.postDataJSON();
      writes.push(['color', value]);
      colors = [...colors, { colorId: nextColorId++, ...value }];
      return route.fulfill({ status: 200 });
    }
    if (path === '/materials/' && request.method() === 'GET') return json(materials);
    if (path === '/materials/create' && request.method() === 'POST') {
      const value = request.postDataJSON();
      writes.push(['material-create', value]);
      const linkedColors = value.colors.map(item => colors.find(color => color.colorId === item.colorId)).filter(Boolean);
      materials = [...materials, { id: nextMaterialId++, ...value, isAvailable: 'AVAILABLE', colors: linkedColors }];
      return route.fulfill({ status: 200 });
    }
    if (/^\/materials\/\d+$/.test(path) && request.method() === 'PUT') {
      const id = Number(path.split('/').at(-1));
      const value = request.postDataJSON();
      writes.push(['material-update', value]);
      materials = materials.map(material => material.id === id ? {
        ...material, ...value, colors: value.colors.map(item => colors.find(color => color.colorId === item.colorId)).filter(Boolean),
      } : material);
      return route.fulfill({ status: 204 });
    }
    if (path === '/products') return json({ items: [], page: 0, size: 4, totalElements: 0, totalPages: 0 });
    if (path === '/admin/products' && request.method() === 'GET') return json({ items: [product], page: 0, size: 20, totalElements: 1, totalPages: 1 });
    if (path === '/admin/products/17') return json(product);
    if (path === '/admin/products/17/mesh-structure') return json(structure);
    if (path === '/admin/products/17/mesh-configurations') {
      if (request.method() === 'PUT') {
        const value = request.postDataJSON();
        meshConfiguration = { productId: 17, mediaAssetId: 23, structureSnapshotId: structure.structureSnapshotId,
          revision: 1, configured: true, materialId: value.materialId, meshes: value.meshes.map(mesh => ({
            ...mesh, originalName: 'Body primitive', defaultSelection: { materialId: value.materialId, colorId: mesh.defaultColorId },
            allowedSelections: mesh.allowedColorIds.map(colorId => ({ materialId: value.materialId, colorId })),
          })) };
      }
      return json(meshConfiguration);
    }
    return route.continue();
  });
  return { writes };
}

async function saveColor(page, color) {
  await page.getByLabel('Tên màu').fill(color.name);
  await page.getByLabel('Mã HEX').fill(color.hexCode);
  await expect(page.locator('.admin-color-preview__swatch')).toHaveCSS('background-color', color.hexCode === '#12A4EF' ? 'rgb(18, 164, 239)' : 'rgb(216, 75, 120)');
  await page.locator('form[aria-label="Tạo màu mới"]').getByRole('button', { name: 'Thêm màu' }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Đã tạo màu' })).toBeVisible();
  await expect(page.locator('.admin-catalog-color-list').getByText(color.name, { exact: true })).toBeVisible();
}

test('independent colors survive reload, link to materials, and feed product mesh choices', async ({ page }) => {
  await installBrowserSession(page);
  const { writes } = await mockSpringRoutes(page);
  await page.goto('/admin/materials');
  await expect(page.getByRole('heading', { name: 'Vật liệu & màu' })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Chưa có màu' })).toBeVisible();

  await saveColor(page, firstColor);
  await page.getByLabel('Tên vật liệu').fill(`Draft ${runId}`);
  await page.getByLabel('Loại').fill('FILAMENT');
  await page.getByLabel('Giá mỗi gram').fill('0.12');
  await page.getByLabel('Số lượng tồn').fill('100');
  await page.getByRole('checkbox', { name: new RegExp(firstColor.name) }).check();
  await saveColor(page, secondColor);
  await expect(page.getByLabel('Tên vật liệu')).toHaveValue(`Draft ${runId}`);
  await expect(page.getByLabel('Loại')).toHaveValue('FILAMENT');
  await expect(page.getByLabel('Giá mỗi gram')).toHaveValue('0.12');
  await expect(page.getByLabel('Số lượng tồn')).toHaveValue('100');
  await expect(page.getByRole('checkbox', { name: new RegExp(firstColor.name) })).toBeChecked();
  await page.reload();
  await expect(page.locator('.admin-catalog-color-list').getByText(firstColor.name, { exact: true })).toBeVisible();
  await expect(page.locator('.admin-catalog-color-list').getByText(secondColor.name, { exact: true })).toBeVisible();

  await page.getByLabel('Tên vật liệu').fill(materialName);
  await page.getByLabel('Loại').fill('FILAMENT');
  await page.getByLabel('Giá mỗi gram').fill('0.12');
  await page.getByLabel('Số lượng tồn').fill('100');
  await page.getByRole('checkbox', { name: new RegExp(firstColor.name) }).check();
  await page.getByRole('checkbox', { name: new RegExp(secondColor.name) }).check();
  await page.getByRole('button', { name: 'Thêm vật liệu', exact: true }).click();
  await expect(page.getByRole('heading', { name: materialName })).toBeVisible();
  if (!process.env.ADMIN_CATALOG_BACKEND_URL) {
    expect(writes.filter(([kind]) => kind === 'material-create')[0][1].colors).toHaveLength(2);
  }
  await page.reload();
  await expect(page.getByRole('heading', { name: materialName })).toBeVisible();
  await page.getByRole('button', { name: 'Sửa vật liệu' }).click();
  await expect(page.getByRole('checkbox', { name: new RegExp(firstColor.name) })).toBeChecked();
  await expect(page.getByRole('checkbox', { name: new RegExp(secondColor.name) })).toBeChecked();
  await page.getByRole('checkbox', { name: new RegExp(secondColor.name) }).uncheck();
  await page.getByRole('button', { name: 'Lưu thay đổi' }).click();
  await expect(page.locator('.admin-material-card').getByText(firstColor.name, { exact: true })).toBeVisible();
  await expect(page.locator('.admin-material-card').getByText(secondColor.name, { exact: true })).toHaveCount(0);
  await page.reload();
  await page.getByRole('button', { name: 'Sửa vật liệu' }).click();
  await expect(page.getByRole('checkbox', { name: new RegExp(firstColor.name) })).toBeChecked();
  await expect(page.getByRole('checkbox', { name: new RegExp(secondColor.name) })).not.toBeChecked();

  await page.goto('/admin/products');
  await page.getByRole('button', { name: 'Chỉnh sửa' }).click();
  await expect(page.getByRole('heading', { name: 'Cấu hình bộ phận & màu' })).toBeVisible();
  await page.getByLabel('Material áp dụng cho revision này').selectOption({ label: materialName });
  const meshColor = page.locator('.admin-mesh-config__row select').first();
  await expect(meshColor.locator('option', { hasText: firstColor.name })).toHaveCount(1);
  await expect(meshColor.locator('option', { hasText: secondColor.name })).toHaveCount(0);
});

test('independent color validation, API errors, and loading state prevent duplicate submits', async ({ page }) => {
  await installBrowserSession(page);
  let createCalls = 0;
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname.replace(/^\/api/, '');
    if (path === '/v1/me') return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ contexts: ['CUSTOMER', 'ADMIN'] }) });
    if (path === '/colors/' || path === '/materials/') return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
    if (path === '/colors/create') {
      createCalls += 1;
      await new Promise(resolve => setTimeout(resolve, 400));
      return route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ message: 'catalog write failed' }) });
    }
    return route.continue();
  });
  await page.goto('/admin/materials');
  await page.getByLabel('Tên màu').fill('Invalid color');
  await page.getByLabel('Mã HEX').fill('blue');
  await page.locator('form[aria-label="Tạo màu mới"]').getByRole('button', { name: 'Thêm màu' }).click();
  await expect(page.getByRole('alert')).toContainText('mã HEX gồm đủ 6 ký tự');
  expect(createCalls).toBe(0);

  await page.getByLabel('Tên màu').fill('Ocean Blue');
  await page.getByLabel('Mã HEX').fill('#12A4EF');
  await page.locator('form[aria-label="Tạo màu mới"]').getByRole('button', { name: 'Thêm màu' }).click();
  const submit = page.locator('form[aria-label="Tạo màu mới"]').getByRole('button', { name: 'Đang lưu…' });
  await expect(submit).toBeDisabled();
  await expect(page.getByRole('alert')).toBeVisible();
  expect(createCalls).toBe(1);
});
