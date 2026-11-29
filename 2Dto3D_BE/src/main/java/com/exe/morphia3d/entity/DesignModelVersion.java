package com.exe.morphia3d.entity;

import com.exe.morphia3d.design.DesignVersionStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;

@Getter @Setter @Entity @Table(name = "design_model_versions") @NoArgsConstructor @DynamicUpdate
public class DesignModelVersion {
    @Id @Column(name = "model_version_id", nullable = false, updatable = false) private UUID id;
    @Column(name = "project_id", nullable = false, updatable = false) private UUID projectId;
    @Column(name = "owner_user_id", nullable = false, updatable = false) private Integer ownerUserId;
    @Column(name = "reference_version_id", nullable = false, updatable = false) private UUID referenceVersionId;
    @Column(name = "version_number", nullable = false, updatable = false) private Integer versionNumber;
    @Column(name = "supersedes_model_version_id", updatable = false) private UUID supersedesModelVersionId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 24) private DesignVersionStatus status;
    @Column(name = "artifact_key", length = 512) private String artifactKey;
    @Column(name = "mime_type", length = 64) private String mimeType;
    @Column(name = "byte_size") private Long byteSize;
    @JdbcTypeCode(SqlTypes.CHAR) @Column(name = "sha256", length = 64) private String sha256;
    @Column(name = "provider_task_ref", length = 256) private String providerTaskRef;
    @Column(name = "revision_feedback", columnDefinition = "text", updatable = false) private String revisionFeedback;
    @Column(name = "operation_type", nullable = false, length = 24) private String operationType = "MODEL_MESH";
    @Column(name = "provider_model", length = 32) private String providerModel;
    @Column(name = "provider_task_expires_at") private Instant providerTaskExpiresAt;
    @Column(name = "face_count") private Long faceCount;
    @Column(name = "split_part_count") private Integer splitPartCount;
    @Column(name = "printability_state", length = 24) private String printabilityState;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "printability_result", columnDefinition = "jsonb") private JsonNode printabilityResult;
    @JdbcTypeCode(SqlTypes.CHAR) @Column(name = "printability_artifact_sha256", length = 64) private String printabilityArtifactSha256;
    @Column(name = "printability_task_ref", length = 256) private String printabilityTaskRef;
    @Column(name = "printability_error_code", length = 64) private String printabilityErrorCode;
    @CreationTimestamp @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
}
