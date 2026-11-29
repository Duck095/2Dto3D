package com.exe.morphia3d.repository;

import java.time.Instant;
import java.util.UUID;

/** Minimal scalar fields allowed in legacy generation history and detail responses. */
public interface AiGenerationJobHistoryProjection {
    UUID getId();
    String getStatus();
    Instant getCreatedAt();
    Instant getUpdatedAt();
    Instant getFinishedAt();
    String getErrorCode();
    String getErrorMessage();
    Integer getModelId();
    UUID getRetryOf();
}
