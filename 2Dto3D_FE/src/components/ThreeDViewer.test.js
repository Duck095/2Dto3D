import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const viewer = await readFile(new URL('./ThreeDViewer.jsx', import.meta.url), 'utf8');

test('customization panel download title, format selector, and button are behind allowDownload', () => {
    const downloadTitle = viewer.indexOf('Tải mô hình</p>');
    assert.notEqual(downloadTitle, -1);

    const gate = viewer.lastIndexOf('{allowDownload && <div', downloadTitle);
    assert.notEqual(gate, -1);
    assert.ok(downloadTitle - gate < 300);

    const nextPanel = viewer.indexOf('{activePanel && (activePanel !==', downloadTitle);
    const downloadSection = viewer.slice(downloadTitle, nextPanel);
    assert.match(downloadSection, /<select/);
    assert.match(downloadSection, /Tải về/);
});

test('a stale download panel is not rendered or focusable after permission is disabled', () => {
    assert.equal((viewer.match(/activePanel && \(activePanel !== 'download' \|\| allowDownload\) && \(/g) || []).length, 2);
});

test('all other download entry points stay permission-gated and the handler keeps its guard', () => {
    assert.match(viewer, /activePanel === 'download' && allowDownload/);
    assert.match(viewer, /tool\.id !== 'download' \|\| allowDownload/);
    assert.match(viewer, /presentationMode && allowDownload/);
    assert.match(viewer, /function handleDownload\(\)\s*\{\s*if \(!allowDownload\) return;/);
});

test('color, size, and AI edit tools remain available under their existing permissions', () => {
    assert.match(viewer, /activePanel === 'color' && allowColorCustomization/);
    assert.match(viewer, /activePanel === 'size' && allowDimensionCustomization/);
    assert.match(viewer, /activePanel === 'edit'/);
    assert.match(viewer, /label: 'Tùy chỉnh màu'/);
    assert.match(viewer, /label: 'Tùy chỉnh kích thước'/);
    assert.match(viewer, /label: 'Chỉnh bằng văn bản hoặc ảnh'/);
});

test('AI Studio can hide the unfinished AI edit panel without changing other viewer defaults', () => {
    assert.match(viewer, /allowAiEdit = true/);
    assert.match(viewer, /tool\.id !== 'edit' \|\| allowAiEdit/);
    assert.match(viewer, /function requestAiEdit\(\)\s*\{\s*if \(!allowAiEdit\) return;/);
});

test('storefront preview can preserve cloned GLB materials without changing other viewer defaults', () => {
    assert.match(viewer, /preserveOriginalMaterials = false/);
    assert.match(viewer, /if \(preserveOriginalMaterials\) return;/);
    assert.match(viewer, /preserveOriginalMaterials=\{preserveOriginalMaterials\}/);
    assert.match(viewer, /this\.props\.message \|\| 'The generated file is temporarily unavailable/);
});

test('GLB viewer applies only exact allowlisted occurrence appearances to cloned materials', () => {
    assert.match(viewer, /mapGltfMeshAppearanceTargets\(sourceScene, model, associations\)/);
    assert.match(viewer, /applyMeshAppearanceColors\(preparedModel\.appearanceTargets, meshAppearances, selectedMeshColors\)/);
    assert.match(viewer, /meshAppearances=\{meshAppearances\}/);
    assert.match(viewer, /selectedMeshColors=\{selectedMeshColors\}/);
});

test('split preview is opt-in, switches to an exact GLB node, and returns to assembled visibility', () => {
    assert.match(viewer, /enableSplitPreview = false/);
    assert.match(viewer, /splitPreviewParts = EMPTY_PARTS/);
    assert.match(viewer, /aria-label="Chế độ xem phần đã tách"/);
    assert.match(viewer, /<option value="">Lắp ráp<\/option>/);
    assert.match(viewer, /isolationNodeName = null/);
    assert.match(viewer, /getObjectByName\(isolationNodeName\)/);
    assert.match(viewer, /onNodeNamesReady\?\.\(\[\.\.\.new Set\(nodeNames\)\]\)/);
    assert.match(viewer, /originalVisibility\.forEach/);
    assert.match(viewer, /child\.visible = targetBranch\.has\(child\) \|\| ancestors\.has\(child\)/);
    assert.match(viewer, /isolationNodeName=\{isolatedPartNodeName \|\| null\}/);
    assert.match(viewer, /enableSplitPreview && availableSplitPreviewParts\.length > 0/);
    assert.match(viewer, /splitPreviewParts\.length === 0/);
    assert.match(viewer, /new Set\(detectedPartIds\.filter/);
    assert.match(viewer, /name: nodeName, nodeName/);
    assert.match(viewer, /: splitPreviewParts\.filter/);
});

test('viewer reports confirmed color and scale changes through the parent callback without prop-effect callbacks', () => {
    assert.match(viewer, /onCustomizationChange/);
    assert.match(viewer, /function emitCustomizationChange/);
    assert.match(viewer, /emitCustomizationChange\(\{ partColors: nextPartColors/);
    assert.match(viewer, /emitCustomizationChange\(\{ modelColor: hex/);
    assert.match(viewer, /emitCustomizationChange\(\{ modelScale: getViewerModelScale/);
    assert.match(viewer, /function resetProductDimensions\(\)/);
});

test('parent customization overrides are applied without emitting a callback loop', () => {
    const propSync = viewer.slice(viewer.indexOf('// Sync external overrides'), viewer.indexOf('function handlePreset'));
    assert.doesNotMatch(propSync, /onCustomizationChange|emitCustomizationChange/);
});

test('model URL changes reset viewer dimensions even when backend dimensions are unchanged', () => {
    assert.match(viewer, /setProductDimensions\(baseDimensionsCm\);\s*\}, \[baseDimensionsCm, resolvedModelUrl\]\);/);
});

test('design workflow opts into parsed GLB geometry validation and reports viewer load failure', () => {
    assert.match(viewer, /requireRenderableGLB && !hasUsableDesignModelScene\(gltf\.scene\)/);
    assert.match(viewer, /if \(requireRenderableGLB\) onModelLoadState\?\.\(\{ phase: 'ready' \}\)/);
    assert.match(viewer, /componentDidCatch\(error\)\s*\{\s*this\.props\.onLoadError\?\.\(error\);/);
    assert.match(viewer, /onLoadError=\{requireRenderableGLB \? \(error\) => onModelLoadState\?\.\(\{ phase: 'error', error \}\) : undefined\}/);
});

test('presentation viewers hide disabled interaction hints and the duplicate 3D badge', () => {
    const controlsStart = viewer.indexOf('Controls are disabled in presentation mode');
    const controlsEnd = viewer.indexOf('{/* ── Color picker panel ── */}', controlsStart);
    assert.notEqual(controlsStart, -1);
    assert.notEqual(controlsEnd, -1);
    const controls = viewer.slice(controlsStart, controlsEnd);
    assert.equal((controls.match(/\{!presentationMode\s*&&\s*<div/g) || []).length, 2);
});

test('extensionless authenticated model3d endpoint is loaded as GLB', () => {
    assert.match(viewer, /\.glb\|\\\/model3d/);
});

test('AI Studio presentation viewers can opt into OrbitControls without enabling edit tools', () => {
    assert.match(viewer, /enableCameraControls = false/);
    assert.match(viewer, /const cameraControlsEnabled = !presentationMode \|\| enableCameraControls/);
    assert.match(viewer, /enableRotate=\{cameraControlsEnabled\}/);
    assert.match(viewer, /enableZoom=\{cameraControlsEnabled\}/);
    assert.match(viewer, /enablePan=\{cameraControlsEnabled\}/);
});

test('AI Studio camera controls auto-resume after interaction and expose reset at the top right', () => {
    assert.doesNotMatch(viewer, /aria-label="Tự xoay mô hình"/);
    assert.match(viewer, /aria-label="Đặt lại góc nhìn"/);
    assert.match(viewer, /onStart=\{enableCameraControls \? pauseAutoRotate : undefined\}/);
    assert.match(viewer, /onEnd=\{enableCameraControls \? scheduleAutoRotateResume : undefined\}/);
    assert.match(viewer, /\}, 3000\);/);
    assert.match(viewer, /clearTimeout\(autoRotateResumeTimerRef\.current\)/);
    assert.match(viewer, /ai-studio-viewer-controls absolute top-3 right-3/);
    assert.match(viewer, /orbitControlsRef\.current\?\.reset\(\)/);
    assert.match(viewer, /function resetCameraView\(\)[\s\S]*?pauseAutoRotate\(\)[\s\S]*?scheduleAutoRotateResume\(\)/);
});

test('design project GLB viewer opts into camera controls', async () => {
    const page = await readFile(new URL('../pages/AIStudioPage.jsx', import.meta.url), 'utf8');
    const modelViewer = page.slice(page.indexOf('data-testid="design-project-model-viewer"'));
    assert.match(modelViewer, /presentationMode[\s\S]*enableCameraControls/);
});
