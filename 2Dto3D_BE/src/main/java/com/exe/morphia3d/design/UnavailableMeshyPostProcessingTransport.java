package com.exe.morphia3d.design;

public final class UnavailableMeshyPostProcessingTransport implements MeshyPostProcessingTransport {
    private static ProviderUnavailableException unavailable() {
        return new ProviderUnavailableException("MESHY_POST_PROCESSING_TRANSPORT_UNAVAILABLE");
    }
    @Override public String submit(OperationRequest request) { throw unavailable(); }
    @Override public MeshyModelProvider.TaskStatus status(DesignOperationType type, String taskReference) { throw unavailable(); }
    @Override public OperationResult result(DesignOperationType type, String taskReference) { throw unavailable(); }
}
