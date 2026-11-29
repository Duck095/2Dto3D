package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.*;
import com.exe.morphia3d.repository.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class DesignModelOperationService {
    public record OperationCommand(String operationType, String idempotencyKey, String instructions,
                                   Map<String, Object> options, Boolean confirmedPaidOperation) { }
    public record OperationAccepted(UUID operationId, String operationType, String status,
                                    UUID sourceModelVersionId, UUID outputModelVersionId) { }
    public record FinalDesignResponse(UUID modelVersionId, String printabilityState,
                                      String artifactSha256, Instant finalizedAt,
                                      boolean productionEligible, String productionReadiness) { }

    private static final long STYLE_IMAGE_LIMIT = 20L * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DesignProjectRepository projects;
    private final DesignModelVersionRepository models;
    private final DesignModelApprovalRepository approvals;
    private final DesignReferenceSetVersionRepository referenceVersions;
    private final DesignPipelineJobRepository jobs;
    private final DesignUsageReservationService usage;
    private final DesignArtifactStore artifacts;
    private final ColorRepository colors;
    private final DesignAdvancedOperationProperties advancedOperations;

    @Autowired
    public DesignModelOperationService(DesignProjectRepository projects, DesignModelVersionRepository models,
            DesignModelApprovalRepository approvals, DesignReferenceSetVersionRepository referenceVersions,
            DesignPipelineJobRepository jobs,
            DesignUsageReservationService usage, DesignArtifactStore artifacts, ColorRepository colors,
            DesignAdvancedOperationProperties advancedOperations) {
        this.projects = projects; this.models = models; this.approvals = approvals; this.referenceVersions = referenceVersions; this.jobs = jobs;
        this.usage = usage; this.artifacts = artifacts; this.colors = colors;
        this.advancedOperations = advancedOperations == null ? new DesignAdvancedOperationProperties() : advancedOperations;
    }

    public DesignModelOperationService(DesignProjectRepository projects, DesignModelVersionRepository models,
            DesignModelApprovalRepository approvals, DesignReferenceSetVersionRepository referenceVersions,
            DesignPipelineJobRepository jobs, DesignUsageReservationService usage,
            DesignArtifactStore artifacts, ColorRepository colors) {
        this(projects, models, approvals, referenceVersions, jobs, usage, artifacts, colors,
                new DesignAdvancedOperationProperties());
    }

    public DesignModelOperationService(DesignProjectRepository projects, DesignModelVersionRepository models,
            DesignModelApprovalRepository approvals, DesignReferenceSetVersionRepository referenceVersions,
            DesignPipelineJobRepository jobs, DesignUsageReservationService usage,
            DesignArtifactStore artifacts, ObjectMapper ignored, ColorRepository colors) {
        this(projects, models, approvals, referenceVersions, jobs, usage, artifacts, colors);
    }

    public DesignModelOperationService(DesignProjectRepository projects, DesignModelVersionRepository models,
            DesignModelApprovalRepository approvals, DesignReferenceSetVersionRepository referenceVersions,
            DesignPipelineJobRepository jobs, DesignUsageReservationService usage,
            DesignArtifactStore artifacts, ObjectMapper ignored, ColorRepository colors,
            DesignAdvancedOperationProperties advancedOperations) {
        this(projects, models, approvals, referenceVersions, jobs, usage, artifacts, colors, advancedOperations);
    }

    public DesignModelOperationService(DesignProjectRepository projects, DesignModelVersionRepository models,
            DesignModelApprovalRepository approvals, DesignReferenceSetVersionRepository referenceVersions,
            DesignPipelineJobRepository jobs, DesignUsageReservationService usage,
            DesignArtifactStore artifacts, ObjectMapper json) {
        this(projects, models, approvals, referenceVersions, jobs, usage, artifacts, json, null);
    }

    @Transactional
    public OperationAccepted enqueue(Integer ownerId, UUID projectId, UUID sourceModelVersionId, OperationCommand command) {
        if (command == null || command.operationType() == null) throw new DesignProjectException("DESIGN_OPERATION_INVALID");
        DesignOperationType type;
        try { type = DesignOperationType.valueOf(command.operationType()); }
        catch (IllegalArgumentException invalid) { throw new DesignProjectException("DESIGN_OPERATION_UNSUPPORTED"); }
        if (DesignOperationPolicy.isAdvancedOperation(type) && !advancedOperations.isEnabled()) {
            throw new DesignProjectException("DESIGN_ADVANCED_OPERATION_DISABLED");
        }
        DesignOperationPolicy.requirePaidConfirmation(type, Boolean.TRUE.equals(command.confirmedPaidOperation()));
        requireKey(command.idempotencyKey());
        DesignProject project = projects.findLockedByIdAndOwner(projectId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_PROJECT_NOT_FOUND"));
        DesignModelVersion source = models.findByIdAndOwnerUserId(sourceModelVersionId, ownerId)
                .filter(value -> projectId.equals(value.getProjectId()))
                .orElseThrow(() -> new DesignProjectException("DESIGN_MODEL_VERSION_NOT_FOUND"));
        if (source.getArtifactKey() == null || source.getSha256() == null
                || !(source.getStatus() == DesignVersionStatus.APPROVED || source.getStatus() == DesignVersionStatus.READY_FOR_REVIEW)) {
            throw new DesignProjectException("DESIGN_MODEL_OPERATION_SOURCE_NOT_ELIGIBLE");
        }
        if (type == DesignOperationType.REPAIR && (!"NEEDS_FIX".equals(source.getPrintabilityState())
                || source.getPrintabilityArtifactSha256() == null
                || !source.getSha256().equals(source.getPrintabilityArtifactSha256()))) {
            throw new DesignProjectException("DESIGN_REPAIR_SOURCE_NOT_ELIGIBLE");
        }
        if (type == DesignOperationType.SPLIT) {
            String reason = DesignOperationPolicy.splitIneligibility(source, Instant.now());
            if (reason != null) throw new DesignProjectException("DESIGN_SPLIT_" + reason);
            DesignOperationPolicy.requireByColorInput(option(command.options(), "mode", "auto"), project.getInputMode());
            String splitMode = option(command.options(), "mode", "auto");
            if (!"auto".equalsIgnoreCase(splitMode) && (command.instructions() == null || command.instructions().isBlank())) {
                throw new DesignProjectException("DESIGN_SPLIT_PROMPT_REQUIRED");
            }
        }
        validateOptions(type, command.options());
        String styleFingerprint = type == DesignOperationType.RETEXTURE
                ? sha256(option(command.options(), "imageStyleDataUri", "").getBytes(StandardCharsets.UTF_8)) : "";
        String optionsJson = safeOptionsJson(type, command.options());
        String effectiveKey = type == DesignOperationType.ANALYZE_PRINTABILITY
                ? analysisKey(source.getId(), source.getSha256()) : command.idempotencyKey();
        String fingerprint = type == DesignOperationType.ANALYZE_PRINTABILITY
                ? analysisFingerprint(projectId, source.getId(), source.getSha256())
                : fingerprint(projectId.toString(), sourceModelVersionId.toString(), type.name(),
                    command.instructions(), optionsJson, styleFingerprint, Boolean.toString(Boolean.TRUE.equals(command.confirmedPaidOperation())));
        var prior = jobs.findByOwnerUserIdAndStageAndIdempotencyKey(ownerId, stage(type), effectiveKey);
        if (prior.isPresent()) {
            DesignPipelineJob job = prior.get();
            if (!projectId.equals(job.getProjectId()) || !sourceModelVersionId.equals(job.getSourceModelVersionId())
                    || !fingerprint.equals(job.getRequestFingerprint())) throw new DesignProjectException("DESIGN_IDEMPOTENCY_CONFLICT");
            return accepted(job, type);
        }

        long credits = DesignOperationPolicy.credits(type);
        DesignModelVersion output = null;
        if (type != DesignOperationType.ANALYZE_PRINTABILITY) {
            output = new DesignModelVersion();
            output.setId(UUID.randomUUID()); output.setProjectId(projectId); output.setOwnerUserId(ownerId);
            output.setReferenceVersionId(source.getReferenceVersionId());
            output.setVersionNumber(models.findTopByProjectIdOrderByVersionNumberDesc(projectId)
                    .map(value -> value.getVersionNumber() + 1).orElse(1));
            output.setSupersedesModelVersionId(source.getId()); output.setRevisionFeedback(command.instructions());
            output.setOperationType(type.name()); output.setStatus(DesignVersionStatus.GENERATING);
            models.save(output);
        } else {
            source.setPrintabilityState("CHECKING"); source.setPrintabilityResult(null);
            source.setPrintabilityArtifactSha256(source.getSha256()); source.setPrintabilityTaskRef(null);
            source.setPrintabilityErrorCode(null); models.save(source);
        }
        DesignPipelineJob job = new DesignPipelineJob();
        job.setId(UUID.randomUUID()); job.setProjectId(projectId); job.setOwnerUserId(ownerId);
        job.setStage(stage(type)); job.setStatus(DesignPipelineJobStatus.PENDING);
        job.setReferenceVersionId(source.getReferenceVersionId());
        job.setConversationRevisionId(nullSafeRevision(projectId, ownerId, source));
        job.setModelVersionId(output == null ? source.getId() : output.getId());
        job.setSourceModelVersionId(source.getId()); job.setIdempotencyKey(effectiveKey);
        job.setSourceArtifactSha256(source.getSha256());
        job.setRequestFingerprint(fingerprint); job.setAttemptCount(0); job.setNextAttemptAt(Instant.now());
        job.setOperationInstructions(limit(effectiveInstructions(type, command.instructions(), command.options()), type));
        job.setOperationOptionsJson(optionsJson); job.setProviderCreditCost(credits);
        if (type == DesignOperationType.RETEXTURE) {
            String style = option(command.options(), "imageStyleDataUri", null);
            if (style != null) {
                byte[] bytes = decodeStyle(style);
                try {
                    DesignArtifactDescriptor descriptor = artifacts.put(ownerId, projectId, style.substring(5, style.indexOf(';')), bytes);
                    job.setOperationStyleImageArtifactKey(descriptor.artifactKey());
                    job.setOperationStyleImageMimeType(style.substring(5, style.indexOf(';')));
                } catch (Exception failure) { throw new DesignProjectException("DESIGN_STYLE_IMAGE_STORAGE_FAILED"); }
            }
        }
        jobs.save(job);
        if (credits > 0) usage.reserve(job.getId(), ownerId, credits);
        return accepted(job, type);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void ensurePrintabilityAnalysis(Integer ownerId, UUID projectId, UUID modelVersionId) {
        DesignModelVersion model = models.findByIdAndOwnerUserId(modelVersionId, ownerId)
                .filter(value -> projectId.equals(value.getProjectId()))
                .orElseThrow(() -> new DesignProjectException("DESIGN_MODEL_VERSION_NOT_FOUND"));
        if (model.getArtifactKey() == null || model.getSha256() == null
                || !(model.getStatus() == DesignVersionStatus.APPROVED || model.getStatus() == DesignVersionStatus.READY_FOR_REVIEW)) return;
        boolean currentResult = Objects.equals(model.getSha256(), model.getPrintabilityArtifactSha256())
                && model.getPrintabilityState() != null;
        if (currentResult) return;
        String currentLegacyFingerprint = fingerprint(model.getId().toString() + ":" + model.getSha256());
        boolean existing = jobs.findBySourceModelVersionIdAndStage(model.getId(), DesignStage.ANALYZE_PRINTABILITY).stream()
                .anyMatch(job -> Objects.equals(job.getSourceArtifactSha256(), model.getSha256())
                        || Objects.equals(job.getRequestFingerprint(), currentLegacyFingerprint)
                        || Objects.equals(job.getIdempotencyKey(), "auto-printability-" + model.getId()));
        if (existing || model.getPrintabilityTaskRef() != null) return;
        enqueue(ownerId, projectId, modelVersionId, new OperationCommand("ANALYZE_PRINTABILITY",
                analysisKey(model.getId(), model.getSha256()), null, Map.of(), false));
    }

    @Transactional
    public FinalDesignResponse finalizeDesign(Integer ownerId, UUID projectId, UUID modelVersionId, String idempotencyKey) {
        if (!advancedOperations.isEnabled()) throw new DesignProjectException("DESIGN_ADVANCED_FINAL_DESIGN_DISABLED");
        requireKey(idempotencyKey);
        DesignProject project = projects.findLockedByIdAndOwner(projectId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_PROJECT_NOT_FOUND"));
        DesignModelVersion model = models.findByIdAndOwnerUserId(modelVersionId, ownerId)
                .filter(value -> projectId.equals(value.getProjectId()))
                .orElseThrow(() -> new DesignProjectException("DESIGN_MODEL_VERSION_NOT_FOUND"));
        String fingerprint = fingerprint(projectId.toString(), modelVersionId.toString());
        if (project.getFinalModelVersionId() != null) {
            if (!idempotencyKey.equals(project.getFinalDesignIdempotencyKey())
                    || !fingerprint.equals(project.getFinalDesignRequestFingerprint())
                    || !modelVersionId.equals(project.getFinalModelVersionId())) {
                throw new DesignProjectException("DESIGN_FINALIZATION_CONFLICT");
            }
            return finalResponse(model, project.getFinalDesignFinalizedAt());
        }
        if (model.getStatus() != DesignVersionStatus.APPROVED || model.getArtifactKey() == null
                || model.getSha256() == null || model.getPrintabilityState() == null
                || "CHECKING".equals(model.getPrintabilityState())) {
            throw new DesignProjectException("DESIGN_FINAL_MODEL_NOT_READY");
        }
        if (model.getPrintabilityArtifactSha256() != null && !model.getSha256().equals(model.getPrintabilityArtifactSha256())) {
            throw new DesignProjectException("DESIGN_PRINTABILITY_RESULT_STALE");
        }
        Instant finalized = Instant.now();
        project.setFinalModelVersionId(modelVersionId); project.setFinalDesignFinalizedAt(finalized);
        project.setFinalDesignIdempotencyKey(idempotencyKey); project.setFinalDesignRequestFingerprint(fingerprint);
        projects.save(project);
        return finalResponse(model, finalized);
    }

    private UUID nullSafeRevision(UUID projectId, Integer ownerId, DesignModelVersion model) {
        // Pipeline operations keep lineage through the source reference; the existing FK requires a real revision.
        return referenceVersions.findSourceRevision(model.getReferenceVersionId(), projectId, ownerId)
                .map(DesignConversationRevision::getId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_REVISION_CONFLICT"));
    }
    private OperationAccepted accepted(DesignPipelineJob job, DesignOperationType type) {
        return new OperationAccepted(job.getId(), type.name(), job.getStatus().name(), job.getSourceModelVersionId(), job.getModelVersionId().equals(job.getSourceModelVersionId()) ? null : job.getModelVersionId());
    }
    private FinalDesignResponse finalResponse(DesignModelVersion model, Instant finalized) {
        return new FinalDesignResponse(model.getId(), model.getPrintabilityState(), model.getSha256(), finalized,
                false, "NOT_A_MANUFACTURING_CLEARANCE");
    }
    public static String analysisKey(UUID modelId, String artifactSha) {
        return "printability-" + modelId + "-" + artifactSha;
    }
    public static String analysisFingerprint(UUID projectId, UUID modelId, String artifactSha) {
        return fingerprint(projectId.toString(), modelId.toString(), DesignOperationType.ANALYZE_PRINTABILITY.name(), artifactSha);
    }
    private static DesignStage stage(DesignOperationType type) { return DesignStage.valueOf(type.name()); }
    private static void requireKey(String key) { if (key == null || key.isBlank() || key.length() > 128) throw new DesignProjectException("DESIGN_INVALID_IDEMPOTENCY_KEY"); }
    private String canonicalJson(Map<String, Object> value) {
        try { return JSON.writeValueAsString(value == null ? Map.of() : value); }
        catch (JsonProcessingException failure) { throw new DesignProjectException("DESIGN_OPERATION_OPTIONS_INVALID"); }
    }
    private String safeOptionsJson(DesignOperationType type, Map<String, Object> value) {
        if (value == null || value.isEmpty()) return "{}";
        var safe = new java.util.LinkedHashMap<>(value);
        if (type == DesignOperationType.RETEXTURE) safe.remove("imageStyleDataUri");
        return canonicalJson(safe);
    }
    private void validateOptions(DesignOperationType type, Map<String, Object> options) {
        if (options == null) return;
        java.util.Set<String> allowed = switch (type) {
            case ANALYZE_PRINTABILITY, REPAIR -> java.util.Set.of();
            case RETEXTURE -> java.util.Set.of("imageStyleDataUri", "paletteColorId");
            case SPLIT -> java.util.Set.of("mode");
        };
        if (!allowed.containsAll(options.keySet())) throw new DesignProjectException("DESIGN_OPERATION_OPTIONS_INVALID");
        if (type == DesignOperationType.SPLIT && !java.util.Set.of("auto", "by_parts", "by_color")
                .contains(option(options, "mode", "auto"))) throw new DesignProjectException("DESIGN_SPLIT_MODE_UNSUPPORTED");
        if (type == DesignOperationType.RETEXTURE && options.containsKey("paletteColorId")
                && (!(options.get("paletteColorId") instanceof Number) || ((Number) options.get("paletteColorId")).intValue() <= 0)) {
            throw new DesignProjectException("DESIGN_OPERATION_OPTIONS_INVALID");
        }
    }
    private static String option(Map<String, Object> options, String name, String fallback) {
        Object value = options == null ? null : options.get(name); return value == null ? fallback : String.valueOf(value);
    }
    private static String limit(String value, DesignOperationType type) {
        if (value == null) return null;
        int max = type == DesignOperationType.SPLIT ? 600 : type == DesignOperationType.RETEXTURE ? 800 : 1000;
        if (value.length() > max) throw new DesignProjectException("DESIGN_OPERATION_INSTRUCTIONS_INVALID");
        return value.trim();
    }
    private String effectiveInstructions(DesignOperationType type, String instructions, Map<String, Object> options) {
        String result = instructions == null ? "" : instructions.trim();
        if (type == DesignOperationType.RETEXTURE && option(options, "imageStyleDataUri", null) == null) {
            String colorId = option(options, "paletteColorId", null);
            if (colorId != null) {
                if (colors == null) throw new DesignProjectException("DESIGN_COLOR_CATALOG_UNAVAILABLE");
                int id;
                try { id = Integer.parseInt(colorId); } catch (NumberFormatException invalid) {
                    throw new DesignProjectException("DESIGN_OPERATION_OPTIONS_INVALID");
                }
                Color color = colors.findById(id).orElseThrow(() -> new DesignProjectException("DESIGN_COLOR_NOT_FOUND"));
                String palette = color.getName() + (color.getHexCode() == null ? "" : " (" + color.getHexCode() + ")");
                result = result.isBlank() ? "Shop palette color: " + palette : result + ". Shop palette color: " + palette;
            }
        }
        return result.isBlank() ? null : result;
    }
    private static byte[] decodeStyle(String value) {
        if (value == null || !value.matches("data:image/(png|jpeg|webp);base64,[A-Za-z0-9+/=]+")) throw new DesignProjectException("DESIGN_STYLE_IMAGE_INVALID");
        try {
            byte[] content = Base64.getDecoder().decode(value.substring(value.indexOf(',') + 1));
            if (content.length == 0 || content.length > STYLE_IMAGE_LIMIT) throw new DesignProjectException("DESIGN_STYLE_IMAGE_INVALID");
            return content;
        } catch (IllegalArgumentException malformed) { throw new DesignProjectException("DESIGN_STYLE_IMAGE_INVALID"); }
    }
    private static String fingerprint(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) digest.update((value == null ? "\u0000" : value).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }
    private static String sha256(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }
}
