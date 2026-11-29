import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const page = await readFile(new URL('./AdminAiStudioPage.jsx', import.meta.url), 'utf8').catch(() => '');
const service = await readFile(new URL('./adminAiStudioService.js', import.meta.url), 'utf8').catch(() => '');
const navigation = await readFile(new URL('../../config/adminNavigation.js', import.meta.url), 'utf8');
const routes = await readFile(new URL('../../routes/AppRoutes.jsx', import.meta.url), 'utf8');

test('AI Management route reuses the guarded Admin shell and existing navigation destination', () => {
  assert.match(navigation, /AI Management[\s\S]*?\/admin\/ai/);
  assert.match(routes, /AdminAiStudioPage/);
  assert.match(routes, /path:\s*'ai'[\s\S]*?AdminAiStudioPage/);
});

test('Admin AI service uses authenticated API client for provider and operation data', () => {
  assert.match(service, /const PROVIDERS = ['"]\/admin\/ai-studio\/providers/);
  assert.match(service, /const JOBS = ['"]\/admin\/ai-studio\/jobs/);
  assert.match(service, /apiClient\.get\(PROVIDERS/);
  assert.match(service, /apiClient\.put\(`\$\{PROVIDERS\}/);
  assert.match(service, /apiClient\.get\(JOBS/);
  assert.match(service, /apiClient\.post\(`\$\{JOBS\}/);
  assert.doesNotMatch(service, /axios\.create|fetch\(/);
  assert.match(service, /AbortSignal|signal/);
});

test('Admin AI view shows V28 fail-closed controls and operation accounting lineage', () => {
  assert.match(page, /dispatchEnabled/);
  assert.match(page, /emergencyStopped/);
  assert.match(page, /expectedVersion/);
  assert.match(page, /operationType/);
  assert.match(page, /providerTaskReference/);
  assert.match(page, /sourceModelVersionId/);
  assert.match(page, /outputModelVersionId/);
  assert.match(page, /creditsReserved/);
  assert.match(page, /creditsConsumed/);
  assert.match(page, /reservationStatus/);
  assert.match(page, /safeErrorCode/);
  assert.match(page, /ownerUserId/);
  assert.match(page, /projectId/);
  assert.doesNotMatch(page, /database actor identity|verified actor/i);
});

test('Admin AI only offers cancellation for pending jobs and refreshes after mutation', () => {
  assert.match(page, /status\s*===\s*['"]PENDING['"]/);
  assert.match(page, /cancelAiStudioJob/);
  assert.match(page, /setReload|reload/);
  assert.match(page, /AbortController/);
});
