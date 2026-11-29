import { forwardRef, useEffect, useLayoutEffect, useReducer, useRef, useState } from 'react';
import {
    editChatSidebarReducer,
    initialEditChatSidebarState,
    MULTI_VIEW_SLOTS,
    getStudioApiInputMode,
    getStudioWorkflowSteps,
    getStylesForProduct,
    getValidStyleForProduct,
    isStudioGenerateActionDisabled,
} from '../features/ai-studio/studioPresentation.js';
import { getNextStudioInputMode } from '../features/ai-studio/inputMode.js';
import { canRetryReferenceGeneration, getPipelineJobFailureMessage, getPipelineStatusLabel, hasActivePipelineJobs } from '../features/ai-studio/pipelinePresentation.js';
import { hasCompleteReferenceViewSlots } from '../features/ai-studio/projectWorkflowPresentation.js';
import { getReferenceRevisionEligibility, isLatestApprovedCompleteReference } from '../features/ai-studio/conversationLifecycle.js';
import { DEFAULT_AUTO_SPLIT_INSTRUCTION, getModelOperationAvailability, getOperationCreditSummary, getOperationRetentionMessage, getOperationStatusLabel, getOperationTypeLabel, getPrintabilityPresentation, validateModelOperationInstructions } from '../features/ai-studio/modelOperationsPresentation.js';
import {
    clampStudioSidebarWidth,
    DEFAULT_STUDIO_SIDEBAR_WIDTH,
    getStudioSidebarBounds,
    getStudioSidebarKeyboardWidth,
    readStudioSidebarWidth,
    writeStudioSidebarWidth,
    readStudioSidebarCollapsed,
    writeStudioSidebarCollapsed,
} from '../features/ai-studio/resizableSidebar.js';

const PRODUCTS = [
    { id: 'keychain', label: 'Móc khóa' },
    { id: 'night-light', label: 'Đèn ngủ' },
    { id: 'figure', label: 'Tượng 3D' },
];

const INPUT_MODES = [
    { id: 'text', label: 'Text to 3D', icon: 'edit_note' },
    { id: 'image', label: 'Image to 3D', icon: 'image' },
    { id: 'multi', label: 'Nhiều góc ảnh', icon: 'collections' },
];

function Icon({ children, className = '' }) {
    return <span aria-hidden="true" className={`material-symbols-outlined ${className}`}>{children}</span>;
}

const StudioButton = forwardRef(function StudioButton({ children, className = '', ...props }, ref) {
    return <button {...props} ref={ref} className={`ai-studio__button ${className}`}>{children}</button>;
});

function ConversationExitDialog({ open, error, onSave, onDiscard, onContinue, continueButtonRef }) {
    const onContinueRef = useRef(onContinue);
    onContinueRef.current = onContinue;
    useEffect(() => {
        if (!open) return undefined;
        const previousFocus = document.activeElement;
        const focusFrame = window.requestAnimationFrame(() => continueButtonRef?.current?.focus());
        function handleKeyDown(event) {
            if (event.key === 'Escape') {
                event.preventDefault();
                onContinueRef.current?.();
                return;
            }
            if (event.key !== 'Tab') return;
            const dialog = document.querySelector('[data-ai-studio-exit-dialog="true"]');
            const controls = dialog?.querySelectorAll('button:not(:disabled)') || [];
            if (!controls.length) return;
            const first = controls[0];
            const last = controls[controls.length - 1];
            if (event.shiftKey && document.activeElement === first) {
                event.preventDefault();
                last.focus();
            } else if (!event.shiftKey && document.activeElement === last) {
                event.preventDefault();
                first.focus();
            }
        }
        document.addEventListener('keydown', handleKeyDown);
        return () => {
            window.cancelAnimationFrame(focusFrame);
            document.removeEventListener('keydown', handleKeyDown);
            if (previousFocus?.isConnected) previousFocus.focus();
        };
    }, [open, continueButtonRef]);

    if (!open) return null;
    return <div className="ai-studio__exit-overlay">
        <section className="ai-studio__exit-dialog" role="dialog" aria-modal="true" aria-labelledby="studio-exit-title" aria-describedby="studio-exit-description" data-ai-studio-exit-dialog="true">
            <h2 id="studio-exit-title">Rời cuộc trò chuyện?</h2>
            <p id="studio-exit-description">Các thay đổi chưa được lưu sẽ mất nếu bạn rời đi.</p>
            {error && <p className="ai-studio__error" role="alert">{error}</p>}
            <div className="ai-studio__exit-actions">
                <StudioButton type="button" className="ai-studio__button--primary" onClick={onSave}>Lưu và thoát</StudioButton>
                <StudioButton type="button" className="ai-studio__button--secondary" onClick={onDiscard}>Không lưu và thoát</StudioButton>
                <StudioButton ref={continueButtonRef} type="button" className="ai-studio__button--text" onClick={onContinue}>Tiếp tục thiết kế</StudioButton>
            </div>
        </section>
    </div>;
}

function PipelinePanel({
    state,
    onReload,
    timelineState,
    onReloadTimeline,
    referenceViewState,
    modelArtifactState,
    selectedReferenceVersionId,
    selectedModelVersionId,
    onSelectReferenceVersion,
    onSelectModelVersion,
    workflowCommandState,
    isWorkflowMutationInFlight,
    shopColorPaletteState,
    onLoadShopColorPalette,
    onRunModelOperation,
    onFinalizeDesign,
    canMutate = false,
    advancedModelOperationsEnabled = false,
    onGenerateReferences,
    onApproveReferences,
    onGenerateModel,
    onApproveModel,
}) {
    const [referenceFeedback, setReferenceFeedback] = useState('');
    const [referenceRevisionFeedback, setReferenceRevisionFeedback] = useState('');
    const [modelFeedback, setModelFeedback] = useState('');
    const [modelRevisionFeedback, setModelRevisionFeedback] = useState('');
    const [modelTool, setModelTool] = useState('');
    const [operationInstructions, setOperationInstructions] = useState('');
    const [splitMode, setSplitMode] = useState('auto');
    const [styleImage, setStyleImage] = useState(null);
    const [selectedShopColorId, setSelectedShopColorId] = useState(null);
    const [styleImageError, setStyleImageError] = useState('');
    const [confirmOperation, setConfirmOperation] = useState(false);
    const [confirmFinalize, setConfirmFinalize] = useState(false);
    const [operationFormError, setOperationFormError] = useState('');
    if (!state || state.phase === 'idle') return null;
    const pipeline = state.pipeline;
    const latestReference = pipeline?.referenceVersions.at(-1);
    const latestModel = pipeline?.modelVersions.at(-1);
    const isPipelineConfirmed = ['ready', 'empty'].includes(state.phase);
    const selectedReference = pipeline?.referenceVersions.find((version) => version.versionId === selectedReferenceVersionId);
    const selectedModel = pipeline?.modelVersions.find((version) => version.modelVersionId === selectedModelVersionId);
    const selectedPrintability = getPrintabilityPresentation(selectedModel?.printability, modelArtifactState?.sha256);
    const terminalPrintability = selectedPrintability.state !== 'CHECKING';
    const canFinalizeSelected = canMutate && isPipelineConfirmed && selectedModel?.status === 'APPROVED'
        && selectedModel?.artifactAvailable === true && modelArtifactState?.phase === 'ready' && terminalPrintability;
    const operationAvailabilityOptions = { hasActiveWork: hasActivePipelineJobs(pipeline) };
    const canRepair = getModelOperationAvailability('REPAIR', selectedModel, modelArtifactState, selectedPrintability, operationAvailabilityOptions);
    const canRetexture = getModelOperationAvailability('RETEXTURE', selectedModel, modelArtifactState, selectedPrintability, operationAvailabilityOptions);
    const canSplit = getModelOperationAvailability('SPLIT', selectedModel, modelArtifactState, selectedPrintability, { ...operationAvailabilityOptions, splitMode, inputMode: pipeline?.inputMode });

    async function handleStyleImage(event) {
        const file = event.target.files?.[0];
        setStyleImageError('');
        setStyleImage(null);
        if (!file) return;
        if (!['image/png', 'image/jpeg', 'image/webp'].includes(file.type) || file.size > 20 * 1024 * 1024) {
            setStyleImageError('Chọn ảnh PNG, JPEG hoặc WebP tối đa 20 MiB.');
            event.target.value = '';
            return;
        }
        try {
            const dataUri = await new Promise((resolve, reject) => {
                const reader = new FileReader();
                reader.onload = () => typeof reader.result === 'string' ? resolve(reader.result) : reject(new Error('Invalid image data'));
                reader.onerror = () => reject(new Error('Unable to read image'));
                reader.readAsDataURL(file);
            });
            setStyleImage({ name: file.name, dataUri });
        } catch {
            setStyleImageError('Không đọc được ảnh phong cách.');
        }
    }

    function submitPaidOperation() {
        if (!confirmOperation || !modelTool || isWorkflowMutationInFlight) return;
        const validationError = validateModelOperationInstructions(modelTool, splitMode, operationInstructions,
            Boolean(styleImage), Boolean(selectedShopColorId));
        if (validationError) {
            setOperationFormError(validationError);
            setConfirmOperation(false);
            return;
        }
        const options = modelTool === 'SPLIT' ? { mode: splitMode }
            : modelTool === 'RETEXTURE' && styleImage ? { imageStyleDataUri: styleImage.dataUri }
                : modelTool === 'RETEXTURE' && selectedShopColorId ? { paletteColorId: selectedShopColorId } : {};
        onRunModelOperation?.(selectedModel?.modelVersionId, {
            operationType: modelTool,
            instructions: modelTool === 'SPLIT' && splitMode === 'auto' && !operationInstructions.trim()
                ? DEFAULT_AUTO_SPLIT_INSTRUCTION
                : operationInstructions.trim(),
            options,
        });
        setConfirmOperation(false);
        setOperationFormError('');
    }
    const latestJob = pipeline?.jobs.at(-1);
    const canGenerateReferences = canMutate && isPipelineConfirmed && pipeline
        && (pipeline.projectStatus === 'DRAFT'
            || canRetryReferenceGeneration(pipeline.projectStatus, latestJob));
    const selectedReferenceEditEligibility = getReferenceRevisionEligibility(selectedReference, selectedReferenceVersionId);
    const canReviseReferences = canMutate && isPipelineConfirmed
        && ['REFERENCES_REVIEW', 'REFERENCES_APPROVED', 'COMPLETED', 'FAILED'].includes(pipeline?.projectStatus)
        && selectedReferenceEditEligibility.eligible;
    const canApproveReferences = canMutate && isPipelineConfirmed && pipeline?.projectStatus === 'REFERENCES_REVIEW'
        && selectedReference?.versionId === latestReference?.versionId
        && selectedReference?.status === 'READY_FOR_REVIEW'
        && hasCompleteReferenceViewSlots(selectedReference.availableViews)
        && referenceViewState?.versionId === selectedReference.versionId
        && referenceViewState?.phase === 'ready'
        && hasCompleteReferenceViewSlots(referenceViewState.items?.filter((item) => item.phase === 'ready').map((item) => item.slot));
    const canGenerateModel = canMutate && isPipelineConfirmed && pipeline
        && isLatestApprovedCompleteReference(pipeline.referenceVersions, selectedReferenceVersionId)
        && (pipeline.projectStatus === 'REFERENCES_APPROVED'
            || pipeline.projectStatus === 'MODEL_REVIEW' && latestModel?.status === 'CHANGES_REQUESTED'
            || pipeline.projectStatus === 'FAILED' && latestJob?.stage === 'MODEL_MESH'
                && latestJob.status === 'FAILED' && latestModel?.status === 'FAILED');
    const canApproveModel = canMutate && isPipelineConfirmed && pipeline?.projectStatus === 'MODEL_REVIEW'
        && selectedModel?.modelVersionId === latestModel?.modelVersionId
        && selectedModel?.status === 'READY_FOR_REVIEW'
        && selectedModel?.artifactAvailable === true
        && modelArtifactState?.modelVersionId === selectedModel.modelVersionId
        && modelArtifactState?.phase === 'ready';
    const canManuallyContinue = state.phase === 'paused'
        || (state.phase === 'ready' && state.pollingStopped && hasActivePipelineJobs(pipeline));
    const showRetry = state.phase === 'error' || canManuallyContinue;

    return (
        <section className="ai-studio__pipeline" aria-labelledby="studio-pipeline-heading">
            <h4 id="studio-pipeline-heading">Design Pipeline</h4>
            {state.message && state.phase !== 'loading' && <p className={state.phase === 'error' ? 'ai-studio__error' : 'ai-studio__notice'} role={state.phase === 'error' ? 'alert' : 'status'} aria-live="polite">{state.message}</p>}
            {state.phase === 'loading' && <p className="ai-studio__helper" role="status" aria-live="polite">{state.message || 'Đang đọc trạng thái Pipeline từ Backend…'}</p>}
            {state.phase === 'empty' && <p className="ai-studio__notice" role="status">Dự án đã được lưu, nhưng chưa có phiên bản ảnh tham chiếu, model hoặc công việc Pipeline nào được Backend ghi nhận.</p>}
            {state.phase === 'ready' && <p className="sr-only" role="status" aria-live="polite">Đã cập nhật trạng thái Pipeline từ Backend.</p>}
            {pipeline && <div className="ai-studio__pipeline-content">
                {pipeline.referenceVersions.length > 0 && <section className="ai-studio__pipeline-group" aria-label="Reference Versions">
                    <h5>Reference Versions</h5>
                    <ol>
                        {pipeline.referenceVersions.map((version) => <li key={version.versionId}>
                            <strong>Version {version.versionNumber}</strong>
                            <span>{getPipelineStatusLabel(version.status, 'reference')}</span>
                            <span>Available views: {version.availableViews.length ? version.availableViews.join(', ') : '—'}</span>
                            {version.parentVersionId && <span>Parent version: {version.parentVersionId}</span>}
                            <time dateTime={version.createdAt}>{version.createdAt}</time>
                        </li>)}
                    </ol>
                </section>}
                {pipeline.modelVersions.length > 0 && <section className="ai-studio__pipeline-group" aria-label="Model Versions">
                    <h5>Model Versions</h5>
                    <ol>
                        {pipeline.modelVersions.map((version) => <li key={version.modelVersionId}>
                            <strong>Version {version.versionNumber}</strong>
                            <span>{getPipelineStatusLabel(version.status, 'model')}</span>
                            {version.referenceVersionId && <span>Reference version: {version.referenceVersionId}</span>}
                            <span>Artifact: {version.artifactAvailable ? 'Có sẵn' : 'Chưa có'}</span>
                            {version.supersedesModelVersionId && <span>Supersedes model: {version.supersedesModelVersionId}</span>}
                            <time dateTime={version.createdAt}>{version.createdAt}</time>
                        </li>)}
                    </ol>
                </section>}
                {pipeline.jobs.length > 0 && <section className="ai-studio__pipeline-group" aria-label="Pipeline Jobs">
                    <h5>Pipeline Jobs</h5>
                    <ol>
                        {pipeline.jobs.map((job) => <li key={job.jobId}>
                            <strong>{job.stage}</strong>
                            <span>{getPipelineStatusLabel(job.status, 'job')}</span>
                            <span>Attempt: {job.attemptCount}</span>
                            <time dateTime={job.updatedAt}>Updated: {job.updatedAt}</time>
                            {getPipelineJobFailureMessage(job) && <span className="ai-studio__pipeline-safe-error">{getPipelineJobFailureMessage(job)}</span>}
                        </li>)}
                    </ol>
                </section>}
                {state.pollingStopped === 'limit' && <p className="ai-studio__helper" role="status">Đã tạm dừng tự cập nhật sau giới hạn theo dõi. Bạn có thể đọc lại Pipeline thủ công.</p>}
            </div>}
            {showRetry && <StudioButton type="button" className="ai-studio__button--text" onClick={onReload}>
                {state.phase === 'error' ? 'Thử đọc lại' : 'Đọc lại Pipeline'}
            </StudioButton>}
            {workflowCommandState?.message && workflowCommandState.projectId === pipeline?.projectId && <p
                className={['error', 'uncertain', 'blocked'].includes(workflowCommandState.phase) ? 'ai-studio__error' : 'ai-studio__notice'}
                role={['error', 'uncertain', 'blocked'].includes(workflowCommandState.phase) ? 'alert' : 'status'}
                aria-live="polite"
            >{workflowCommandState.message}</p>}
            {pipeline && <section className="ai-studio__workflow-actions" aria-label="Design Project actions">
                {pipeline.referenceProviderAvailable === false && <p className="ai-studio__notice" role="status">GPT Image đang tắt hoặc chưa xác minh được trạng thái; ảnh tham chiếu sẽ tiếp tục ở hàng đợi và chưa gửi yêu cầu đến provider.</p>}
                {pipeline.modelProviderAvailable === false && <p className="ai-studio__notice" role="status">Meshy đang tắt hoặc chưa xác minh được trạng thái; yêu cầu tạo model chưa thể được gửi đến provider.</p>}
                <section id="studio-reference-workflow" className="ai-studio__pipeline-group" aria-label="Reference review">
                    <h5>Ảnh tham chiếu</h5>
                    {pipeline.referenceVersions.length > 0 && <label className="ai-studio__workflow-field">
                        <span>Phiên bản ảnh</span>
                        <select aria-label="Phiên bản ảnh tham chiếu" value={selectedReference?.versionId || ''} onChange={event => onSelectReferenceVersion?.(event.target.value)}>
                            {pipeline.referenceVersions.map(version => <option key={version.versionId} value={version.versionId}>Version {version.versionNumber} · {getPipelineStatusLabel(version.status, 'reference')}</option>)}
                        </select>
                    </label>}
                    {referenceViewState?.phase === 'loading' && <p className="ai-studio__helper" role="status">Đang tải ảnh tham chiếu…</p>}
                    {referenceViewState?.message && referenceViewState.phase !== 'loading' && <p className="ai-studio__notice" role="status">{referenceViewState.message}</p>}
                    {referenceViewState?.items?.filter(item => item.phase === 'ready').length > 0 && <div className="ai-studio__reference-views">
                        {referenceViewState.items.filter(item => item.phase === 'ready').map(item => <figure key={item.slot}>
                            <img src={item.url} alt={'Ảnh tham chiếu ' + item.slot} />
                            <figcaption>{item.slot}</figcaption>
                        </figure>)}
                    </div>}
                    {canGenerateReferences && <StudioButton type="button" className="ai-studio__button--primary" disabled={isWorkflowMutationInFlight} onClick={() => onGenerateReferences?.({ sourceReferenceVersionId: null, revisionFeedback: null })}>
                        {pipeline.projectStatus === 'FAILED' ? 'Thử lại tạo ảnh tham chiếu' : 'Tạo ảnh tham chiếu'}
                    </StudioButton>}
                    {canApproveReferences && <div className="ai-studio__workflow-form">
                        <label className="ai-studio__workflow-field"><span>Phản hồi duyệt ảnh (không bắt buộc)</span><textarea maxLength={2000} value={referenceFeedback} onChange={event => setReferenceFeedback(event.target.value)} /></label>
                        <div className="ai-studio__workflow-buttons">
                            <StudioButton type="button" className="ai-studio__button--primary" disabled={isWorkflowMutationInFlight} onClick={() => onApproveReferences?.(selectedReference.versionId, 'APPROVED', referenceFeedback)}>Duyệt ảnh tham chiếu</StudioButton>
                            <StudioButton type="button" className="ai-studio__button--secondary" disabled={isWorkflowMutationInFlight || !referenceFeedback.trim()} onClick={() => onApproveReferences?.(selectedReference.versionId, 'CHANGES_REQUESTED', referenceFeedback)}>Yêu cầu chỉnh sửa</StudioButton>
                        </div>
                    </div>}
                    {canReviseReferences && <div className="ai-studio__workflow-form">
                        <p className="ai-studio__helper">Tạo lại toàn bộ bốn ảnh từ Version {selectedReference.versionNumber}; bộ ảnh cũ được giữ nguyên.</p>
                        <label className="ai-studio__workflow-field"><span>Nội dung chỉnh sửa</span><textarea maxLength={2000} value={referenceRevisionFeedback} onChange={event => setReferenceRevisionFeedback(event.target.value)} /></label>
                        <StudioButton type="button" className="ai-studio__button--primary" disabled={isWorkflowMutationInFlight || !referenceRevisionFeedback.trim()} onClick={() => onGenerateReferences?.({ sourceReferenceVersionId: selectedReference.versionId, revisionFeedback: referenceRevisionFeedback.trim() })}>Tạo bộ bốn ảnh mới</StudioButton>
                    </div>}
                </section>
                <section className="ai-studio__pipeline-group" aria-label="Model review">
                    <h5>Model 3D</h5>
                    {selectedModel && <div id="studio-model-tools" tabIndex={-1} className="ai-studio__model-tools" aria-label="Công cụ hoàn thiện thiết kế">
                        <section className="ai-studio__printability" aria-live="polite">
                            <strong>Khả năng in sơ bộ: {selectedPrintability.label}</strong>
                            <p>Kết quả chỉ áp dụng cho đúng artifact đang tải và không đảm bảo sản phẩm đạt yêu cầu sản xuất.</p>
                            {selectedModel.printability?.report && selectedPrintability.state !== 'UNAVAILABLE' && <pre>{JSON.stringify(selectedModel.printability.report, null, 2)}</pre>}
                            {selectedPrintability.state === 'UNAVAILABLE' && selectedModel.printability && <p>Mã lỗi an toàn: {selectedModel.printability.safeErrorCode || 'không có'} · Kết quả chưa khớp SHA-256 artifact hiện tại.</p>}
                        </section>
                        <div className="ai-studio__model-tool-buttons">
                            <StudioButton type="button" className="ai-studio__button--secondary" onClick={() => { setModelTool('REFERENCE_EDIT'); document.getElementById('studio-reference-workflow')?.scrollIntoView({ behavior: 'smooth', block: 'center' }); }}>Chỉnh sửa thiết kế</StudioButton>
                            {advancedModelOperationsEnabled && <>
                                <StudioButton type="button" className="ai-studio__button--secondary" disabled={!canRetexture.enabled} title={canRetexture.reason || ''} onClick={() => { setModelTool(modelTool === 'RETEXTURE' ? '' : 'RETEXTURE'); setConfirmOperation(false); if (shopColorPaletteState?.phase === 'idle') onLoadShopColorPalette?.(); }}>Phối màu / texture</StudioButton>
                                <StudioButton type="button" className="ai-studio__button--secondary" disabled={!canSplit.enabled} title={selectedModel.splitIneligibleReason || canSplit.reason || ''} onClick={() => { setModelTool(modelTool === 'SPLIT' ? '' : 'SPLIT'); setConfirmOperation(false); }}>Tách model</StudioButton>
                                {selectedPrintability.canRepair && <StudioButton type="button" className="ai-studio__button--secondary" disabled={!canRepair.enabled} onClick={() => { setModelTool(modelTool === 'REPAIR' ? '' : 'REPAIR'); setConfirmOperation(false); }}>Khắc phục vấn đề in</StudioButton>}
                            </>}
                        </div>
                        {modelTool === 'REFERENCE_EDIT' && <p className="ai-studio__notice" role="status">Luồng này tạo revision ảnh tham chiếu rồi dựng model mới; không chỉnh sửa trực tiếp hình học model 3D.</p>}
                        {advancedModelOperationsEnabled && modelTool === 'RETEXTURE' && <div className="ai-studio__model-tool-form">
                            <h6>Phối màu / texture</h6>
                            <p>Thao tác có thể tiêu thụ Meshy credits. Chỉ mở công cụ chưa gửi yêu cầu. Mô tả tối đa 800 ký tự.</p>
                            <label className="ai-studio__workflow-field"><span>Mô tả phong cách hoặc màu</span><textarea maxLength={800} value={operationInstructions} onChange={(event) => { setOperationInstructions(event.target.value); setOperationFormError(''); }} placeholder="Ví dụ: đổi phần lông ở hai má sang màu kem, giữ nguyên hình dạng." /></label>
                            <label className="ai-studio__workflow-field"><span>Ảnh phong cách (tùy chọn)</span><input type="file" accept="image/png,image/jpeg,image/webp" onChange={handleStyleImage} /></label>
                            {styleImage && <p>{styleImage.name} · khi có ảnh, backend dùng ảnh làm style thay cho văn bản.</p>}
                            {styleImageError && <p className="ai-studio__error" role="alert">{styleImageError}</p>}
                            <div className="ai-studio__shop-palette">
                                <span>Màu gợi ý từ bảng màu cửa hàng (chỉ hướng dẫn texture):</span>
                                {shopColorPaletteState?.phase === 'loading' && <span role="status">Đang tải…</span>}
                                {shopColorPaletteState?.phase === 'error' && <span role="status">{shopColorPaletteState.message}</span>}
                                {shopColorPaletteState?.phase === 'ready' && shopColorPaletteState.colors.map((color) => <button type="button" key={color.colorId} aria-pressed={selectedShopColorId === color.colorId} title={`${color.name} ${color.hexCode}`} onClick={() => { setSelectedShopColorId(selectedShopColorId === color.colorId ? null : color.colorId); setOperationFormError(''); }}><i style={{ backgroundColor: color.hexCode }} />{color.name}</button>)}
                                {selectedShopColorId && <span role="status">Màu cửa hàng đã chọn; Backend sẽ xác minh lại màu trước khi gửi.</span>}
                                {shopColorPaletteState?.phase === 'ready' && shopColorPaletteState.colors.length === 0 && <span>Không có màu để gợi ý.</span>}
                                {shopColorPaletteState?.phase === 'idle' && <StudioButton type="button" className="ai-studio__button--text" onClick={onLoadShopColorPalette}>Tải màu gợi ý</StudioButton>}
                            </div>
                            {operationFormError && <p className="ai-studio__error" role="alert">{operationFormError}</p>}
                            <StudioButton type="button" className="ai-studio__button--primary" disabled={!canRetexture.enabled || (!operationInstructions.trim() && !styleImage && !selectedShopColorId)} onClick={() => { const error = validateModelOperationInstructions('RETEXTURE', splitMode, operationInstructions, Boolean(styleImage), Boolean(selectedShopColorId)); setOperationFormError(error || ''); if (!error) setConfirmOperation(true); }}>Tiếp tục để xác nhận chi phí</StudioButton>
                        </div>}
                        {advancedModelOperationsEnabled && modelTool === 'SPLIT' && <div className="ai-studio__model-tool-form">
                            <h6>Tách model thành phần</h6>
                            <p>{selectedModel.splitEligible ? 'Nguồn Meshy hiện được đánh dấu đủ điều kiện. Khả năng tiếp tục còn phụ thuộc thời hạn lưu task của provider.' : selectedModel.splitIneligibleReason || canSplit.reason}</p>
                            <label className="ai-studio__workflow-field"><span>Phương thức tách</span><select value={splitMode} onChange={(event) => setSplitMode(event.target.value)}><option value="auto">Tự động</option><option value="by_parts">Theo phần</option><option value="by_color" disabled={!['IMAGE', 'MULTI'].includes(pipeline?.inputMode)}>Theo vùng màu (IMAGE / MULTI)</option></select></label>
                            {splitMode !== 'auto' && <label className="ai-studio__workflow-field"><span>{splitMode === 'by_color' ? 'Mô tả vùng màu cần tách' : 'Mô tả các phần cần tách'}</span><textarea maxLength={600} value={operationInstructions} onChange={(event) => { setOperationInstructions(event.target.value); setOperationFormError(''); }} placeholder="Ví dụ: tách riêng hai tai và chiếc đuôi." /> <small>{operationInstructions.length}/600 ký tự</small></label>}
                            {splitMode === 'auto' && <p>Backend sẽ nhận hướng dẫn tự động mặc định; thao tác vẫn cần xác nhận trước khi gửi.</p>}
                            {operationFormError && <p className="ai-studio__error" role="alert">{operationFormError}</p>}
                            {selectedModel.partCount != null && <p>Hiện có {selectedModel.partCount} phần: {(selectedModel.parts || []).map((part) => `${part.name} (${part.nodeName})`).join(', ') || 'chưa có tên phần'}.</p>}
                            <StudioButton type="button" className="ai-studio__button--primary" disabled={!canSplit.enabled} onClick={() => { const error = validateModelOperationInstructions('SPLIT', splitMode, operationInstructions); setOperationFormError(error || ''); if (!error) setConfirmOperation(true); }}>Tiếp tục để xác nhận chi phí</StudioButton>
                        </div>}
                        {advancedModelOperationsEnabled && modelTool === 'REPAIR' && <div className="ai-studio__model-tool-form"><h6>Sửa lỗi được phát hiện</h6><p>Yêu cầu khắc phục dựa trên báo cáo sơ bộ của đúng artifact này.</p><StudioButton type="button" className="ai-studio__button--primary" disabled={!canRepair.enabled} onClick={() => setConfirmOperation(true)}>Tiếp tục để xác nhận chi phí</StudioButton></div>}
                        {advancedModelOperationsEnabled && confirmOperation && ['RETEXTURE', 'SPLIT', 'REPAIR'].includes(modelTool) && <div className="ai-studio__operation-confirm" role="group" aria-label="Xác nhận thao tác có phí">
                            <p>Yêu cầu {modelTool} có thể tiêu thụ 10 credits. Backend sẽ giữ reservation theo chính sách hiện hành. Không tự gửi lại nếu kết quả không xác định.</p>
                            <StudioButton type="button" className="ai-studio__button--primary" disabled={isWorkflowMutationInFlight || (modelTool === 'RETEXTURE' && !canRetexture.enabled) || (modelTool === 'SPLIT' && !canSplit.enabled) || (modelTool === 'REPAIR' && !canRepair.enabled)} onClick={submitPaidOperation}>Xác nhận và gửi một lần</StudioButton>
                            <StudioButton type="button" className="ai-studio__button--text" onClick={() => setConfirmOperation(false)}>Hủy</StudioButton>
                        </div>}
                        {advancedModelOperationsEnabled && canFinalizeSelected && <div className="ai-studio__final-design">
                            <p>Phiên bản đã duyệt sẽ được lưu làm thiết kế cuối. Phân tích UNAVAILABLE vẫn cần được xác nhận kèm cảnh báo.</p>
                            {!confirmFinalize && <StudioButton type="button" className="ai-studio__button--primary" disabled={isWorkflowMutationInFlight} onClick={() => setConfirmFinalize(true)}>Chọn làm thiết kế cuối…</StudioButton>}
                            {confirmFinalize && <div className="ai-studio__operation-confirm" role="group" aria-label="Xác nhận thiết kế cuối">
                                <p>{selectedPrintability.state === 'UNAVAILABLE' ? 'Cảnh báo: chưa có kết quả phân tích in hợp lệ cho artifact này. Bạn vẫn có thể lưu thiết kế với trạng thái UNAVAILABLE.' : `Trạng thái phân tích: ${selectedPrintability.label}. Kết quả không phải cam kết sản xuất.`}</p>
                                <StudioButton type="button" className="ai-studio__button--primary" disabled={isWorkflowMutationInFlight} onClick={() => { onFinalizeDesign?.(selectedModel.modelVersionId); setConfirmFinalize(false); }}>Xác nhận và lưu thiết kế cuối</StudioButton>
                                <StudioButton type="button" className="ai-studio__button--text" onClick={() => setConfirmFinalize(false)}>Hủy</StudioButton>
                            </div>}
                        </div>}
                        {pipeline.finalDesign && <p className="ai-studio__notice" role="status">Thiết kế cuối đã lưu: {pipeline.modelVersions.find((version) => version.modelVersionId === pipeline.finalDesign.modelVersionId)?.versionNumber ? `Version ${pipeline.modelVersions.find((version) => version.modelVersionId === pipeline.finalDesign.modelVersionId).versionNumber}` : pipeline.finalDesign.modelVersionId} · Kiểm tra sơ bộ: {pipeline.finalDesign.printabilityState} · SHA-256 {pipeline.finalDesign.artifactSha256}. Không phải xác nhận đủ điều kiện sản xuất; kết quả FAIL hoặc UNAVAILABLE cũng không được xem là đạt.</p>}
                        {pipeline.operations?.length > 0 && <section className="ai-studio__operation-history" aria-label="Thao tác model">
                            <h6>Thao tác và trạng thái</h6><ul>{pipeline.operations.map((operation) => <li key={operation.operationId}><strong>{getOperationTypeLabel(operation.operationType)}</strong><span>{getOperationStatusLabel(operation.status, operation.safeErrorCode)}</span><span>{getOperationCreditSummary(operation)}</span>{operation.providerTaskReference && <code>Task {operation.providerTaskReference}</code>}{getOperationRetentionMessage(operation) && <span>{getOperationRetentionMessage(operation)}</span>}{operation.safeErrorCode && <span>Mã lỗi: {operation.safeErrorCode}</span>}</li>)}</ul>
                        </section>}
                    </div>}
                    {pipeline.modelVersions.length > 0 && <label className="ai-studio__workflow-field">
                        <span>Phiên bản model</span>
                        <select aria-label="Phiên bản model" value={selectedModel?.modelVersionId || ''} onChange={event => onSelectModelVersion?.(event.target.value)}>
                            {pipeline.modelVersions.map(version => <option key={version.modelVersionId} value={version.modelVersionId}>Version {version.versionNumber} · {getPipelineStatusLabel(version.status, 'model')}</option>)}
                        </select>
                    </label>}
                    {['loading', 'validated'].includes(modelArtifactState?.phase) && <p className="ai-studio__helper" role="status">{modelArtifactState.message}</p>}
                    {['error', 'invalid'].includes(modelArtifactState?.phase) && <p className="ai-studio__error" role="alert">{modelArtifactState.message}</p>}
                    {canGenerateModel && <div className="ai-studio__workflow-form">
                        {latestModel?.status === 'CHANGES_REQUESTED' && <label className="ai-studio__workflow-field"><span>Nội dung chỉnh sửa model</span><textarea maxLength={2000} value={modelRevisionFeedback} onChange={event => setModelRevisionFeedback(event.target.value)} /></label>}
                        <StudioButton type="button" className="ai-studio__button--primary" disabled={isWorkflowMutationInFlight || latestModel?.status === 'CHANGES_REQUESTED' && !modelRevisionFeedback.trim()} onClick={() => onGenerateModel?.(selectedReference.versionId, modelRevisionFeedback.trim() || null)}>
                            {pipeline.projectStatus === 'FAILED' ? 'Thử lại tạo model' : latestModel?.status === 'CHANGES_REQUESTED' ? 'Tạo revision model' : 'Tạo model 3D'}
                        </StudioButton>
                    </div>}
                    {canApproveModel && <div className="ai-studio__workflow-form">
                        <label className="ai-studio__workflow-field"><span>Phản hồi duyệt model (không bắt buộc)</span><textarea maxLength={2000} value={modelFeedback} onChange={event => setModelFeedback(event.target.value)} /></label>
                        <div className="ai-studio__workflow-buttons">
                            <StudioButton type="button" className="ai-studio__button--primary" disabled={isWorkflowMutationInFlight} onClick={() => onApproveModel?.(selectedModel.modelVersionId, 'APPROVED', modelFeedback)}>Duyệt model</StudioButton>
                            <StudioButton type="button" className="ai-studio__button--secondary" disabled={isWorkflowMutationInFlight || !modelFeedback.trim()} onClick={() => onApproveModel?.(selectedModel.modelVersionId, 'CHANGES_REQUESTED', modelFeedback)}>Yêu cầu chỉnh sửa</StudioButton>
                        </div>
                    </div>}
                    {modelArtifactState?.phase === 'ready' && <p className="ai-studio__notice" role="status">Artifact GLB đã parse, có mesh hình học hợp lệ và tải thành công trong Viewer.</p>}
                </section>
                <section className="ai-studio__pipeline-group" aria-label="Project Timeline">
                    <h5>Timeline & phiên bản</h5>
                    {timelineState?.phase === 'loading' && <p className="ai-studio__helper" role="status">{timelineState.message}</p>}
                    {['error', 'invalid'].includes(timelineState?.phase) && <div className="ai-studio__history-error">
                        <p className="ai-studio__error" role="alert">{timelineState.message}</p>
                        <StudioButton type="button" className="ai-studio__button--text" onClick={onReloadTimeline}>Đọc lại Timeline</StudioButton>
                    </div>}
                    {timelineState?.phase === 'ready' && timelineState.timeline.events.length === 0 && <p className="ai-studio__helper">Backend chưa ghi nhận sự kiện Timeline.</p>}
                    {timelineState?.phase === 'ready' && timelineState.timeline.events.length > 0 && <ol className="ai-studio__timeline">
                        {timelineState.timeline.events.map(event => <li key={event.recordType + '-' + event.eventId}>
                            <strong>{event.eventType.replaceAll('_', ' ')}</strong>
                            {event.status && <span>{event.status}</span>}
                            {event.decision && <span>{event.decision}</span>}
                            {event.versionId && <small>Version: {event.versionId}</small>}
                            {event.parentId && <small>Parent: {event.parentId}</small>}
                            {event.supersedesId && <small>Supersedes: {event.supersedesId}</small>}
                            {event.viewSlot && <small>View: {event.viewSlot}</small>}
                            {event.stage && <small>{event.stage} · lần thử {event.attemptCount}</small>}
                            {event.safeErrorCode && <small className="ai-studio__pipeline-safe-error">Mã lỗi: {event.safeErrorCode}</small>}
                            {event.feedback && <p>{event.feedback}</p>}
                            <time dateTime={event.occurredAt}>{new Intl.DateTimeFormat('vi-VN', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(event.occurredAt))}</time>
                        </li>)}
                    </ol>}
                </section>
            </section>}
        </section>
    );
}

function ProjectDetailsPanel({
    projectState,
    onReloadProject,
    pipelineState,
    onReloadPipeline,
    timelineState,
    onReloadTimeline,
    referenceViewState,
    modelArtifactState,
    selectedReferenceVersionId,
    selectedModelVersionId,
    onSelectReferenceVersion,
    onSelectModelVersion,
    workflowCommandState,
    isWorkflowMutationInFlight,
    shopColorPaletteState,
    onLoadShopColorPalette,
    onRunModelOperation,
    onFinalizeDesign,
    canMutate,
    advancedModelOperationsEnabled = false,
    onGenerateReferences,
    onApproveReferences,
    onGenerateModel,
    onApproveModel,
}) {
    if (projectState?.phase !== 'loaded' || !projectState.project) return null;
    const project = projectState.project;

    return <div className="ai-studio__history-project-details" aria-label="Chi tiết dự án đang mở">
        <dl className="ai-studio__project-details">
            <div><dt>Project ID</dt><dd>{project.projectId}</dd></div>
            <div><dt>Sản phẩm</dt><dd>{project.productType}</dd></div>
            <div><dt>Phong cách</dt><dd>{project.styleId}</dd></div>
            <div><dt>Chế độ nhập</dt><dd>{project.inputMode}</dd></div>
            {typeof project.originalIdea === 'string' && <div><dt>Ý tưởng đã lưu</dt><dd>{project.originalIdea}</dd></div>}
            {Array.isArray(project.clientSlots) && <div><dt>Góc ảnh đã lưu</dt><dd>{project.clientSlots.join(', ')}</dd></div>}
            {Array.isArray(project.viewHints) && <div><dt>View hints</dt><dd>{project.viewHints.map((hint) => hint || '—').join(', ')}</dd></div>}
        </dl>
        {project.inputMode === 'image' && !projectState.sourceImageAvailable && !projectState.sourceRestoreMessage && <p className="ai-studio__helper" role="status">Backend chưa trả về nội dung ảnh nguồn có thể khôi phục cho dự án này.</p>}
        {project.inputMode === 'multi' && !projectState.sourceMultiFilesAvailable && !projectState.sourceRestoreMessage && <p className="ai-studio__helper" role="status">Backend chưa trả về đủ nội dung ảnh nguồn để khôi phục dự án MULTI.</p>}
        {projectState.sourceRestoreMessage && <><p className="ai-studio__notice" role="status">{projectState.sourceRestoreMessage}</p><StudioButton type="button" className="ai-studio__button--text" onClick={onReloadProject}>Đọc lại dự án</StudioButton></>}
        <PipelinePanel
            state={pipelineState}
            onReload={onReloadPipeline}
            timelineState={timelineState}
            onReloadTimeline={onReloadTimeline}
            referenceViewState={referenceViewState}
            modelArtifactState={modelArtifactState}
            selectedReferenceVersionId={selectedReferenceVersionId}
            selectedModelVersionId={selectedModelVersionId}
            onSelectReferenceVersion={onSelectReferenceVersion}
            onSelectModelVersion={onSelectModelVersion}
            workflowCommandState={workflowCommandState}
            isWorkflowMutationInFlight={isWorkflowMutationInFlight}
            shopColorPaletteState={shopColorPaletteState}
            onLoadShopColorPalette={onLoadShopColorPalette}
            onRunModelOperation={onRunModelOperation}
            onFinalizeDesign={onFinalizeDesign}
            canMutate={canMutate}
            advancedModelOperationsEnabled={advancedModelOperationsEnabled}
            onGenerateReferences={onGenerateReferences}
            onApproveReferences={onApproveReferences}
            onGenerateModel={onGenerateModel}
            onApproveModel={onApproveModel}
        />
    </div>;
}

export default function AIStudioWorkspace({
    advancedModelOperationsEnabled = false,
    inputMode,
    setInputMode,
    productType,
    setProductType,
    keychainVariant,
    setKeychainVariant,
    style,
    setStyle,
    textPrompt,
    setTextPrompt,
    uploadedImg,
    onUploadFile,
    clearUploadedFile,
    uploadError,
    multiViews = {},
    extraViewSlots = [],
    multiUploadError = '',
    isPreparingMulti = false,
    onMultiViewFile,
    onRemoveMultiView,
    onAddExtraViewSlot,
    onClearMultiViews,
    isGenerated,
    selectedGeneration,
    modelViewer,
    genError,
    genStatus,
    onGenerate,
    isGenerating = false,
    activeJobId = null,
    requestIndeterminate = false,
    requestConfirmed = false,
    historyItems,
    legacyHistoryState = { phase: 'idle', message: '' },
    onRetryLegacyHistory,
    onSelectGeneration,
    projectHistoryState = { phase: 'idle', items: [], page: -1, last: true },
    currentProjectId = '',
    onOpenProject,
    onLoadMoreProjects,
    onRetryProjectHistory,
    onResetPreview,
    onRequestNewConversation,
    conversationKey = '',
    conversationLifecycle = 'empty-session',
    exitGuardOpen = false,
    exitGuardError = '',
    exitContinueButtonRef,
    onSaveAndExit,
    onDiscardAndExit,
    onContinueEditing,
    isProjectAuthenticated = false,
    authLoading = false,
    isSavingProject = false,
    isPreparingImage = false,
    projectState,
    onReloadProject,
    pipelineState,
    onReloadPipeline,
    timelineState,
    onReloadTimeline,
    referenceViewState,
    modelArtifactState,
    selectedReferenceVersionId = '',
    selectedModelVersionId = '',
    onSelectReferenceVersion,
    onSelectModelVersion,
    workflowCommandState,
    isWorkflowMutationInFlight = false,
    shopColorPaletteState,
    onLoadShopColorPalette,
    onRunModelOperation,
    onFinalizeDesign,
    onGenerateReferences,
    onApproveReferences,
    onGenerateModel,
    onApproveModel,
    designProjectModelViewer,
    designProjectPrintReadinessState = { phase: 'idle', modelVersionId: '', data: null, message: '' },
    onRetryPrintReadiness,
    onOpenDesignProjectPrintPreparation,
}) {
    const singleFileRef = useRef(null);
    const multiFileRefs = useRef({});
    const mobileDrawerToggleRef = useRef(null);
    const mobileDrawerCloseRef = useRef(null);
    const imageDescriptionTextareaRef = useRef(null);
    const inputPanelRef = useRef(null);
    const workspaceRef = useRef(null);
    const sidebarRef = useRef(null);
    const resizeHandleRef = useRef(null);
    const resizeStartRef = useRef(null);
    const sidebarWidthRef = useRef(DEFAULT_STUDIO_SIDEBAR_WIDTH);
    const [sidebarWidth, setSidebarWidth] = useState(() => {
        try {
            return readStudioSidebarWidth(window.localStorage);
        } catch {
            return DEFAULT_STUDIO_SIDEBAR_WIDTH;
        }
    });
    const [workspaceMetrics, setWorkspaceMetrics] = useState({ width: 0, dividerWidth: 16, historyWidth: 250 });
    const effectiveSidebarWidth = workspaceMetrics.width > 0
        ? clampStudioSidebarWidth(sidebarWidth, workspaceMetrics.width, workspaceMetrics.dividerWidth, workspaceMetrics.historyWidth)
        : sidebarWidth;
    const [isSidebarResizing, setIsSidebarResizing] = useState(false);
    const [workspacePanelState, dispatchWorkspacePanel] = useReducer(
        editChatSidebarReducer,
        initialEditChatSidebarState,
        initialState => ({ ...initialState, isPanelCollapsed: readStudioSidebarCollapsed(window.localStorage) }),
    );
    const {
        isPanelCollapsed: panelCollapsed,
        isMobileDrawerOpen,
    } = workspacePanelState;
    const [isCompactLayout, setIsCompactLayout] = useState(() => (
        typeof window !== 'undefined' && window.matchMedia('(max-width: 960px)').matches
    ));
    const [selectedMultiView, setSelectedMultiView] = useState('front');
    const [isImageExpanded, setIsImageExpanded] = useState(false);
    const previousConversationKeyRef = useRef(conversationKey);
    useEffect(() => {
        if (previousConversationKeyRef.current === conversationKey) return;
        previousConversationKeyRef.current = conversationKey;
        setSelectedMultiView('front');
        dispatchWorkspacePanel({ type: 'reset' });
        setIsImageExpanded(false);
        setImageZoom(1);
    }, [conversationKey]);
    const [imageZoom, setImageZoom] = useState(1);

    useEffect(() => {
        sidebarWidthRef.current = sidebarWidth;
    }, [sidebarWidth]);

    useEffect(() => {
        writeStudioSidebarCollapsed(window.localStorage, panelCollapsed);
    }, [panelCollapsed]);

    useLayoutEffect(() => {
        if (inputMode !== 'image') return;
        const textarea = imageDescriptionTextareaRef.current;
        if (!textarea) return;
        textarea.style.height = 'auto';
        textarea.style.height = `${Math.min(textarea.scrollHeight, 200)}px`;
    }, [inputMode, textPrompt]);

    useLayoutEffect(() => {
        if (!workspaceRef.current) return undefined;

        const measureWorkspace = () => {
            const element = workspaceRef.current;
            if (!element) return;
            const width = element.getBoundingClientRect().width;
            const computedStyle = window.getComputedStyle(element);
            const configuredDividerWidth = Number.parseFloat(computedStyle.getPropertyValue('--studio-divider-width'));
            const measuredDividerWidth = resizeHandleRef.current?.getBoundingClientRect().width;
            const dividerWidth = measuredDividerWidth > 0 ? measuredDividerWidth
                : Number.isFinite(configuredDividerWidth) && configuredDividerWidth > 0 ? configuredDividerWidth : 16;
            const configuredHistoryMinWidth = Number.parseFloat(computedStyle.getPropertyValue('--studio-history-min-width'));
            const historyPanel = element.querySelector('.ai-studio__history-panel');
            const measuredHistoryWidth = historyPanel?.getBoundingClientRect().width;
            const historyWidth = measuredHistoryWidth > 0 ? measuredHistoryWidth
                : Number.isFinite(configuredHistoryMinWidth) && configuredHistoryMinWidth > 0
                ? configuredHistoryMinWidth : 250;
            setWorkspaceMetrics(current => current.width === width
                && current.dividerWidth === dividerWidth
                && current.historyWidth === historyWidth
                ? current : { width, dividerWidth, historyWidth });
        };

        measureWorkspace();
        if (typeof ResizeObserver !== 'undefined') {
            const observer = new ResizeObserver(measureWorkspace);
            observer.observe(workspaceRef.current);
            const historyPanel = workspaceRef.current.querySelector('.ai-studio__history-panel');
            if (historyPanel) observer.observe(historyPanel);
            return () => observer.disconnect();
        }

        window.addEventListener('resize', measureWorkspace);
        return () => window.removeEventListener('resize', measureWorkspace);
    }, [isCompactLayout, panelCollapsed]);

    useEffect(() => {
        const media = window.matchMedia('(max-width: 960px)');
        const handleChange = event => {
            setIsCompactLayout(event.matches);
            dispatchWorkspacePanel({ type: 'mobile-close' });
        };
        setIsCompactLayout(media.matches);
        media.addEventListener('change', handleChange);
        return () => media.removeEventListener('change', handleChange);
    }, []);

    const availableStyles = getStylesForProduct(productType, keychainVariant);
    const validApiMode = getStudioApiInputMode(inputMode);
    const hasSelection = Boolean(productType && availableStyles.some(option => option.id === style));
    const workflowSteps = getStudioWorkflowSteps({
        projectState,
        pipelineState,
    });
    const isShowingDesignProjectModel = Boolean(designProjectModelViewer);
    const viewerPipeline = pipelineState?.pipeline;
    const selectedModelForViewer = viewerPipeline?.modelVersions?.find((version) =>
        version.modelVersionId === modelArtifactState?.modelVersionId)
        || viewerPipeline?.modelVersions?.find((version) => version.modelVersionId === selectedModelVersionId)
        || [...(viewerPipeline?.modelVersions || [])].reverse().find((version) => version.artifactAvailable);
    const viewerPrintability = getPrintabilityPresentation(selectedModelForViewer?.printability, modelArtifactState?.sha256);
    const canOpenDesignProjectPrintPreparation = isShowingDesignProjectModel
        && modelArtifactState?.phase === 'ready'
        && designProjectPrintReadinessState?.phase === 'ready'
        && designProjectPrintReadinessState.modelVersionId === modelArtifactState.modelVersionId
        && designProjectPrintReadinessState.data?.readiness === 'READY'
        && designProjectPrintReadinessState.data?.modelVersionId === modelArtifactState.modelVersionId
        && designProjectPrintReadinessState.data?.artifactSha256 === modelArtifactState.sha256;
    const viewSlots = [...MULTI_VIEW_SLOTS, ...extraViewSlots];
    const currentMultiImage = multiViews[selectedMultiView];
    const previewImage = inputMode === 'multi' ? currentMultiImage?.url : uploadedImg;

    useEffect(() => {
        if (!isCompactLayout || !isMobileDrawerOpen) return undefined;

        const previousOverflow = document.body.style.overflow;
        document.body.style.overflow = 'hidden';
        mobileDrawerCloseRef.current?.focus();

        function handleDrawerKeyDown(event) {
            if (document.querySelector('[data-ai-studio-exit-dialog="true"]')) return;
            if (event.key === 'Escape') {
                event.preventDefault();
                dispatchWorkspacePanel({ type: 'mobile-close' });
                return;
            }
            if (event.key !== 'Tab' || !inputPanelRef.current) return;

            const focusable = [...inputPanelRef.current.querySelectorAll(
                'a[href], button:not(:disabled), input:not(:disabled), textarea:not(:disabled), select:not(:disabled), [tabindex]:not([tabindex="-1"])',
            )].filter(element => !element.closest('[inert]') && element.getClientRects().length > 0);
            if (!focusable.length) return;
            const first = focusable[0];
            const last = focusable[focusable.length - 1];
            if (event.shiftKey && (document.activeElement === first || !inputPanelRef.current.contains(document.activeElement))) {
                event.preventDefault();
                last.focus();
            } else if (!event.shiftKey && (document.activeElement === last || !inputPanelRef.current.contains(document.activeElement))) {
                event.preventDefault();
                first.focus();
            }
        }

        window.addEventListener('keydown', handleDrawerKeyDown);
        return () => {
            window.removeEventListener('keydown', handleDrawerKeyDown);
            document.body.style.overflow = previousOverflow;
            if (window.matchMedia('(max-width: 960px)').matches && mobileDrawerToggleRef.current?.isConnected) {
                mobileDrawerToggleRef.current.focus();
            }
        };
    }, [isCompactLayout, isMobileDrawerOpen]);

    useEffect(() => {
        if (!isImageExpanded) return undefined;
        function closeExpandedImage(event) {
            if (event.key === 'Escape') setIsImageExpanded(false);
        }
        window.addEventListener('keydown', closeExpandedImage);
        return () => window.removeEventListener('keydown', closeExpandedImage);
    }, [isImageExpanded]);

    function chooseProduct(nextProduct) {
        const selectedProduct = productType === nextProduct ? null : nextProduct;
        const nextVariant = selectedProduct === 'keychain' && productType === 'keychain'
            ? keychainVariant : 'ordinary';
        setProductType(selectedProduct);
        setKeychainVariant(nextVariant);
        setStyle(getValidStyleForProduct(selectedProduct, nextVariant, ''));
    }

    function chooseKeychainVariant(nextVariant) {
        setKeychainVariant(nextVariant);
        setStyle(getValidStyleForProduct(productType, nextVariant, style));
    }

    function chooseInputMode(mode) {
        setInputMode(mode);
    }

    function handleInputModeKeyDown(event, modeId) {
        const modes = INPUT_MODES.map(mode => mode.id);
        const nextMode = getNextStudioInputMode(modeId, event.key, modes);
        if (!nextMode) return;

        event.preventDefault();
        chooseInputMode(nextMode);
        const nextIndex = modes.indexOf(nextMode);
        event.currentTarget.parentElement?.querySelectorAll('[role="tab"]')[nextIndex]?.focus();
    }

    function removeMultiView(slotId) {
        if (selectedMultiView === slotId) {
            const remaining = viewSlots.find(slot => slot.id !== slotId && multiViews[slot.id]);
            setSelectedMultiView(remaining?.id || 'front');
        }
        onRemoveMultiView?.(slotId);
    }

    function resetStudioSelections() {
        if (onRequestNewConversation) {
            onRequestNewConversation();
            return;
        }
        onClearMultiViews?.();
        setSelectedMultiView('front');
        setProductType(null);
        setStyle('');
        setKeychainVariant('ordinary');
        dispatchWorkspacePanel({ type: 'reset' });
        setInputMode('text');
        setTextPrompt('');
        clearUploadedFile();
        setIsImageExpanded(false);
        setImageZoom(1);
        onResetPreview?.();
    }

    function applySidebarWidth(requestedWidth, persist = false) {
        const workspaceWidth = workspaceRef.current?.getBoundingClientRect().width || workspaceMetrics.width;
        if (workspaceWidth <= 0) return;
        const nextWidth = clampStudioSidebarWidth(requestedWidth, workspaceWidth, workspaceMetrics.dividerWidth, workspaceMetrics.historyWidth);
        sidebarWidthRef.current = nextWidth;
        setSidebarWidth(nextWidth);
        if (persist) {
            try {
                writeStudioSidebarWidth(window.localStorage, nextWidth);
            } catch {
                // Resizing remains available when browser storage is disabled.
            }
        }
    }

    function startSidebarResize(event) {
        if (isCompactLayout || panelCollapsed || event.button !== 0) return;
        const workspaceWidth = workspaceRef.current?.getBoundingClientRect().width || workspaceMetrics.width;
        const currentWidth = sidebarRef.current?.getBoundingClientRect().width || effectiveSidebarWidth;
        if (workspaceWidth <= 0) return;
        event.preventDefault();
        resizeStartRef.current = { pointerId: event.pointerId, x: event.clientX, width: currentWidth };
        event.currentTarget.setPointerCapture?.(event.pointerId);
        setIsSidebarResizing(true);
    }

    function moveSidebarResize(event) {
        const start = resizeStartRef.current;
        if (!start || start.pointerId !== event.pointerId) return;
        applySidebarWidth(start.width + event.clientX - start.x);
    }

    function finishSidebarResize(event) {
        const start = resizeStartRef.current;
        if (!start || (event?.pointerId !== undefined && start.pointerId !== event.pointerId)) return;
        resizeStartRef.current = null;
        setIsSidebarResizing(false);
        try {
            writeStudioSidebarWidth(window.localStorage, sidebarWidthRef.current);
        } catch {
            // Resizing remains available when browser storage is disabled.
        }
        if (event?.currentTarget?.hasPointerCapture?.(start.pointerId)) {
            event.currentTarget.releasePointerCapture(start.pointerId);
        }
    }

    function handleSidebarResizeKeyDown(event) {
        const { min, max } = getStudioSidebarBounds(workspaceMetrics.width, workspaceMetrics.dividerWidth, workspaceMetrics.historyWidth);
        const nextWidth = getStudioSidebarKeyboardWidth(effectiveSidebarWidth, event.key, { min, max });
        if (nextWidth === null) return;
        event.preventDefault();
        applySidebarWidth(nextWidth, true);
    }

    const inputReady = hasSelection && (
        inputMode === 'text' ? Boolean(textPrompt.trim())
            : inputMode === 'image' ? Boolean(uploadedImg)
        : viewSlots.filter(slot => multiViews[slot.id]?.sha256).length >= 2 && !isPreparingMulti
    );
    const generateActionDisabled = isStudioGenerateActionDisabled({
        inputMode,
        inputReady,
        isGenerating,
        activeJobId,
        requestIndeterminate,
    });

    return (
        <div className={`ai-studio-page ${panelCollapsed ? 'ai-studio-page--panel-collapsed' : ''} ${isCompactLayout ? 'ai-studio-page--compact' : ''} ${isMobileDrawerOpen ? 'ai-studio-page--drawer-open' : ''}`} data-conversation-state={conversationLifecycle}>
            <div className="ai-studio__container">
                <header className="ai-studio__studio-bar">
                    <div className="ai-studio__studio-heading"><span className="ai-studio__brand-mark"><Icon>view_in_ar</Icon></span><div><p className="ai-studio__eyebrow">Pocket Joy</p><h1>AI Studio</h1></div></div>
                    <ol className="ai-studio__stepper" aria-label="Tiến trình AI Studio">
                        {workflowSteps.map((step, index) => <li
                            key={step.label}
                            className={`is-${step.status}`}
                            aria-current={step.status === 'current' ? 'step' : undefined}
                            aria-disabled={step.status === 'unavailable' ? 'true' : undefined}
                        ><span>{index + 1}</span><div><strong>{step.label}</strong><small>{step.detail}</small></div></li>)}
                    </ol>
                </header>
                <div
                    ref={workspaceRef}
                    className={`ai-studio__workspace ${isSidebarResizing ? 'is-resizing' : ''}`}
                    style={{ '--studio-sidebar-width': `${effectiveSidebarWidth}px` }}
                >
                    {isCompactLayout && isMobileDrawerOpen && <button
                        type="button"
                        className="ai-studio__drawer-backdrop"
                        aria-label="Đóng bảng ý tưởng"
                        onClick={() => dispatchWorkspacePanel({ type: 'mobile-close' })}
                    />}
                    <aside ref={sidebarRef} className={`ai-studio__sidebar ${panelCollapsed ? 'is-collapsed' : ''} ${isMobileDrawerOpen ? 'is-mobile-open' : ''}`} aria-label="Công cụ tạo mô hình">
                        <div className="ai-studio__sidebar-rail">
                            <StudioButton
                                type="button"
                                className="ai-studio__icon-button"
                                title="Mở bảng ý tưởng"
                                aria-label="Mở bảng ý tưởng"
                                aria-expanded="false"
                                aria-controls="studio-input-panel"
                                onClick={() => dispatchWorkspacePanel({ type: 'toggle-panel' })}
                            ><Icon>left_panel_open</Icon></StudioButton>
                        </div>
                        <section
                            ref={inputPanelRef}
                            id="studio-input-panel"
                            className="ai-studio__input-panel"
                            aria-label="Bảng tạo mô hình"
                            aria-hidden={isCompactLayout ? !isMobileDrawerOpen : panelCollapsed}
                            inert={(isCompactLayout ? !isMobileDrawerOpen : panelCollapsed) ? '' : undefined}
                        >
                            <div className="ai-studio__panel-heading">
                                <div>
                                    <p className="ai-studio__eyebrow">Bắt đầu sáng tạo</p>
                                    <h2>Ý tưởng của bạn</h2>
                                </div>
                                <div className="ai-studio__panel-controls">
                                    <StudioButton type="button" className="ai-studio__icon-button ai-studio__reset-button" onClick={resetStudioSelections} title="Làm mới lựa chọn" aria-label="Làm mới lựa chọn">
                                        <Icon>refresh</Icon>
                                    </StudioButton>
                                    <StudioButton ref={mobileDrawerCloseRef} type="button" className="ai-studio__icon-button ai-studio__mobile-close" onClick={() => dispatchWorkspacePanel({ type: 'mobile-close' })} title="Đóng bảng ý tưởng" aria-label="Đóng bảng ý tưởng">
                                        <Icon>close</Icon>
                                    </StudioButton>
                                    <StudioButton type="button" className="ai-studio__icon-button ai-studio__desktop-collapse" onClick={() => dispatchWorkspacePanel({ type: 'toggle-panel' })} title="Thu gọn bảng ý tưởng" aria-label="Thu gọn bảng ý tưởng" aria-expanded="true" aria-controls="studio-input-panel">
                                        <Icon>left_panel_close</Icon>
                                    </StudioButton>
                                </div>
                            </div>

                            <div className="ai-studio__input-block">
                                <div className="ai-studio__mode-tabs" role="tablist" aria-label="Generation input mode">
                                    {INPUT_MODES.map(mode => <button key={mode.id} type="button" role="tab" tabIndex={inputMode === mode.id ? 0 : -1} aria-selected={inputMode === mode.id} onKeyDown={event => handleInputModeKeyDown(event, mode.id)} onClick={() => chooseInputMode(mode.id)}>
                                        <Icon>{mode.icon}</Icon><span>{mode.label}</span>
                                    </button>)}
                                </div>
                            </div>

                            <section className="ai-studio__description-card" aria-labelledby="studio-description-heading">
                                <h3 id="studio-description-heading"><Icon>{inputMode === 'text' ? 'edit_note' : 'image'}</Icon>{inputMode === 'multi' ? 'MULTI-VIEW REFERENCES' : inputMode === 'text' ? 'DESCRIBE YOUR MODEL' : 'IMAGE REFERENCE'}</h3>
                                {inputMode === 'text' && <label className="ai-studio__input-block">
                                    <span className="sr-only">Describe your model</span>
                                    <textarea value={textPrompt} onChange={event => setTextPrompt(event.target.value.slice(0, 4000))} maxLength={4000} placeholder="Describe the 3D model you want to create… e.g. 'A futuristic hexagonal desk organizer with rounded edges and a honeycomb pattern'" rows={8} />
                                    <span className="ai-studio__helper">{textPrompt.length}/4000 ký tự</span>
                                </label>}

                                {inputMode === 'image' && <div className="ai-studio__input-block">
                                    <input ref={singleFileRef} type="file" accept="image/png,image/jpeg,image/webp,.png,.jpg,.jpeg,.webp" onChange={event => { onUploadFile(event.target.files?.[0]); event.target.value = ''; }} hidden aria-label="Choose a PNG, JPEG or WebP reference image" />
                                    <button type="button" className="ai-studio__upload-zone" onClick={() => singleFileRef.current?.click()}>
                                        <Icon>{uploadedImg ? 'photo_camera' : 'add_photo_alternate'}</Icon>
                                        <span>{uploadedImg ? 'Choose another image' : 'Upload one image'}</span>
                                        <small>Choose an image from your device</small>
                                    </button>
                                    {uploadError && <p className="ai-studio__error" role="alert">{uploadError}</p>}
                                    {uploadedImg && <StudioButton type="button" className="ai-studio__button--text" onClick={clearUploadedFile}>Remove selected image</StudioButton>}
                                    <label className="ai-studio__input-block">
                                        <span>Mô tả bổ sung (không bắt buộc)</span>
                                        <textarea ref={imageDescriptionTextareaRef} data-autosize="true" value={textPrompt} onChange={event => setTextPrompt(event.target.value.slice(0, 4000))} maxLength={4000} placeholder="Thêm mô tả cho ảnh (tối đa 4.000 ký tự)" rows={3} />
                                        <span className="ai-studio__helper">{textPrompt.length}/4000 ký tự</span>
                                    </label>
                                </div>}

                                {inputMode === 'multi' && <div className="ai-studio__input-block">
                                    <p className="ai-studio__helper">Tải lên từ 2 đến 8 ảnh PNG, JPEG hoặc WebP (tối đa 10 MiB mỗi ảnh). Có thể chọn các góc front, left, right, back và thêm tối đa 4 góc bổ sung.</p>
                                    <p className="ai-studio__helper">Đã chọn {Object.keys(multiViews).length}/8 ảnh.{isPreparingMulti ? ' Đang chuẩn bị nội dung ảnh…' : ''}</p>
                                    <div className="ai-studio__view-slots">
                                        {viewSlots.map(slot => <div className="ai-studio__view-slot" key={slot.id}>
                                            <input ref={node => { multiFileRefs.current[slot.id] = node; }} type="file" accept="image/png,image/jpeg,image/webp,.png,.jpg,.jpeg,.webp" disabled={isSavingProject} hidden aria-label={`Choose ${slot.label} view`} onChange={event => { onMultiViewFile?.(slot.id, event.target.files?.[0]); setSelectedMultiView(slot.id); event.target.value = ''; }} />
                                            <button type="button" disabled={isSavingProject} aria-pressed={Boolean(multiViews[slot.id])} onClick={() => multiFileRefs.current[slot.id]?.click()}>
                                                {multiViews[slot.id] ? <img src={multiViews[slot.id].url} alt={`${slot.label} view`} /> : <Icon>add</Icon>}
                                                <span>{slot.label}</span>
                                            </button>
                                            {multiViews[slot.id] && <StudioButton type="button" className="ai-studio__button--text" disabled={isSavingProject} onClick={() => removeMultiView(slot.id)}>Remove</StudioButton>}
                                        </div>)}
                                    </div>
                                    <StudioButton type="button" className="ai-studio__button--text" disabled={extraViewSlots.length >= 4 || isSavingProject} onClick={onAddExtraViewSlot}><Icon>add</Icon>Add another view</StudioButton>
                                    {multiUploadError && <p className="ai-studio__error" role="alert">{multiUploadError}</p>}
                                </div>}
                            </section>

                            <fieldset className="ai-studio__choice-group">
                                <legend>Chọn sản phẩm</legend>
                                <div className="ai-studio__product-options">
                                    {PRODUCTS.map(product => (
                                        <button key={product.id} type="button" aria-pressed={productType === product.id} onClick={() => chooseProduct(product.id)} className={`ai-studio__choice ${productType === product.id ? 'is-selected' : ''}`}>
                                            {product.label}
                                        </button>
                                    ))}
                                </div>
                            </fieldset>

                            {productType === 'keychain' && <fieldset className="ai-studio__choice-group">
                                <legend>Loại móc khóa</legend>
                                <div className="ai-studio__design-options" role="group" aria-label="Loại móc khóa">
                                    {[['ordinary', 'Thường'], ['click', 'Click']].map(([value, label]) => <button key={value} type="button" aria-pressed={keychainVariant === value} onClick={() => chooseKeychainVariant(value)} className={`ai-studio__choice ${keychainVariant === value ? 'is-selected' : ''}`}>{label}</button>)}
                                </div>
                                <p className="ai-studio__helper">Loại móc khóa được lưu cùng Design Project; generation cũ chưa nhận trường này.</p>
                            </fieldset>}

                            {hasSelection && <section className="ai-studio__settings-card" aria-labelledby="studio-settings-heading">
                                <h3 id="studio-settings-heading"><Icon>tune</Icon>Generation Settings</h3>
                                <label className="ai-studio__style-field">
                                    <span>PHONG CÁCH</span>
                                    <select aria-label="Phong cách theo sản phẩm" value={style} onChange={event => setStyle(event.target.value)}>
                                        {availableStyles.map(option => <option key={option.id} value={option.id}>{option.label}</option>)}
                                    </select>
                                </label>
                                <p className="ai-studio__settings-note">Lựa chọn sản phẩm, biến thể và phong cách được lưu cùng Design Project khi bắt đầu tạo bộ ảnh.</p>
                            </section>}

                            <div className="ai-studio__submit-block">
                                {authLoading && <p className="ai-studio__helper" role="status">Đang kiểm tra phiên đăng nhập…</p>}
                                {!authLoading && !isProjectAuthenticated && <p className="ai-studio__helper" role="status">Đăng nhập để tạo Design Project riêng tư và xem lịch sử.</p>}
                                {projectState?.message && <p className={['error', 'validation-error', 'indeterminate', 'auth-required', 'conflict'].includes(projectState.phase) ? 'ai-studio__error' : 'ai-studio__notice'} role={['error', 'validation-error', 'conflict'].includes(projectState.phase) ? 'alert' : 'status'} aria-live="polite">{projectState.message}</p>}
                                {projectState?.projectId && projectState.phase === 'error' && <StudioButton type="button" className="ai-studio__button--text" onClick={onReloadProject}>Đọc lại dự án</StudioButton>}
                                {inputMode === 'multi' && <p id="studio-multi-view-notice" className="ai-studio__helper" role="status">Chọn tối thiểu hai ảnh góc nhìn. Design Project sẽ lưu chúng trước khi gửi yêu cầu tạo bộ ảnh tham chiếu.</p>}
                                <StudioButton type="button" className="ai-studio__button--primary ai-studio__generate-button" disabled={generateActionDisabled || isSavingProject || isPreparingImage || isPreparingMulti} aria-describedby={inputMode === 'multi' ? 'studio-multi-view-notice' : undefined} onClick={onGenerate}>
                                    <Icon>auto_awesome</Icon>{isSavingProject ? 'Đang chuẩn bị Design Project…' : isPreparingImage || isPreparingMulti ? 'Đang chuẩn bị ảnh…' : 'Tạo bộ ảnh tham chiếu'}
                                </StudioButton>
                            </div>
                    </section>
                    </aside>

                    {!isCompactLayout && !panelCollapsed && workspaceMetrics.width > 0 && <div
                        ref={resizeHandleRef}
                        className="ai-studio__resize-handle"
                        role="separator"
                        tabIndex={0}
                        aria-label="Thay đổi độ rộng bảng ý tưởng"
                        aria-orientation="vertical"
                        aria-valuemin={getStudioSidebarBounds(workspaceMetrics.width, workspaceMetrics.dividerWidth, workspaceMetrics.historyWidth).min}
                        aria-valuemax={getStudioSidebarBounds(workspaceMetrics.width, workspaceMetrics.dividerWidth, workspaceMetrics.historyWidth).max}
                        aria-valuenow={effectiveSidebarWidth}
                        aria-valuetext={`${effectiveSidebarWidth} pixel`}
                        title="Kéo để thay đổi độ rộng bảng ý tưởng; dùng phím mũi tên để điều chỉnh"
                        onPointerDown={startSidebarResize}
                        onPointerMove={moveSidebarResize}
                        onPointerUp={finishSidebarResize}
                        onPointerCancel={finishSidebarResize}
                        onLostPointerCapture={finishSidebarResize}
                        onKeyDown={handleSidebarResizeKeyDown}
                    ><span aria-hidden="true" /></div>}

                    <section className="ai-studio__preview-panel" aria-label="Vùng xem trước">
                        <div className="ai-studio__mobile-tools">
                            <StudioButton
                                ref={mobileDrawerToggleRef}
                                type="button"
                                className="ai-studio__button--subtle ai-studio__mobile-open"
                                title={isMobileDrawerOpen ? 'Bảng ý tưởng đang mở' : 'Mở bảng ý tưởng'}
                                aria-label={isMobileDrawerOpen ? 'Bảng ý tưởng đang mở' : 'Mở bảng ý tưởng'}
                                aria-expanded={isMobileDrawerOpen}
                                aria-controls="studio-input-panel"
                                onClick={() => dispatchWorkspacePanel({ type: 'mobile-open' })}
                            ><Icon>tune</Icon><span>Ý tưởng của bạn</span></StudioButton>
                        </div>
                        <div className="ai-studio__preview-stage">
                                <div className="ai-studio__stage-toolbar">
                                <span>{isShowingDesignProjectModel ? 'Model của Design Project' : isGenerated ? 'Mô hình 3D' : inputMode === 'multi' ? `Góc ${viewSlots.find(slot => slot.id === selectedMultiView)?.label || 'Trước'}` : 'Ảnh 2D'}</span>
                                <span className="ai-studio__backend-state">{isShowingDesignProjectModel ? 'Artifact đã xác minh từ Backend' : isGenerated ? 'Đã xác nhận bởi Backend' : activeJobId ? 'Đang được Backend xử lý' : 'Chưa có kết quả được xác nhận'}</span>
                                {isShowingDesignProjectModel && selectedModelForViewer && <span
                                    className="ai-studio__viewer-printability"
                                    title="Kiểm tra sơ bộ, không phải xác nhận đủ điều kiện sản xuất."
                                    aria-live="polite"
                                >Khả năng in sơ bộ: {viewerPrintability.label}</span>}
                            </div>
                            {isShowingDesignProjectModel && <div className="ai-studio__viewer-tools" role="group" aria-label="Công cụ model đã lưu">
                                <StudioButton type="button" className="ai-studio__button--secondary" onClick={() => document.getElementById('studio-reference-workflow')?.scrollIntoView({ behavior: 'smooth', block: 'center' })}>Chỉnh sửa thiết kế qua ảnh tham chiếu</StudioButton>
                                <StudioButton type="button" className="ai-studio__button--secondary" onClick={() => document.getElementById('studio-model-tools')?.scrollIntoView({ behavior: 'smooth', block: 'center' })}>Phối màu, tách hoặc kiểm tra in</StudioButton>
                            </div>}
                            {(genError || genStatus) && <div className={`ai-studio__stage-status ${genError ? 'is-error' : ''}`}>
                                {genError && <p role="alert">{genError}</p>}
                                {!genError && genStatus && <p role="status">{genStatus}</p>}
                            </div>}

                            <div className={`ai-studio__stage-content ${isGenerated || isShowingDesignProjectModel ? 'is-model' : ''}`}>
                                {isShowingDesignProjectModel ? designProjectModelViewer : isGenerated ? modelViewer : previewImage ? <button type="button" className="ai-studio__image-preview" onClick={() => setIsImageExpanded(true)} aria-label="Phóng to ảnh tham chiếu">
                                    <img src={previewImage} alt={inputMode === 'multi' ? `Ảnh góc ${viewSlots.find(slot => slot.id === selectedMultiView)?.label}` : 'Ảnh tham chiếu đã chọn'} style={{ transform: `scale(${imageZoom})` }} />
                                </button> : <div className="ai-studio__empty-state">
                                    <div className="ai-studio__empty-art" aria-hidden="true"><span className="ai-studio__art-shape ai-studio__art-shape--one" /><span className="ai-studio__art-shape ai-studio__art-shape--two" /><Icon>view_in_ar</Icon></div>
                                    <h2>Hôm nay bạn muốn tạo gì bằng 3D?</h2>
                                    <p>Chọn sản phẩm, kiểu thiết kế và cách nhập ý tưởng để bắt đầu.</p>
                                    <ul><li>Chọn sản phẩm và kiểu thiết kế.</li><li>Nhập mô tả hoặc tải ảnh tham chiếu.</li><li>Tạo mô hình khi API hiện tại hỗ trợ cách nhập đã chọn.</li></ul>
                                </div>}
                            </div>

                            {!isGenerated && previewImage && <div className="ai-studio__image-controls" aria-label="Điều khiển ảnh">
                                <StudioButton type="button" className="ai-studio__icon-button" onClick={() => setImageZoom(value => Math.max(.5, value - .15))} aria-label="Thu nhỏ ảnh"><Icon>zoom_out</Icon></StudioButton>
                                <StudioButton type="button" className="ai-studio__icon-button" onClick={() => setImageZoom(value => Math.min(2.5, value + .15))} aria-label="Phóng to ảnh"><Icon>zoom_in</Icon></StudioButton>
                                <StudioButton type="button" className="ai-studio__icon-button" onClick={() => setImageZoom(1)} aria-label="Đặt lại kích thước ảnh"><Icon>restart_alt</Icon></StudioButton>
                            </div>}

                            {!isGenerated && inputMode === 'multi' && viewSlots.some(slot => multiViews[slot.id]) && <div className="ai-studio__thumbnails" aria-label="Ảnh thu nhỏ các góc nhìn">
                                    {viewSlots.filter(slot => multiViews[slot.id]).map(slot => <button type="button" key={slot.id} aria-pressed={selectedMultiView === slot.id} onClick={() => setSelectedMultiView(slot.id)}>
                                    <img src={multiViews[slot.id].url} alt="" /><span>{slot.label}</span>
                                </button>)}
                            </div>}

                            {isShowingDesignProjectModel && <div className="ai-studio__model-actions ai-studio__project-print-gate">
                                <StudioButton type="button" className="ai-studio__button--secondary" disabled={!canOpenDesignProjectPrintPreparation} aria-describedby="design-project-print-gate" onClick={onOpenDesignProjectPrintPreparation}>Mở chuẩn bị cấu hình in</StudioButton>
                                <div id="design-project-print-gate" className="ai-studio__notice" role={['error', 'invalid'].includes(designProjectPrintReadinessState?.phase) ? 'alert' : 'status'}>
                                    {designProjectPrintReadinessState?.phase === 'loading' && (designProjectPrintReadinessState.message || 'Đang xác minh Print Readiness từ Backend…')}
                                    {designProjectPrintReadinessState?.phase === 'ready' && canOpenDesignProjectPrintPreparation && <>
                                        <p>Backend xác nhận READY cho model này: {designProjectPrintReadinessState.data.dimensionsMm.x} × {designProjectPrintReadinessState.data.dimensionsMm.y} × {designProjectPrintReadinessState.data.dimensionsMm.z} mm.</p>
                                        <p className="mt-1">Nguồn: {designProjectPrintReadinessState.data.dimensionSource} · Phương pháp: {designProjectPrintReadinessState.data.dimensionMethod} · Bằng chứng: {designProjectPrintReadinessState.data.provenanceId}</p>
                                        <p className="mt-1">Chỉ mở cấu hình tham khảo; chưa xác nhận khả năng in hoặc báo giá.</p>
                                    </>}
                                    {designProjectPrintReadinessState?.phase === 'ready' && !canOpenDesignProjectPrintPreparation && <p>Model hoặc digest hiện tại không khớp kết quả READY; bước tiếp theo vẫn bị khóa.</p>}
                                    {['not-ready', 'error', 'invalid'].includes(designProjectPrintReadinessState?.phase) && <>
                                        <p>{designProjectPrintReadinessState.message || 'Chưa xác minh được điều kiện chuẩn bị in từ Backend.'}</p>
                                        <StudioButton type="button" className="ai-studio__button--secondary mt-2" disabled={designProjectPrintReadinessState.phase === 'loading'} onClick={onRetryPrintReadiness}>Kiểm tra lại Print Readiness</StudioButton>
                                    </>}
                                    {designProjectPrintReadinessState?.phase === 'idle' && <p>Chưa có kết quả Print Readiness được xác nhận từ Backend.</p>}
                                </div>
                            </div>}

                        </div>
                    </section>
                    <aside className="ai-studio__history-panel" aria-label="Generation History">
                        <div className="ai-studio__history-panel-heading"><div><p className="ai-studio__eyebrow">Tài khoản của bạn</p><h2>Generation History</h2></div><Icon>history</Icon></div>
                        <section className="ai-studio__history-project-list" aria-label="Design Projects">
                            <h3>Dự án đã lưu</h3>
                            {['loading', 'refreshing'].includes(projectHistoryState.phase) && <p className="ai-studio__helper" role="status">{projectHistoryState.phase === 'loading' ? 'Đang tải danh sách dự án…' : 'Đang cập nhật danh sách dự án…'}</p>}
                            {['error', 'invalid', 'forbidden', 'auth-required'].includes(projectHistoryState.phase) && <div className="ai-studio__history-error">
                                <p className="ai-studio__error" role="alert">{projectHistoryState.message || 'Chưa tải được danh sách dự án.'}</p>
                                {projectHistoryState.phase !== 'auth-required' && <StudioButton type="button" className="ai-studio__button--text" onClick={onRetryProjectHistory}>Thử lại</StudioButton>}
                            </div>}
                            {projectHistoryState.phase === 'ready' && projectHistoryState.items.length === 0 && <p className="ai-studio__history-empty">Backend chưa có dự án đã lưu.</p>}
                            {projectHistoryState.items?.length > 0 && <div className="ai-studio__history-project-items">
                                {projectHistoryState.items.map((project) => {
                                    const updatedAt = typeof project.updatedAt === 'string' && Number.isFinite(Date.parse(project.updatedAt))
                                        ? new Date(project.updatedAt)
                                        : null;
                                    const updatedLabel = updatedAt ? new Intl.DateTimeFormat('vi-VN', { dateStyle: 'medium', timeStyle: 'short' }).format(updatedAt) : null;
                                    const isCurrentProject = project.projectId === currentProjectId;
                                    const isLoadedCurrentProject = isCurrentProject
                                        && projectState?.phase === 'loaded'
                                        && projectState?.project?.projectId === project.projectId;
                                    const currentPipeline = pipelineState?.pipeline?.projectId === project.projectId ? pipelineState.pipeline : null;
                                    return <article key={project.projectId} className="ai-studio__history-project-entry">
                                        <button
                                            type="button"
                                            className="ai-studio__history-project-item"
                                            aria-current={isCurrentProject ? 'page' : undefined}
                                            onClick={() => onOpenProject?.(project)}
                                        >
                                            <span className="ai-studio__history-project-title">{project.originalIdea?.trim() || 'Dự án đã lưu'}</span>
                                            <span className="ai-studio__history-project-meta">{project.productType}{project.keychainVariant ? ` · ${project.keychainVariant}` : ''} · {project.inputMode}</span>
                                            <span className="ai-studio__history-project-status">{getPipelineStatusLabel(currentPipeline?.projectStatus || project.status, 'project')}</span>
                                            {updatedLabel && <time dateTime={project.updatedAt}>Cập nhật {updatedLabel}</time>}
                                        </button>
                                        {isLoadedCurrentProject && <ProjectDetailsPanel
                                            projectState={projectState}
                                            onReloadProject={onReloadProject}
                                            pipelineState={pipelineState}
                                            onReloadPipeline={onReloadPipeline}
                                            timelineState={timelineState}
                                            onReloadTimeline={onReloadTimeline}
                                            referenceViewState={referenceViewState}
                                            modelArtifactState={modelArtifactState}
                                            selectedReferenceVersionId={selectedReferenceVersionId}
                                            selectedModelVersionId={selectedModelVersionId}
                                            onSelectReferenceVersion={onSelectReferenceVersion}
                                            onSelectModelVersion={onSelectModelVersion}
                                            workflowCommandState={workflowCommandState}
                                            isWorkflowMutationInFlight={isWorkflowMutationInFlight}
                                            shopColorPaletteState={shopColorPaletteState}
                                            onLoadShopColorPalette={onLoadShopColorPalette}
                                            onRunModelOperation={onRunModelOperation}
                                            onFinalizeDesign={onFinalizeDesign}
                                            canMutate={isProjectAuthenticated}
                                            advancedModelOperationsEnabled={advancedModelOperationsEnabled}
                                            onGenerateReferences={onGenerateReferences}
                                            onApproveReferences={onApproveReferences}
                                            onGenerateModel={onGenerateModel}
                                            onApproveModel={onApproveModel}
                                        />}
                                    </article>;
                                })}
                            </div>}
                            {projectState?.phase === 'loaded'
                                && projectState.project?.projectId === currentProjectId
                                && !projectHistoryState.items?.some((project) => project.projectId === currentProjectId)
                                && <ProjectDetailsPanel
                                    projectState={projectState}
                                    onReloadProject={onReloadProject}
                                    pipelineState={pipelineState}
                                    onReloadPipeline={onReloadPipeline}
                                    timelineState={timelineState}
                                    onReloadTimeline={onReloadTimeline}
                                    referenceViewState={referenceViewState}
                                    modelArtifactState={modelArtifactState}
                                    selectedReferenceVersionId={selectedReferenceVersionId}
                                    selectedModelVersionId={selectedModelVersionId}
                                    onSelectReferenceVersion={onSelectReferenceVersion}
                                    onSelectModelVersion={onSelectModelVersion}
                                    workflowCommandState={workflowCommandState}
                                    isWorkflowMutationInFlight={isWorkflowMutationInFlight}
                                    shopColorPaletteState={shopColorPaletteState}
                                    onLoadShopColorPalette={onLoadShopColorPalette}
                                    onRunModelOperation={onRunModelOperation}
                                    onFinalizeDesign={onFinalizeDesign}
                                    canMutate={isProjectAuthenticated}
                                    advancedModelOperationsEnabled={advancedModelOperationsEnabled}
                                    onGenerateReferences={onGenerateReferences}
                                    onApproveReferences={onApproveReferences}
                                    onGenerateModel={onGenerateModel}
                                    onApproveModel={onApproveModel}
                                />}
                            {projectHistoryState.pageError && <div className="ai-studio__history-error">
                                <p className="ai-studio__error" role="alert">{projectHistoryState.pageError}</p>
                                <StudioButton type="button" className="ai-studio__button--text" onClick={onLoadMoreProjects}>Thử tải lại trang tiếp theo</StudioButton>
                            </div>}
                            {projectHistoryState.phase === 'ready' && !projectHistoryState.last && !projectHistoryState.pageError && <StudioButton
                                type="button"
                                className="ai-studio__button--text"
                                disabled={projectHistoryState.loadingMore}
                                aria-busy={projectHistoryState.loadingMore}
                                onClick={onLoadMoreProjects}
                            >{projectHistoryState.loadingMore ? 'Đang tải thêm…' : 'Tải thêm dự án'}</StudioButton>}
                        </section>
                        <section className="ai-studio__legacy-history" aria-label="Legacy Generation History">
                            <h3>Mô hình tạo theo lịch sử generation cũ</h3>
                        {legacyHistoryState.phase === 'loading' && <p className="ai-studio__helper" role="status">{legacyHistoryState.message}</p>}
                        {legacyHistoryState.phase === 'auth-required' && <p className="ai-studio__helper" role="status">{legacyHistoryState.message}</p>}
                        {legacyHistoryState.phase === 'error' && <div className="ai-studio__history-error"><p className="ai-studio__error" role="alert">{legacyHistoryState.message}</p><StudioButton type="button" className="ai-studio__button--text" onClick={onRetryLegacyHistory}>Thử tải lại lịch sử cũ</StudioButton></div>}
                        {legacyHistoryState.phase === 'ready' && historyItems.length === 0 && <p className="ai-studio__history-empty">Chưa có mô hình hoàn tất trong tài khoản này.</p>}
                        {legacyHistoryState.phase === 'ready' && historyItems.length > 0 && <div className="ai-studio__history-list">
                            {historyItems.map(item => <button type="button" key={item.id || item.modelUrl} onClick={() => onSelectGeneration(item)} aria-current={selectedGeneration?.id === item.id ? 'true' : undefined}>
                                {item.img ? <img src={item.img} alt="" /> : <span className="ai-studio__history-model-icon"><Icon>view_in_ar</Icon></span>}
                                <span>{item.title || 'Mô hình đã tạo'}</span>
                            </button>)}
                        </div>}
                        </section>
                    </aside>
                </div>

                {isImageExpanded && previewImage && <div className="ai-studio__image-lightbox" role="dialog" aria-modal="true" aria-label="Ảnh tham chiếu phóng to" onClick={() => setIsImageExpanded(false)}>
                    <StudioButton type="button" className="ai-studio__icon-button" onClick={() => setIsImageExpanded(false)} aria-label="Đóng ảnh"><Icon>close</Icon></StudioButton>
                    <img src={previewImage} alt="Ảnh tham chiếu phóng to" onClick={event => event.stopPropagation()} />
                </div>}
            </div>
            <ConversationExitDialog
                open={exitGuardOpen}
                error={exitGuardError}
                onSave={onSaveAndExit}
                onDiscard={onDiscardAndExit}
                onContinue={onContinueEditing}
                continueButtonRef={exitContinueButtonRef}
            />
        </div>
    );
}
