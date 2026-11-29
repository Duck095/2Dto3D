const PRINTABILITY_STATES = new Set(['CHECKING', 'PASS', 'NEEDS_FIX', 'FAIL', 'UNAVAILABLE']);
const PAID_OPERATIONS = new Set(['RETEXTURE', 'SPLIT', 'REPAIR']);
export const DEFAULT_AUTO_SPLIT_INSTRUCTION = 'Automatically separate the model into distinct logical parts while preserving the assembled design.';

export function validateModelOperationInstructions(operationType, splitMode, instructions, hasStyleImage = false, hasShopPaletteColor = false) {
    const value = typeof instructions === 'string' ? instructions.trim() : '';
    if (operationType === 'RETEXTURE') {
        if (hasStyleImage || hasShopPaletteColor) return null;
        if (!value) return 'Nhập mô tả phối màu hoặc chọn ảnh phong cách.';
        return value.length <= 800 ? null : 'Mô tả phối màu tối đa 800 ký tự.';
    }
    if (operationType === 'SPLIT') {
        if (!['auto', 'by_parts', 'by_color'].includes(splitMode)) return 'Chọn phương thức tách hợp lệ.';
        if (splitMode === 'auto') return null;
        if (!value) return 'Nhập phần hoặc vùng màu cần tách.';
        return value.length <= 600 ? null : 'Mô tả phần cần tách tối đa 600 ký tự.';
    }
    return null;
}

export function getConfirmedSplitPreviewParts(modelVersion, operations) {
    if (!modelVersion?.artifactAvailable || !Array.isArray(modelVersion.parts) || !Array.isArray(operations)) return [];
    if (!isConfirmedSplitOutput(modelVersion, operations)) return [];
    return modelVersion.parts.filter((part) => typeof part?.name === 'string' && part.name.trim()
        && typeof part?.nodeName === 'string' && part.nodeName.trim())
        .map(({ name, nodeName }) => ({ name: name.trim(), nodeName: nodeName.trim() }));
}

export function isConfirmedSplitOutput(modelVersion, operations) {
    return modelVersion?.artifactAvailable === true && typeof modelVersion.modelVersionId === 'string'
        && Array.isArray(operations) && operations.some((operation) => operation?.operationType === 'SPLIT'
            && operation.status === 'COMPLETED'
            && operation.outputModelVersionId === modelVersion.modelVersionId);
}

const PRINTABILITY_LABELS = Object.freeze({
    CHECKING: { label: 'Đang kiểm tra', kind: 'pending', canRepair: false },
    PASS: { label: 'Đạt kiểm tra sơ bộ', kind: 'success', canRepair: false },
    NEEDS_FIX: { label: 'Cần khắc phục', kind: 'warning', canRepair: true },
    FAIL: { label: 'Không đạt', kind: 'error', canRepair: true },
    UNAVAILABLE: { label: 'Chưa thể kiểm tra', kind: 'neutral', canRepair: false },
});

const OPERATION_STATUS_LABELS = Object.freeze({
    PENDING: 'Đang chờ xử lý',
    PROCESSING: 'Đang xử lý',
    COMPLETED: 'Hoàn tất',
    FAILED: 'Không hoàn tất',
    CANCELLED: 'Đã hủy',
    UNKNOWN: 'Đang đối soát kết quả',
    EXPIRED_SOURCE_TASK: 'Nguồn Meshy đã hết hạn; không thể tiếp tục thao tác này',
});

const OPERATION_TYPE_LABELS = Object.freeze({
    MODEL_MESH: 'Tạo model 3D',
    ANALYZE_PRINTABILITY: 'Phân tích khả năng in',
    RETEXTURE: 'Đổi texture',
    SPLIT: 'Tách model',
    REPAIR: 'Sửa model',
});

export function getOperationTypeLabel(operationType) {
    return OPERATION_TYPE_LABELS[operationType] || 'Thao tác model';
}

export function getPrintabilityPresentation(result, artifactSha256) {
    const state = PRINTABILITY_STATES.has(result?.state) ? result.state : 'UNAVAILABLE';
    const matchesArtifact = typeof artifactSha256 === 'string'
        && /^[0-9a-f]{64}$/i.test(artifactSha256)
        && typeof result?.artifactSha256 === 'string'
        && result.artifactSha256.toLowerCase() === artifactSha256.toLowerCase();
    const visibleState = matchesArtifact ? state : 'UNAVAILABLE';
    return { state: visibleState, ...PRINTABILITY_LABELS[visibleState], canRepair: visibleState === 'NEEDS_FIX' || visibleState === 'FAIL' };
}

export function getModelOperationAvailability(operationType, model, artifactState, printability, options = {}) {
    if (!PAID_OPERATIONS.has(operationType)) return { enabled: false, requiresConfirmation: false, reason: 'Thao tác chưa được hỗ trợ.' };
    if (options.hasActiveWork === true) return { enabled: false, requiresConfirmation: true, reason: 'Đang có công việc chưa kết thúc trên Pipeline; chờ trạng thái được xác nhận trước khi gửi thao tác khác.' };
    if (!model?.artifactAvailable || artifactState?.phase !== 'ready') {
        return { enabled: false, requiresConfirmation: true, reason: 'Cần tải và xác minh model trước khi tiếp tục.' };
    }
    if (operationType === 'REPAIR' && !printability?.canRepair) {
        return { enabled: false, requiresConfirmation: true, reason: 'Chỉ đề xuất sửa chữa khi kiểm tra sơ bộ phát hiện vấn đề.' };
    }
    if (operationType === 'SPLIT') {
        if (model.splitEligible !== true) {
            return { enabled: false, requiresConfirmation: true, reason: 'Nguồn Meshy chưa được xác minh còn hợp lệ để tách.' };
        }
        if (options.splitMode === 'by_color' && !['IMAGE', 'MULTI'].includes(options.inputMode)) {
            return { enabled: false, requiresConfirmation: true, reason: 'Tách theo vùng màu chỉ hỗ trợ thiết kế IMAGE hoặc MULTI.' };
        }
    }
    return { enabled: true, requiresConfirmation: true, reason: null };
}

export function getOperationStatusLabel(status, safeErrorCode) {
    if (typeof safeErrorCode === 'string' && /(UNKNOWN|INDETERMINATE)/.test(safeErrorCode)) {
        return 'Chưa xác định kết quả provider · đang đối soát, không gửi lại';
    }
    return OPERATION_STATUS_LABELS[status] || 'Trạng thái chưa nhận diện';
}

export function getOperationCreditSummary(operation) {
    const reserved = operation?.creditsReserved;
    const consumed = operation?.creditsConsumed;
    const reserveSummary = Number.isSafeInteger(reserved) && reserved >= 0
        ? reserved > 0 ? `Đã giữ ${reserved} credits` : 'Không phát sinh credits'
        : 'Chưa có dữ liệu reservation';
    const consumedSummary = Number.isSafeInteger(consumed) && consumed >= 0
        ? `Đã dùng ${consumed}`
        : 'Chưa có dữ liệu credits tiêu thụ';
    return `${reserveSummary} · ${consumedSummary}`;
}

export function getOperationRetentionMessage(operation) {
    if ((typeof operation?.safeErrorCode === 'string' && operation.safeErrorCode.includes('SOURCE_TASK_EXPIRED'))
        || operation?.status === 'EXPIRED_SOURCE_TASK') {
        return OPERATION_STATUS_LABELS.EXPIRED_SOURCE_TASK;
    }
    return null;
}
