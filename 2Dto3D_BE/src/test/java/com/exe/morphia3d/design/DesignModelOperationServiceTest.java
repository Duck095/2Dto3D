package com.exe.morphia3d.design;

import com.exe.morphia3d.repository.*;
import com.exe.morphia3d.entity.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DesignModelOperationServiceTest {
    private final DesignProjectRepository projects = mock(DesignProjectRepository.class);
    private final DesignModelVersionRepository models = mock(DesignModelVersionRepository.class);
    private final DesignModelApprovalRepository approvals = mock(DesignModelApprovalRepository.class);
    private final DesignReferenceSetVersionRepository references = mock(DesignReferenceSetVersionRepository.class);
    private final DesignPipelineJobRepository jobs = mock(DesignPipelineJobRepository.class);
    private final DesignUsageReservationService usage = mock(DesignUsageReservationService.class);
    private final DesignArtifactStore artifacts = mock(DesignArtifactStore.class);
    private final com.exe.morphia3d.repository.ColorRepository colors = mock(com.exe.morphia3d.repository.ColorRepository.class);
    private final DesignModelOperationService service = new DesignModelOperationService(projects, models, approvals,
            references, jobs, usage, artifacts, new ObjectMapper(), colors, new DesignAdvancedOperationProperties(true));

    @Test void lockedAdvancedOperationIsRejectedBeforePersistenceOrReservation() {
        var lockedService = new DesignModelOperationService(projects, models, approvals, references, jobs, usage,
                artifacts, new ObjectMapper(), colors);
        var command = new DesignModelOperationService.OperationCommand("RETEXTURE", "key", "blue",
                Map.of(), true);
        assertEquals("DESIGN_ADVANCED_OPERATION_DISABLED",
                assertThrows(DesignProjectException.class,
                        () -> lockedService.enqueue(1, UUID.randomUUID(), UUID.randomUUID(), command)).getMessage());
        verifyNoInteractions(projects, models, approvals, references, jobs, usage, artifacts, colors);
    }

    @Test void lockedFinalDesignIsRejectedBeforePersistenceReads() {
        var lockedService = new DesignModelOperationService(projects, models, approvals, references, jobs, usage,
                artifacts, new ObjectMapper(), colors);
        assertEquals("DESIGN_ADVANCED_FINAL_DESIGN_DISABLED", assertThrows(DesignProjectException.class,
                () -> lockedService.finalizeDesign(1, UUID.randomUUID(), UUID.randomUUID(), "final-1234")).getMessage());
        verifyNoInteractions(projects, models, approvals, references, jobs, usage, artifacts, colors);
    }

    @Test void paidOperationWithoutOwnerConfirmationIsRejectedBeforeAnyPersistenceReadOrWrite() {
        var command = new DesignModelOperationService.OperationCommand("RETEXTURE", "key", "blue",
                Map.of(), false);
        assertEquals("DESIGN_PAID_OPERATION_CONFIRMATION_REQUIRED",
                assertThrows(DesignProjectException.class, () -> service.enqueue(1, UUID.randomUUID(), UUID.randomUUID(), command)).getMessage());
        verifyNoInteractions(projects, models, approvals, references, jobs, usage, artifacts);
    }

    @Test void unknownOperationTypeIsRejectedWithoutCreatingAJob() {
        var command = new DesignModelOperationService.OperationCommand("DIRECT_GEOMETRY_EDIT", "key", "remove whiskers",
                Map.of(), true);
        assertEquals("DESIGN_OPERATION_UNSUPPORTED",
                assertThrows(DesignProjectException.class, () -> service.enqueue(1, UUID.randomUUID(), UUID.randomUUID(), command)).getMessage());
        verifyNoInteractions(projects, models, approvals, references, jobs, usage, artifacts);
    }

    @Test void confirmedRetextureCreatesChildAndReplayDoesNotCreateSecondJobOrReservation() {
        int owner = 21; UUID projectId = UUID.randomUUID(); UUID sourceId = UUID.randomUUID();
        var project = project(projectId, owner);
        var source = model(sourceId, projectId, owner, "MODEL_MESH");
        var revision = new DesignConversationRevision(); revision.setId(UUID.randomUUID());
        var savedJob = new AtomicReference<DesignPipelineJob>();
        when(projects.findLockedByIdAndOwner(projectId, owner)).thenReturn(Optional.of(project));
        when(models.findByIdAndOwnerUserId(sourceId, owner)).thenReturn(Optional.of(source));
        when(models.findTopByProjectIdOrderByVersionNumberDesc(projectId)).thenReturn(Optional.of(source));
        when(references.findSourceRevision(source.getReferenceVersionId(), projectId, owner)).thenReturn(Optional.of(revision));
        when(jobs.findByOwnerUserIdAndStageAndIdempotencyKey(owner, DesignStage.RETEXTURE, "ret-1"))
                .thenAnswer(ignored -> Optional.ofNullable(savedJob.get()));
        when(models.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(jobs.save(any())).thenAnswer(invocation -> {
            DesignPipelineJob job = invocation.getArgument(0); savedJob.set(job); return job;
        });
        var command = new DesignModelOperationService.OperationCommand("RETEXTURE", "ret-1", "warm amber",
                Map.of(), true);

        var first = service.enqueue(owner, projectId, sourceId, command);
        var replay = service.enqueue(owner, projectId, sourceId, command);

        assertThat(first).isEqualTo(replay);
        assertThat(first.operationType()).isEqualTo("RETEXTURE");
        assertThat(first.status()).isEqualTo("PENDING");
        assertThat(first.sourceModelVersionId()).isEqualTo(sourceId);
        assertThat(first.outputModelVersionId()).isNotNull().isNotEqualTo(sourceId);
        ArgumentCaptor<DesignModelVersion> modelCaptor = ArgumentCaptor.forClass(DesignModelVersion.class);
        verify(models).save(modelCaptor.capture());
        DesignModelVersion child = modelCaptor.getValue();
        assertThat(child.getSupersedesModelVersionId()).isEqualTo(sourceId);
        assertThat(child.getOperationType()).isEqualTo("RETEXTURE");
        assertThat(child.getStatus()).isEqualTo(DesignVersionStatus.GENERATING);
        ArgumentCaptor<DesignPipelineJob> jobCaptor = ArgumentCaptor.forClass(DesignPipelineJob.class);
        verify(jobs).save(jobCaptor.capture());
        assertThat(jobCaptor.getValue().getProviderCreditCost()).isEqualTo(10L);
        assertThat(jobCaptor.getValue().getConversationRevisionId()).isEqualTo(revision.getId());
        verify(usage, times(1)).reserve(first.operationId(), owner, 10L);
        verifyNoMoreInteractions(usage);
    }

    @Test void rejectsSourceOwnedByDifferentUserBeforeCreatingJobOrReservation() {
        int owner = 21; UUID projectId = UUID.randomUUID(); UUID sourceId = UUID.randomUUID();
        when(projects.findLockedByIdAndOwner(projectId, owner)).thenReturn(Optional.of(project(projectId, owner)));
        when(models.findByIdAndOwnerUserId(sourceId, owner)).thenReturn(Optional.empty());
        var command = new DesignModelOperationService.OperationCommand("RETEXTURE", "ret-owner", "blue", Map.of(), true);

        assertEquals("DESIGN_MODEL_VERSION_NOT_FOUND", assertThrows(DesignProjectException.class,
                () -> service.enqueue(owner, projectId, sourceId, command)).getMessage());
        verify(jobs, never()).save(any());
        verify(usage, never()).reserve(any(), anyInt(), anyLong());
    }

    @Test void rejectsSourceFromAnotherProjectEvenWhenOwnerMatches() {
        int owner = 21; UUID projectId = UUID.randomUUID(); UUID sourceId = UUID.randomUUID();
        when(projects.findLockedByIdAndOwner(projectId, owner)).thenReturn(Optional.of(project(projectId, owner)));
        when(models.findByIdAndOwnerUserId(sourceId, owner)).thenReturn(Optional.of(model(sourceId, UUID.randomUUID(), owner, "MODEL_MESH")));
        var command = new DesignModelOperationService.OperationCommand("RETEXTURE", "ret-project", "blue", Map.of(), true);

        assertEquals("DESIGN_MODEL_VERSION_NOT_FOUND", assertThrows(DesignProjectException.class,
                () -> service.enqueue(owner, projectId, sourceId, command)).getMessage());
        verify(jobs, never()).save(any());
        verify(usage, never()).reserve(any(), anyInt(), anyLong());
    }

    @Test void finalizationRequiresTerminalPrintabilityAndMatchingArtifactHashThenReplaysIdempotently() {
        int owner = 21; UUID projectId = UUID.randomUUID(); UUID modelId = UUID.randomUUID();
        String hash = "a".repeat(64);
        var project = project(projectId, owner);
        var model = model(modelId, projectId, owner, "MODEL_MESH");
        model.setStatus(DesignVersionStatus.APPROVED); model.setSha256(hash);
        model.setPrintabilityState("UNAVAILABLE"); model.setPrintabilityArtifactSha256(hash);
        when(projects.findLockedByIdAndOwner(projectId, owner)).thenReturn(Optional.of(project));
        when(models.findByIdAndOwnerUserId(modelId, owner)).thenReturn(Optional.of(model));
        when(projects.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        var first = service.finalizeDesign(owner, projectId, modelId, "final-1");
        var replay = service.finalizeDesign(owner, projectId, modelId, "final-1");

        assertThat(first).isEqualTo(replay);
        assertThat(first.modelVersionId()).isEqualTo(modelId);
        assertThat(first.printabilityState()).isEqualTo("UNAVAILABLE");
        assertThat(first.artifactSha256()).isEqualTo(hash);
        assertThat(project.getFinalModelVersionId()).isEqualTo(modelId);
        verify(projects, times(1)).save(project);
        assertEquals("DESIGN_FINALIZATION_CONFLICT", assertThrows(DesignProjectException.class,
                () -> service.finalizeDesign(owner, projectId, modelId, "different-key")).getMessage());
    }

    @Test void finalizationRejectsCheckingOrStalePrintabilityEvidence() {
        int owner = 21; UUID projectId = UUID.randomUUID(); UUID modelId = UUID.randomUUID();
        var project = project(projectId, owner);
        var model = model(modelId, projectId, owner, "MODEL_MESH");
        model.setStatus(DesignVersionStatus.APPROVED); model.setPrintabilityArtifactSha256(model.getSha256());
        when(projects.findLockedByIdAndOwner(projectId, owner)).thenReturn(Optional.of(project));
        when(models.findByIdAndOwnerUserId(modelId, owner)).thenReturn(Optional.of(model));
        model.setPrintabilityState("CHECKING");
        assertEquals("DESIGN_FINAL_MODEL_NOT_READY", assertThrows(DesignProjectException.class,
                () -> service.finalizeDesign(owner, projectId, modelId, "final-checking")).getMessage());
        model.setPrintabilityState("PASS"); model.setPrintabilityArtifactSha256("b".repeat(64));
        assertEquals("DESIGN_PRINTABILITY_RESULT_STALE", assertThrows(DesignProjectException.class,
                () -> service.finalizeDesign(owner, projectId, modelId, "final-stale")).getMessage());
        verify(projects, never()).save(any());
    }

    @Test void analysisDeduplicatesByModelArtifactEvenWhenClientKeysDiffer() {
        int owner = 21; UUID projectId = UUID.randomUUID(); UUID sourceId = UUID.randomUUID();
        var project = project(projectId, owner);
        var source = model(sourceId, projectId, owner, "MODEL_MESH");
        var revision = new DesignConversationRevision(); revision.setId(UUID.randomUUID());
        var savedJob = new AtomicReference<DesignPipelineJob>();
        when(projects.findLockedByIdAndOwner(projectId, owner)).thenReturn(Optional.of(project));
        when(models.findByIdAndOwnerUserId(sourceId, owner)).thenReturn(Optional.of(source));
        when(references.findSourceRevision(source.getReferenceVersionId(), projectId, owner)).thenReturn(Optional.of(revision));
        when(jobs.findByOwnerUserIdAndStageAndIdempotencyKey(eq(owner), eq(DesignStage.ANALYZE_PRINTABILITY), anyString()))
                .thenAnswer(ignored -> Optional.ofNullable(savedJob.get()));
        when(models.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(jobs.save(any())).thenAnswer(invocation -> { DesignPipelineJob job = invocation.getArgument(0); savedJob.set(job); return job; });
        var first = service.enqueue(owner, projectId, sourceId,
                new DesignModelOperationService.OperationCommand("ANALYZE_PRINTABILITY", "client-key-a", null, Map.of(), false));
        var replay = service.enqueue(owner, projectId, sourceId,
                new DesignModelOperationService.OperationCommand("ANALYZE_PRINTABILITY", "client-key-b", null, Map.of(), false));
        assertThat(replay).isEqualTo(first);
        verify(jobs, times(1)).save(any());
        verify(usage, never()).reserve(any(), anyInt(), anyLong());
    }

    @Test void ensuresAnalysisForExistingV28ArtifactOnlyOnceWithoutGeneratingModel() {
        int owner = 21; UUID projectId = UUID.randomUUID(); UUID sourceId = UUID.randomUUID();
        var source = model(sourceId, projectId, owner, "MODEL_MESH");
        source.setPrintabilityState(null); source.setPrintabilityArtifactSha256(null);
        var revision = new DesignConversationRevision(); revision.setId(UUID.randomUUID());
        var savedJob = new AtomicReference<DesignPipelineJob>();
        when(models.findByIdAndOwnerUserId(sourceId, owner)).thenReturn(Optional.of(source));
        when(projects.findLockedByIdAndOwner(projectId, owner)).thenReturn(Optional.of(project(projectId, owner)));
        when(references.findSourceRevision(source.getReferenceVersionId(), projectId, owner)).thenReturn(Optional.of(revision));
        when(jobs.findByOwnerUserIdAndStageAndIdempotencyKey(owner, DesignStage.ANALYZE_PRINTABILITY,
                DesignModelOperationService.analysisKey(sourceId, source.getSha256())))
                .thenAnswer(ignored -> Optional.ofNullable(savedJob.get()));
        when(jobs.findBySourceModelVersionIdAndStage(sourceId, DesignStage.ANALYZE_PRINTABILITY)).thenAnswer(ignored ->
                savedJob.get() == null ? java.util.List.of() : java.util.List.of(savedJob.get()));
        when(models.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(jobs.save(any())).thenAnswer(invocation -> { DesignPipelineJob job = invocation.getArgument(0); savedJob.set(job); return job; });

        service.ensurePrintabilityAnalysis(owner, projectId, sourceId);
        service.ensurePrintabilityAnalysis(owner, projectId, sourceId);

        assertThat(savedJob.get().getStage()).isEqualTo(DesignStage.ANALYZE_PRINTABILITY);
        assertThat(savedJob.get().getSourceArtifactSha256()).isEqualTo(source.getSha256());
        assertThat(savedJob.get().getStatus()).isEqualTo(DesignPipelineJobStatus.PENDING);
        verify(jobs, times(1)).save(any());
        verify(usage, never()).reserve(any(), anyInt(), anyLong());
        ArgumentCaptor<DesignModelVersion> modelCaptor = ArgumentCaptor.forClass(DesignModelVersion.class);
        verify(models, times(1)).save(modelCaptor.capture());
        assertThat(modelCaptor.getValue().getId()).isEqualTo(sourceId);
    }

    @Test void repairRequiresCurrentNeedsFixEvidenceBeforeCreatingOrReserving() {
        int owner = 21; UUID projectId = UUID.randomUUID(); UUID sourceId = UUID.randomUUID();
        var source = model(sourceId, projectId, owner, "MODEL_MESH");
        source.setPrintabilityState("FAIL");
        source.setPrintabilityArtifactSha256(source.getSha256());
        when(projects.findLockedByIdAndOwner(projectId, owner)).thenReturn(Optional.of(project(projectId, owner)));
        when(models.findByIdAndOwnerUserId(sourceId, owner)).thenReturn(Optional.of(source));
        var command = new DesignModelOperationService.OperationCommand("REPAIR", "repair-1", "", Map.of(), true);
        assertEquals("DESIGN_REPAIR_SOURCE_NOT_ELIGIBLE", assertThrows(DesignProjectException.class,
                () -> service.enqueue(owner, projectId, sourceId, command)).getMessage());
        verify(jobs, never()).save(any());
        verify(usage, never()).reserve(any(), anyInt(), anyLong());
    }

    @Test void retexturePaletteUsesServerCatalogAndRejectsClientSuppliedPaletteText() {
        int owner = 21; UUID projectId = UUID.randomUUID(); UUID sourceId = UUID.randomUUID();
        var project = project(projectId, owner);
        var source = model(sourceId, projectId, owner, "MODEL_MESH");
        var revision = new DesignConversationRevision(); revision.setId(UUID.randomUUID());
        var savedJob = new AtomicReference<DesignPipelineJob>();
        var catalogColor = new Color(); catalogColor.setId(7); catalogColor.setName("Coral"); catalogColor.setHexCode("#FF7F50");
        when(projects.findLockedByIdAndOwner(projectId, owner)).thenReturn(Optional.of(project));
        when(models.findByIdAndOwnerUserId(sourceId, owner)).thenReturn(Optional.of(source));
        when(models.findTopByProjectIdOrderByVersionNumberDesc(projectId)).thenReturn(Optional.of(source));
        when(references.findSourceRevision(source.getReferenceVersionId(), projectId, owner)).thenReturn(Optional.of(revision));
        when(colors.findById(7)).thenReturn(Optional.of(catalogColor));
        when(jobs.findByOwnerUserIdAndStageAndIdempotencyKey(owner, DesignStage.RETEXTURE, "palette-1"))
                .thenAnswer(ignored -> Optional.ofNullable(savedJob.get()));
        when(models.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(jobs.save(any())).thenAnswer(invocation -> { DesignPipelineJob job = invocation.getArgument(0); savedJob.set(job); return job; });
        service.enqueue(owner, projectId, sourceId, new DesignModelOperationService.OperationCommand(
                "RETEXTURE", "palette-1", "", Map.of("paletteColorId", 7), true));
        assertThat(savedJob.get().getOperationInstructions()).contains("Coral", "#FF7F50");

        var forged = new DesignModelOperationService.OperationCommand("RETEXTURE", "palette-2", "",
                Map.of("palette", "unverified color name"), true);
        assertEquals("DESIGN_OPERATION_OPTIONS_INVALID", assertThrows(DesignProjectException.class,
                () -> service.enqueue(owner, projectId, sourceId, forged)).getMessage());
    }

    private static DesignProject project(UUID projectId, int owner) {
        var project = new DesignProject(); project.setId(projectId); project.setOwnerUserId(owner); project.setInputMode("TEXT");
        return project;
    }

    private static DesignModelVersion model(UUID id, UUID projectId, int owner, String operationType) {
        var model = new DesignModelVersion(); model.setId(id); model.setProjectId(projectId); model.setOwnerUserId(owner);
        model.setReferenceVersionId(UUID.randomUUID()); model.setOperationType(operationType);
        model.setVersionNumber(1);
        model.setArtifactKey("models/" + id + ".glb"); model.setSha256("a".repeat(64));
        model.setByteSize(100L); model.setStatus(DesignVersionStatus.APPROVED);
        return model;
    }
}
