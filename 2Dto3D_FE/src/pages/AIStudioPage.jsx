import { lazy, Suspense, useState, useRef, useEffect, useLayoutEffect, useReducer, useCallback } from 'react';
import { useBlocker, useLocation, useNavigate } from 'react-router-dom';
import { useAuth } from '../context/AuthContext';
import { approveAIStudioProjectModel, approveAIStudioProjectReference, createAIStudioProject, createAIStudioModelOperation, discardAIStudioProjectConversation, finalizeAIStudioDesign, generateAIStudioProjectModel, generateAIStudioProjectReferences, getAIGeneration, getAIGenerationHistory, getAIStudioColorPalette, getAIStudioProject, getAIStudioProjectHistory, getAIStudioProjectInputContent, getAIStudioProjectModelArtifact, getAIStudioProjectModelPrintReadiness, getAIStudioProjectPipeline, getAIStudioProjectReferenceView, getAIStudioProjectTimeline, updateAIStudioProjectConversation } from '../services/aiStudioService';
import { API_ROUTES } from '../config/apiRoutes.js';
import { config } from '../app/config.js';
import { getStudioInputMode } from '../features/ai-studio/inputMode';
import { createGenerationResultsState, generationResultsReducer, generationSubmissionReducer, getGenerationOwnerKey, getGenerationResultsForOwner, initialGenerationSubmissionState, resolveGenerationResponse } from '../features/ai-studio/generationPresentation';
import { buildImageDesignProjectRequest, buildMultiDesignProjectRequest, buildTextDesignProjectRequest, claimDesignProjectSave, classifyDesignProjectIdempotencyRecord, classifyDesignProjectRequestError, createDesignProjectIdempotencyRecord, createMultiDesignProjectIdempotencyRecord, getCreatedDesignProjectId, getDesignProjectStateForOwner, getImageContentSha256, getMultiDesignProjectRequestFingerprint, hasMatchingProjectInputBlob, parseDesignProjectIdempotencyRecord, releaseDesignProjectSave, resolveDesignProject } from '../features/ai-studio/projectPresentation.js';
import { classifyPipelineReadError, getDefaultModelVersion, getPipelineJobFailureMessage, getPipelineStatusLabel, getProjectPipelineStateForOwner, getReferenceGenerationBlockReason, hasActivePipelineJobs, MAX_AUTOMATIC_PIPELINE_READS, normalizeProjectPipeline, PIPELINE_POLL_INTERVAL_MS, shouldContinuePipelinePolling } from '../features/ai-studio/pipelinePresentation.js';
import { classifyProjectHistoryError, getProjectHistoryStateForOwner, mergeDesignProjectHistoryPages, normalizeDesignProjectHistoryPage, PROJECT_HISTORY_PAGE_SIZE } from '../features/ai-studio/projectHistoryPresentation.js';
import { getOrCreateDesignCommandKey, markDesignCommandKeyOutcome } from '../features/ai-studio/designCommandIdempotency.js';
import { buildAIStudioDraftSnapshot, buildPersistedAIStudioDraftSnapshot, buildReferenceRevisionCommand, classifyConversationLifecycle, getReferenceRevisionEligibility, shouldProtectConversationExit } from '../features/ai-studio/conversationLifecycle.js';
import { getDesignReferenceViewMetadata, getReferenceViewSetIssue, hasCompleteReferenceViewSlots, normalizeProjectTimeline, validateDesignModelArtifactBlob, validateDesignReferenceImageBlob } from '../features/ai-studio/projectWorkflowPresentation.js';
import { normalizeAIStudioPrintReadiness } from '../features/ai-studio/printReadinessPresentation.js';
import { getConfirmedSplitPreviewParts, isConfirmedSplitOutput } from '../features/ai-studio/modelOperationsPresentation.js';
import { validateStudioImage } from '../features/ai-studio/uploadValidation';
import { initialViewerCustomizationState, viewerCustomizationReducer } from '../features/ai-studio/studioPresentation.js';
import AIStudioWorkspace from './AIStudioWorkspace.jsx';
import './ai-studio.css';

const ThreeDViewer = lazy(() => import('../components/ThreeDViewer'));
const BACKEND_PROJECT_STATUSES = new Set([
    'DRAFT', 'REFERENCES_QUEUED', 'REFERENCES_GENERATING', 'REFERENCES_REVIEW',
    'REFERENCES_APPROVED', 'MODEL_QUEUED', 'MODEL_GENERATING', 'MODEL_REVIEW', 'COMPLETED', 'FAILED',
]);

function isBackendUuid(value) {
    return typeof value === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
}

function getWorkflowCommandErrorMessage(error) {
    const status = error?.response?.status;
    if (status === 401) return 'Phiên đăng nhập cần được xác thực lại trước khi thao tác.';
    if (status === 403) return 'Tài khoản hiện không có quyền thực hiện thao tác này.';
    if (status === 404) return 'Project hoặc phiên bản không còn khả dụng.';
    if (status === 409) return 'Pipeline đã thay đổi hoặc phiên bản đã cũ. Đã đọc lại trạng thái Backend; hãy chọn phiên bản hiện tại trước khi thử lại.';
    if (status === 422) return 'Backend từ chối dữ liệu thao tác. Kiểm tra lại nội dung và trạng thái phiên bản.';
    if (status === 429) return 'Backend đang giới hạn lượt sử dụng. Lệnh chưa được xác nhận; hãy thử lại cùng thao tác sau.';
    if (status >= 500) return 'Backend chưa xác nhận kết quả thao tác. Giữ nguyên nội dung và thử lại để dùng lại cùng Idempotency-Key.';
    if (status) return 'Backend từ chối thao tác. Trạng thái thực tế đã được đọc lại.';
    return 'Mất kết nối trước khi xác nhận thao tác. Thử lại cùng nội dung để dùng lại cùng Idempotency-Key.';
}

function getPrintReadinessErrorMessage(error) {
    const status = error?.response?.status;
    if (status === 401) return 'Phiên đăng nhập cần được xác thực lại trước khi kiểm tra điều kiện chuẩn bị in.';
    if (status === 403) return 'Tài khoản hiện không có quyền đọc điều kiện chuẩn bị in.';
    if (status === 404) return 'Project hoặc model version không còn khả dụng để kiểm tra.';
    return 'Chưa đọc được điều kiện chuẩn bị in từ Backend. Bạn có thể thử lại.';
}

const POLL_DELAYS_MS = [500, 800, 1200, 1800, 2500, 3500, 5000];

function createIdempotencyKey() {
    return globalThis.crypto?.randomUUID?.()
        || `studio-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

function getProjectErrorMessage(error, operation) {
    const classification = classifyDesignProjectRequestError(error);
    if (classification.code === 'unauthenticated') return 'Phiên đăng nhập không còn hợp lệ. Vui lòng đăng nhập lại rồi thử tiếp.';
    if (classification.code === 'forbidden') return 'Tài khoản hiện tại không có quyền truy cập dự án này.';
    if (classification.outcome === 'indeterminate') {
        return operation === 'save'
            ? 'Chưa xác định được Backend đã lưu dự án hay chưa. Có thể gửi lại an toàn bằng cùng khóa idempotency.'
            : 'Chưa tải được dự án từ Backend. Vui lòng thử đọc lại.';
    }
    const backendMessage = error?.response?.data?.message;
    if (typeof backendMessage === 'string' && backendMessage.trim()) return backendMessage;
    return operation === 'save'
        ? 'Backend đã từ chối lưu dự án. Kiểm tra lựa chọn rồi thử lại.'
        : 'Backend không trả về dự án hợp lệ.';
}

function getErrorMessage(error) {
    const response = error?.response?.data;
    if (typeof response?.message === 'string' && response.message.trim()) return response.message;
    if (response?.code === 'FEATURE_DISABLED') return 'AI Studio chưa được bật cho môi trường này.';
    if (response?.code === 'AI_PROVIDER_NOT_CONFIGURED') return 'Backend chưa được cấu hình nhà cung cấp AI.';
    if (error?.response?.status === 401) return 'Vui lòng đăng nhập để tạo và xem mô hình của bạn.';
    return error instanceof Error && error.message
        ? error.message
        : 'Không thể kết nối với dịch vụ tạo mô hình. Vui lòng thử lại.';
}

function waitForPoll(delayMs, signal) {
    return new Promise((resolve, reject) => {
        if (signal.aborted) {
            reject(new DOMException('Request aborted', 'AbortError'));
            return;
        }
        const timer = window.setTimeout(resolve, delayMs);
        signal.addEventListener('abort', () => {
            window.clearTimeout(timer);
            reject(new DOMException('Request aborted', 'AbortError'));
        }, { once: true });
    });
}

function getProjectInputExtension(mimeType) {
    if (mimeType === 'image/png') return 'png';
    if (mimeType === 'image/jpeg') return 'jpg';
    if (mimeType === 'image/webp') return 'webp';
    return null;
}

async function restoreProjectInputFile(projectId, input, signal) {
    const extension = getProjectInputExtension(input.mimeType);
    if (!extension) throw new Error('Unsupported project input type.');
    const content = await getAIStudioProjectInputContent(projectId, input.inputId, { signal });
    if (!hasMatchingProjectInputBlob(content, input)) throw new Error('Project input content did not match its metadata.');
    const file = new File([content], `project-${input.order + 1}.${extension}`, { type: input.mimeType });
    const sha256 = await getImageContentSha256(file);
    if (sha256 !== input.sha256) throw new Error('Project input content failed integrity validation.');
    return { file, sha256 };
}

function readStoredProjectRequest(accountKey, memoryRecords) {
    if (!accountKey) return { classification: 'none', record: null };
    if (memoryRecords.has(accountKey)) {
        const record = memoryRecords.get(accountKey);
        return { classification: classifyDesignProjectIdempotencyRecord(record), record };
    }
    try {
        return parseDesignProjectIdempotencyRecord(window.sessionStorage.getItem(`2dto3d.ai-studio.project-idempotency:${accountKey}`));
    } catch {
        return { classification: 'unknown', record: null };
    }
}

function getProjectReconciliationMessage(classification) {
    if (classification === 'legacy-multi-v2') {
        return 'Lượt lưu MULTI cũ có thể còn lưu ý tưởng thô trong sessionStorage. Hãy đối chiếu thủ công; dữ liệu chưa được tự xóa.';
    }
    if (classification === 'legacy-fnv') {
        return 'Lượt lưu cũ dùng fingerprint 32-bit nên chưa thể xác minh an toàn. Cần đối chiếu thủ công trước khi thử lại MULTI.';
    }
    return 'Không thể xác minh bản ghi idempotency đã lưu. Yêu cầu chưa được gửi; cần đối chiếu thủ công trước khi tiếp tục.';
}

/* ═══════════════════════════════════════════════════════════
   AI STUDIO PAGE
   ═══════════════════════════════════════════════════════════ */
export default function AIStudioPage() {
    const location = useLocation();
    const navigate = useNavigate();
    const { user, sessionVersion, isLoading: authLoading } = useAuth();
    const persistedGenerationOwnerKey = getGenerationOwnerKey(user);
    const generationOwnerKey = persistedGenerationOwnerKey ?? (user ? `session-${sessionVersion}` : 'anonymous');
    const generationSessionKey = `${generationOwnerKey}:session-${sessionVersion}`;
    const editDraft = location.state?.modelEditDraft;
    const [inputMode, setInputMode] = useState(() => getStudioInputMode(location.search, editDraft));
    const [style, setStyle] = useState('Realistic');
    const [productType, setProductType] = useState(null);
    const [keychainVariant, setKeychainVariant] = useState('ordinary');
    const [textPrompt, setTextPrompt] = useState(editDraft?.prompt || '');
    const [generationSubmission, dispatchGeneration] = useReducer(generationSubmissionReducer, initialGenerationSubmissionState);
    const [generationResults, dispatchGenerationResults] = useReducer(
        generationResultsReducer,
        generationSessionKey,
        createGenerationResultsState,
    );
    const { isGenerated, selectedGeneration, history: sessionHistory } = getGenerationResultsForOwner(generationResults, generationSessionKey);
    const [viewerCustomization, dispatchViewerCustomization] = useReducer(viewerCustomizationReducer, initialViewerCustomizationState);
    const { partColors, modelColor, modelScale } = viewerCustomization;
    const [uploadedImg, setUploadedImg] = useState(editDraft?.imageDataUrl || null);
    const [uploadedFile, setUploadedFileState] = useState(null);
    const [imageContentSha256, setImageContentSha256] = useState(null);
    const [isPreparingImage, setIsPreparingImage] = useState(false);
    const [uploadError, setUploadError] = useState('');
    const [multiViews, setMultiViews] = useState({});
    const [extraViewSlots, setExtraViewSlots] = useState([]);
    const [multiUploadError, setMultiUploadError] = useState('');
    const [pendingMultiHashes, setPendingMultiHashes] = useState(0);

    useEffect(() => {
        const nextInputMode = getStudioInputMode(location.search, editDraft);
        if (nextInputMode !== inputMode) updateProjectInput(setInputMode, nextInputMode);
    }, [location.search, editDraft]);
    const [pendingOwnerReadyKey, setPendingOwnerReadyKey] = useState(undefined);
    const [activeJobId, setActiveJobId] = useState(null);
    const uploadedObjectUrlRef = useRef(null);
    const multiViewsRef = useRef({});
    const multiObjectUrlsRef = useRef(new Set());
    const multiHashTasksRef = useRef(new Map());
    const multiHashTaskIdRef = useRef(0);
    const uploadFingerprintTaskRef = useRef(0);
    const localProjectIdRef = useRef(null);
    const localProjectImageSha256Ref = useRef(null);
    const localProjectMultiFingerprintRef = useRef(null);
    const [generationMessageOwnerKey, setGenerationMessageOwnerKey] = useState(generationSessionKey);
    const [genError, setGenError] = useState('');
    const [genStatus, setGenStatus] = useState('');
    const generationRequestRef = useRef(null);
    const projectCreateRequestRef = useRef(null);
    const projectReadRequestRef = useRef(null);
    const pipelineReadRequestRef = useRef(null);
    const pipelineGenerationRef = useRef(0);
    const projectInFlightOwnersRef = useRef(new Set());
    const projectIdempotencyKeysRef = useRef(new Map());
    const projectInputRevisionRef = useRef(0);
    const projectOwnerKeyRef = useRef(generationSessionKey);
    const previousProjectOwnerKeyRef = useRef(persistedGenerationOwnerKey);
    projectOwnerKeyRef.current = generationSessionKey;
    const [projectSavingOwnerKey, setProjectSavingOwnerKey] = useState(null);
    const [projectReadRevision, setProjectReadRevision] = useState(0);
    const [projectState, setProjectState] = useState({ ownerKey: null, phase: 'idle', projectId: '', project: null, message: '' });
    const [exitError, setExitError] = useState('');
    const exitContinueButtonRef = useRef(null);
    const exitNavigationBypassRef = useRef(false);
    const [projectHistoryState, setProjectHistoryState] = useState({ ownerKey: null, phase: 'idle', items: [], page: -1, size: PROJECT_HISTORY_PAGE_SIZE, totalElements: 0, totalPages: 0, last: true, loadingMore: false, message: '', pageError: '' });
    const [projectHistoryReloadRevision, setProjectHistoryReloadRevision] = useState(0);
    const [legacyHistoryReloadRevision, setLegacyHistoryReloadRevision] = useState(0);
    const [legacyHistoryState, setLegacyHistoryState] = useState({ ownerKey: null, phase: 'idle', message: '' });
    const projectHistoryStateRef = useRef(projectHistoryState);
    const projectHistoryOwnerKeyRef = useRef(generationSessionKey);
    const projectHistoryInitialRequestRef = useRef(null);
    const projectHistoryPageRequestRef = useRef(null);
    const projectHistoryPageInFlightRef = useRef(null);
    projectHistoryStateRef.current = projectHistoryState;
    projectHistoryOwnerKeyRef.current = generationSessionKey;
    const visibleProjectHistoryState = getProjectHistoryStateForOwner(projectHistoryState, generationSessionKey);
    const visibleLegacyHistoryState = legacyHistoryState.ownerKey === generationSessionKey
        ? legacyHistoryState : { ownerKey: generationSessionKey, phase: 'idle', message: '' };
    const projectIdFromUrl = new URLSearchParams(location.search).get('projectId')?.trim() || '';
    const newConversationKey = new URLSearchParams(location.search).get('newChat')?.trim() || '';
    const projectIdFromUrlRef = useRef(projectIdFromUrl);
    projectIdFromUrlRef.current = projectIdFromUrl;
    const [pipelineReadRevision, setPipelineReadRevision] = useState(0);
    const [pipelineState, setPipelineState] = useState({ ownerKey: null, projectId: '', phase: 'idle', pipeline: null, message: '', automaticReadCount: 0, pollingStopped: null });
    const [selectedReferenceVersionId, setSelectedReferenceVersionId] = useState('');
    const [selectedModelVersionId, setSelectedModelVersionId] = useState('');
    const [referenceViewState, setReferenceViewState] = useState({ ownerKey: null, projectId: '', versionId: '', phase: 'idle', items: [], message: '' });
    const [modelArtifactState, setModelArtifactState] = useState({ ownerKey: null, projectId: '', modelVersionId: '', phase: 'idle', url: '', viewerUrl: '', message: '' });
    const modelArtifactStateRef = useRef(modelArtifactState);
    modelArtifactStateRef.current = modelArtifactState;
    const [timelineState, setTimelineState] = useState({ ownerKey: null, projectId: '', phase: 'idle', timeline: null, message: '' });
    const [timelineReadRevision, setTimelineReadRevision] = useState(0);
    const [printReadinessState, setPrintReadinessState] = useState({ ownerKey: null, projectId: '', modelVersionId: '', phase: 'idle', data: null, message: '' });
    const [printReadinessReadRevision, setPrintReadinessReadRevision] = useState(0);
    const [workflowCommandState, setWorkflowCommandState] = useState({ ownerKey: null, projectId: '', phase: 'idle', operation: '', message: '' });
    const [shopColorPaletteState, setShopColorPaletteState] = useState({ ownerKey: null, projectId: '', phase: 'idle', colors: [], message: '' });
    const workflowMutationRequestRef = useRef(null);
    const workflowMutationInFlightRef = useRef(false);
    const colorPaletteRequestRef = useRef(null);
    const referenceStartInFlightRef = useRef(false);
    const selectedReferenceVersionIdRef = useRef(selectedReferenceVersionId);
    const selectedModelVersionIdRef = useRef(selectedModelVersionId);
    const isSavingProject = projectSavingOwnerKey === generationSessionKey;
    const visibleProjectState = getDesignProjectStateForOwner(projectState, generationSessionKey);
    const visibleProject = visibleProjectState.project;
    const isProjectAuthenticated = Boolean(user && persistedGenerationOwnerKey && !authLoading);
    const confirmedProjectId = isProjectAuthenticated
        && visibleProjectState.phase === 'loaded'
        && visibleProject?.projectId === projectIdFromUrl
        ? visibleProject.projectId
        : '';
    const visiblePipelineState = getProjectPipelineStateForOwner(pipelineState, generationSessionKey, confirmedProjectId);
    const visiblePipeline = visiblePipelineState.pipeline;
    const referenceVersions = visiblePipeline?.referenceVersions || [];
    const modelVersions = visiblePipeline?.modelVersions || [];
    const latestReferenceVersion = referenceVersions.at(-1) || null;
    const latestModelVersion = modelVersions.at(-1) || null;
    const approvedModelVersionId = modelVersions.find((version) => version.status === 'APPROVED')?.modelVersionId || '';
    const selectedReferenceVersion = referenceVersions.find((version) => version.versionId === selectedReferenceVersionId)
        || (!selectedReferenceVersionId ? latestReferenceVersion : null);
    const selectedModelVersion = modelVersions.find((version) => version.modelVersionId === selectedModelVersionId)
        || (!selectedModelVersionId ? getDefaultModelVersion(modelVersions) : null);
    const selectedSplitPreviewParts = getConfirmedSplitPreviewParts(selectedModelVersion, visiblePipeline?.operations);
    const selectedIsConfirmedSplitOutput = isConfirmedSplitOutput(selectedModelVersion, visiblePipeline?.operations);
    selectedReferenceVersionIdRef.current = selectedReferenceVersion?.versionId || '';
    selectedModelVersionIdRef.current = selectedModelVersion?.modelVersionId || '';
    const visibleReferenceViewState = referenceViewState.ownerKey === generationSessionKey
        && referenceViewState.projectId === confirmedProjectId
        && referenceViewState.versionId === selectedReferenceVersion?.versionId
        ? referenceViewState
        : { ownerKey: generationSessionKey, projectId: confirmedProjectId, versionId: selectedReferenceVersion?.versionId || '', phase: 'idle', items: [], message: '' };
    const visibleModelArtifactState = modelArtifactState.ownerKey === generationSessionKey
        && modelArtifactState.projectId === confirmedProjectId
        && modelArtifactState.modelVersionId === selectedModelVersion?.modelVersionId
        ? modelArtifactState
        : { ownerKey: generationSessionKey, projectId: confirmedProjectId, modelVersionId: selectedModelVersion?.modelVersionId || '', phase: 'idle', url: '', viewerUrl: '', sha256: '', message: '' };
    const visiblePrintReadinessState = printReadinessState.ownerKey === generationSessionKey
        && printReadinessState.projectId === confirmedProjectId
        && printReadinessState.modelVersionId === selectedModelVersion?.modelVersionId
        ? printReadinessState
        : { ownerKey: generationSessionKey, projectId: confirmedProjectId, modelVersionId: selectedModelVersion?.modelVersionId || '', phase: 'idle', data: null, message: '' };
    const visibleTimelineState = timelineState.ownerKey === generationSessionKey && timelineState.projectId === confirmedProjectId
        ? timelineState
        : { ownerKey: generationSessionKey, projectId: confirmedProjectId, phase: 'idle', timeline: null, message: '' };
    const visibleWorkflowCommandState = workflowCommandState.ownerKey === generationSessionKey && workflowCommandState.projectId === confirmedProjectId
        ? workflowCommandState
        : { ownerKey: generationSessionKey, projectId: confirmedProjectId, phase: 'idle', operation: '', message: '' };
    const visibleShopColorPaletteState = shopColorPaletteState.ownerKey === generationSessionKey && shopColorPaletteState.projectId === confirmedProjectId
        ? shopColorPaletteState
        : { ownerKey: generationSessionKey, projectId: confirmedProjectId, phase: 'idle', colors: [], message: '' };
    useLayoutEffect(() => {
        colorPaletteRequestRef.current?.abort();
        colorPaletteRequestRef.current = null;
        setShopColorPaletteState({ ownerKey: generationSessionKey, projectId: confirmedProjectId, phase: 'idle', colors: [], message: '' });
        return () => colorPaletteRequestRef.current?.abort();
    }, [confirmedProjectId, generationSessionKey]);
    useLayoutEffect(() => {
        const pending = workflowMutationRequestRef.current;
        if (pending && (pending.projectId !== projectIdFromUrl || pending.ownerKey !== generationSessionKey)) {
            pending.controller.abort();
            workflowMutationRequestRef.current = null;
            workflowMutationInFlightRef.current = false;
        }
        setSelectedReferenceVersionId('');
        setSelectedModelVersionId('');
        setWorkflowCommandState({ ownerKey: generationSessionKey, projectId: '', phase: 'idle', operation: '', message: '' });
    }, [generationSessionKey, projectIdFromUrl]);
    const currentProjectRequest = inputMode === 'text'
        ? buildTextDesignProjectRequest({ productType, keychainVariant, styleId: style, originalIdea: textPrompt })
        : inputMode === 'image'
            ? buildImageDesignProjectRequest({ productType, keychainVariant, styleId: style, originalIdea: textPrompt })
            : inputMode === 'multi'
                ? buildMultiDesignProjectRequest({
                    productType, keychainVariant, styleId: style, originalIdea: textPrompt,
                    uploads: Object.entries(multiViews).map(([slotId, upload]) => ({ slotId, ...upload })),
                })
                : { error: 'mode', data: null };
    const currentDraftSnapshot = buildAIStudioDraftSnapshot({
        inputMode, productType, keychainVariant, styleId: style, originalIdea: textPrompt,
        inputSha256s: inputMode === 'image'
            ? (uploadedFile ? [imageContentSha256 || `pending:${uploadedFile.size}:${uploadedFile.lastModified}`] : [])
            : inputMode === 'multi'
                ? (currentProjectRequest.uploads || []).map(({ slotId, sha256 }) => ({ slotId, sha256 }))
                : [],
    });
    const currentDraftSnapshotRef = useRef(currentDraftSnapshot);
    currentDraftSnapshotRef.current = currentDraftSnapshot;
    const completionRefreshKeyRef = useRef('');
    const persistedDraftSnapshot = buildPersistedAIStudioDraftSnapshot(visibleProject);
    const conversationLifecycle = classifyConversationLifecycle({
        project: visibleProject,
        snapshot: currentDraftSnapshot,
        savedSnapshot: persistedDraftSnapshot,
        pipeline: visiblePipeline,
    });
    const shouldProtectExit = shouldProtectConversationExit(conversationLifecycle);
    const blocker = useBlocker(useCallback(({ currentLocation, nextLocation }) => {
        if (exitNavigationBypassRef.current) return false;
        const locationChanged = currentLocation.pathname !== nextLocation.pathname
            || currentLocation.search !== nextLocation.search
            || currentLocation.hash !== nextLocation.hash;
        return locationChanged && shouldProtectExit;
    }, [shouldProtectExit]));
    useEffect(() => {
        exitNavigationBypassRef.current = false;
    }, [location.key]);
    useEffect(() => {
        if (!shouldProtectExit) return undefined;
        const warnBeforeUnload = (event) => {
            event.preventDefault();
            event.returnValue = '';
        };
        window.addEventListener('beforeunload', warnBeforeUnload);
        return () => window.removeEventListener('beforeunload', warnBeforeUnload);
    }, [shouldProtectExit]);
    const generationOwnerKeyRef = useRef(generationSessionKey);
    generationOwnerKeyRef.current = generationSessionKey;

    const visibleGenError = generationMessageOwnerKey === generationSessionKey ? genError : '';
    const visibleGenStatus = generationMessageOwnerKey === generationSessionKey ? genStatus : '';
    const pendingOwnerReady = !authLoading
        && pendingOwnerReadyKey !== undefined
        && pendingOwnerReadyKey === generationSessionKey;
    const isGenerating = pendingOwnerReady && generationSubmission.status === 'submitting';
    const isGenerationPending = pendingOwnerReady && Boolean(activeJobId)
        && generationSubmission.status === 'pending';

    useEffect(() => {
        if (authLoading) {
            setPendingOwnerReadyKey(undefined);
            return;
        }
        generationRequestRef.current?.abort();
        generationRequestRef.current = null;
        setActiveJobId(null);
        dispatchGeneration({ type: 'restore', state: initialGenerationSubmissionState });
        dispatchGenerationResults({ type: 'reset-owner', ownerKey: generationSessionKey });
        setGenerationMessageOwnerKey(generationSessionKey);
        setGenError('');
        setGenStatus('');
        setPendingOwnerReadyKey(generationSessionKey);

        if (!user || !persistedGenerationOwnerKey) {
            setLegacyHistoryState({ ownerKey: generationSessionKey, phase: 'auth-required', message: 'Đăng nhập để xem lịch sử generation cũ.' });
            return () => { };
        }
        const controller = new AbortController();
        setLegacyHistoryState({ ownerKey: generationSessionKey, phase: 'loading', message: 'Đang tải lịch sử generation cũ…' });
        getAIGenerationHistory(0, 50, { signal: controller.signal }).then(response => {
            if (controller.signal.aborted || generationOwnerKeyRef.current !== generationSessionKey) return;
            if (!Array.isArray(response?.content)) throw new Error('Backend chưa trả về danh sách legacy history hợp lệ.');
            const rows = response.content;
            dispatchGenerationResults({ type: 'history-loaded', ownerKey: generationSessionKey, history: rows });
            setLegacyHistoryState({ ownerKey: generationSessionKey, phase: 'ready', message: '' });
            const pending = rows.find(item => ['PENDING', 'PROCESSING'].includes(String(item?.status || '').toUpperCase()));
            if (pending?.id) {
                setActiveJobId(pending.id);
                dispatchGeneration({ type: 'pending' });
                setGenStatus('Đang có yêu cầu tạo mô hình trên máy chủ. Chọn “Theo dõi mô hình” để cập nhật trạng thái.');
            }
        }).catch(() => {
            if (controller.signal.aborted || generationOwnerKeyRef.current !== generationSessionKey) return;
            setLegacyHistoryState({ ownerKey: generationSessionKey, phase: 'error', message: 'Chưa tải được lịch sử generation cũ từ Backend. Thử lại để kiểm tra trạng thái thực tế.' });
            setGenStatus('Chưa tải được lịch sử tạo mô hình. Có thể thử lại bằng cách mở lại trang.');
        });
        return () => controller.abort();
    }, [authLoading, generationOwnerKey, generationSessionKey, legacyHistoryReloadRevision, persistedGenerationOwnerKey]);

    useEffect(() => {
        projectHistoryInitialRequestRef.current?.abort();
        projectHistoryPageRequestRef.current?.abort();
        projectHistoryPageRequestRef.current = null;
        projectHistoryPageInFlightRef.current = null;
        const requestOwnerKey = generationSessionKey;

        if (authLoading) {
            setProjectHistoryState({ ownerKey: requestOwnerKey, phase: 'idle', items: [], page: -1, size: PROJECT_HISTORY_PAGE_SIZE, totalElements: 0, totalPages: 0, last: true, loadingMore: false, message: '', pageError: '' });
            return undefined;
        }
        if (!user || !persistedGenerationOwnerKey) {
            setProjectHistoryState({ ownerKey: requestOwnerKey, phase: 'auth-required', items: [], page: -1, size: PROJECT_HISTORY_PAGE_SIZE, totalElements: 0, totalPages: 0, last: true, loadingMore: false, message: 'Đăng nhập để xem các dự án đã lưu.', pageError: '' });
            return undefined;
        }

        const previous = projectHistoryStateRef.current;
        const retainedItems = previous.ownerKey === requestOwnerKey ? previous.items : [];
        const controller = new AbortController();
        projectHistoryInitialRequestRef.current = controller;
        setProjectHistoryState({
            ownerKey: requestOwnerKey,
            phase: retainedItems.length ? 'refreshing' : 'loading',
            items: retainedItems,
            page: previous.ownerKey === requestOwnerKey ? previous.page : -1,
            size: PROJECT_HISTORY_PAGE_SIZE,
            totalElements: previous.ownerKey === requestOwnerKey ? previous.totalElements : 0,
            totalPages: previous.ownerKey === requestOwnerKey ? previous.totalPages : 0,
            last: previous.ownerKey === requestOwnerKey ? previous.last : true,
            loadingMore: false,
            message: '',
            pageError: '',
        });

        getAIStudioProjectHistory(0, PROJECT_HISTORY_PAGE_SIZE, { signal: controller.signal }).then((response) => {
            if (controller.signal.aborted || projectHistoryOwnerKeyRef.current !== requestOwnerKey) return;
            const page = normalizeDesignProjectHistoryPage(response, 0, PROJECT_HISTORY_PAGE_SIZE);
            if (!page) {
                setProjectHistoryState((current) => current.ownerKey === requestOwnerKey ? {
                    ...current,
                    phase: 'invalid',
                    message: 'Backend trả về danh sách dự án chưa hợp lệ.',
                } : current);
                return;
            }
            setProjectHistoryState({
                ownerKey: requestOwnerKey,
                phase: 'ready',
                items: page.content,
                page: page.page,
                size: page.size,
                totalElements: page.totalElements,
                totalPages: page.totalPages,
                last: page.last,
                loadingMore: false,
                message: '',
                pageError: '',
            });
        }).catch((error) => {
            if (controller.signal.aborted || projectHistoryOwnerKeyRef.current !== requestOwnerKey) return;
            const classification = classifyProjectHistoryError(error);
            setProjectHistoryState((current) => current.ownerKey === requestOwnerKey ? {
                ...current,
                phase: 'error',
                message: classification.message,
            } : current);
        });

        return () => {
            controller.abort();
            projectHistoryPageRequestRef.current?.abort();
            if (projectHistoryInitialRequestRef.current === controller) projectHistoryInitialRequestRef.current = null;
        };
    }, [authLoading, generationSessionKey, persistedGenerationOwnerKey, projectHistoryReloadRevision, user]);

    useLayoutEffect(() => {
        const accountChanged = previousProjectOwnerKeyRef.current !== persistedGenerationOwnerKey;
        previousProjectOwnerKeyRef.current = persistedGenerationOwnerKey;
        invalidateProjectInput();
        projectCreateRequestRef.current?.abort();
        projectReadRequestRef.current?.abort();
        pipelineReadRequestRef.current?.abort();
        workflowMutationRequestRef.current?.controller.abort();
        workflowMutationRequestRef.current = null;
        workflowMutationInFlightRef.current = false;
        pipelineReadRequestRef.current = null;
        pipelineGenerationRef.current += 1;
        projectCreateRequestRef.current = null;
        projectReadRequestRef.current = null;
        projectInFlightOwnersRef.current.clear();
        setProjectSavingOwnerKey(null);
        setProjectState({ ownerKey: generationSessionKey, phase: 'idle', projectId: '', project: null, message: '' });
        setPipelineState({ ownerKey: generationSessionKey, projectId: '', phase: 'idle', pipeline: null, message: '', automaticReadCount: 0, pollingStopped: null });
        setSelectedReferenceVersionId('');
        setSelectedModelVersionId('');
        setReferenceViewState({ ownerKey: generationSessionKey, projectId: '', versionId: '', phase: 'idle', items: [], message: '' });
        setModelArtifactState({ ownerKey: generationSessionKey, projectId: '', modelVersionId: '', phase: 'idle', url: '', viewerUrl: '', message: '' });
        setTimelineState({ ownerKey: generationSessionKey, projectId: '', phase: 'idle', timeline: null, message: '' });
        setWorkflowCommandState({ ownerKey: generationSessionKey, projectId: '', phase: 'idle', operation: '', message: '' });
        if (accountChanged) {
            setProductType(null);
            setKeychainVariant('ordinary');
            setStyle('Realistic');
            setTextPrompt('');
            clearUploadedFile();
            clearMultiViews();
            localProjectIdRef.current = null;
            localProjectImageSha256Ref.current = null;
            localProjectMultiFingerprintRef.current = null;
        }
    }, [generationSessionKey, persistedGenerationOwnerKey]);

    useEffect(() => {
        if (authLoading) return undefined;
        const requestSessionKey = generationSessionKey;
        if (!projectIdFromUrl) {
            pipelineReadRequestRef.current?.abort();
            pipelineGenerationRef.current += 1;
            setPipelineState({ ownerKey: requestSessionKey, projectId: '', phase: 'idle', pipeline: null, message: '', automaticReadCount: 0, pollingStopped: null });
            const savedState = user && persistedGenerationOwnerKey
                ? readStoredProjectRequest(persistedGenerationOwnerKey, projectIdempotencyKeysRef.current)
                : { classification: 'none', record: null };
            const hasUnresolvedSave = savedState.classification !== 'none';
            const visibleSavedFingerprint = ['legacy-fnv', 'multi-v3'].includes(savedState.classification)
                ? savedState.record?.fingerprint
                : null;
            setProjectState({
                ownerKey: requestSessionKey,
                phase: hasUnresolvedSave ? 'indeterminate' : 'idle',
                projectId: '',
                project: null,
                requestFingerprint: visibleSavedFingerprint || null,
                message: hasUnresolvedSave
                    ? savedState.classification === 'legacy-fnv' || savedState.classification === 'legacy-multi-v2' || savedState.classification === 'unknown'
                        ? getProjectReconciliationMessage(savedState.classification)
                        : 'Có lượt lưu dự án chưa được xác nhận. Hãy khôi phục đúng dữ liệu trước khi gửi lại bằng cùng khóa idempotency.'
                    : '',
            });
            return undefined;
        }
        if (!user || !persistedGenerationOwnerKey) {
            pipelineReadRequestRef.current?.abort();
            pipelineGenerationRef.current += 1;
            setPipelineState({ ownerKey: requestSessionKey, projectId: '', phase: 'idle', pipeline: null, message: '', automaticReadCount: 0, pollingStopped: null });
            setProjectState({
                ownerKey: requestSessionKey,
                phase: 'auth-required',
                projectId: projectIdFromUrl,
                project: null,
                message: 'Vui lòng đăng nhập để đọc dự án từ Backend.',
            });
            return undefined;
        }

        const controller = new AbortController();
        projectReadRequestRef.current?.abort();
        pipelineReadRequestRef.current?.abort();
        pipelineGenerationRef.current += 1;
        setPipelineState({ ownerKey: requestSessionKey, projectId: '', phase: 'idle', pipeline: null, message: '', automaticReadCount: 0, pollingStopped: null });
        projectReadRequestRef.current = controller;
        setProjectState({ ownerKey: requestSessionKey, phase: 'loading', projectId: projectIdFromUrl, project: null, message: 'Đang đọc dự án từ Backend…' });

        getAIStudioProject(projectIdFromUrl, { signal: controller.signal }).then(async (response) => {
            if (controller.signal.aborted || projectOwnerKeyRef.current !== requestSessionKey) return;
            const project = resolveDesignProject(response, projectIdFromUrl);
            if (!project) {
                setProjectState({ ownerKey: requestSessionKey, phase: 'error', projectId: projectIdFromUrl, project: null, message: 'Backend chưa trả về đủ thông tin hợp lệ của dự án.' });
                return;
            }
            invalidateProjectInput();
            setProductType(project.productType);
            setKeychainVariant(project.keychainVariant || 'ordinary');
            setStyle(project.styleId);
            setTextPrompt(project.originalIdea || '');
            setInputMode(project.inputMode);
            clearUploadedFile();
            clearMultiViews();
            let sourceImageAvailable = false;
            let sourceMultiFilesAvailable = false;
            let sourceRestoreMessage = '';
            const restoredUrls = [];
            try {
                if (project.inputMode === 'image' && project.inputs.length === 1) {
                    const input = project.inputs[0];
                    const restored = await restoreProjectInputFile(project.projectId, input, controller.signal);
                    if (controller.signal.aborted || projectOwnerKeyRef.current !== requestSessionKey) return;
                    const url = URL.createObjectURL(restored.file);
                    restoredUrls.push(url);
                    uploadedObjectUrlRef.current = url;
                    setUploadedImg(url);
                    setUploadedFileState(restored.file);
                    setImageContentSha256(restored.sha256);
                    localProjectIdRef.current = project.projectId;
                    localProjectImageSha256Ref.current = restored.sha256;
                    sourceImageAvailable = true;
                } else if (project.inputMode === 'multi' && project.inputs.length >= 2) {
                    const restoredInputs = await Promise.all(project.inputs.map(async (input) => ({
                        input,
                        restored: await restoreProjectInputFile(project.projectId, input, controller.signal),
                    })));
                    if (controller.signal.aborted || projectOwnerKeyRef.current !== requestSessionKey) return;
                    const restoredViews = {};
                    for (const { input, restored } of restoredInputs) {
                        if (!input.clientSlot || restoredViews[input.clientSlot]) throw new Error('Project input slots are invalid.');
                        const url = URL.createObjectURL(restored.file);
                        restoredUrls.push(url);
                        multiObjectUrlsRef.current.add(url);
                        restoredViews[input.clientSlot] = { file: restored.file, url, sha256: restored.sha256 };
                    }
                    multiViewsRef.current = restoredViews;
                    setMultiViews(restoredViews);
                    setExtraViewSlots(project.clientSlots.filter((slot) => slot.startsWith('extra-')).map((id, index) => ({ id, label: `Góc bổ sung ${index + 1}` })));
                    localProjectIdRef.current = project.projectId;
                    localProjectMultiFingerprintRef.current = JSON.stringify(project.inputs.map((input) => ({ slotId: input.clientSlot, sha256: input.sha256 })));
                    sourceMultiFilesAvailable = true;
                }
            } catch {
                if (controller.signal.aborted || projectOwnerKeyRef.current !== requestSessionKey) {
                    restoredUrls.forEach((url) => URL.revokeObjectURL(url));
                    return;
                }
                restoredUrls.forEach((url) => {
                    URL.revokeObjectURL(url);
                    multiObjectUrlsRef.current.delete(url);
                });
                if (uploadedObjectUrlRef.current && restoredUrls.includes(uploadedObjectUrlRef.current)) uploadedObjectUrlRef.current = null;
                sourceRestoreMessage = 'Chưa khôi phục được ảnh nguồn từ Backend. Đọc lại dự án để thử lại.';
            }
            setProjectState({ ownerKey: requestSessionKey, phase: 'loaded', projectId: projectIdFromUrl, project, sourceImageAvailable, sourceMultiFilesAvailable, sourceRestoreMessage, message: 'Đã đọc dự án đã được Backend xác nhận.' });
        }).catch((error) => {
            if (controller.signal.aborted || projectOwnerKeyRef.current !== requestSessionKey) return;
            setProjectState({
                ownerKey: requestSessionKey,
                phase: 'error',
                projectId: projectIdFromUrl,
                project: null,
                message: getProjectErrorMessage(error, 'read'),
            });
        });

        return () => {
            controller.abort();
            if (projectReadRequestRef.current === controller) projectReadRequestRef.current = null;
        };
    }, [authLoading, generationSessionKey, persistedGenerationOwnerKey, projectIdFromUrl, projectReadRevision, user]);

    useEffect(() => {
        if (!confirmedProjectId || visiblePipeline?.projectStatus !== 'COMPLETED' || !approvedModelVersionId) return undefined;
        const ownerKey = generationSessionKey;
        const projectId = confirmedProjectId;
        const refreshKey = `${projectId}:${approvedModelVersionId}`;
        if (completionRefreshKeyRef.current === refreshKey) return undefined;
        completionRefreshKeyRef.current = refreshKey;
        const controller = new AbortController();
        getAIStudioProject(projectId, { signal: controller.signal }).then((response) => {
            if (controller.signal.aborted || projectOwnerKeyRef.current !== ownerKey
                || projectIdFromUrlRef.current !== projectId) return;
            const refreshedProject = resolveDesignProject(response, projectId);
            if (!refreshedProject) return;
            const refreshedSnapshot = buildPersistedAIStudioDraftSnapshot(refreshedProject);
            setProjectState((current) => {
                if (current.projectId !== projectId || currentDraftSnapshotRef.current !== refreshedSnapshot) return current;
                return {
                    ...current,
                    phase: 'loaded',
                    project: refreshedProject,
                    message: 'Backend đã xác nhận model được duyệt và conversation hoàn tất.',
                };
            });
            setProjectHistoryReloadRevision((revision) => revision + 1);
        }).catch(() => {
            if (!controller.signal.aborted && projectOwnerKeyRef.current === ownerKey
                && projectIdFromUrlRef.current === projectId) {
                completionRefreshKeyRef.current = '';
                setWorkflowCommandState({ ownerKey, projectId, phase: 'uncertain', operation: 'completion-refresh', message: 'Pipeline đã xác nhận hoàn tất; chưa tải lại được conversation và lịch sử. Có thể thử đọc lại.' });
            }
        });
        return () => controller.abort();
    }, [approvedModelVersionId, confirmedProjectId, generationSessionKey, pipelineReadRevision, visiblePipeline?.projectStatus]);

    useEffect(() => {
        if (authLoading || !user || !persistedGenerationOwnerKey || !confirmedProjectId) {
            setPipelineState({ ownerKey: generationSessionKey, projectId: '', phase: 'idle', pipeline: null, message: '', automaticReadCount: 0, pollingStopped: null });
            return undefined;
        }

        const requestOwnerKey = generationSessionKey;
        const projectId = confirmedProjectId;
        const pipelineController = new AbortController();
        pipelineReadRequestRef.current?.abort();
        pipelineReadRequestRef.current = pipelineController;
        const requestGeneration = ++pipelineGenerationRef.current;
        let automaticReadCount = 1;
        let pollTimer = null;
        let cancelled = false;
        let readInProgress = false;
        let latestPipeline = null;

        const isCurrentRequest = () => !cancelled
            && !pipelineController.signal.aborted
            && pipelineGenerationRef.current === requestGeneration
            && projectOwnerKeyRef.current === requestOwnerKey
            && projectIdFromUrlRef.current === projectId;

        const updateCurrentPipelineState = (update) => {
            if (!isCurrentRequest()) return;
            setPipelineState((current) => {
                if (current.ownerKey !== requestOwnerKey || current.projectId !== projectId) return current;
                return typeof update === 'function' ? update(current) : update;
            });
        };

        const pauseForBackground = () => {
            if (document.visibilityState !== 'hidden' || cancelled || (!readInProgress && pollTimer === null)) return;
            cancelled = true;
            if (pollTimer !== null) {
                window.clearTimeout(pollTimer);
                pollTimer = null;
            }
            setPipelineState((current) => {
                if (current.ownerKey !== requestOwnerKey || current.projectId !== projectId) return current;
                return {
                    ...current,
                    phase: 'paused',
                    pipeline: current.pipeline || latestPipeline,
                    pollingStopped: 'background',
                    message: 'Đã tạm dừng đọc Pipeline khi tab chạy nền. Chọn đọc lại để cập nhật.',
                };
            });
            pipelineController.abort();
        };

        const onVisibilityChange = () => {
            if (document.visibilityState === 'hidden') pauseForBackground();
        };
        document.addEventListener('visibilitychange', onVisibilityChange);

        setPipelineState({
            ownerKey: requestOwnerKey,
            projectId,
            phase: 'loading',
            pipeline: null,
            message: 'Đang đọc trạng thái Pipeline từ Backend…',
            automaticReadCount,
            pollingStopped: null,
        });

        const scheduleNextRead = (pipeline) => {
            if (!hasActivePipelineJobs(pipeline)) return;
            if (document.visibilityState === 'hidden') {
                pauseForBackground();
                return;
            }
            if (!shouldContinuePipelinePolling(pipeline, automaticReadCount, true)) {
                updateCurrentPipelineState((current) => ({ ...current, pollingStopped: 'limit' }));
                return;
            }
            pollTimer = window.setTimeout(() => {
                pollTimer = null;
                if (!isCurrentRequest()) return;
                if (document.visibilityState === 'hidden') {
                    pauseForBackground();
                    return;
                }
                automaticReadCount += 1;
                void readPipeline(true);
            }, PIPELINE_POLL_INTERVAL_MS);
        };

        const readPipeline = async (automatic = false) => {
            if (readInProgress || !isCurrentRequest()) return;
            readInProgress = true;
            updateCurrentPipelineState((current) => ({
                ...current,
                phase: 'loading',
                pipeline: current.pipeline || latestPipeline,
                message: automatic ? 'Đang cập nhật trạng thái Pipeline…' : 'Đang đọc trạng thái Pipeline từ Backend…',
                automaticReadCount,
                pollingStopped: null,
            }));
            try {
                const response = await getAIStudioProjectPipeline(projectId, { signal: pipelineController.signal });
                if (!isCurrentRequest()) return;
                const pipeline = normalizeProjectPipeline(response, projectId);
                if (!pipeline) {
                    updateCurrentPipelineState({
                        ownerKey: requestOwnerKey,
                        projectId,
                        phase: 'error',
                        pipeline: null,
                        message: 'Backend trả về dữ liệu Pipeline chưa hợp lệ. Bạn có thể thử đọc lại.',
                        automaticReadCount,
                        pollingStopped: 'invalid',
                    });
                    return;
                }
                latestPipeline = pipeline;
                const phase = pipeline.referenceVersions.length === 0
                    && pipeline.modelVersions.length === 0
                    && pipeline.jobs.length === 0
                    ? 'empty'
                    : 'ready';
                updateCurrentPipelineState({
                    ownerKey: requestOwnerKey,
                    projectId,
                    phase,
                    pipeline,
                    message: '',
                    automaticReadCount,
                    pollingStopped: null,
                });
                scheduleNextRead(pipeline);
            } catch (error) {
                if (!isCurrentRequest()) return;
                const classification = classifyPipelineReadError(error);
                updateCurrentPipelineState({
                    ownerKey: requestOwnerKey,
                    projectId,
                    phase: classification.phase,
                    pipeline: null,
                    message: classification.message,
                    automaticReadCount,
                    pollingStopped: 'error',
                });
            } finally {
                readInProgress = false;
            }
        };

        void readPipeline();

        return () => {
            cancelled = true;
            if (pollTimer !== null) window.clearTimeout(pollTimer);
            document.removeEventListener('visibilitychange', onVisibilityChange);
            pipelineController.abort();
            if (pipelineReadRequestRef.current === pipelineController) pipelineReadRequestRef.current = null;
            if (pipelineGenerationRef.current === requestGeneration) pipelineGenerationRef.current += 1;
        };
    }, [authLoading, confirmedProjectId, generationSessionKey, persistedGenerationOwnerKey, pipelineReadRevision, user]);

    useEffect(() => {
        if (!confirmedProjectId || !user || !persistedGenerationOwnerKey || authLoading) {
            setTimelineState({ ownerKey: generationSessionKey, projectId: '', phase: 'idle', timeline: null, message: '' });
            return undefined;
        }
        const requestOwnerKey = generationSessionKey;
        const projectId = confirmedProjectId;
        const controller = new AbortController();
        setTimelineState({ ownerKey: requestOwnerKey, projectId, phase: 'loading', timeline: null, message: 'Đang đọc lịch sử phiên bản từ Backend…' });
        getAIStudioProjectTimeline(projectId, { signal: controller.signal }).then((response) => {
            if (controller.signal.aborted || projectOwnerKeyRef.current !== requestOwnerKey || projectIdFromUrlRef.current !== projectId) return;
            const timeline = normalizeProjectTimeline(response, projectId);
            if (!timeline) {
                setTimelineState({ ownerKey: requestOwnerKey, projectId, phase: 'invalid', timeline: null, message: 'Backend trả về Timeline chưa hợp lệ.' });
                return;
            }
            setTimelineState({ ownerKey: requestOwnerKey, projectId, phase: 'ready', timeline, message: '' });
        }).catch(() => {
            if (controller.signal.aborted || projectOwnerKeyRef.current !== requestOwnerKey || projectIdFromUrlRef.current !== projectId) return;
            setTimelineState({ ownerKey: requestOwnerKey, projectId, phase: 'error', timeline: null, message: 'Chưa đọc được Timeline từ Backend. Bạn có thể thử đọc lại.' });
        });
        return () => controller.abort();
    }, [authLoading, confirmedProjectId, generationSessionKey, persistedGenerationOwnerKey, timelineReadRevision, user]);

    const selectedReferenceViewSignature = selectedReferenceVersion?.availableViews?.join('|') || '';
    const visibleTimeline = visibleTimelineState.phase === 'ready' ? visibleTimelineState.timeline : null;
    const referenceMetadata = getDesignReferenceViewMetadata(visibleTimeline, selectedReferenceVersion?.versionId);
    useEffect(() => {
        const version = selectedReferenceVersion;
        const projectId = confirmedProjectId;
        const requestOwnerKey = generationSessionKey;
        if (!projectId || !version || !user || !persistedGenerationOwnerKey || authLoading) {
            setReferenceViewState({ ownerKey: requestOwnerKey, projectId: '', versionId: '', phase: 'idle', items: [], message: '' });
            return undefined;
        }
        const controller = new AbortController();
        const createdUrls = [];
        const isCurrentRequest = () => !controller.signal.aborted
            && projectOwnerKeyRef.current === requestOwnerKey
            && projectIdFromUrlRef.current === projectId;
        if (version.status === 'GENERATING') {
            const latestReferenceJob = [...(visiblePipeline?.jobs || [])].reverse()
                .find((job) => job.stage === 'REFERENCE_IMAGE');
            const isQueued = visiblePipeline?.projectStatus === 'REFERENCES_QUEUED'
                || latestReferenceJob?.status === 'PENDING';
            setReferenceViewState({ ownerKey: requestOwnerKey, projectId, versionId: version.versionId, phase: 'pending', items: [],
                message: `${isQueued ? 'Ảnh tham chiếu đang chờ worker xử lý.' : 'Backend đang tạo ảnh tham chiếu.'} Các góc ảnh sẽ xuất hiện sau khi phiên bản sẵn sàng.` });
            return undefined;
        }
        if (version.status === 'FAILED') {
            setReferenceViewState({ ownerKey: requestOwnerKey, projectId, versionId: version.versionId, phase: 'failed', items: [], message: 'Backend báo tạo ảnh tham chiếu thất bại; chưa có bộ ảnh để xem hoặc duyệt.' });
            return undefined;
        }
        if (!['READY_FOR_REVIEW', 'APPROVED', 'CHANGES_REQUESTED'].includes(version.status)) {
            setReferenceViewState({ ownerKey: requestOwnerKey, projectId, versionId: version.versionId, phase: 'idle', items: [], message: '' });
            return undefined;
        }
        const viewSetIssue = getReferenceViewSetIssue(version);
        if (viewSetIssue) {
            setReferenceViewState({ ownerKey: requestOwnerKey, projectId, versionId: version.versionId, phase: 'invalid', items: [], message: viewSetIssue });
            return undefined;
        }
        if (['idle', 'loading'].includes(visibleTimelineState.phase)) {
            setReferenceViewState({ ownerKey: requestOwnerKey, projectId, versionId: version.versionId, phase: 'loading', items: [], message: 'Đang xác minh metadata ảnh tham chiếu…' });
            return undefined;
        }
        if (visibleTimelineState.phase !== 'ready') {
            setReferenceViewState({ ownerKey: requestOwnerKey, projectId, versionId: version.versionId, phase: 'invalid', items: [], message: 'Chưa xác minh được Timeline của phiên bản ảnh tham chiếu; không thể duyệt.' });
            return undefined;
        }
        if (referenceMetadata.available && !referenceMetadata.valid) {
            setReferenceViewState({ ownerKey: requestOwnerKey, projectId, versionId: version.versionId, phase: 'invalid', items: [], message: 'Metadata phiên bản ảnh tham chiếu không khớp đủ bốn góc; không thể duyệt.' });
            return undefined;
        }
        setReferenceViewState({ ownerKey: requestOwnerKey, projectId, versionId: version.versionId, phase: 'loading', items: [], message: 'Đang đọc ảnh tham chiếu từ Backend…' });
        Promise.all(version.availableViews.map(async (slot) => {
            try {
                const blob = await getAIStudioProjectReferenceView(projectId, version.versionId, slot, { signal: controller.signal });
                if (!isCurrentRequest()) return null;
                const validation = await validateDesignReferenceImageBlob(blob, {
                    slot,
                    expectedMetadata: referenceMetadata.available ? referenceMetadata.bySlot.get(slot) : null,
                });
                if (!isCurrentRequest()) return null;
                if (!validation.valid) return { slot, phase: 'invalid', url: '', message: 'Backend trả về ảnh tham chiếu có MIME hoặc nội dung không hợp lệ.' };
                const url = URL.createObjectURL(blob);
                createdUrls.push(url);
                return { slot, phase: 'ready', url, mimeType: validation.mimeType, message: '' };
            } catch {
                if (!isCurrentRequest()) return null;
                return { slot, phase: 'error', url: '', message: 'Chưa tải được ảnh tham chiếu từ Backend.' };
            }
        })).then((items) => {
            if (!isCurrentRequest()) {
                createdUrls.forEach((url) => URL.revokeObjectURL(url));
                return;
            }
            const validItems = items.filter(Boolean);
            setReferenceViewState({
                ownerKey: requestOwnerKey,
                projectId,
                versionId: version.versionId,
                phase: validItems.some((item) => item.phase !== 'ready')
                    || !hasCompleteReferenceViewSlots(validItems.map((item) => item.slot)) ? 'partial' : 'ready',
                items: validItems,
                message: validItems.some((item) => item.phase !== 'ready') ? 'Một hoặc nhiều ảnh tham chiếu chưa thể đọc an toàn.' : '',
            });
        });
        return () => {
            controller.abort();
            createdUrls.forEach((url) => URL.revokeObjectURL(url));
        };
    }, [authLoading, confirmedProjectId, generationSessionKey, persistedGenerationOwnerKey, selectedReferenceVersion?.versionId, selectedReferenceVersion?.status, selectedReferenceViewSignature, visiblePipeline?.projectStatus, visiblePipeline?.jobs, visibleTimelineState.phase, visibleTimeline?.events, user]);

    useEffect(() => {
        const model = selectedModelVersion;
        const projectId = confirmedProjectId;
        const requestOwnerKey = generationSessionKey;
        if (!projectId || !model || !model.artifactAvailable || !user || !persistedGenerationOwnerKey || authLoading) {
                setModelArtifactState({ ownerKey: requestOwnerKey, projectId: '', modelVersionId: '', phase: 'idle', url: '', viewerUrl: '', sha256: '', message: '' });
            return undefined;
        }
        const controller = new AbortController();
        let artifactUrl = '';
        const isCurrentRequest = () => !controller.signal.aborted
            && projectOwnerKeyRef.current === requestOwnerKey
            && projectIdFromUrlRef.current === projectId;
        setModelArtifactState({ ownerKey: requestOwnerKey, projectId, modelVersionId: model.modelVersionId, phase: 'loading', url: '', viewerUrl: '', message: 'Đang tải GLB riêng tư từ Backend…' });
        getAIStudioProjectModelArtifact(projectId, model.modelVersionId, { signal: controller.signal }).then(async (blob) => {
            if (!isCurrentRequest()) return;
            const validation = await validateDesignModelArtifactBlob(blob);
            if (!isCurrentRequest()) return;
            if (!validation.valid) {
                setModelArtifactState({ ownerKey: requestOwnerKey, projectId, modelVersionId: model.modelVersionId, phase: 'invalid', url: '', viewerUrl: '', sha256: '', message: 'Artifact từ Backend không phải GLB v2 hợp lệ; model chưa được mở trong Viewer.' });
                return;
            }
            artifactUrl = URL.createObjectURL(blob);
            setModelArtifactState({ ownerKey: requestOwnerKey, projectId, modelVersionId: model.modelVersionId, phase: 'validated', url: artifactUrl, viewerUrl: `${artifactUrl}#design-model.glb`, sha256: validation.sha256, message: 'GLB đã parse và kiểm tra hình học; đang xác nhận tải trong Viewer…' });
        }).catch(() => {
            if (!isCurrentRequest()) return;
            setModelArtifactState({ ownerKey: requestOwnerKey, projectId, modelVersionId: model.modelVersionId, phase: 'error', url: '', viewerUrl: '', sha256: '', message: 'Chưa tải được artifact GLB từ Backend.' });
        });
        return () => {
            controller.abort();
            if (artifactUrl) URL.revokeObjectURL(artifactUrl);
        };
    }, [authLoading, confirmedProjectId, generationSessionKey, persistedGenerationOwnerKey, selectedModelVersion?.artifactAvailable, selectedModelVersion?.modelVersionId, user]);

    useEffect(() => {
        const model = selectedModelVersion;
        const projectId = confirmedProjectId;
        const requestOwnerKey = generationSessionKey;
        const artifactMatches = modelArtifactState.ownerKey === requestOwnerKey
            && modelArtifactState.projectId === projectId
            && modelArtifactState.modelVersionId === model?.modelVersionId
            && modelArtifactState.phase === 'ready';
        if (!projectId || !model || !artifactMatches || !user || !persistedGenerationOwnerKey || authLoading) {
            setPrintReadinessState({ ownerKey: requestOwnerKey, projectId: '', modelVersionId: '', phase: 'idle', data: null, message: '' });
            return undefined;
        }
        const controller = new AbortController();
        const isCurrentRequest = () => !controller.signal.aborted
            && projectOwnerKeyRef.current === requestOwnerKey
            && projectIdFromUrlRef.current === projectId
            && selectedModelVersionIdRef.current === model.modelVersionId;
        setPrintReadinessState({ ownerKey: requestOwnerKey, projectId, modelVersionId: model.modelVersionId, phase: 'loading', data: null, message: 'Đang xác minh Print Readiness từ Backend…' });
        getAIStudioProjectModelPrintReadiness(projectId, model.modelVersionId, { signal: controller.signal }).then((response) => {
            if (!isCurrentRequest()) return;
            const normalized = normalizeAIStudioPrintReadiness(response, projectId, model.modelVersionId);
            if (normalized.phase === 'invalid') {
                setPrintReadinessState({ ownerKey: requestOwnerKey, projectId, modelVersionId: model.modelVersionId, phase: 'invalid', data: null, message: 'Backend trả về Print Readiness không đầy đủ hoặc không khớp version/digest.' });
                return;
            }
            if (normalized.phase === 'ready' && normalized.artifactSha256 !== modelArtifactState.sha256) {
                setPrintReadinessState({ ownerKey: requestOwnerKey, projectId, modelVersionId: model.modelVersionId, phase: 'invalid', data: null, message: 'Digest artifact tải về không khớp digest đã đo; bước chuẩn bị in bị khóa.' });
                return;
            }
            setPrintReadinessState({
                ownerKey: requestOwnerKey,
                projectId,
                modelVersionId: model.modelVersionId,
                phase: normalized.phase,
                data: normalized,
                message: normalized.phase === 'not-ready'
                    ? `Backend chưa cho phép chuẩn bị in (reasonCode: ${normalized.reasonCode}).`
                    : '',
            });
        }).catch((error) => {
            if (!isCurrentRequest()) return;
            setPrintReadinessState({ ownerKey: requestOwnerKey, projectId, modelVersionId: model.modelVersionId, phase: 'error', data: null, message: getPrintReadinessErrorMessage(error) });
        });
        return () => controller.abort();
    }, [authLoading, confirmedProjectId, generationSessionKey, modelArtifactState.ownerKey, modelArtifactState.projectId, modelArtifactState.modelVersionId, modelArtifactState.phase, modelArtifactState.sha256, persistedGenerationOwnerKey, printReadinessReadRevision, selectedModelVersion?.modelVersionId, selectedModelVersion?.status, user]);

    const handleDesignModelLoadState = useCallback((result) => {
        const current = modelArtifactStateRef.current;
        if (current.ownerKey !== generationSessionKey || current.projectId !== confirmedProjectId
            || current.modelVersionId !== selectedModelVersion?.modelVersionId || !current.url) return;
        if (result?.phase === 'ready') {
            setModelArtifactState((state) => state.ownerKey === current.ownerKey && state.projectId === current.projectId
                && state.modelVersionId === current.modelVersionId && state.url === current.url && state.phase === 'validated'
                ? { ...state, phase: 'ready', message: '' } : state);
            return;
        }
        if (result?.phase === 'error') {
            URL.revokeObjectURL(current.url);
            setModelArtifactState((state) => state.ownerKey === current.ownerKey && state.projectId === current.projectId
                && state.modelVersionId === current.modelVersionId && state.url === current.url
                ? { ...state, phase: 'invalid', url: '', viewerUrl: '', message: 'Viewer không thể tải hoặc xác minh scene GLB; model chưa thể được duyệt.' }
                : state);
        }
    }, [confirmedProjectId, generationSessionKey, selectedModelVersion?.modelVersionId]);

    function retryPrintReadiness() {
        setPrintReadinessReadRevision((revision) => revision + 1);
    }

    function openDesignProjectPrintPreparation() {
        const readiness = visiblePrintReadinessState.data;
        const model = selectedModelVersion;
        if (visiblePrintReadinessState.phase !== 'ready'
            || readiness?.readiness !== 'READY'
            || readiness.projectId !== confirmedProjectId
            || readiness.modelVersionId !== model?.modelVersionId
            || visibleModelArtifactState.phase !== 'ready'
            || visibleModelArtifactState.sha256 !== readiness.artifactSha256) return;
        const title = 'Mô hình Design Project';
        const artifactPath = `/api${API_ROUTES.aiStudio.projectModelArtifact(confirmedProjectId, model.modelVersionId)}#design-model.glb`;
        navigate('/print-quote', {
            state: {
                printDraft: {
                    id: `${confirmedProjectId}:${model.modelVersionId}`,
                    projectId: readiness.projectId,
                    modelVersionId: readiness.modelVersionId,
                    title,
                    productName: title,
                    modelUrl: artifactPath,
                    artifactSha256: readiness.artifactSha256,
                    format: 'glb',
                    dimensions: readiness.dimensionsMm,
                    printReadiness: readiness.readiness,
                    dimensionSource: readiness.dimensionSource,
                    dimensionMethod: readiness.dimensionMethod,
                    measuredAt: readiness.measuredAt,
                    provenanceId: readiness.provenanceId,
                    measurementModelVersionId: readiness.measurementModelVersionId,
                    measurementArtifactSha256: readiness.measurementArtifactSha256,
                },
            },
        });
    }

    useEffect(() => () => generationRequestRef.current?.abort(), []);

    useEffect(() => () => {
        if (uploadedObjectUrlRef.current) {
            URL.revokeObjectURL(uploadedObjectUrlRef.current);
            uploadedObjectUrlRef.current = null;
        }
    }, []);

    useEffect(() => () => {
        multiObjectUrlsRef.current.forEach((url) => URL.revokeObjectURL(url));
        multiObjectUrlsRef.current.clear();
        multiHashTasksRef.current.clear();
    }, []);

    function releaseUploadedObjectUrl() {
        if (!uploadedObjectUrlRef.current) return;
        URL.revokeObjectURL(uploadedObjectUrlRef.current);
        uploadedObjectUrlRef.current = null;
    }

    function setUploadedFile(file) {
        clearUploadedFile();
        const validationError = validateStudioImage(file);
        if (validationError) {
            setUploadError(validationError);
            return;
        }

        const nextUrl = URL.createObjectURL(file);
        uploadedObjectUrlRef.current = nextUrl;
        setUploadedImg(nextUrl);
        setUploadedFileState(file);
        setUploadError('');
        setIsPreparingImage(true);
        const taskId = uploadFingerprintTaskRef.current;
        getImageContentSha256(file).then((digest) => {
            if (uploadFingerprintTaskRef.current !== taskId) return;
            setImageContentSha256(digest);
            setIsPreparingImage(false);
        }).catch(() => {
            if (uploadFingerprintTaskRef.current !== taskId) return;
            clearUploadedFile();
            setUploadError('Không thể xác định nội dung ảnh trong trình duyệt. Hãy chọn lại ảnh.');
        });
    }

    function clearUploadedFile() {
        uploadFingerprintTaskRef.current += 1;
        releaseUploadedObjectUrl();
        setUploadedImg(null);
        setUploadedFileState(null);
        setImageContentSha256(null);
        setIsPreparingImage(false);
        setUploadError('');
        localProjectIdRef.current = null;
        localProjectImageSha256Ref.current = null;
        setProjectState((current) => current.project?.inputMode === 'image'
            ? { ...current, sourceImageAvailable: false }
            : current);
    }

    function updateMultiViews(update) {
        const next = update(multiViewsRef.current);
        multiViewsRef.current = next;
        setMultiViews(next);
    }

    function invalidateProjectInput() {
        projectInputRevisionRef.current += 1;
    }

    function updateProjectInput(setter, value) {
        invalidateProjectInput();
        setter(value);
    }

    function handleMultiViewFile(slotId, file) {
        if (!file) return;
        const validationError = validateStudioImage(file);
        if (validationError) {
            setMultiUploadError(validationError);
            return;
        }
        invalidateProjectInput();

        const previous = multiViewsRef.current[slotId];
        if (previous?.url) {
            URL.revokeObjectURL(previous.url);
            multiObjectUrlsRef.current.delete(previous.url);
        }
        const url = URL.createObjectURL(file);
        multiObjectUrlsRef.current.add(url);
        localProjectIdRef.current = null;
        localProjectMultiFingerprintRef.current = null;
        setProjectState((current) => current.project?.inputMode === 'multi'
            ? { ...current, sourceMultiFilesAvailable: false }
            : current);
        const taskId = ++multiHashTaskIdRef.current;
        multiHashTasksRef.current.set(slotId, taskId);
        setPendingMultiHashes(multiHashTasksRef.current.size);
        updateMultiViews((current) => ({ ...current, [slotId]: { file, url, sha256: null } }));
        setMultiUploadError('');

        getImageContentSha256(file).then((sha256) => {
            if (multiHashTasksRef.current.get(slotId) !== taskId || multiViewsRef.current[slotId]?.file !== file) return;
            updateMultiViews((current) => ({ ...current, [slotId]: { ...current[slotId], sha256 } }));
        }).catch(() => {
            if (multiHashTasksRef.current.get(slotId) !== taskId || multiViewsRef.current[slotId]?.file !== file) return;
            removeMultiView(slotId);
            setMultiUploadError('Không thể xác định nội dung ảnh trong trình duyệt. Hãy chọn lại ảnh.');
        }).finally(() => {
            if (multiHashTasksRef.current.get(slotId) === taskId) {
                multiHashTasksRef.current.delete(slotId);
                setPendingMultiHashes(multiHashTasksRef.current.size);
            }
        });
    }

    function removeMultiView(slotId) {
        invalidateProjectInput();
        const previous = multiViewsRef.current[slotId];
        if (previous?.url) {
            URL.revokeObjectURL(previous.url);
            multiObjectUrlsRef.current.delete(previous.url);
        }
        multiHashTasksRef.current.delete(slotId);
        setPendingMultiHashes(multiHashTasksRef.current.size);
        setMultiUploadError('');
        localProjectIdRef.current = null;
        localProjectMultiFingerprintRef.current = null;
        setProjectState((current) => current.project?.inputMode === 'multi'
            ? { ...current, sourceMultiFilesAvailable: false }
            : current);
        updateMultiViews((current) => {
            const next = { ...current };
            delete next[slotId];
            return next;
        });
    }

    function addExtraViewSlot() {
        if (extraViewSlots.length >= 4) return;
        invalidateProjectInput();
        setExtraViewSlots((current) => {
            if (current.length >= 4) return current;
            const nextNumber = current.length + 1;
            return [...current, { id: `extra-${nextNumber}`, label: `Góc bổ sung ${nextNumber}` }];
        });
    }

    function clearMultiViews() {
        invalidateProjectInput();
        multiObjectUrlsRef.current.forEach((url) => URL.revokeObjectURL(url));
        multiObjectUrlsRef.current.clear();
        multiHashTasksRef.current.clear();
        multiViewsRef.current = {};
        setMultiViews({});
        setExtraViewSlots([]);
        setMultiUploadError('');
        setPendingMultiHashes(0);
        setProjectState((current) => current.project?.inputMode === 'multi'
            ? { ...current, sourceMultiFilesAvailable: false }
            : current);
        localProjectMultiFingerprintRef.current = null;
    }

    function resetCustomization(item) {
        const parts = Array.isArray(item?.parts) ? item.parts : [];
        dispatchViewerCustomization({ type: 'reset-for-model', parts });
    }

    function handleViewerCustomizationChange(customization) {
        dispatchViewerCustomization({ type: 'viewer-change', customization });
    }

    async function handleSaveProject({ save = true, shouldNavigate = true } = {}) {
        if (authLoading) return;
        if (!user || !persistedGenerationOwnerKey) {
            setProjectState({ ownerKey: generationSessionKey, phase: 'auth-required', projectId: '', project: null, message: 'Vui lòng đăng nhập để lưu dự án vào tài khoản của bạn.' });
            return;
        }
        if (!['text', 'image', 'multi'].includes(inputMode)) {
            setProjectState({ ownerKey: generationSessionKey, phase: 'validation-error', projectId: '', project: null, message: 'Chế độ đầu vào này chưa thể lưu Design Project.' });
            return;
        }
        if (inputMode === 'image' && !uploadedFile) {
            setProjectState({ ownerKey: generationSessionKey, phase: 'validation-error', projectId: '', project: null, message: 'Vui lòng tải lên một ảnh hợp lệ trước khi lưu dự án.' });
            return;
        }
        if (inputMode === 'image' && (!imageContentSha256 || isPreparingImage)) {
            setProjectState({ ownerKey: generationSessionKey, phase: 'validation-error', projectId: '', project: null, message: 'Đang chuẩn bị ảnh. Vui lòng đợi trước khi lưu dự án.' });
            return;
        }
        if (inputMode === 'multi' && pendingMultiHashes > 0) {
            setProjectState({ ownerKey: generationSessionKey, phase: 'validation-error', projectId: '', project: null, message: 'Đang chuẩn bị ảnh MULTI. Vui lòng đợi trước khi lưu dự án.' });
            return;
        }

        const request = inputMode === 'multi'
            ? buildMultiDesignProjectRequest({
                productType, keychainVariant, styleId: style, originalIdea: textPrompt,
                uploads: Object.entries(multiViewsRef.current).map(([slotId, upload]) => ({ slotId, ...upload })),
            })
            : inputMode === 'image'
                ? buildImageDesignProjectRequest({ productType, keychainVariant, styleId: style, originalIdea: textPrompt })
                : buildTextDesignProjectRequest({ productType, keychainVariant, styleId: style, originalIdea: textPrompt });
        const validationMessages = {
            product: 'Vui lòng chọn một loại sản phẩm.',
            keychainVariant: 'Vui lòng chọn loại móc khóa hợp lệ.',
            style: 'Vui lòng chọn phong cách hợp lệ cho sản phẩm.',
            idea: 'Vui lòng nhập ý tưởng trước khi lưu dự án.',
            'idea-too-long': 'Mô tả tối đa 4.000 ký tự.',
            'image-count': 'Chế độ MULTI cần từ 2 đến 8 ảnh hợp lệ.',
            slots: 'Danh sách góc ảnh không hợp lệ. Hãy chọn lại ảnh trong từng góc.',
        };
        if (request.error) {
            setProjectState({ ownerKey: generationSessionKey, phase: 'validation-error', projectId: '', project: null, message: validationMessages[request.error] });
            return null;
        }
        request.data = { ...request.data, save };

        if (projectIdFromUrl && !confirmedProjectId) {
            setProjectState({ ...visibleProjectState, phase: 'loading', message: 'Đang khôi phục conversation đã chọn. Chưa tạo project khác.' });
            return null;
        }

        if (confirmedProjectId && visibleProject) {
            const expectedRevision = visibleProject.revision;
            if (!Number.isSafeInteger(expectedRevision) || expectedRevision < 1) {
                setProjectState({ ...visibleProjectState, phase: 'error', message: 'Backend không trả về revision token hợp lệ; chưa thể cập nhật dự án an toàn.' });
                return null;
            }
            if (currentDraftSnapshot === persistedDraftSnapshot
                && (!save || visibleProject.workingRevision === visibleProject.savedRevision)) return visibleProject;
            const payload = { ...request.data, expectedRevision };
            const ownerKey = generationSessionKey;
            const projectId = confirmedProjectId;
            const controller = new AbortController();
            projectCreateRequestRef.current?.abort();
            projectCreateRequestRef.current = controller;
            setProjectSavingOwnerKey(ownerKey);
            setProjectState({ ...visibleProjectState, phase: 'saving', message: save ? 'Đang lưu bản nháp vào Backend…' : 'Đang đồng bộ bản nháp với Pipeline…' });
            let command = null;
            try {
                command = await getOrCreateDesignCommandKey(
                    window.sessionStorage, ownerKey, projectId, `conversation-update-${save ? 'saved' : 'working'}`, payload,
                );
                if (controller.signal.aborted || projectOwnerKeyRef.current !== ownerKey) return null;
                if (!command.key) throw new Error('Không thể xác minh khóa idempotency của bản nháp.');
                const files = inputMode === 'multi' ? request.files : inputMode === 'image' ? [uploadedFile] : [];
                const response = await updateAIStudioProjectConversation(projectId, payload, files, command.key, { signal: controller.signal });
                if (controller.signal.aborted || projectOwnerKeyRef.current !== ownerKey) return null;
                const updatedProject = resolveDesignProject(response, projectId);
                if (!updatedProject) throw new Error('Backend chưa trả về conversation/revision hợp lệ sau cập nhật.');
                markDesignCommandKeyOutcome(window.sessionStorage, command, 'accepted');
                setProjectState({ ownerKey, phase: 'loaded', projectId, project: updatedProject, sourceImageAvailable: inputMode === 'image', sourceMultiFilesAvailable: inputMode === 'multi', message: save ? 'Đã lưu bản nháp theo revision Backend xác nhận.' : 'Đã đồng bộ bản nháp theo revision Backend xác nhận.' });
                setProjectHistoryReloadRevision((revision) => revision + 1);
                return updatedProject;
            } catch (error) {
                if (controller.signal.aborted || projectOwnerKeyRef.current !== ownerKey) return null;
                const status = error?.response?.status;
                if (command && [400, 401, 403, 404, 409, 422].includes(status)) markDesignCommandKeyOutcome(window.sessionStorage, command, 'rejected');
                setProjectState({ ...visibleProjectState, phase: status === 409 ? 'conflict' : 'error', message: status === 409
                    ? 'Bản nháp đã thay đổi ở Backend. Hãy đọc lại lịch sử trước khi thử lại.'
                    : getProjectErrorMessage(error, 'save') });
                return null;
            } finally {
                if (projectCreateRequestRef.current === controller) projectCreateRequestRef.current = null;
                if (projectOwnerKeyRef.current === ownerKey) setProjectSavingOwnerKey(null);
            }
        }
        const accountKey = persistedGenerationOwnerKey;
        const storageKey = `2dto3d.ai-studio.project-idempotency:${accountKey}`;
        const savedState = readStoredProjectRequest(accountKey, projectIdempotencyKeysRef.current);
        const savedRequest = savedState.record;
        const requiresManualReconciliation = savedState.classification === 'unknown'
            || (inputMode === 'multi' && ['legacy-fnv', 'legacy-multi-v2'].includes(savedState.classification));
        if (requiresManualReconciliation) {
            setProjectState({
                ownerKey: generationSessionKey,
                phase: 'reconciliation-required',
                projectId: '',
                project: null,
                message: getProjectReconciliationMessage(savedState.classification),
            });
            return null;
        }
        const requestContentFingerprint = inputMode === 'image'
            ? imageContentSha256
            : inputMode === 'multi'
                ? JSON.stringify(request.uploads.map(({ slotId, sha256 }) => ({ slotId, sha256 })))
                : null;
        const requestImageHashes = inputMode === 'multi'
            ? request.uploads.map(({ slotId, sha256 }) => ({ slotId, sha256 }))
            : null;
        if (inputMode === 'multi' && requestImageHashes.some(({ sha256 }) => !/^[a-f0-9]{64}$/.test(sha256 || ''))) {
            setProjectState({ ownerKey: generationSessionKey, phase: 'validation-error', projectId: '', project: null, message: 'Đang chuẩn bị nội dung ảnh MULTI. Vui lòng đợi rồi thử lại.' });
            return null;
        }
        if (!claimDesignProjectSave(projectInFlightOwnersRef.current, generationOwnerKey)) return null;

        const requestSessionKey = generationSessionKey;
        const requestOwnerKey = generationOwnerKey;
        const requestRevision = projectInputRevisionRef.current;
        const controller = new AbortController();
        projectCreateRequestRef.current?.abort();
        projectCreateRequestRef.current = controller;
        setProjectSavingOwnerKey(requestSessionKey);
        setProjectState({ ownerKey: requestSessionKey, phase: 'saving', projectId: '', project: null, message: inputMode === 'multi' ? 'Đang xác minh dấu vân tay an toàn cho yêu cầu MULTI…' : 'Đang lưu thông tin dự án vào Backend…' });
        let createRequestSent = false;
        let keyRecord = null;
        try {
            keyRecord = inputMode === 'multi'
                ? await createMultiDesignProjectIdempotencyRecord(request.data, savedRequest, createIdempotencyKey, requestImageHashes)
                : createDesignProjectIdempotencyRecord(request.data, savedRequest, createIdempotencyKey, requestContentFingerprint);
            if (controller.signal.aborted || projectOwnerKeyRef.current !== requestSessionKey) return;
            if (projectInputRevisionRef.current !== requestRevision) {
                setProjectState({ ownerKey: requestSessionKey, phase: 'validation-error', projectId: '', project: null, message: 'Lựa chọn đã thay đổi trong lúc xác minh. Hãy lưu lại với dữ liệu hiện tại.' });
                return;
            }
            projectIdempotencyKeysRef.current.set(accountKey, keyRecord);
            try {
                window.sessionStorage.setItem(storageKey, JSON.stringify(keyRecord));
            } catch {
                if (inputMode === 'multi') {
                    projectIdempotencyKeysRef.current.delete(accountKey);
                    setProjectState({ ownerKey: requestSessionKey, phase: 'validation-error', projectId: '', project: null, message: 'Không thể lưu an toàn khóa MULTI trong phiên trình duyệt. Yêu cầu chưa được gửi.' });
                    return;
                }
                /* TEXT/IMAGE keep their existing in-memory fallback. */
            }
            const requestFiles = inputMode === 'multi' ? request.files : inputMode === 'image' ? [uploadedFile] : [];
            createRequestSent = true;
            const response = await createAIStudioProject(request.data, requestFiles, keyRecord.key, { signal: controller.signal });
            if (controller.signal.aborted || projectOwnerKeyRef.current !== requestSessionKey) return;
            const projectId = getCreatedDesignProjectId(response);
            if (!projectId) {
                setProjectState({ ownerKey: requestSessionKey, phase: 'indeterminate', projectId: '', project: null, requestFingerprint: keyRecord.fingerprint, message: 'Backend đã phản hồi nhưng chưa trả về Project ID hợp lệ. Giữ nguyên khóa để gửi lại an toàn.' });
                return null;
            }

            const createdProject = resolveDesignProject(response, projectId);
            if (!createdProject) {
                setProjectState({ ownerKey: requestSessionKey, phase: 'indeterminate', projectId: '', project: null, requestFingerprint: keyRecord.fingerprint, message: 'Backend đã nhận project ID nhưng chưa trả về conversation hợp lệ. Giữ nguyên khóa để xử lý an toàn.' });
                return null;
            }
            projectIdempotencyKeysRef.current.delete(accountKey);
            try { window.sessionStorage.removeItem(storageKey); } catch { /* The completed project ID is now available in the URL. */ }
            setProjectState({ ownerKey: requestSessionKey, phase: 'loaded', projectId, project: createdProject, sourceImageAvailable: inputMode === 'image', sourceMultiFilesAvailable: inputMode === 'multi', message: save ? 'Đã lưu dự án theo xác nhận Backend.' : 'Đã chuẩn bị conversation theo revision Backend xác nhận.' });
            localProjectIdRef.current = projectId;
            localProjectImageSha256Ref.current = inputMode === 'image' ? imageContentSha256 : null;
            localProjectMultiFingerprintRef.current = inputMode === 'multi' ? requestContentFingerprint : null;
            setProjectHistoryReloadRevision((revision) => revision + 1);
            if (shouldNavigate) {
                const search = new URLSearchParams(location.search);
                search.set('projectId', projectId);
                exitNavigationBypassRef.current = true;
                navigate({ pathname: location.pathname, search: `?${search.toString()}`, hash: location.hash }, { replace: true });
            }
            return createdProject;
        } catch (error) {
            if (controller.signal.aborted || projectOwnerKeyRef.current !== requestSessionKey) return;
            if (!createRequestSent) {
                setProjectState({ ownerKey: requestSessionKey, phase: 'validation-error', projectId: '', project: null, message: 'Không thể xác minh an toàn dấu vân tay ảnh MULTI. Yêu cầu chưa được gửi; hãy thử lại khi trình duyệt hỗ trợ Web Crypto.' });
                return null;
            }
            const classification = classifyDesignProjectRequestError(error);
            if (classification.outcome === 'rejected') {
                projectIdempotencyKeysRef.current.delete(accountKey);
                try { window.sessionStorage.removeItem(storageKey); } catch { /* Ignore unavailable storage. */ }
            }
            setProjectState({
                ownerKey: requestSessionKey,
                phase: classification.outcome === 'indeterminate' ? 'indeterminate' : 'error',
                projectId: '',
                project: null,
                requestFingerprint: classification.outcome === 'indeterminate' ? keyRecord.fingerprint : null,
                message: getProjectErrorMessage(error, 'save'),
            });
            return null;
        } finally {
            releaseDesignProjectSave(projectInFlightOwnersRef.current, requestOwnerKey);
            if (projectCreateRequestRef.current === controller) projectCreateRequestRef.current = null;
            if (projectOwnerKeyRef.current === requestSessionKey) setProjectSavingOwnerKey(null);
        }
    }

    async function trackGeneration(jobId, requestOwnerKey, controller) {
        for (let attempt = 0; attempt < 20; attempt += 1) {
            await waitForPoll(POLL_DELAYS_MS[Math.min(attempt, POLL_DELAYS_MS.length - 1)], controller.signal);
            const job = await getAIGeneration(jobId, { signal: controller.signal });
            if (generationOwnerKeyRef.current !== requestOwnerKey) return;
            const resolution = resolveGenerationResponse(job);
            if (resolution.state === 'pending') {
                setGenStatus(`Đang xử lý yêu cầu ${jobId}. Studio sẽ tự cập nhật trạng thái.`);
                continue;
            }
            if (resolution.state === 'failed') {
                setActiveJobId(null);
                dispatchGeneration({ type: 'failed' });
                setGenError(job.errorMessage || 'Backend báo tạo mô hình thất bại. Bạn có thể gửi lại yêu cầu.');
                setGenStatus('');
                return;
            }
            if (resolution.state !== 'completed') {
                setActiveJobId(null);
                dispatchGeneration({ type: 'invalid' });
                setGenError('Backend chưa xác nhận mô hình hoàn tất hoặc chưa trả về đường dẫn kết quả được bảo vệ.');
                return;
            }

            const generated = resolution.generation;
            setActiveJobId(null);
            dispatchGeneration({ type: 'completed' });
            dispatchGenerationResults({ type: 'completed', ownerKey: requestOwnerKey, generation: generated });
            resetCustomization(generated);
            setGenStatus('Mô hình đã được tạo và lưu trên Backend.');
            return;
        }
        dispatchGeneration({ type: 'pending' });
        setGenStatus(`Yêu cầu ${jobId} vẫn đang chạy. Chọn “Theo dõi mô hình” để kiểm tra lại.`);
    }

    async function handleGenerate() {
        if (activeJobId) {
            if (!pendingOwnerReady) return;
            const requestOwnerKey = generationSessionKey;
            const controller = new AbortController();
            generationRequestRef.current?.abort();
            generationRequestRef.current = controller;
            dispatchGeneration({ type: 'track' });
            setGenError('');
            try {
                await trackGeneration(activeJobId, requestOwnerKey, controller);
            } catch (error) {
                if (!controller.signal.aborted && generationOwnerKeyRef.current === requestOwnerKey) {
                    setGenError(getErrorMessage(error));
                    dispatchGeneration({ type: 'pending' });
                }
            } finally {
                if (generationRequestRef.current === controller) generationRequestRef.current = null;
            }
            return;
        }
        return handleStartReferenceGeneration();
    }

    function handleSelectGeneration(item) {
        if (!item) return;
        const stored = sessionHistory.find(candidate => (
            (candidate.id ?? candidate.modelUrl) === (item.id ?? item.modelUrl)
        ));
        if (!stored || resolveGenerationResponse(stored).state !== 'completed') return;
        dispatchGenerationResults({ type: 'select-history', ownerKey: generationSessionKey, generation: stored });
        resetCustomization(stored);
    }

    async function handleLoadMoreProjects() {
        const current = projectHistoryStateRef.current;
        const requestOwnerKey = generationSessionKey;
        if (!user || !persistedGenerationOwnerKey
            || current.ownerKey !== requestOwnerKey
            || current.phase !== 'ready'
            || current.last) return;
        const nextPage = current.page + 1;
        if (projectHistoryPageInFlightRef.current === nextPage) return;

        projectHistoryPageInFlightRef.current = nextPage;
        const controller = new AbortController();
        projectHistoryPageRequestRef.current?.abort();
        projectHistoryPageRequestRef.current = controller;
        setProjectHistoryState((state) => state.ownerKey === requestOwnerKey
            ? { ...state, loadingMore: true, pageError: '' }
            : state);
        try {
            const response = await getAIStudioProjectHistory(nextPage, PROJECT_HISTORY_PAGE_SIZE, { signal: controller.signal });
            if (controller.signal.aborted || projectHistoryOwnerKeyRef.current !== requestOwnerKey) return;
            const page = normalizeDesignProjectHistoryPage(response, nextPage, PROJECT_HISTORY_PAGE_SIZE);
            if (!page) {
                setProjectHistoryState((state) => state.ownerKey === requestOwnerKey
                    ? { ...state, loadingMore: false, pageError: 'Backend trả về trang dự án chưa hợp lệ. Bạn có thể thử tải lại trang này.' }
                    : state);
                return;
            }
            setProjectHistoryState((state) => state.ownerKey === requestOwnerKey ? {
                ...state,
                phase: 'ready',
                items: mergeDesignProjectHistoryPages(state.items, page.content),
                page: page.page,
                size: page.size,
                totalElements: page.totalElements,
                totalPages: page.totalPages,
                last: page.last,
                loadingMore: false,
                pageError: '',
            } : state);
        } catch (error) {
            if (controller.signal.aborted || projectHistoryOwnerKeyRef.current !== requestOwnerKey) return;
            const classification = classifyProjectHistoryError(error);
            setProjectHistoryState((state) => state.ownerKey === requestOwnerKey
                ? { ...state, loadingMore: false, pageError: classification.message }
                : state);
        } finally {
            if (projectHistoryPageRequestRef.current === controller) {
                projectHistoryPageRequestRef.current = null;
                if (projectHistoryPageInFlightRef.current === nextPage) projectHistoryPageInFlightRef.current = null;
            }
        }
    }

    function handleOpenProjectSummary(project) {
        if (!user || !persistedGenerationOwnerKey || !project?.projectId) return;
        if (project.projectId === projectIdFromUrl) {
            setProjectReadRevision((revision) => revision + 1);
            setPipelineReadRevision((revision) => revision + 1);
            return;
        }
        const search = new URLSearchParams(location.search);
        search.delete('mode');
        search.set('projectId', project.projectId);
        navigate({ pathname: location.pathname, search: `?${search.toString()}`, hash: location.hash });
    }

    async function runDesignProjectCommand({
        operation,
        payload,
        send,
        validateResponse,
        commandProjectId = confirmedProjectId,
        allowPreparingProject = false,
        versionId = '',
        acceptedVersionField = '',
        acceptedMessage,
    }) {
        if (!isProjectAuthenticated || !commandProjectId || (!allowPreparingProject && visibleProjectState.phase !== 'loaded')) return;
        if (workflowMutationInFlightRef.current) return;
        const ownerKey = generationSessionKey;
        const projectId = commandProjectId;
        const controller = new AbortController();
        const request = { ownerKey, projectId, versionId, controller };
        workflowMutationRequestRef.current = request;
        workflowMutationInFlightRef.current = true;
        setWorkflowCommandState({ ownerKey, projectId, phase: 'submitting', operation, message: 'Đang gửi lệnh đến Backend…' });
        try {
            const command = await getOrCreateDesignCommandKey(
                window.sessionStorage,
                ownerKey,
                projectId,
                operation,
                payload,
            );
            request.command = command;
            if (controller.signal.aborted || workflowMutationRequestRef.current !== request) return;
            if (!command.key) {
                setWorkflowCommandState({
                    ownerKey,
                    projectId,
                    phase: 'blocked',
                    operation,
                    message: 'Có lệnh trước chưa được Backend xác nhận. Chỉ có thể thử lại đúng nội dung cũ bằng Idempotency-Key đã lưu.',
                });
                return;
            }
            const response = await send(command.key, { signal: controller.signal });
            const selectedVersionStillMatches = !versionId
                || selectedReferenceVersionIdRef.current === versionId
                || selectedModelVersionIdRef.current === versionId;
            if (controller.signal.aborted
                || workflowMutationRequestRef.current !== request
                || projectOwnerKeyRef.current !== ownerKey
                || (!allowPreparingProject && projectIdFromUrlRef.current !== projectId)
                || !selectedVersionStillMatches) return;

            if (!validateResponse(response)) {
                setWorkflowCommandState({
                    ownerKey,
                    projectId,
                    phase: 'uncertain',
                    operation,
                    message: 'Backend phản hồi nhưng chưa xác nhận đúng mã lệnh/trạng thái. Đang đọc lại Pipeline và Timeline.',
                });
                setPipelineReadRevision((revision) => revision + 1);
                setTimelineReadRevision((revision) => revision + 1);
                return;
            }
            markDesignCommandKeyOutcome(window.sessionStorage, command, 'accepted');
            const acceptedVersionId = acceptedVersionField && response?.[acceptedVersionField];
            if (operation.startsWith('references-generate') && isBackendUuid(acceptedVersionId)) {
                setSelectedReferenceVersionId(acceptedVersionId);
            } else if ((operation.startsWith('models-generate') || operation.startsWith('model-operation'))
                && isBackendUuid(acceptedVersionId)) {
                setSelectedModelVersionId(acceptedVersionId);
            }
            setWorkflowCommandState({
                ownerKey,
                projectId,
                phase: 'accepted',
                operation,
                message: acceptedMessage || 'Backend đã xác nhận lệnh. Kết quả sẽ hiển thị sau khi Pipeline xác nhận xử lý.',
            });
            setPipelineReadRevision((revision) => revision + 1);
            setTimelineReadRevision((revision) => revision + 1);
        } catch (error) {
            if (controller.signal.aborted || workflowMutationRequestRef.current !== request
                || projectOwnerKeyRef.current !== ownerKey || (!allowPreparingProject && projectIdFromUrlRef.current !== projectId)) return;
            const status = error?.response?.status;
            const errorCode = error?.response?.data?.code;
            if (request.command && ([400, 401, 403, 404, 422, 429].includes(status)
                || status === 409 && errorCode !== 'DESIGN_IDEMPOTENCY_CONFLICT')) {
                markDesignCommandKeyOutcome(window.sessionStorage, request.command, 'rejected');
            }
            setWorkflowCommandState({
                ownerKey,
                projectId,
                phase: status ? 'error' : 'uncertain',
                operation,
                message: getWorkflowCommandErrorMessage(error),
            });
            setPipelineReadRevision((revision) => revision + 1);
            setTimelineReadRevision((revision) => revision + 1);
        } finally {
            if (workflowMutationRequestRef.current === request) {
                workflowMutationRequestRef.current = null;
                workflowMutationInFlightRef.current = false;
            }
        }
    }

    function handleGenerateReferences({ sourceReferenceVersionId = null, revisionFeedback = null, project = visibleProject, prepared = false } = {}) {
        const expectedRevision = project?.revision;
        const payload = sourceReferenceVersionId
            ? buildReferenceRevisionCommand({ sourceReferenceVersionId, revisionFeedback, expectedRevision })
            : (Number.isSafeInteger(expectedRevision) ? { expectedRevision } : null);
        if (!payload) {
            setWorkflowCommandState({ ownerKey: generationSessionKey, projectId: confirmedProjectId, phase: 'error', operation: 'references-generate', message: 'Chưa có project revision hợp lệ hoặc phiên bản nguồn chỉnh sửa chưa đủ điều kiện.' });
            return Promise.resolve(null);
        }
        const nextVersionNumber = (latestReferenceVersion?.versionNumber || 0) + 1;
        const commandProjectId = project?.projectId || confirmedProjectId;
        return runDesignProjectCommand({
            operation: 'references-generate-v' + nextVersionNumber,
            payload,
            commandProjectId,
            allowPreparingProject: prepared,
            send: (key, options) => generateAIStudioProjectReferences(commandProjectId, payload, key, options),
            validateResponse: (response) => isBackendUuid(response?.jobId)
                && isBackendUuid(response?.versionId)
                && response.projectStatus === 'REFERENCES_QUEUED',
            acceptedVersionField: 'versionId',
            acceptedMessage: sourceReferenceVersionId
                ? 'Backend đã xếp lệnh tạo bộ bốn ảnh mới từ phiên bản nguồn đã chọn. HTTP 202 chưa đồng nghĩa ảnh đã hoàn tất.'
                : 'Backend đã xếp lệnh tạo bộ ảnh tham chiếu. HTTP 202 chưa đồng nghĩa ảnh đã hoàn tất.',
        });
    }

    async function handleStartReferenceGeneration() {
        if (workflowMutationInFlightRef.current || referenceStartInFlightRef.current || !pendingOwnerReady) return;
        if (projectIdFromUrl && !confirmedProjectId) {
            setGenError('Đang khôi phục conversation đã chọn. Hãy đợi rồi thử lại.');
            return;
        }
        const generationBlockReason = getReferenceGenerationBlockReason(confirmedProjectId, visiblePipeline);
        if (generationBlockReason) {
            setGenError(generationBlockReason);
            return;
        }
        referenceStartInFlightRef.current = true;
        if (!user || !persistedGenerationOwnerKey) {
            setGenError('Vui lòng đăng nhập để bắt đầu Design Project.');
            referenceStartInFlightRef.current = false;
            return;
        }
        try {
            setGenError('');
            setGenStatus('Đang chuẩn bị conversation trước khi gửi lệnh tạo ảnh…');
            const project = await handleSaveProject({ save: false, shouldNavigate: true });
            if (!project) return;
            await handleGenerateReferences({ project, prepared: !confirmedProjectId });
        } finally {
            referenceStartInFlightRef.current = false;
            setGenStatus('');
        }
    }

    function handleRequestNewConversation() {
        const search = new URLSearchParams(location.search);
        search.delete('projectId');
        search.delete('mode');
        search.set('newChat', createIdempotencyKey());
        navigate({ pathname: location.pathname, search: `?${search.toString()}`, hash: '' });
    }

    function handleContinueEditing() {
        setExitError('');
        if (blocker.state === 'blocked') blocker.reset();
    }

    async function refreshProjectHistoryBeforeExit() {
        const ownerKey = generationSessionKey;
        const response = await getAIStudioProjectHistory(0, PROJECT_HISTORY_PAGE_SIZE);
        if (projectHistoryOwnerKeyRef.current !== ownerKey) throw new Error('Tài khoản đã thay đổi trước khi lịch sử được cập nhật.');
        const page = normalizeDesignProjectHistoryPage(response, 0, PROJECT_HISTORY_PAGE_SIZE);
        if (!page) throw new Error('Backend chưa trả về danh sách lịch sử hợp lệ.');
        setProjectHistoryState({
            ownerKey,
            phase: 'ready',
            items: page.content,
            page: page.page,
            size: page.size,
            totalElements: page.totalElements,
            totalPages: page.totalPages,
            last: page.last,
            loadingMore: false,
            message: '',
            pageError: '',
        });
    }

    async function handleSaveAndExit() {
        if (blocker.state !== 'blocked') return;
        setExitError('');
        const saved = await handleSaveProject({ save: true, shouldNavigate: false });
        if (!saved) {
            setExitError('Chưa lưu được bản nháp. Nội dung vẫn còn trong Studio; hãy sửa lỗi hoặc thử lại.');
            return;
        }
        try {
            await refreshProjectHistoryBeforeExit();
        } catch {
            setExitError('Bản nháp đã được lưu, nhưng chưa thể cập nhật lịch sử. Hãy thử lại trước khi rời cuộc trò chuyện.');
            return;
        }
        blocker.proceed();
    }

    async function handleDiscardAndExit() {
        if (blocker.state !== 'blocked') return;
        setExitError('');
        const project = visibleProject;
        if (project?.projectId && project.workingRevision !== project.savedRevision) {
            const controller = new AbortController();
            try {
                const response = await discardAIStudioProjectConversation(project.projectId, project.revision, { signal: controller.signal });
                const restored = resolveDesignProject(response, project.projectId);
                if (!restored) throw new Error('Backend chưa xác nhận bản nháp đã hoàn nguyên.');
                setProjectState({ ownerKey: generationSessionKey, phase: 'loaded', projectId: project.projectId, project: restored, message: 'Bản nháp làm việc đã được hoàn nguyên theo xác nhận Backend.' });
                await refreshProjectHistoryBeforeExit();
            } catch (error) {
                setExitError(error?.response?.status === 409
                    ? 'Bản nháp đã thay đổi trên Backend. Đang giữ cuộc trò chuyện mở để đọc lại.'
                    : getProjectErrorMessage(error, 'read'));
                return;
            }
        }
        blocker.proceed();
    }

    useEffect(() => {
        if (!newConversationKey) return;
        setInputMode('text');
        setProductType(null);
        setKeychainVariant('ordinary');
        setStyle('Realistic');
        setTextPrompt('');
        clearUploadedFile();
        clearMultiViews();
        localProjectIdRef.current = null;
        localProjectImageSha256Ref.current = null;
        localProjectMultiFingerprintRef.current = null;
        setSelectedReferenceVersionId('');
        setSelectedModelVersionId('');
        setReferenceViewState({ ownerKey: generationSessionKey, projectId: '', versionId: '', phase: 'idle', items: [], message: '' });
        dispatchGenerationResults({ type: 'reset-preview', ownerKey: generationSessionKey });
    }, [newConversationKey]);

    function handleApproveReferences(versionId, decision, feedback = '') {
        const payload = { decision, feedback };
        return runDesignProjectCommand({
            operation: 'reference-approval-' + versionId,
            payload,
            versionId,
            send: (key, options) => approveAIStudioProjectReference(confirmedProjectId, versionId, payload, key, options),
            validateResponse: (response) => isBackendUuid(response?.approvalId)
                && BACKEND_PROJECT_STATUSES.has(response?.projectStatus)
                && ['APPROVED', 'CHANGES_REQUESTED'].includes(response?.versionStatus),
            acceptedMessage: decision === 'APPROVED'
                ? 'Backend đã ghi nhận quyết định duyệt ảnh. Đang cập nhật Pipeline.'
                : 'Backend đã ghi nhận yêu cầu chỉnh sửa. Chọn góc và gửi nội dung chỉnh sửa để tạo revision.',
        });
    }

    function handleGenerateModel(referenceVersionId, revisionFeedback = null) {
        const payload = { referenceVersionId, revisionFeedback };
        const nextVersionNumber = (latestModelVersion?.versionNumber || 0) + 1;
        return runDesignProjectCommand({
            operation: 'models-generate-v' + nextVersionNumber,
            payload,
            versionId: referenceVersionId,
            send: (key, options) => generateAIStudioProjectModel(confirmedProjectId, payload, key, options),
            validateResponse: (response) => isBackendUuid(response?.jobId)
                && isBackendUuid(response?.versionId)
                && response.projectStatus === 'MODEL_QUEUED',
            acceptedVersionField: 'versionId',
            acceptedMessage: 'Backend đã xếp lệnh tạo model. HTTP 202 chưa đồng nghĩa model đã hoàn tất.',
        });
    }

    function handleApproveModel(modelVersionId, decision, feedback = '') {
        const payload = { decision, feedback };
        return runDesignProjectCommand({
            operation: 'model-approval-' + modelVersionId,
            payload,
            versionId: modelVersionId,
            send: (key, options) => approveAIStudioProjectModel(confirmedProjectId, modelVersionId, payload, key, options),
            validateResponse: (response) => isBackendUuid(response?.approvalId)
                && BACKEND_PROJECT_STATUSES.has(response?.projectStatus)
                && ['APPROVED', 'CHANGES_REQUESTED'].includes(response?.versionStatus),
            acceptedMessage: decision === 'APPROVED'
                ? 'Backend đã ghi nhận quyết định duyệt model. Đang cập nhật Pipeline.'
                : 'Backend đã ghi nhận yêu cầu chỉnh sửa model. Bạn có thể gửi revision với nội dung mới.',
        });
    }

    function handleStartModelOperation(sourceModelVersionId, { operationType, instructions, options = {} } = {}) {
        if (!config.features.aiStudioAdvancedOperations) return;
        if (!['RETEXTURE', 'SPLIT', 'REPAIR'].includes(operationType) || !isBackendUuid(sourceModelVersionId)) return;
        const payload = { operationType, instructions: instructions || '', options, confirmedPaidOperation: true };
        return runDesignProjectCommand({
            operation: `model-operation-${operationType.toLowerCase()}-${sourceModelVersionId}`,
            payload,
            versionId: sourceModelVersionId,
            send: (key, requestOptions) => createAIStudioModelOperation(
                confirmedProjectId,
                sourceModelVersionId,
                { ...payload, idempotencyKey: key },
                key,
                requestOptions,
            ),
            validateResponse: (response) => isBackendUuid(response?.operationId)
                && ['PENDING', 'PROCESSING'].includes(response?.status)
                && response?.sourceModelVersionId === sourceModelVersionId
                && (response?.outputModelVersionId == null || isBackendUuid(response.outputModelVersionId)),
            acceptedVersionField: 'outputModelVersionId',
            acceptedMessage: 'Backend đã xếp thao tác hậu xử lý. Chưa có request provider nào được xác nhận hoàn tất; theo dõi job trong Lịch sử.',
        });
    }

    function handleFinalizeDesign(modelVersionId) {
        if (!config.features.aiStudioAdvancedOperations) return;
        if (!isBackendUuid(modelVersionId)) return;
        const payload = { modelVersionId };
        return runDesignProjectCommand({
            operation: `final-design-${modelVersionId}`,
            payload,
            versionId: modelVersionId,
            send: (key, requestOptions) => finalizeAIStudioDesign(
                confirmedProjectId,
                { modelVersionId, idempotencyKey: key },
                key,
                requestOptions,
            ),
            validateResponse: (response) => response?.modelVersionId === modelVersionId
                && ['PASS', 'NEEDS_FIX', 'FAIL', 'UNAVAILABLE'].includes(response?.printabilityState)
                && typeof response?.artifactSha256 === 'string' && /^[0-9a-f]{64}$/i.test(response.artifactSha256)
                && typeof response?.finalizedAt === 'string' && Number.isFinite(Date.parse(response.finalizedAt)),
            acceptedMessage: 'Thiết kế đã được lưu theo xác nhận Backend. Có thể mở lại từ Lịch sử.',
        });
    }

    async function handleLoadShopColorPalette() {
        if (!confirmedProjectId || !isProjectAuthenticated
            || ['loading', 'ready'].includes(visibleShopColorPaletteState.phase)) return;
        colorPaletteRequestRef.current?.abort();
        const controller = new AbortController();
        colorPaletteRequestRef.current = controller;
        const requestOwnerKey = generationSessionKey;
        const requestProjectId = confirmedProjectId;
        setShopColorPaletteState({ ownerKey: requestOwnerKey, projectId: requestProjectId, phase: 'loading', colors: [], message: 'Đang đọc bảng màu cửa hàng…' });
        try {
            const result = await getAIStudioColorPalette({ signal: controller.signal });
            if (controller.signal.aborted || projectOwnerKeyRef.current !== requestOwnerKey
                || projectIdFromUrlRef.current !== requestProjectId) return;
            if (!Array.isArray(result)) throw new Error('Invalid color palette response');
            const colors = result.filter((color) => Number.isSafeInteger(color?.colorId) && color.colorId > 0
                && typeof color.name === 'string' && color.name.trim()
                && typeof color.hexCode === 'string' && /^#[\da-f]{6}$/i.test(color.hexCode))
                .map(({ colorId, name, hexCode }) => ({ colorId, name: name.trim(), hexCode: hexCode.toLowerCase() }));
            setShopColorPaletteState({ ownerKey: requestOwnerKey, projectId: requestProjectId, phase: 'ready', colors, message: '' });
        } catch {
            if (controller.signal.aborted || projectOwnerKeyRef.current !== requestOwnerKey
                || projectIdFromUrlRef.current !== requestProjectId) return;
            setShopColorPaletteState({ ownerKey: requestOwnerKey, projectId: requestProjectId, phase: 'error', colors: [], message: 'Chưa đọc được bảng màu cửa hàng. Bạn vẫn có thể nhập mô tả phối màu.' });
        } finally {
            if (colorPaletteRequestRef.current === controller) colorPaletteRequestRef.current = null;
        }
    }

    function cancelMutationForSelectedVersion(versionId) {
        const pending = workflowMutationRequestRef.current;
        if (!pending || pending.versionId !== versionId) return;
        pending.controller.abort();
        workflowMutationRequestRef.current = null;
        workflowMutationInFlightRef.current = false;
        setWorkflowCommandState({
            ownerKey: pending.ownerKey,
            projectId: pending.projectId,
            phase: 'uncertain',
            operation: '',
            message: 'Đã dừng chờ phản hồi cho phiên bản cũ. Backend có thể đã nhận lệnh; chỉ thử lại đúng nội dung cũ để dùng lại cùng Idempotency-Key.',
        });
    }

    function handleSelectReferenceVersion(versionId) {
        if (selectedReferenceVersionId && selectedReferenceVersionId !== versionId) cancelMutationForSelectedVersion(selectedReferenceVersionId);
        setSelectedReferenceVersionId(versionId);
    }

    function handleSelectModelVersion(modelVersionId) {
        if (selectedModelVersionId && selectedModelVersionId !== modelVersionId) cancelMutationForSelectedVersion(selectedModelVersionId);
        setSelectedModelVersionId(modelVersionId);
    }

    return (
        <div className="ai-studio-page-shell">
            <AIStudioWorkspace
                advancedModelOperationsEnabled={config.features.aiStudioAdvancedOperations}
                inputMode={inputMode}
                setInputMode={(value) => updateProjectInput(setInputMode, value)}
                productType={productType}
                setProductType={(value) => updateProjectInput(setProductType, value)}
                keychainVariant={keychainVariant}
                setKeychainVariant={(value) => updateProjectInput(setKeychainVariant, value)}
                style={style}
                setStyle={(value) => updateProjectInput(setStyle, value)}
                textPrompt={textPrompt}
                setTextPrompt={(value) => updateProjectInput(setTextPrompt, value)}
                uploadedImg={uploadedImg}
                onUploadFile={setUploadedFile}
                clearUploadedFile={clearUploadedFile}
                uploadError={uploadError}
                multiViews={multiViews}
                extraViewSlots={extraViewSlots}
                multiUploadError={multiUploadError}
                isPreparingMulti={pendingMultiHashes > 0}
                onMultiViewFile={handleMultiViewFile}
                onRemoveMultiView={removeMultiView}
                onAddExtraViewSlot={addExtraViewSlot}
                onClearMultiViews={clearMultiViews}
                isGenerated={isGenerated}
                selectedGeneration={selectedGeneration}
                modelViewer={isGenerated && selectedGeneration ? (
                    <div className="ai-studio__model-viewer">
                        <Suspense fallback={
                            <div className="ai-studio__viewer-loading" role="status">
                                <span className="ai-studio__spinner" />
                                <span>Đang mở mô hình 3D…</span>
                            </div>
                        }>
                            <ThreeDViewer
                                stlUrl={selectedGeneration.modelUrl}
                                imgSrc={selectedGeneration.img || null}
                                modelColor="#e2e8f0"
                                dimensions={selectedGeneration.dimensions}
                                partDefinitions={selectedGeneration.parts}
                                onCustomizationChange={handleViewerCustomizationChange}
                                allowDownload={false}
                                allowAiEdit={false}
                            />
                        </Suspense>
                    </div>
                ) : null}
                genError={visibleGenError}
                genStatus={visibleGenStatus}
                onGenerate={handleStartReferenceGeneration}
                isGenerating={isGenerating}
                activeJobId={isGenerationPending ? activeJobId : null}
                requestConfirmed={Boolean(activeJobId || selectedGeneration)}
                requestIndeterminate={generationSubmission.status === 'pending' && !activeJobId}
                historyItems={sessionHistory}
                legacyHistoryState={visibleLegacyHistoryState}
                onRetryLegacyHistory={() => setLegacyHistoryReloadRevision((revision) => revision + 1)}
                onSelectGeneration={handleSelectGeneration}
                projectHistoryState={visibleProjectHistoryState}
                currentProjectId={projectIdFromUrl}
                conversationKey={newConversationKey}
                conversationLifecycle={conversationLifecycle}
                exitGuardOpen={blocker.state === 'blocked'}
                exitGuardError={exitError}
                exitContinueButtonRef={exitContinueButtonRef}
                onSaveAndExit={handleSaveAndExit}
                onDiscardAndExit={handleDiscardAndExit}
                onContinueEditing={handleContinueEditing}
                onRequestNewConversation={handleRequestNewConversation}
                onOpenProject={handleOpenProjectSummary}
                onLoadMoreProjects={handleLoadMoreProjects}
                onRetryProjectHistory={() => setProjectHistoryReloadRevision((revision) => revision + 1)}
                onResetPreview={() => dispatchGenerationResults({ type: 'reset-preview', ownerKey: generationSessionKey })}
                isProjectAuthenticated={isProjectAuthenticated}
                authLoading={authLoading}
                isSavingProject={isSavingProject}
                isPreparingImage={isPreparingImage}
                projectState={visibleProjectState}
                onReloadProject={() => setProjectReadRevision((revision) => revision + 1)}
                pipelineState={visiblePipelineState}
                onReloadPipeline={() => setPipelineReadRevision((revision) => revision + 1)}
                timelineState={visibleTimelineState}
                onReloadTimeline={() => setTimelineReadRevision((revision) => revision + 1)}
                referenceViewState={visibleReferenceViewState}
                modelArtifactState={visibleModelArtifactState}
                selectedReferenceVersionId={selectedReferenceVersion?.versionId || ''}
                selectedModelVersionId={selectedModelVersion?.modelVersionId || ''}
                onSelectReferenceVersion={handleSelectReferenceVersion}
                onSelectModelVersion={handleSelectModelVersion}
                workflowCommandState={visibleWorkflowCommandState}
                isWorkflowMutationInFlight={workflowMutationInFlightRef.current}
                shopColorPaletteState={visibleShopColorPaletteState}
                onLoadShopColorPalette={handleLoadShopColorPalette}
                onRunModelOperation={handleStartModelOperation}
                onFinalizeDesign={handleFinalizeDesign}
                onGenerateReferences={handleGenerateReferences}
                onApproveReferences={handleApproveReferences}
                onGenerateModel={handleGenerateModel}
                onApproveModel={handleApproveModel}
                designProjectModelViewer={['validated', 'ready'].includes(visibleModelArtifactState.phase) ? (
                    <div className="ai-studio__model-viewer" data-testid="design-project-model-viewer">
                        <Suspense fallback={
                            <div className="ai-studio__viewer-loading" role="status">
                                <span className="ai-studio__spinner" />
                                <span>Đang mở GLB của dự án…</span>
                            </div>
                        }>
                            <ThreeDViewer
                                modelUrl={visibleModelArtifactState.viewerUrl}
                                modelColor="#e2e8f0"
                                presentationMode
                                enableCameraControls
                                fixedExportFormat="glb"
                                allowColorCustomization={false}
                                allowDimensionCustomization={false}
                                allowSegmentedCustomization={false}
                                allowDownload={false}
                                allowAiEdit={false}
                                preserveOriginalMaterials
                                requireRenderableGLB
                                enableSplitPreview={selectedIsConfirmedSplitOutput}
                                splitPreviewParts={selectedSplitPreviewParts}
                                onModelLoadState={handleDesignModelLoadState}
                            />
                        </Suspense>
                    </div>
                ) : null}
                designProjectPrintReadinessState={visiblePrintReadinessState}
                onRetryPrintReadiness={retryPrintReadiness}
                onOpenDesignProjectPrintPreparation={openDesignProjectPrintPreparation}
            />

        </div>
    );
}
