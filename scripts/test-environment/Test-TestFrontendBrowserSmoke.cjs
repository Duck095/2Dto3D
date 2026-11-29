const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require(path.resolve(__dirname, '../../2Dto3D_FE/node_modules/@playwright/test'));

const repoRoot = path.resolve(__dirname, '../..');
const localRoot = 'D:/2Dto3D/.test-environment';
const accounts = JSON.parse(fs.readFileSync(path.join(localRoot, 'secrets/accounts.json'), 'utf8'));
const evidenceRoot = path.join(localRoot, 'evidence/SYS-DB-TEST-FOUNDATION-02C');
fs.mkdirSync(evidenceRoot, { recursive: true });

const results = {
  homepage: false,
  catalogRoute: false,
  login: false,
  studioModes: false,
  historyCount: false,
  imageRestore: false,
  multiRestore: false,
  mobileLayout: false,
  multiProviderUnsupportedNoticeRemoved: false,
  generationRequests: 0,
  projectWrites: 0,
  artifactReads: 0,
  pageErrors: 0,
  consoleErrors: 0,
  generationHistoryConsoleErrors: 0,
  otherConsoleErrors: 0,
  consoleErrorSummary: [],
  failedApiResponses: [],
};
let stage = 'launch';
let currentPage;

async function login(page) {
  await page.goto('http://127.0.0.1:3001/login', { waitUntil: 'domcontentloaded' });
  await page.locator('#auth-email').fill(accounts.customerA.email);
  await page.locator('#auth-password').fill(accounts.customerA.password);
  await page.getByRole('button', { name: 'Đăng nhập', exact: true }).click();
  await page.waitForURL((url) => url.pathname === '/', { timeout: 12000 });
}

async function restoreProject(page, title, mode) {
  const item = page.locator('.ai-studio__history-project-item').filter({ hasText: title });
  await item.waitFor({ state: 'visible', timeout: 10000 });
  const artifactRequest = page.waitForResponse((response) =>
    response.url().includes('/api/ai-studio/projects/')
      && response.url().endsWith('/content')
      && response.request().method() === 'GET', { timeout: 10000 }).catch(() => null);
  await item.click();
  await page.locator('.ai-studio__history-project-details').filter({ hasText: mode }).waitFor({ state: 'visible', timeout: 12000 });
  const response = await artifactRequest;
  if (mode !== 'text' && response && response.status() === 200) results.artifactReads += 1;
  return Boolean(response && response.status() === 200);
}

(async () => {
  const browser = await chromium.launch({ headless: true });
  try {
    const context = await browser.newContext({ viewport: { width: 1365, height: 900 }, deviceScaleFactor: 1 });
    const page = await context.newPage();
    currentPage = page;
    const generationRequests = [];
    let projectWrites = 0;
    page.on('pageerror', () => { results.pageErrors += 1; });
    page.on('console', (message) => {
      if (message.type() === 'error') {
        results.consoleErrors += 1;
        let safeMessage = message.text();
        for (const account of [accounts.customerA, accounts.customerB, accounts.admin, accounts.employee]) {
          if (account && typeof account === 'object') {
            if (account.email) safeMessage = safeMessage.replaceAll(account.email, '<test-email>');
            if (account.password) safeMessage = safeMessage.replaceAll(account.password, '<secret>');
          }
        }
        safeMessage = safeMessage.replace(/Bearer\s+[^\s"']+/gi, 'Bearer <token>')
          .replace(/\beyJ[A-Za-z0-9._-]{20,}\b/g, '<token>')
          .replace(/\b[0-9a-f]{8}-[0-9a-f-]{27,}\b/gi, '<id>')
          .slice(0, 240);
        results.consoleErrorSummary.push(safeMessage);
        if (safeMessage.includes('/ai-studio/generations/history')) results.generationHistoryConsoleErrors += 1;
        else results.otherConsoleErrors += 1;
      }
    });
    page.on('request', (request) => {
      const url = request.url();
      if (/\/api\/(?:ai-studio\/generations|ai-studio\/projects)\/?(?:$|\?)/.test(url)
          && request.method() !== 'GET') {
        if (/\/api\/ai-studio\/projects\/?(?:$|\?)/.test(url)) projectWrites += 1;
        else generationRequests.push(request.method());
      }
      if (/\/api\/ai-studio\/generations/.test(url) && request.method() !== 'GET') generationRequests.push(request.method());
    });
    page.on('requestfinished', (request) => {
      if (request.url().includes('/api/ai-studio/projects/') && request.url().endsWith('/content')) results.artifactReads += 0;
    });
    page.on('response', (response) => {
      const url = new URL(response.url());
      if (url.pathname.startsWith('/api/') && response.status() >= 400) {
        const safePath = url.pathname.replace(/[0-9a-f]{8}-[0-9a-f-]{27,}/gi, '<id>').replace(/\/\d+(?=\/|$)/g, '/<id>');
        results.failedApiResponses.push({ method: response.request().method(), status: response.status(), path: safePath });
      }
    });

    stage = 'homepage';
    await page.goto('http://127.0.0.1:3001/', { waitUntil: 'domcontentloaded' });
    results.homepage = (await page.locator('body').innerText()).trim().length > 100;
    stage = 'catalog';
    await page.goto('http://127.0.0.1:3001/marketplace', { waitUntil: 'domcontentloaded' });
    results.catalogRoute = (await page.locator('body').innerText()).trim().length > 100
      && !(await page.locator('body').innerText()).includes('404');

    stage = 'login';
    await login(page);
    results.login = true;
    stage = 'studio';
    await page.goto('http://127.0.0.1:3001/studio', { waitUntil: 'domcontentloaded' });
    await page.getByRole('tablist', { name: 'Generation input mode' }).waitFor({ state: 'visible', timeout: 12000 });
    stage = 'studio-modes';
    const tabs = page.getByRole('tab');
    const tabCount = await tabs.count();
    for (const label of ['Text to 3D', 'Image to 3D', 'Nhiều góc ảnh']) {
      await page.getByRole('tab', { name: label }).click();
      await page.getByRole('tab', { name: label }).waitFor({ state: 'visible' });
    }
    results.studioModes = tabCount === 3;

    stage = 'history';
    const historyTitles = page.locator('.ai-studio__history-project-title');
    await page.waitForFunction(() => document.querySelectorAll('.ai-studio__history-project-title').length >= 3, null, { timeout: 12000 });
    results.historyCount = (await historyTitles.count()) >= 3;
    await page.screenshot({ path: path.join(evidenceRoot, 'frontend-test-desktop.png'), fullPage: false });

    stage = 'image-restore';
    results.imageRestore = await restoreProject(page,
      'Synthetic TEST image project; no customer or production data.', 'image');
    stage = 'multi-restore';
    results.multiRestore = await restoreProject(page,
      'Synthetic TEST multi project; no customer or production data.', 'multi');
    const mobileTools = page.getByRole('button', { name: 'Mở bảng ý tưởng' });
    if (await mobileTools.count()) await mobileTools.click();
    results.multiProviderUnsupportedNoticeRemoved = !(await page.locator('body').innerText()).includes('Tạo model từ nhiều ảnh chưa được hỗ trợ bởi API hiện tại.');

    stage = 'mobile';
    await page.setViewportSize({ width: 390, height: 844 });
    await page.waitForTimeout(400);
    const dimensions = await page.evaluate(() => ({ width: window.innerWidth, scrollWidth: document.documentElement.scrollWidth }));
    results.mobileLayout = dimensions.scrollWidth <= dimensions.width + 2;
    await page.screenshot({ path: path.join(evidenceRoot, 'frontend-test-mobile.png'), fullPage: false });
    results.generationRequests = generationRequests.length;
    results.projectWrites = projectWrites;
    await context.close();
  } finally {
    await browser.close();
  }
  fs.writeFileSync(path.join(evidenceRoot, 'browser-smoke-results.json'), `${JSON.stringify(results, null, 2)}\n`, { encoding: 'utf8' });
  console.log(JSON.stringify(results));
    if (Object.entries(results).some(([key, value]) => !['generationRequests', 'projectWrites', 'artifactReads', 'pageErrors', 'consoleErrors', 'generationHistoryConsoleErrors', 'otherConsoleErrors'].includes(key) && value === false)
      || results.generationRequests !== 0 || results.projectWrites !== 0 || results.artifactReads < 2
      || results.pageErrors !== 0 || results.consoleErrors !== 0) process.exitCode = 1;
})().catch(async (error) => {
  results.failureStage = stage;
  results.failureType = error.name;
  if (currentPage) {
    results.failurePath = new URL(currentPage.url()).pathname;
    results.loginFormVisible = await currentPage.locator('#auth-email').count().catch(() => 0) > 0;
    results.alertVisible = await currentPage.getByRole('alert').count().catch(() => 0) > 0;
    await currentPage.screenshot({ path: path.join(evidenceRoot, 'frontend-test-failure.png'), fullPage: false }).catch(() => {});
  }
  fs.writeFileSync(path.join(evidenceRoot, 'browser-smoke-results.json'), `${JSON.stringify(results, null, 2)}\n`, { encoding: 'utf8' });
  console.error(`BROWSER_SMOKE_FAILED=${stage}:${error.name}:${String(error.message).split('\n')[0]}`);
  process.exitCode = 1;
});
