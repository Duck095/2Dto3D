package com.exe.morphia3d.design;

import java.util.Map;

public interface MeshyPostProcessingTransport {
    String submit(OperationRequest request);
    MeshyModelProvider.TaskStatus status(DesignOperationType type, String taskReference);
    default Long consumedCredits(DesignOperationType type, String taskReference) { return null; }
    OperationResult result(DesignOperationType type, String taskReference);

    record OperationRequest(DesignOperationType type, String sourceTaskReference, byte[] modelContent,
                            String instructions, String styleImageDataUri, Map<String, Object> options) {
        public OperationRequest {
            modelContent = modelContent == null ? null : modelContent.clone();
            options = options == null ? Map.of() : Map.copyOf(options);
        }
        @Override public byte[] modelContent() { return modelContent == null ? null : modelContent.clone(); }
    }

    record OperationResult(byte[] modelContent, String mimeType, Long consumedCredits,
                           String printabilityJson, Integer partCount, String safeErrorCode,
                           String providerModel, java.time.Instant taskCreatedAt) {
        public OperationResult(byte[] modelContent, String mimeType, Long consumedCredits,
                               String printabilityJson, Integer partCount, String safeErrorCode) {
            this(modelContent, mimeType, consumedCredits, printabilityJson, partCount, safeErrorCode, null, null);
        }
        public OperationResult { modelContent = modelContent == null ? null : modelContent.clone(); }
        @Override public byte[] modelContent() { return modelContent == null ? null : modelContent.clone(); }
    }
}
