package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.DesignModelVersion;
import com.exe.morphia3d.entity.DesignProject;
import com.exe.morphia3d.entity.DesignReferenceSet;
import com.exe.morphia3d.repository.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DesignPipelineStatusServiceTest {
    @Test
    void analyzeSchedulingFailureDoesNotBreakPipelineReadOrHideExistingModel() {
        int ownerId = 1;
        UUID projectId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        UUID refSetId = UUID.randomUUID();
        var project = new DesignProject();
        project.setId(projectId);
        project.setOwnerUserId(ownerId);
        project.setStatus(DesignProjectStatus.COMPLETED);
        project.setInputMode("image");
        var refSet = new DesignReferenceSet();
        refSet.setId(refSetId);
        var model = new DesignModelVersion();
        model.setId(modelId);
        model.setProjectId(projectId);
        model.setOwnerUserId(ownerId);
        model.setVersionNumber(1);
        model.setStatus(DesignVersionStatus.APPROVED);
        model.setArtifactKey("existing/model.glb");
        model.setSha256("a".repeat(64));

        var projects = mock(DesignProjectRepository.class);
        var sets = mock(DesignReferenceSetRepository.class);
        var refs = mock(DesignReferenceSetVersionRepository.class);
        var views = mock(DesignReferenceSetViewRepository.class);
        var models = mock(DesignModelVersionRepository.class);
        var jobs = mock(DesignPipelineJobRepository.class);
        var reservations = mock(DesignUsageReservationRepository.class);
        var dispatch = mock(ProviderDispatchGate.class);
        var operations = mock(DesignModelOperationService.class);
        var providerProperties = new DesignProviderProperties();

        when(projects.findByIdAndOwnerUserId(projectId, ownerId)).thenReturn(Optional.of(project));
        when(sets.findByProjectIdAndOwnerUserId(projectId, ownerId)).thenReturn(Optional.of(refSet));
        when(refs.findByReferenceSetIdAndOwnerUserIdOrderByVersionNumberAsc(refSetId, ownerId)).thenReturn(List.of());
        when(models.findByProjectIdAndOwnerUserIdOrderByVersionNumberAsc(projectId, ownerId)).thenReturn(List.of(model));
        when(jobs.findByProjectIdAndOwnerUserIdOrderByCreatedAtAsc(projectId, ownerId)).thenReturn(List.of());
        when(dispatch.isEnabled(any(), anyBoolean())).thenReturn(false);
        doThrow(new RuntimeException("simulated PostgreSQL column privilege denial"))
                .when(operations).ensurePrintabilityAnalysis(ownerId, projectId, modelId);

        var service = new DesignPipelineStatusService(projects, sets, refs, views, models, jobs,
                reservations, dispatch, providerProperties, operations);

        var response = service.getForOwner(projectId, ownerId);

        assertThat(response.projectId()).isEqualTo(projectId);
        assertThat(response.modelVersions()).hasSize(1);
        assertThat(response.modelVersions().get(0).modelVersionId()).isEqualTo(modelId);
        assertThat(response.modelVersions().get(0).artifactAvailable()).isTrue();
        assertThat(response.modelVersions().get(0).printability().state()).isEqualTo("UNAVAILABLE");
        verify(operations).ensurePrintabilityAnalysis(ownerId, projectId, modelId);
    }
}
