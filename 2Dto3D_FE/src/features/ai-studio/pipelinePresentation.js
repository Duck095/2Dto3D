import { normalizeDesignInputMode } from './inputMode.js';

export const PIPELINE_POLL_INTERVAL_MS = 8000;
export const MAX_AUTOMATIC_PIPELINE_READS = 15;

const PROJECT_STATUSES = new Set([
    'DRAFT', 'REFERENCES_QUEUED', 'REFERENCES_GENERATING', 'REFERENCES_REVIEW',
    'REFERENCES_APPROVED', 'MODEL_QUEUED', 'MODEL_GENERATING', 'MODEL_REVIEW', 'COMPLETED', 'FAILED', 'CANCELLED',
]);
const VERSION_STATUSES = new Set(['GENERATING', 'READY_FOR_REVIEW', 'APPROVED', 'CHANGES_REQUESTED', 'FAILED', 'CANCELLED']);
const JOB_STATUSES = new Set(['PENDING', 'PROCESSING', 'COMPLETED', 'FAILED', 'CANCELLED', 'UNKNOWN']);
const ACTIVE_JOB_STATUSES = new Set(['PENDING', 'PROCESSING']);
const OPERATION_TYPES = new Set(['MODEL_MESH', 'ANALYZE_PRINTABILITY', 'RETEXTURE', 'SPLIT', 'REPAIR']);
const OPERATION_STATUSES = new Set(['PENDING', 'PROCESSING', 'COMPLETED', 'FAILED', 'CANCELLED', 'UNKNOWN', 'EXPIRED_SOURCE_TASK']);
const PRINTABILITY_STATES = new Set(['CHECKING', 'PASS', 'NEEDS_FIX', 'FAIL', 'UNAVAILABLE']);

const STATUS_LABELS = {
    DRAFT: 'Bản nháp',
    REFERENCES_QUEUED: 'Đang chờ tạo ảnh tham chiếu',
    REFERENCES_GENERATING: 'Đang tạo ảnh tham chiếu',
    REFERENCES_REVIEW: 'Ảnh tham chiếu chờ duyệt',
    REFERENCES_APPROVED: 'Ảnh tham chiếu đã duyệt',
    MODEL_QUEUED: 'Đang chờ dựng model',
    MODEL_GENERATING: 'Đang dựng model',
    MODEL_REVIEW: 'Model chờ duyệt',
    COMPLETED: 'Đã hoàn tất',
    FAILED: 'Thất bại',
    CANCELLED: 'Đã hủy',
    GENERATING: 'Đang tạo',
    READY_FOR_REVIEW: 'Sẵn sàng để duyệt',
    APPROVED: 'Đã duyệt',
    CHANGES_REQUESTED: 'Được yêu cầu chỉnh sửa',
    PENDING: 'Đang chờ',
    PROCESSING: 'Đang xử lý',
    UNKNOWN: 'Đang đối soát kết quả',
};

const EMPTY_PIPELINE_STATE = Object.freeze({ ownerKey: null, projectId: '', phase: 'idle', pipeline: null, message: '' });

function isIdentifier(value) {
    return typeof value === 'string' && value.length > 0 && value.trim() === value;
}

function isTimestamp(value) {
    return typeof value === 'string' && value.trim() === value && value.length > 0 && Number.isFinite(Date.parse(value));
}

function isNullableIdentifier(value) {
    return value == null || isIdentifier(value);
}

function isNullableNonNegativeInteger(value) {
    return value == null || (Number.isSafeInteger(value) && value >= 0);
}

function isNullableSha256(value) {
    return value == null || (typeof value === 'string' && /^[0-9a-f]{64}$/i.test(value));
}

function normalizeReferenceVersion(version) {
    if (!version || typeof version !== 'object' || Array.isArray(version)
        || !isIdentifier(version.versionId)
        || !Number.isSafeInteger(version.versionNumber) || version.versionNumber < 1
        || !isIdentifier(version.status)
        || !Array.isArray(version.availableViews)
        || !version.availableViews.every(isIdentifier)
        || !isNullableIdentifier(version.parentVersionId)
        || !isTimestamp(version.createdAt)) return null;

    return {
        versionId: version.versionId,
        versionNumber: version.versionNumber,
        status: version.status,
        availableViews: [...version.availableViews],
        parentVersionId: version.parentVersionId,
        createdAt: version.createdAt,
    };
}

function normalizeModelVersion(version) {
    if (!version || typeof version !== 'object' || Array.isArray(version)
        || !isIdentifier(version.modelVersionId)
        || !Number.isSafeInteger(version.versionNumber) || version.versionNumber < 1
        || !isNullableIdentifier(version.referenceVersionId)
        || !isIdentifier(version.status)
        || !isNullableIdentifier(version.supersedesModelVersionId)
        || typeof version.artifactAvailable !== 'boolean'
        || !isTimestamp(version.createdAt)) return null;

    const normalized = {
        modelVersionId: version.modelVersionId,
        versionNumber: version.versionNumber,
        referenceVersionId: version.referenceVersionId,
        status: version.status,
        supersedesModelVersionId: version.supersedesModelVersionId,
        artifactAvailable: version.artifactAvailable,
        createdAt: version.createdAt,
    };
    if (version.splitEligible !== undefined) {
        if (typeof version.splitEligible !== 'boolean') return null;
        normalized.splitEligible = version.splitEligible;
    }
    if (version.splitIneligibleReason !== undefined) {
        if (version.splitIneligibleReason !== null && !isIdentifier(version.splitIneligibleReason)) return null;
        normalized.splitIneligibleReason = version.splitIneligibleReason;
    }
    if (version.partCount !== undefined || version.splitPartCount !== undefined) {
        if (version.partCount !== undefined && version.splitPartCount !== undefined
            && version.partCount !== version.splitPartCount) return null;
        const partCount = version.partCount !== undefined ? version.partCount : version.splitPartCount;
        if (!isNullableNonNegativeInteger(partCount)) return null;
        normalized.partCount = partCount ?? null;
    }
    if (version.parts !== undefined) {
        if (!Array.isArray(version.parts) || !version.parts.every((part) => part && typeof part.name === 'string'
            && typeof part.nodeName === 'string')) return null;
        normalized.parts = version.parts.map(({ name, nodeName }) => ({ name, nodeName }));
    }
    if (version.printability !== undefined && version.printability !== null) {
        const printability = version.printability;
        if (!printability || typeof printability !== 'object' || Array.isArray(printability)
            || !PRINTABILITY_STATES.has(printability.state)
            || !isNullableSha256(printability.artifactSha256)
            || (printability.report != null && (typeof printability.report !== 'object' || Array.isArray(printability.report)))
            || !isNullableIdentifier(printability.providerTaskReference)
            || (printability.safeErrorCode != null && normalizeSafeErrorCode(printability.safeErrorCode) === null)) return null;
        normalized.printability = {
            state: printability.state,
            report: printability.report ?? null,
            artifactSha256: printability.artifactSha256 ?? null,
            providerTaskReference: printability.providerTaskReference ?? null,
            safeErrorCode: printability.safeErrorCode ?? null,
        };
    } else if (version.printability === null) normalized.printability = null;
    return normalized;
}

function normalizeSafeErrorCode(value) {
    return typeof value === 'string' && /^[A-Z0-9][A-Z0-9_.-]{0,63}$/.test(value) ? value : null;
}

function normalizePipelineJob(job) {
    if (!job || typeof job !== 'object' || Array.isArray(job)
        || !isIdentifier(job.jobId)
        || !isIdentifier(job.stage)
        || !isIdentifier(job.status)
        || !Number.isSafeInteger(job.attemptCount) || job.attemptCount < 0
        || !isTimestamp(job.createdAt)
        || !isTimestamp(job.updatedAt)) return null;

    return {
        jobId: job.jobId,
        stage: job.stage,
        status: job.status,
        safeErrorCode: normalizeSafeErrorCode(job.safeErrorCode),
        attemptCount: job.attemptCount,
        createdAt: job.createdAt,
        updatedAt: job.updatedAt,
    };
}

function normalizeModelOperation(operation) {
    if (!operation || typeof operation !== 'object' || Array.isArray(operation)
        || !isIdentifier(operation.operationId)
        || !OPERATION_TYPES.has(operation.operationType)
        || !isNullableIdentifier(operation.sourceModelVersionId)
        || !isNullableIdentifier(operation.outputModelVersionId)
        || !OPERATION_STATUSES.has(operation.status)
        || !isNullableIdentifier(operation.providerTaskReference)
        || (operation.safeErrorCode != null && normalizeSafeErrorCode(operation.safeErrorCode) === null)
        || !isNullableNonNegativeInteger(operation.creditsReserved)
        || !isNullableNonNegativeInteger(operation.creditsConsumed)
        || !isNullableIdentifier(operation.reservationStatus)
        || !isTimestamp(operation.createdAt) || !isTimestamp(operation.updatedAt)) return null;
    return {
        operationId: operation.operationId,
        operationType: operation.operationType,
        sourceModelVersionId: operation.sourceModelVersionId ?? null,
        outputModelVersionId: operation.outputModelVersionId,
        status: operation.status,
        providerTaskReference: operation.providerTaskReference,
        safeErrorCode: operation.safeErrorCode ?? null,
        creditsReserved: operation.creditsReserved ?? null,
        creditsConsumed: operation.creditsConsumed ?? null,
        reservationStatus: operation.reservationStatus ?? null,
        createdAt: operation.createdAt,
        updatedAt: operation.updatedAt,
    };
}

function isKnownStatus(status, kind) {
    if (kind === 'project') return PROJECT_STATUSES.has(status);
    if (kind === 'reference' || kind === 'model') return VERSION_STATUSES.has(status);
    if (kind === 'job') return JOB_STATUSES.has(status);
    return false;
}

export function normalizeProjectPipeline(response, expectedProjectId) {
    const inputMode = response?.inputMode === undefined ? undefined : normalizeDesignInputMode(response.inputMode, 'upper');
    if (!response || typeof response !== 'object' || Array.isArray(response)
        || !isIdentifier(expectedProjectId)
        || response.projectId !== expectedProjectId
        || !isIdentifier(response.projectStatus)
        || (response.referenceProviderAvailable !== undefined && typeof response.referenceProviderAvailable !== 'boolean')
        || (response.modelProviderAvailable !== undefined && typeof response.modelProviderAvailable !== 'boolean')
        || !Array.isArray(response.referenceVersions)
        || !Array.isArray(response.modelVersions)
        || !Array.isArray(response.jobs)
        || (response.inputMode !== undefined && !inputMode)
        || (response.operations !== undefined && !Array.isArray(response.operations))) return null;

    const referenceVersions = response.referenceVersions.map(normalizeReferenceVersion);
    const modelVersions = response.modelVersions.map(normalizeModelVersion);
    const jobs = response.jobs.map(normalizePipelineJob);
    const operations = (response.operations || []).map(normalizeModelOperation);
    if (referenceVersions.includes(null) || modelVersions.includes(null) || jobs.includes(null) || operations.includes(null)) return null;
    if (new Set(referenceVersions.map((version) => version.versionNumber)).size !== referenceVersions.length
        || new Set(modelVersions.map((version) => version.versionNumber)).size !== modelVersions.length) return null;

    // Keep unrecognized Backend states as data, but label them neutrally in the UI.
    const normalized = {
        projectId: response.projectId,
        projectStatus: response.projectStatus,
        // Older TEST backends may omit these additive fields. Missing state is unavailable, never enabled.
        referenceProviderAvailable: response.referenceProviderAvailable === true,
        modelProviderAvailable: response.modelProviderAvailable === true,
        referenceVersions: [...referenceVersions].sort((left, right) => left.versionNumber - right.versionNumber),
        modelVersions: [...modelVersions].sort((left, right) => left.versionNumber - right.versionNumber),
        jobs,
    };
    if (inputMode !== undefined) normalized.inputMode = inputMode;
    if (response.operations !== undefined) normalized.operations = operations;
    if (response.finalDesign !== undefined) {
        const finalDesign = response.finalDesign;
        if (finalDesign === null) normalized.finalDesign = null;
        else if (!finalDesign || typeof finalDesign !== 'object' || Array.isArray(finalDesign)
            || !isIdentifier(finalDesign.modelVersionId)
            || (finalDesign.printabilityState != null && !PRINTABILITY_STATES.has(finalDesign.printabilityState))
            || !isNullableSha256(finalDesign.artifactSha256)
            || (finalDesign.finalizedAt != null && !isTimestamp(finalDesign.finalizedAt))) return null;
        else normalized.finalDesign = {
            modelVersionId: finalDesign.modelVersionId,
            printabilityState: finalDesign.printabilityState ?? null,
            artifactSha256: finalDesign.artifactSha256 ?? null,
            finalizedAt: finalDesign.finalizedAt ?? null,
            productionEligible: finalDesign.productionEligible === true,
            productionReadiness: typeof finalDesign.productionReadiness === 'string'
                ? finalDesign.productionReadiness : 'NOT_A_MANUFACTURING_CLEARANCE',
        };
    }
    return normalized;
}

export function getDefaultModelVersion(modelVersions) {
    if (!Array.isArray(modelVersions) || modelVersions.length === 0) return null;
    return [...modelVersions].reverse().find((version) => version?.artifactAvailable === true)
        || modelVersions.at(-1)
        || null;
}

export function getPipelineStatusLabel(status, kind) {
    if (!isKnownStatus(status, kind)) return 'Trạng thái chưa nhận diện';
    return STATUS_LABELS[status] || 'Trạng thái chưa nhận diện';
}

export function hasActivePipelineJobs(pipeline) {
    return (Array.isArray(pipeline?.jobs) && pipeline.jobs.some((job) => ACTIVE_JOB_STATUSES.has(job?.status)))
        || (Array.isArray(pipeline?.operations) && pipeline.operations.some((operation) => ACTIVE_JOB_STATUSES.has(operation?.status)));
}

export function getReferenceGenerationBlockReason(confirmedProjectId, pipeline) {
    if (!confirmedProjectId || !Array.isArray(pipeline?.referenceVersions) || pipeline.referenceVersions.length === 0) return null;
    const latestReferenceJob = [...(pipeline.jobs || [])].reverse()
        .find((job) => job?.stage === 'REFERENCE_IMAGE');
    const latestReference = pipeline.referenceVersions.at(-1);
    const referenceGenerationIsActive = ['REFERENCES_QUEUED', 'REFERENCES_GENERATING'].includes(pipeline.projectStatus)
        || ['PENDING', 'PROCESSING'].includes(latestReferenceJob?.status)
        || latestReference?.status === 'GENERATING';
    if (referenceGenerationIsActive) {
        return 'Project này đã xếp hàng hoặc đang xử lý yêu cầu tạo ảnh tham chiếu. Không gửi lại; hãy theo dõi trạng thái trong Pipeline/History.';
    }
    return 'Để tạo revision, hãy chọn một phiên bản ảnh tham chiếu trong lịch sử và dùng thao tác tạo bộ bốn ảnh mới.';
}

export function canRetryReferenceGeneration(projectStatus, latestJob) {
    return projectStatus === 'FAILED'
        && latestJob?.stage === 'REFERENCE_IMAGE'
        && ['FAILED', 'CANCELLED'].includes(latestJob.status);
}

export function shouldContinuePipelinePolling(pipeline, automaticReadCount, pageVisible = true) {
    return pageVisible
        && hasActivePipelineJobs(pipeline)
        && Number.isSafeInteger(automaticReadCount)
        && automaticReadCount >= 0
        && automaticReadCount < MAX_AUTOMATIC_PIPELINE_READS;
}

export function getPipelineJobFailureMessage(job) {
    if (job?.status !== 'FAILED') return null;
    const safeErrorCode = normalizeSafeErrorCode(job.safeErrorCode);
    if (safeErrorCode === 'PROVIDER_UNAVAILABLE') return 'Nhà cung cấp AI hiện tạm thời không khả dụng; công việc chưa được xác nhận hoàn tất.';
    return safeErrorCode ? `Mã lỗi: ${safeErrorCode}` : 'Backend báo công việc thất bại.';
}

export function classifyPipelineReadError(error) {
    const status = error?.response?.status;
    const code = error?.response?.data?.code;
    if (status === 401) {
        return { phase: 'auth-required', message: 'Phiên đăng nhập cần được xác thực lại trước khi đọc Pipeline.' };
    }
    if (status === 403 || status === 404 || code === 'FEATURE_DISABLED') {
        return { phase: 'unavailable', message: 'Pipeline chưa khả dụng hoặc tài khoản hiện không có quyền đọc.' };
    }
    return { phase: 'error', message: 'Chưa đọc được trạng thái Pipeline từ Backend. Bạn có thể thử đọc lại.' };
}

export function getProjectPipelineStateForOwner(state, ownerKey, projectId) {
    if (state?.ownerKey === ownerKey && state?.projectId === projectId && isIdentifier(projectId)) return state;
    return { ...EMPTY_PIPELINE_STATE, ownerKey, projectId: isIdentifier(projectId) ? projectId : '' };
}
