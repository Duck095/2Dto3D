package com.exe.morphia3d.design;

import com.exe.morphia3d.repository.*;
import com.exe.morphia3d.entity.DesignUsageReservation;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class DesignPipelineStatusService {
    private static final com.fasterxml.jackson.databind.ObjectMapper PRINTABILITY_JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    private static final com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>> PRINTABILITY_REPORT_TYPE =
            new com.fasterxml.jackson.core.type.TypeReference<>() { };
    private static final Logger log = LoggerFactory.getLogger(DesignPipelineStatusService.class);
    private final DesignProjectRepository projects;
    private final DesignReferenceSetRepository sets;
    private final DesignReferenceSetVersionRepository referenceVersions;
    private final DesignReferenceSetViewRepository views;
    private final DesignModelVersionRepository modelVersions;
    private final DesignPipelineJobRepository jobs;
    private final DesignUsageReservationRepository reservations;
    private final ProviderDispatchGate providerDispatchGate;
    private final DesignProviderProperties providerProperties;
    private final DesignModelOperationService operationService;
    @Autowired
    public DesignPipelineStatusService(DesignProjectRepository projects, DesignReferenceSetRepository sets,
            DesignReferenceSetVersionRepository referenceVersions, DesignReferenceSetViewRepository views,
            DesignModelVersionRepository modelVersions, DesignPipelineJobRepository jobs,
            DesignUsageReservationRepository reservations, ProviderDispatchGate providerDispatchGate,
            DesignProviderProperties providerProperties, DesignModelOperationService operationService) {
        this.projects=projects; this.sets=sets; this.referenceVersions=referenceVersions; this.views=views;
        this.modelVersions=modelVersions; this.jobs=jobs; this.reservations=reservations; this.providerDispatchGate=providerDispatchGate;
        this.providerProperties=providerProperties; this.operationService=operationService;
    }

    public DesignPipelineStatusService(DesignProjectRepository projects, DesignReferenceSetRepository sets,
            DesignReferenceSetVersionRepository referenceVersions, DesignReferenceSetViewRepository views,
            DesignModelVersionRepository modelVersions, DesignPipelineJobRepository jobs,
            DesignUsageReservationRepository reservations, ProviderDispatchGate providerDispatchGate,
            DesignProviderProperties providerProperties) {
        this(projects, sets, referenceVersions, views, modelVersions, jobs, reservations, providerDispatchGate,
                providerProperties, null);
    }

    public DesignPipelineStatusService(DesignProjectRepository projects, DesignReferenceSetRepository sets,
            DesignReferenceSetVersionRepository referenceVersions, DesignReferenceSetViewRepository views,
            DesignModelVersionRepository modelVersions, DesignPipelineJobRepository jobs,
            ProviderDispatchGate providerDispatchGate, DesignProviderProperties providerProperties) {
        this(projects, sets, referenceVersions, views, modelVersions, jobs, null,
                providerDispatchGate, providerProperties);
    }

    @Transactional
    public DesignPipelineStatusResponse getForOwner(UUID projectId, Integer ownerId) {
        var project = projects.findByIdAndOwnerUserId(projectId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_PROJECT_NOT_FOUND"));
        var set = sets.findByProjectIdAndOwnerUserId(projectId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_SET_NOT_FOUND"));
        List<DesignPipelineStatusResponse.ReferenceVersion> refs = referenceVersions
                .findByReferenceSetIdAndOwnerUserIdOrderByVersionNumberAsc(set.getId(), ownerId).stream().map(version ->
                        new DesignPipelineStatusResponse.ReferenceVersion(version.getId(), version.getVersionNumber(),
                                version.getStatus().name(), views.findByReferenceVersionIdAndOwnerUserId(version.getId(), ownerId)
                                .stream().map(view -> view.getViewSlot()).sorted(java.util.Comparator.comparingInt(value ->
                                        ReferenceViewSlot.canonicalOrder().stream().map(ReferenceViewSlot::apiValue).toList().indexOf(value))).toList(),
                                version.getParentVersionId(), version.getCreatedAt(), version.getConversationRevisionId())).toList();
        var storedModels = modelVersions.findByProjectIdAndOwnerUserIdOrderByVersionNumberAsc(projectId, ownerId);
        if (operationService != null) storedModels.stream()
                .filter(model -> model.getPrintabilityState() == null
                        || !java.util.Objects.equals(model.getSha256(), model.getPrintabilityArtifactSha256()))
                .forEach(model -> {
                    try {
                        operationService.ensurePrintabilityAnalysis(ownerId, projectId, model.getId());
                    } catch (RuntimeException unavailable) {
                        log.warn("Automatic printability analysis could not be scheduled for project {} model {}; keeping Pipeline read available ({})",
                                projectId, model.getId(), unavailable.getClass().getSimpleName());
                    }
                });
        List<DesignPipelineStatusResponse.ModelVersion> modelList = modelVersions
                .findByProjectIdAndOwnerUserIdOrderByVersionNumberAsc(projectId, ownerId).stream().map(model ->
                        new DesignPipelineStatusResponse.ModelVersion(model.getId(), model.getVersionNumber(),
                                model.getReferenceVersionId(), model.getStatus().name(), model.getSupersedesModelVersionId(),
                                model.getArtifactKey() != null, model.getCreatedAt(), printability(model),
                                DesignOperationPolicy.splitIneligibility(model, java.time.Instant.now()) == null,
                                DesignOperationPolicy.splitIneligibility(model, java.time.Instant.now()),
                                model.getOperationType(), model.getSplitPartCount())).toList();
        List<DesignPipelineStatusResponse.PipelineJob> jobList = jobs
                .findByProjectIdAndOwnerUserIdOrderByCreatedAtAsc(projectId, ownerId).stream().map(job ->
                        new DesignPipelineStatusResponse.PipelineJob(job.getId(), job.getStage().name(), job.getStatus().name(),
                                job.getSafeErrorCode(), job.getAttemptCount(), job.getCreatedAt(), job.getUpdatedAt(), job.getConversationRevisionId())).toList();
        List<DesignPipelineStatusResponse.Operation> operationList = jobs
                .findByProjectIdAndOwnerUserIdOrderByCreatedAtAsc(projectId, ownerId).stream()
                .filter(job -> job.getStage() != DesignStage.REFERENCE_IMAGE)
                .map(job -> {
                    DesignUsageReservation reservation = reservations == null ? null : reservations.findByJobId(job.getId()).orElse(null);
                    Long reserved = reservation != null && reservation.getStatus() == DesignUsageReservationStatus.RESERVED
                            ? reservation.getReservedUnits() : 0L;
                    UUID outputId = job.getSourceModelVersionId() != null
                            && job.getSourceModelVersionId().equals(job.getModelVersionId()) ? null : job.getModelVersionId();
                    return new DesignPipelineStatusResponse.Operation(job.getId(), job.getStage().name(),
                            job.getSourceModelVersionId(), outputId, job.getStatus().name(), job.getProviderTaskRef(),
                            job.getSafeErrorCode(), reserved, job.getProviderCreditsConsumed(),
                            reservation == null ? null : reservation.getStatus().name(), job.getCreatedAt(), job.getUpdatedAt());
                }).toList();
        var finalDesign = project.getFinalModelVersionId() == null ? null : modelVersions
                .findByIdAndOwnerUserId(project.getFinalModelVersionId(), ownerId)
                .map(model -> new DesignPipelineStatusResponse.FinalDesign(model.getId(), model.getPrintabilityState(),
                        model.getSha256(), project.getFinalDesignFinalizedAt(), false,
                        "NOT_A_MANUFACTURING_CLEARANCE")).orElse(null);
        return new DesignPipelineStatusResponse(projectId, project.getStatus().name(), refs, modelList, jobList,
                providerAvailable(AiProviderKey.GPT_IMAGE, providerProperties.getGptImage().isEnabled()),
                providerAvailable(AiProviderKey.MESHY, providerProperties.getMeshy().isEnabled()), project.getInputMode(),
                operationList, finalDesign);
    }

    private DesignPipelineStatusResponse.Printability printability(com.exe.morphia3d.entity.DesignModelVersion model) {
        String state = model.getPrintabilityState();
        if (state == null || (model.getSha256() != null && !model.getSha256().equals(model.getPrintabilityArtifactSha256()))) state = "UNAVAILABLE";
        return new DesignPipelineStatusResponse.Printability(state,
                printabilityReportMap(model.getPrintabilityResult()), model.getPrintabilityArtifactSha256(),
                model.getPrintabilityTaskRef(), model.getPrintabilityErrorCode());
    }

    static Map<String, Object> printabilityReportMap(com.fasterxml.jackson.databind.JsonNode report) {
        if (report == null || !report.isObject()) return null;
        return PRINTABILITY_JSON.convertValue(report, PRINTABILITY_REPORT_TYPE);
    }

    private boolean providerAvailable(AiProviderKey provider, boolean deploymentCapabilityEnabled) {
        try {
            return providerDispatchGate.isEnabled(provider, deploymentCapabilityEnabled);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
