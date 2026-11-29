package com.exe.morphia3d.design;

import java.util.List;
import java.util.UUID;

public interface ReferenceImageProvider {
    List<GeneratedReferenceImage> generate(ReferenceImageRequest request);
    enum Operation { INITIAL_GENERATION, REFERENCE_SET_EDITING }
    enum GenerationStrategy { INDEPENDENT_VIEWS, FRONT_MASTER }
    record DesignContext(String sourceRevisionId, int sourceRevisionNumber, String productType,
                         String keychainVariant, String styleId, String inputMode,
                         List<String> acceptedRevisionFeedback) {
        public DesignContext { acceptedRevisionFeedback = acceptedRevisionFeedback == null ? List.of() : List.copyOf(acceptedRevisionFeedback); }
    }
    record InputArtifact(String artifactKey, String mimeType, long byteSize, String sha256, byte[] content,
                         ReferenceViewSlot viewSlot) {
        public InputArtifact { content = content == null ? null : content.clone(); }
        public InputArtifact(String artifactKey, String mimeType, long byteSize, String sha256, byte[] content) {
            this(artifactKey, mimeType, byteSize, sha256, content, null);
        }
        @Override public byte[] content() { return content == null ? null : content.clone(); }
    }
    record ReferenceImageRequest(UUID jobId, String idempotencyKey, Operation operation,
                                 UUID sourceReferenceVersionId, String revisionFeedback,
                                 DesignContext designContext, String normalizedPrompt,
                                 String profileVersion, List<InputArtifact> inputs,
                                 List<InputArtifact> sourceReferenceImages, List<ReferenceViewSlot> slots) {
        public ReferenceImageRequest {
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
            sourceReferenceImages = sourceReferenceImages == null ? List.of() : List.copyOf(sourceReferenceImages);
            slots = slots == null ? List.of() : List.copyOf(slots);
        }
        public GenerationStrategy generationStrategy() {
            return GenerationStrategy.INDEPENDENT_VIEWS;
        }
        public ReferenceImageRequest(UUID jobId, String idempotencyKey, String normalizedPrompt,
                                     String profileVersion, List<InputArtifact> inputs, List<ReferenceViewSlot> slots) {
            this(jobId, idempotencyKey, Operation.INITIAL_GENERATION, null, null, null,
                    normalizedPrompt, profileVersion, inputs, List.of(), slots);
        }
    }
    record GeneratedReferenceImage(ReferenceViewSlot slot, String mimeType, byte[] content, Long reportedUsageUnits) {
        public GeneratedReferenceImage { content = content == null ? null : content.clone(); }
        @Override public byte[] content() { return content == null ? null : content.clone(); }
    }
}
