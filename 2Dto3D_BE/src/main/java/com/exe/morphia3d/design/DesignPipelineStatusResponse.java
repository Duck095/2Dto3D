package com.exe.morphia3d.design;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record DesignPipelineStatusResponse(UUID projectId, String projectStatus,
        List<ReferenceVersion> referenceVersions, List<ModelVersion> modelVersions, List<PipelineJob> jobs,
        boolean referenceProviderAvailable, boolean modelProviderAvailable, String inputMode,
        List<Operation> operations, FinalDesign finalDesign) {
    public record ReferenceVersion(UUID versionId, int versionNumber, String status, List<String> availableViews,
                                   UUID parentVersionId, Instant createdAt, UUID conversationRevisionId) { }
    public record ModelVersion(UUID modelVersionId, int versionNumber, UUID referenceVersionId, String status,
                               UUID supersedesModelVersionId, boolean artifactAvailable, Instant createdAt,
                               Printability printability, boolean splitEligible, String splitIneligibleReason,
                               String operationType, Integer splitPartCount) { }
    public record Printability(String state, Map<String, Object> report, String artifactSha256,
                               String providerTaskReference, String safeErrorCode) { }
    public record Operation(UUID operationId, String operationType, UUID sourceModelVersionId,
                            UUID outputModelVersionId, String status, String providerTaskReference,
                            String safeErrorCode, Long creditsReserved, Long creditsConsumed,
                            String reservationStatus, Instant createdAt, Instant updatedAt) { }
    public record FinalDesign(UUID modelVersionId, String printabilityState, String artifactSha256, Instant finalizedAt,
                              boolean productionEligible, String productionReadiness) { }
    public record PipelineJob(UUID jobId, String stage, String status, String safeErrorCode,
                              int attemptCount, Instant createdAt, Instant updatedAt, UUID conversationRevisionId) { }
}
