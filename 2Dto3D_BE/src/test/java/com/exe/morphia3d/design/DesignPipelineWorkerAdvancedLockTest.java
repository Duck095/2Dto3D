package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.DesignPipelineJob;
import com.exe.morphia3d.repository.*;
import com.exe.morphia3d.service.MediaValidationService;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DesignPipelineWorkerAdvancedLockTest {
    @Test void pendingAdvancedJobIsFailedAndReservationReleasedWithoutTransportCall() {
        DesignPipelineJobRepository jobs = mock(DesignPipelineJobRepository.class);
        DesignProjectRepository projects = mock(DesignProjectRepository.class);
        DesignConversationInputRepository inputs = mock(DesignConversationInputRepository.class);
        DesignReferenceSetVersionRepository references = mock(DesignReferenceSetVersionRepository.class);
        DesignReferenceImageVersionRepository imageVersions = mock(DesignReferenceImageVersionRepository.class);
        DesignReferenceSetViewRepository views = mock(DesignReferenceSetViewRepository.class);
        DesignModelVersionRepository models = mock(DesignModelVersionRepository.class);
        DesignReferenceApprovalRepository approvals = mock(DesignReferenceApprovalRepository.class);
        DesignArtifactStore artifacts = mock(DesignArtifactStore.class);
        ReferenceImageProvider imageProvider = mock(ReferenceImageProvider.class);
        MeshyModelProvider modelProvider = mock(MeshyModelProvider.class);
        DesignImageValidator imageValidator = mock(DesignImageValidator.class);
        MediaValidationService mediaValidation = mock(MediaValidationService.class);
        DesignUsageReservationService usage = mock(DesignUsageReservationService.class);
        MeshyPostProcessingTransport transport = mock(MeshyPostProcessingTransport.class);

        UUID jobId = UUID.randomUUID();
        DesignPipelineJob job = new DesignPipelineJob();
        job.setId(jobId); job.setOwnerUserId(1); job.setProjectId(UUID.randomUUID());
        job.setModelVersionId(UUID.randomUUID()); job.setSourceModelVersionId(UUID.randomUUID());
        job.setStage(DesignStage.RETEXTURE); job.setStatus(DesignPipelineJobStatus.PENDING); job.setAttemptCount(0);
        when(jobs.lockClaimableForStage(any(), any(), any(), any())).thenAnswer(invocation ->
                invocation.getArgument(0) == DesignStage.RETEXTURE
                        && invocation.getArgument(1) == DesignPipelineJobStatus.PENDING ? List.of(job) : List.of());
        when(jobs.findById(jobId)).thenReturn(Optional.of(job));
        when(jobs.lockByIdForUpdate(jobId)).thenReturn(Optional.of(job));
        when(jobs.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(models.findByIdAndOwnerUserId(any(), anyInt())).thenReturn(Optional.empty());

        DesignPipelineWorker worker = new DesignPipelineWorker(jobs, projects, inputs, references, imageVersions,
                views, models, approvals, artifacts, imageProvider, modelProvider, imageValidator,
                mediaValidation, usage, transactionManager());
        worker.setProviderDispatchGate((provider, capability) -> true);
        worker.setPostProcessingTransport(transport);

        assertTrue(worker.processOne());
        assertEquals(DesignPipelineJobStatus.FAILED, job.getStatus());
        assertEquals("DESIGN_ADVANCED_OPERATION_DISABLED", job.getSafeErrorCode());
        verify(usage).releaseUnsubmitted(jobId);
        verifyNoInteractions(transport);
    }

    private static PlatformTransactionManager transactionManager() {
        return new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }
            @Override public void commit(TransactionStatus status) { }
            @Override public void rollback(TransactionStatus status) { }
        };
    }
}
