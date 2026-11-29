package com.exe.morphia3d.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import org.hibernate.annotations.CreationTimestamp;

@Entity
@Table(name = "design_conversation_revisions")
@Getter @Setter @Immutable
public class DesignConversationRevision {
    @Id @Column(name = "revision_id", nullable = false, updatable = false) private UUID id;
    @Column(name = "project_id", nullable = false, updatable = false) private UUID projectId;
    @Column(name = "owner_user_id", nullable = false, updatable = false) private Integer ownerUserId;
    @Column(name = "revision_no", nullable = false, updatable = false) private Integer revisionNo;
    @Column(name = "product_type", nullable = false, updatable = false, length = 24) private String productType;
    @Column(name = "keychain_variant", updatable = false, length = 16) private String keychainVariant;
    @Column(name = "style_id", nullable = false, updatable = false, length = 64) private String styleId;
    @Column(name = "input_mode", nullable = false, updatable = false, length = 16) private String inputMode;
    @Column(name = "original_idea", updatable = false, columnDefinition = "text") private String originalIdea;
    @Column(name = "normalized_prompt", nullable = false, updatable = false, columnDefinition = "text") private String normalizedPrompt;
    @Column(name = "prompt_profile_version", nullable = false, updatable = false, length = 16) private String promptProfileVersion;
    @Column(name = "idempotency_key", updatable = false, length = 128) private String idempotencyKey;
    @JdbcTypeCode(SqlTypes.CHAR) @Column(name = "request_fingerprint", nullable = false, updatable = false, length = 64) private String requestFingerprint;
    @Column(name = "saved_revision_after", updatable = false) private Integer savedRevisionAfter;
    @CreationTimestamp @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
}
