import assert from 'node:assert/strict';
import test from 'node:test';
import {
    getPrintabilityPresentation,
    getConfirmedSplitPreviewParts,
    isConfirmedSplitOutput,
    getModelOperationAvailability,
    getOperationStatusLabel,
    getOperationCreditSummary,
    getOperationTypeLabel,
    validateModelOperationInstructions,
    DEFAULT_AUTO_SPLIT_INSTRUCTION,
} from './modelOperationsPresentation.js';

test('printability state labels keep Meshy analysis separate from a production guarantee', () => {
    assert.deepEqual(getPrintabilityPresentation({ state: 'CHECKING', artifactSha256: 'a'.repeat(64) }, 'a'.repeat(64)), {
        state: 'CHECKING', label: 'Đang kiểm tra', kind: 'pending', canRepair: false,
    });
    assert.equal(getPrintabilityPresentation({ state: 'PASS', artifactSha256: 'a'.repeat(64) }, 'a'.repeat(64)).label, 'Đạt kiểm tra sơ bộ');
    assert.equal(getPrintabilityPresentation({ state: 'NEEDS_FIX', artifactSha256: 'a'.repeat(64) }, 'a'.repeat(64)).canRepair, true);
    assert.equal(getPrintabilityPresentation({ state: 'FAIL', artifactSha256: 'a'.repeat(64) }, 'a'.repeat(64)).kind, 'error');
    assert.equal(getPrintabilityPresentation({ state: 'UNAVAILABLE', artifactSha256: 'a'.repeat(64) }, 'a'.repeat(64)).label, 'Chưa thể kiểm tra');
});

test('printability result is hidden when it belongs to a different artifact hash', () => {
    assert.equal(getPrintabilityPresentation({ state: 'PASS', artifactSha256: 'a'.repeat(64) }, 'b'.repeat(64)).state, 'UNAVAILABLE');
});

test('repair is offered only when the matching analysis says the model needs a repair', () => {
    const digest = 'a'.repeat(64);
    const needsFix = getPrintabilityPresentation({ state: 'NEEDS_FIX', artifactSha256: digest }, digest);
    const passed = getPrintabilityPresentation({ state: 'PASS', artifactSha256: digest }, digest);
    assert.equal(getModelOperationAvailability('REPAIR', { artifactAvailable: true }, { phase: 'ready' }, needsFix).enabled, true);
    assert.equal(getModelOperationAvailability('REPAIR', { artifactAvailable: true }, { phase: 'ready' }, passed).enabled, false);
    assert.equal(getModelOperationAvailability('REPAIR', { artifactAvailable: true }, { phase: 'ready' }, null).enabled, false);
});

test('all paid operations require a loaded artifact and explicit confirmation before dispatch', () => {
    const digest = 'a'.repeat(64);
    const analysis = getPrintabilityPresentation({ state: 'NEEDS_FIX', artifactSha256: digest }, digest);
    for (const operationType of ['RETEXTURE', 'SPLIT', 'REPAIR']) {
        const availability = getModelOperationAvailability(operationType, { artifactAvailable: true, splitEligible: true }, { phase: 'ready' }, analysis);
        assert.equal(availability.requiresConfirmation, true);
        assert.equal(availability.enabled, true);
        assert.equal(getModelOperationAvailability(operationType, { artifactAvailable: true }, { phase: 'loading' }, { state: 'NEEDS_FIX' }).enabled, false);
    }
});

test('custom split modes follow API eligibility and reject by-color for TEXT projects', () => {
    const model = { artifactAvailable: true, splitEligible: true };
    assert.equal(getModelOperationAvailability('SPLIT', model, { phase: 'ready' }, null, { inputMode: 'TEXT', splitMode: 'by_color' }).enabled, false);
    assert.equal(getModelOperationAvailability('SPLIT', model, { phase: 'ready' }, null, { inputMode: 'MULTI', splitMode: 'by_color' }).enabled, true);
});

test('provider retention and failure information are shown as safe, human-readable status labels', () => {
    assert.equal(getOperationStatusLabel('PROCESSING'), 'Đang xử lý');
    assert.equal(getOperationStatusLabel('UNKNOWN'), 'Đang đối soát kết quả');
    assert.equal(getOperationStatusLabel('EXPIRED_SOURCE_TASK'), 'Nguồn Meshy đã hết hạn; không thể tiếp tục thao tác này');
    assert.equal(getOperationStatusLabel('OTHER'), 'Trạng thái chưa nhận diện');
    assert.match(getOperationStatusLabel('PROCESSING', 'MESHY_SUBMISSION_OUTCOME_UNKNOWN'), /không gửi lại/);
});

test('active pipeline work prevents a second paid operation from being submitted', () => {
    const availability = getModelOperationAvailability('RETEXTURE', { artifactAvailable: true }, { phase: 'ready' }, null, { hasActiveWork: true });
    assert.equal(availability.enabled, false);
    assert.match(availability.reason, /chưa kết thúc/);
});

test('split preview parts are exposed only for the exact completed SPLIT output version', () => {
    const model = { modelVersionId: 'output-1', artifactAvailable: true, parts: [{ name: 'Body', nodeName: 'Mesh_Body' }] };
    assert.deepEqual(getConfirmedSplitPreviewParts(model, [{ operationType: 'SPLIT', status: 'COMPLETED', outputModelVersionId: 'other' }]), []);
    assert.deepEqual(getConfirmedSplitPreviewParts(model, [{ operationType: 'RETEXTURE', status: 'COMPLETED', outputModelVersionId: 'output-1' }]), []);
    assert.deepEqual(getConfirmedSplitPreviewParts(model, [{ operationType: 'SPLIT', status: 'PROCESSING', outputModelVersionId: 'output-1' }]), []);
    assert.deepEqual(getConfirmedSplitPreviewParts(model, [{ operationType: 'SPLIT', status: 'COMPLETED', outputModelVersionId: 'output-1' }]), [{ name: 'Body', nodeName: 'Mesh_Body' }]);
    assert.deepEqual(getConfirmedSplitPreviewParts({ ...model, artifactAvailable: false }, [{ operationType: 'SPLIT', status: 'COMPLETED', outputModelVersionId: 'output-1' }]), []);
    const manifestlessOutput = { modelVersionId: 'output-2', artifactAvailable: true, parts: [] };
    assert.equal(isConfirmedSplitOutput(manifestlessOutput, [{ operationType: 'SPLIT', status: 'COMPLETED', outputModelVersionId: 'output-2' }]), true);
    assert.equal(isConfirmedSplitOutput(manifestlessOutput, [{ operationType: 'SPLIT', status: 'PROCESSING', outputModelVersionId: 'output-2' }]), false);
    assert.equal(isConfirmedSplitOutput({ ...manifestlessOutput, artifactAvailable: false }, [{ operationType: 'SPLIT', status: 'COMPLETED', outputModelVersionId: 'output-2' }]), false);
});

test('operation instructions obey Meshy Retexture and Split prompt requirements', () => {
    assert.match(validateModelOperationInstructions('RETEXTURE', null, ''), /Nhập mô tả/);
    assert.match(validateModelOperationInstructions('RETEXTURE', null, 'x'.repeat(801)), /800 ký tự/);
    assert.equal(validateModelOperationInstructions('RETEXTURE', null, '', true), null);
    assert.equal(validateModelOperationInstructions('RETEXTURE', null, '', false, true), null);
    assert.equal(validateModelOperationInstructions('RETEXTURE', null, 'x'.repeat(800)), null);
    assert.equal(validateModelOperationInstructions('SPLIT', 'auto', ''), null);
    assert.ok(DEFAULT_AUTO_SPLIT_INSTRUCTION.length > 0);
    assert.match(validateModelOperationInstructions('SPLIT', 'by_parts', ''), /phần hoặc vùng/);
    assert.match(validateModelOperationInstructions('SPLIT', 'by_color', 'x'.repeat(601)), /600 ký tự/);
    assert.equal(validateModelOperationInstructions('SPLIT', 'by_parts', 'separate tail'), null);
});

test('operation history labels legacy model generation and keeps unknown credit values unknown', () => {
    assert.equal(getOperationTypeLabel('MODEL_MESH'), 'Tạo model 3D');
    assert.equal(getOperationCreditSummary({ creditsReserved: 0, creditsConsumed: null }),
        'Không phát sinh credits · Chưa có dữ liệu credits tiêu thụ');
    assert.equal(getOperationCreditSummary({ creditsReserved: null, creditsConsumed: 0 }),
        'Chưa có dữ liệu reservation · Đã dùng 0');
});
