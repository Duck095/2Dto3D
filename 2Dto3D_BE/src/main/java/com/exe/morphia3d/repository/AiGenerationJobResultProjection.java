package com.exe.morphia3d.repository;

/** Owner-scoped result lookup; the artifact key is never serialized in API responses. */
public interface AiGenerationJobResultProjection {
    String getStatus();
    String getResultArtifactKey();
}
