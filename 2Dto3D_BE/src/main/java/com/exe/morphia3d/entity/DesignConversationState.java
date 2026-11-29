package com.exe.morphia3d.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;

@Entity
@Table(name = "design_conversation_states")
@Getter @Setter @DynamicUpdate
public class DesignConversationState {
    @Id @Column(name = "project_id", nullable = false, updatable = false) private UUID projectId;
    @Column(name = "owner_user_id", nullable = false, updatable = false) private Integer ownerUserId;
    @Column(name = "revision", nullable = false) private Integer revision;
    @Column(name = "working_revision") private Integer workingRevision;
    @Column(name = "saved_revision") private Integer savedRevision;
}
