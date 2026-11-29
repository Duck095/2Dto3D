package com.exe.morphia3d.entity;

import com.exe.morphia3d.design.DesignPipelineJobStatus;
import com.exe.morphia3d.design.DesignStage;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.UUID;

@Getter @Setter @Entity @Table(name = "design_pipeline_jobs") @NoArgsConstructor @DynamicUpdate
public class DesignPipelineJob {
    @Id @Column(name = "job_id", nullable = false, updatable = false) private UUID id;
    @Column(name = "project_id", nullable = false, updatable = false) private UUID projectId;
    @Column(name = "conversation_revision_id", nullable = false, updatable = false) private UUID conversationRevisionId;
    @Column(name = "owner_user_id", nullable = false, updatable = false) private Integer ownerUserId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 24, updatable = false) private DesignStage stage;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 24) private DesignPipelineJobStatus status;
    @Column(name = "reference_version_id", nullable = false, updatable = false) private UUID referenceVersionId;
    @Column(name = "model_version_id", updatable = false) private UUID modelVersionId;
    @Column(name = "source_model_version_id", updatable = false) private UUID sourceModelVersionId;
    @JdbcTypeCode(SqlTypes.CHAR) @Column(name = "source_artifact_sha256", length = 64, updatable = false) private String sourceArtifactSha256;
    @Column(name = "requested_view_slot", length = 16, updatable = false) private String requestedViewSlot;
    @Column(name = "idempotency_key", nullable = false, length = 128, updatable = false) private String idempotencyKey;
    @JdbcTypeCode(SqlTypes.CHAR) @Column(name = "request_fingerprint", nullable = false, length = 64, updatable = false) private String requestFingerprint;
    @Column(name = "provider_task_ref", length = 256) private String providerTaskRef;
    @Column(name = "attempt_count", nullable = false) private Integer attemptCount;
    @Column(name = "lease_until") private Instant leaseUntil;
    @Column(name = "next_attempt_at") private Instant nextAttemptAt;
    @Column(name = "safe_error_code", length = 64) private String safeErrorCode;
    @Column(name = "operation_instructions", columnDefinition = "text", updatable = false) private String operationInstructions;
    @Column(name = "operation_options_json", columnDefinition = "text", updatable = false) private String operationOptionsJson;
    @Column(name = "operation_style_image_artifact_key", length = 512, updatable = false) private String operationStyleImageArtifactKey;
    @Column(name = "operation_style_image_mime_type", length = 64, updatable = false) private String operationStyleImageMimeType;
    @Column(name = "provider_credit_cost", nullable = false, updatable = false) private Long providerCreditCost = 0L;
    @Column(name = "provider_credits_consumed") private Long providerCreditsConsumed;
    @CreationTimestamp @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
    @UpdateTimestamp @Column(name = "updated_at", nullable = false) private Instant updatedAt;
}
