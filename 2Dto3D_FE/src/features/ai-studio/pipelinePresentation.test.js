import assert from 'node:assert/strict';
import test from 'node:test';
import * as pipelinePresentation from './pipelinePresentation.js';
import {
    MAX_AUTOMATIC_PIPELINE_READS,
    PIPELINE_POLL_INTERVAL_MS,
    canRetryReferenceGeneration,
    classifyPipelineReadError,
    getPipelineJobFailureMessage,
    getPipelineStatusLabel,
    getDefaultModelVersion,
    getProjectPipelineStateForOwner,
    hasActivePipelineJobs,
    normalizeProjectPipeline,
    shouldContinuePipelinePolling,
} from './pipelinePresentation.js';
import { getOperationCreditSummary } from './modelOperationsPresentation.js';

const timestamp = '2026-11-17T03:00:00Z';

test('model restore defaults to the latest version with an artifact when a newer version failed', () => {
    const versions = [
        { modelVersionId: 'model-v1', versionNumber: 1, status: 'CHANGES_REQUESTED', artifactAvailable: true },
        { modelVersionId: 'model-v2', versionNumber: 2, status: 'FAILED', artifactAvailable: false },
    ];
    assert.equal(getDefaultModelVersion(versions), versions[0]);
    assert.equal(getDefaultModelVersion([{ ...versions[1], modelVersionId: 'model-only-v2' }]).modelVersionId, 'model-only-v2');
    assert.equal(getDefaultModelVersion([]), null);
});

test('a queued IMAGE request is reported as already queued instead of a reference revision', () => {
    const message = pipelinePresentation.getReferenceGenerationBlockReason('project-1', {
        projectStatus: 'REFERENCES_QUEUED',
        referenceVersions: [{ versionId: 'ref-1', status: 'GENERATING' }],
        jobs: [{ stage: 'REFERENCE_IMAGE', status: 'PENDING', attemptCount: 0 }],
    });
    assert.match(message, /đã xếp hàng/i);
    assert.doesNotMatch(message, /revision/i);
});

test('an existing reference history without an active reference job requires revision selection', () => {
    const message = pipelinePresentation.getReferenceGenerationBlockReason('project-1', {
        projectStatus: 'REFERENCES_REVIEW',
        referenceVersions: [{ versionId: 'ref-1', status: 'READY_FOR_REVIEW' }],
        jobs: [{ stage: 'REFERENCE_IMAGE', status: 'COMPLETED', attemptCount: 1 }],
    });
    assert.match(message, /revision/i);
});

test('cancelled reference jobs leave failed projects retryable', () => {
    assert.equal(canRetryReferenceGeneration('FAILED', { stage: 'REFERENCE_IMAGE', status: 'CANCELLED' }), true);
    assert.equal(canRetryReferenceGeneration('FAILED', { stage: 'REFERENCE_IMAGE', status: 'FAILED' }), true);
    assert.equal(canRetryReferenceGeneration('FAILED', { stage: 'MODEL_MESH', status: 'CANCELLED' }), false);
    assert.equal(canRetryReferenceGeneration('REFERENCES_QUEUED', { stage: 'REFERENCE_IMAGE', status: 'CANCELLED' }), false);
});

const emptyPipeline = (projectId = 'project-1') => ({
    projectId,
    projectStatus: 'DRAFT',
    referenceProviderAvailable: true,
    modelProviderAvailable: true,
    referenceVersions: [],
    modelVersions: [],
    jobs: [],
});

function populatedPipeline(projectId = 'project-1') {
    return {
        projectId,
        projectStatus: 'MODEL_GENERATING',
        referenceProviderAvailable: true,
        modelProviderAvailable: true,
        referenceVersions: [
            { versionId: 'ref-1', versionNumber: 1, status: 'APPROVED', availableViews: ['front', 'left'], parentVersionId: null, createdAt: timestamp },
            { versionId: 'ref-2', versionNumber: 2, status: 'READY_FOR_REVIEW', availableViews: ['front', 'back'], parentVersionId: 'ref-1', createdAt: timestamp },
        ],
        modelVersions: [
            { modelVersionId: 'model-1', versionNumber: 1, referenceVersionId: 'ref-1', status: 'CHANGES_REQUESTED', supersedesModelVersionId: null, artifactAvailable: false, createdAt: timestamp },
            { modelVersionId: 'model-2', versionNumber: 2, referenceVersionId: 'ref-2', status: 'READY_FOR_REVIEW', supersedesModelVersionId: 'model-1', artifactAvailable: true, createdAt: timestamp },
        ],
        jobs: [
            { jobId: 'job-1', stage: 'REFERENCE_GENERATION', status: 'PENDING', safeErrorCode: null, attemptCount: 0, createdAt: timestamp, updatedAt: timestamp },
            { jobId: 'job-2', stage: 'MODEL_GENERATION', status: 'PROCESSING', safeErrorCode: null, attemptCount: 2, createdAt: timestamp, updatedAt: timestamp },
        ],
    };
}

test('accepts a valid empty Pipeline and preserves empty arrays without invented results', () => {
    assert.deepEqual(normalizeProjectPipeline(emptyPipeline(), 'project-1'), {
        ...emptyPipeline(), referenceVersions: [], modelVersions: [], jobs: [],
    });
});

test('normalizes model printability by version hash and active operations extend polling', () => {
    const digest = 'a'.repeat(64);
    const response = {
        ...emptyPipeline(),
        inputMode: 'MULTI',
        operations: [{
            operationId: 'operation-1', operationType: 'ANALYZE_PRINTABILITY',
            sourceModelVersionId: 'model-1', outputModelVersionId: null,
            status: 'PROCESSING', providerTaskReference: 'meshy-task-1', safeErrorCode: null,
            creditsReserved: 0, creditsConsumed: 0, reservationStatus: null,
            createdAt: timestamp, updatedAt: timestamp,
        }],
        modelVersions: [{
            modelVersionId: 'model-1', versionNumber: 1, referenceVersionId: 'ref-1',
            status: 'APPROVED', supersedesModelVersionId: null, artifactAvailable: true, createdAt: timestamp,
            splitEligible: true, printability: { state: 'CHECKING', artifactSha256: digest, report: null,
                providerTaskReference: 'meshy-task-1', safeErrorCode: null },
        }],
    };
    const normalized = normalizeProjectPipeline(response, 'project-1');
    assert.equal(normalized.inputMode, 'MULTI');
    assert.equal(normalized.modelVersions[0].splitEligible, true);
    assert.equal(normalized.modelVersions[0].printability.artifactSha256, digest);
    assert.equal(normalized.operations[0].operationId, 'operation-1');
    assert.equal(hasActivePipelineJobs(normalized), true);
});

test('accepts a serialized legacy Pipeline with lowercase mode and nullable V29 operation fields', () => {
    const response = {
        ...emptyPipeline(),
        projectStatus: 'COMPLETED',
        inputMode: 'image',
        modelVersions: [{
            modelVersionId: 'model-legacy', versionNumber: 1, referenceVersionId: 'ref-legacy',
            status: 'APPROVED', supersedesModelVersionId: null, artifactAvailable: true, createdAt: timestamp,
            splitEligible: false, splitIneligibleReason: 'SOURCE_MODEL_UNAVAILABLE', splitPartCount: null,
            printability: { state: 'UNAVAILABLE', report: null, artifactSha256: null,
                providerTaskReference: null, safeErrorCode: null },
        }],
        jobs: [{ jobId: 'job-legacy', stage: 'MODEL_MESH', status: 'COMPLETED', safeErrorCode: null,
            attemptCount: 1, createdAt: timestamp, updatedAt: timestamp, conversationRevisionId: null }],
        operations: [{ operationId: 'job-legacy', operationType: 'MODEL_MESH', sourceModelVersionId: null,
            outputModelVersionId: 'model-legacy', status: 'COMPLETED', providerTaskReference: 'provider-task',
            safeErrorCode: null, creditsReserved: 0, creditsConsumed: null, reservationStatus: 'SETTLED',
            createdAt: timestamp, updatedAt: timestamp }],
    };

    const normalized = normalizeProjectPipeline(response, 'project-1');
    assert.ok(normalized);
    assert.equal(normalized.inputMode, 'IMAGE');
    assert.equal(normalized.modelVersions[0].partCount, null);
    assert.equal(normalized.modelVersions[0].printability.artifactSha256, null);
    assert.equal(normalized.operations[0].operationType, 'MODEL_MESH');
    assert.equal(normalized.operations[0].sourceModelVersionId, null);
    assert.equal(normalized.operations[0].creditsConsumed, null);
    assert.match(getOperationCreditSummary(normalized.operations[0]), /chưa có dữ liệu/i);
});

test('preserves nullable final design metadata without claiming printability', () => {
    const response = { ...emptyPipeline(), finalDesign: {
        modelVersionId: 'model-final', printabilityState: null, artifactSha256: null,
        finalizedAt: null, productionEligible: false, productionReadiness: 'NOT_A_MANUFACTURING_CLEARANCE',
    } };
    const normalized = normalizeProjectPipeline(response, 'project-1');
    assert.ok(normalized);
    assert.equal(normalized.finalDesign.printabilityState, null);
    assert.equal(normalized.finalDesign.artifactSha256, null);
    assert.equal(normalized.finalDesign.finalizedAt, null);
    assert.equal(normalized.finalDesign.productionEligible, false);
});

test('final design selection remains bound to the selected version printability digest after reload', () => {
    const digest = 'b'.repeat(64);
    const pipeline = normalizeProjectPipeline({
        ...emptyPipeline(),
        finalDesign: { modelVersionId: 'model-final', printabilityState: 'PASS', artifactSha256: digest, finalizedAt: timestamp },
    }, 'project-1');
    assert.deepEqual(pipeline.finalDesign, {
        modelVersionId: 'model-final', printabilityState: 'PASS', artifactSha256: digest, finalizedAt: timestamp,
        productionEligible: false, productionReadiness: 'NOT_A_MANUFACTURING_CLEARANCE',
    });
});

test('rejects malformed operation records instead of showing untrusted version or billing associations', () => {
    const response = { ...emptyPipeline(), operations: [{ operationId: 'op', operationType: 'REPAIR', status: 'PENDING' }] };
    assert.equal(normalizeProjectPipeline(response, 'project-1'), null);
});

test('normalizes multiple versions and jobs without inferring job-to-version associations', () => {
    const pipeline = normalizeProjectPipeline(populatedPipeline(), 'project-1');
    assert.equal(pipeline.referenceVersions.length, 2);
    assert.equal(pipeline.modelVersions.length, 2);
    assert.equal(pipeline.jobs.length, 2);
    assert.deepEqual(pipeline.jobs.map(job => Object.keys(job)), [
        ['jobId', 'stage', 'status', 'safeErrorCode', 'attemptCount', 'createdAt', 'updatedAt'],
        ['jobId', 'stage', 'status', 'safeErrorCode', 'attemptCount', 'createdAt', 'updatedAt'],
    ]);
    assert.equal(pipeline.modelVersions[1].referenceVersionId, 'ref-2');
});

test('orders versions by contract versionNumber rather than Backend array order', () => {
    const input = populatedPipeline();
    input.referenceVersions.reverse();
    input.modelVersions.reverse();
    const pipeline = normalizeProjectPipeline(input, 'project-1');
    assert.deepEqual(pipeline.referenceVersions.map(version => version.versionNumber), [1, 2]);
    assert.deepEqual(pipeline.modelVersions.map(version => version.versionNumber), [1, 2]);
});

test('rejects duplicate version numbers that would make latest selection ambiguous', () => {
    const input = populatedPipeline();
    input.referenceVersions[1] = { ...input.referenceVersions[1], versionNumber: 1 };
    assert.equal(normalizeProjectPipeline(input, 'project-1'), null);
    const modelInput = populatedPipeline();
    modelInput.modelVersions[1] = { ...modelInput.modelVersions[1], versionNumber: 1 };
    assert.equal(normalizeProjectPipeline(modelInput, 'project-1'), null);
});

test('accepts nullable DTO fields without inventing replacement values', () => {
    const input = populatedPipeline();
    input.referenceVersions[0].parentVersionId = null;
    input.modelVersions[0].supersedesModelVersionId = null;
    input.jobs[0].safeErrorCode = null;
    const pipeline = normalizeProjectPipeline(input, 'project-1');
    assert.equal(pipeline.referenceVersions[0].parentVersionId, null);
    assert.equal(pipeline.modelVersions[0].supersedesModelVersionId, null);
    assert.equal(pipeline.jobs[0].safeErrorCode, null);
});

test('preserves fail-closed provider availability from Backend status', () => {
    const input = { ...emptyPipeline(), referenceProviderAvailable: false, modelProviderAvailable: false };
    const pipeline = normalizeProjectPipeline(input, 'project-1');
    assert.equal(pipeline.referenceProviderAvailable, false);
    assert.equal(pipeline.modelProviderAvailable, false);
    const legacyPipeline = emptyPipeline();
    delete legacyPipeline.referenceProviderAvailable;
    delete legacyPipeline.modelProviderAvailable;
    const legacyNormalized = normalizeProjectPipeline(legacyPipeline, 'project-1');
    assert.equal(legacyNormalized.referenceProviderAvailable, false);
    assert.equal(legacyNormalized.modelProviderAvailable, false);
});

test('rejects a mismatched project ID and missing required arrays', () => {
    assert.equal(normalizeProjectPipeline(emptyPipeline('foreign-project'), 'project-1'), null);
    for (const field of ['referenceVersions', 'modelVersions', 'jobs']) {
        const malformed = emptyPipeline();
        delete malformed[field];
        assert.equal(normalizeProjectPipeline(malformed, 'project-1'), null, `${field} is required`);
    }
    for (const field of ['referenceProviderAvailable', 'modelProviderAvailable']) {
        const malformed = { ...emptyPipeline(), [field]: 'yes' };
        assert.equal(normalizeProjectPipeline(malformed, 'project-1'), null, `${field} must be boolean when present`);
    }
});

test('rejects malformed version and job fields rather than accepting partial Pipeline success', () => {
    const mutations = [
        p => { p.referenceVersions = [null]; },
        p => { p.referenceVersions = [{ ...populatedPipeline().referenceVersions[0], versionNumber: 0 }]; },
        p => { p.referenceVersions = [{ ...populatedPipeline().referenceVersions[0], availableViews: 'front' }]; },
        p => { p.modelVersions = [{ ...populatedPipeline().modelVersions[0], artifactAvailable: 'yes' }]; },
        p => { p.jobs = [{ ...populatedPipeline().jobs[0], attemptCount: -1 }]; },
        p => { p.jobs = [{ ...populatedPipeline().jobs[0], updatedAt: 'not-a-date' }]; },
    ];
    for (const mutate of mutations) {
        const input = emptyPipeline();
        mutate(input);
        assert.equal(normalizeProjectPipeline(input, 'project-1'), null);
    }
});

test('keeps unknown statuses unrecognized and never interprets them as completion', () => {
    const input = populatedPipeline();
    input.projectStatus = 'FUTURE_STATE';
    input.jobs = [{ ...input.jobs[0], status: 'FUTURE_JOB_STATE' }];
    const pipeline = normalizeProjectPipeline(input, 'project-1');
    assert.equal(pipeline.projectStatus, 'FUTURE_STATE');
    assert.equal(getPipelineStatusLabel('FUTURE_STATE', 'project'), 'Trạng thái chưa nhận diện');
    assert.equal(getPipelineStatusLabel('FUTURE_JOB_STATE', 'job'), 'Trạng thái chưa nhận diện');
    assert.equal(hasActivePipelineJobs(pipeline), false);
});

test('polls only for PENDING or PROCESSING jobs', () => {
    for (const status of ['PENDING', 'PROCESSING']) {
        const pipeline = normalizeProjectPipeline({ ...emptyPipeline(), jobs: [{
            jobId: 'job-active', stage: 'MODEL_GENERATION', status, safeErrorCode: null,
            attemptCount: 1, createdAt: timestamp, updatedAt: timestamp,
        }] }, 'project-1');
        assert.equal(hasActivePipelineJobs(pipeline), true);
    }
    for (const status of ['COMPLETED', 'FAILED', 'CANCELLED']) {
        const pipeline = normalizeProjectPipeline({ ...emptyPipeline(), jobs: [{
            jobId: 'job-done', stage: 'MODEL_GENERATION', status, safeErrorCode: null,
            attemptCount: 1, createdAt: timestamp, updatedAt: timestamp,
        }] }, 'project-1');
        assert.equal(hasActivePipelineJobs(pipeline), false);
    }
    assert.equal(PIPELINE_POLL_INTERVAL_MS, 8000);
    assert.equal(MAX_AUTOMATIC_PIPELINE_READS, 15);
});

test('maps provider transport unavailability to a clear customer-safe failure message', () => {
    assert.match(getPipelineJobFailureMessage({ status: 'FAILED', safeErrorCode: 'PROVIDER_UNAVAILABLE' }), /provider|nhà cung cấp/i);
});

test('polling decision stops at the configured budget or when the page is hidden', () => {
    const active = normalizeProjectPipeline({ ...emptyPipeline(), jobs: [{
        jobId: 'job-active', stage: 'MODEL_GENERATION', status: 'PROCESSING', safeErrorCode: null,
        attemptCount: 1, createdAt: timestamp, updatedAt: timestamp,
    }] }, 'project-1');
    assert.equal(shouldContinuePipelinePolling(active, 0, true), true);
    assert.equal(shouldContinuePipelinePolling(active, MAX_AUTOMATIC_PIPELINE_READS - 1, true), true);
    assert.equal(shouldContinuePipelinePolling(active, MAX_AUTOMATIC_PIPELINE_READS, true), false);
    assert.equal(shouldContinuePipelinePolling(active, 0, false), false);
    assert.equal(shouldContinuePipelinePolling(emptyPipeline(), 0, true), false);
});

test('renders only validated safe error codes and a neutral fallback', () => {
    assert.equal(getPipelineJobFailureMessage({ status: 'FAILED', safeErrorCode: 'PROVIDER_TIMEOUT' }), 'Mã lỗi: PROVIDER_TIMEOUT');
    assert.equal(getPipelineJobFailureMessage({ status: 'FAILED', safeErrorCode: 'SQL: private detail' }), 'Backend báo công việc thất bại.');
    assert.equal(getPipelineJobFailureMessage({ status: 'PROCESSING', safeErrorCode: null }), null);
});

test('classifies pipeline read errors without surfacing internal messages', () => {
    assert.equal(classifyPipelineReadError({ response: { status: 401 } }).phase, 'auth-required');
    for (const status of [403, 404]) assert.equal(classifyPipelineReadError({ response: { status } }).phase, 'unavailable');
    assert.equal(classifyPipelineReadError({ response: { status: 400, data: { code: 'FEATURE_DISABLED' } } }).phase, 'unavailable');
    assert.equal(classifyPipelineReadError({ response: { status: 409 } }).phase, 'error');
    assert.equal(classifyPipelineReadError({ response: { status: 429 } }).phase, 'error');
    assert.equal(classifyPipelineReadError({ response: { status: 503, data: { message: 'internal stack' } } }).message.includes('internal stack'), false);
    assert.equal(classifyPipelineReadError({ code: 'ERR_NETWORK' }).phase, 'error');
});

test('hides private Pipeline state when owner or confirmed project differs', () => {
    const state = { ownerKey: 'user-a:session-1', projectId: 'project-1', phase: 'ready', pipeline: populatedPipeline() };
    assert.equal(getProjectPipelineStateForOwner(state, 'user-a:session-1', 'project-1'), state);
    assert.equal(getProjectPipelineStateForOwner(state, 'user-b:session-2', 'project-1').pipeline, null);
    assert.equal(getProjectPipelineStateForOwner(state, 'user-a:session-1', 'project-2').pipeline, null);
    assert.equal(getProjectPipelineStateForOwner(state, 'user-a:session-1', '').pipeline, null);
});
