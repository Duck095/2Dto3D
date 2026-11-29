package com.exe.morphia3d.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "design_conversation_inputs")
@Getter @Setter @Immutable
public class DesignConversationInput {
    @Id @Column(name = "input_id", nullable = false, updatable = false) private UUID id;
    @Column(name = "project_id", nullable = false, updatable = false) private UUID projectId;
    @Column(name = "owner_user_id", nullable = false, updatable = false) private Integer ownerUserId;
    @Column(name = "revision_id", nullable = false, updatable = false) private UUID revisionId;
    @Column(name = "input_order", nullable = false, updatable = false) private Integer inputOrder;
    @Column(name = "artifact_key", nullable = false, updatable = false, length = 512) private String artifactKey;
    @Column(name = "mime_type", nullable = false, updatable = false, length = 64) private String mimeType;
    @Column(name = "byte_size", nullable = false, updatable = false) private Long byteSize;
    @JdbcTypeCode(SqlTypes.CHAR) @Column(name = "sha256", nullable = false, updatable = false, length = 64) private String sha256;
    @Column(name = "client_slot", updatable = false, length = 64) private String clientSlot;
    @Column(name = "view_hint", updatable = false, length = 16) private String viewHint;
}
