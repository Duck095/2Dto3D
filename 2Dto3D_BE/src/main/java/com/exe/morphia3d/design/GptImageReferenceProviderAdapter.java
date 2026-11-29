package com.exe.morphia3d.design;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Maps the domain contract to a future GPT Image transport; this adapter contains no network client. */
public class GptImageReferenceProviderAdapter implements ReferenceImageProvider {
    private final GptImageTransport transport;
    public GptImageReferenceProviderAdapter(GptImageTransport transport) { this.transport = Objects.requireNonNull(transport); }

    @Override public List<GeneratedReferenceImage> generate(ReferenceImageRequest request) {
        if (request == null || request.jobId() == null || request.idempotencyKey() == null || request.idempotencyKey().isBlank()) {
            throw new IllegalArgumentException("A stable generation job reference is required");
        }
        if (request.operation() == null || request.slots() == null
                || !request.slots().equals(ReferenceViewSlot.canonicalOrder())) {
            throw new IllegalArgumentException("Reference generation requires all four canonical view slots");
        }
        if (request.operation() == Operation.REFERENCE_SET_EDITING
                && (request.sourceReferenceVersionId() == null || request.designContext() == null
                || request.revisionFeedback() == null || request.revisionFeedback().isBlank()
                || !hasCanonicalSourceViews(request.sourceReferenceImages()))) {
            throw new IllegalArgumentException("Reference-set editing requires the selected source set and revision context");
        }
        if (request.operation() == Operation.INITIAL_GENERATION
                && (request.sourceReferenceVersionId() != null || !request.sourceReferenceImages().isEmpty())) {
            throw new IllegalArgumentException("Initial generation cannot include a prior reference set");
        }
        List<GeneratedReferenceImage> outputs = transport.generate(request);
        Set<ReferenceViewSlot> returnedSlots = outputs == null ? Set.of() : outputs.stream()
                .map(GeneratedReferenceImage::slot).collect(Collectors.toSet());
        if (outputs == null || outputs.size() != request.slots().size() || !returnedSlots.equals(Set.copyOf(request.slots()))) {
            throw new ProviderUnavailableException("REFERENCE_OUTPUT_CONTRACT_INVALID");
        }
        return List.copyOf(outputs);
    }

    private boolean hasCanonicalSourceViews(List<InputArtifact> inputs) {
        if (inputs == null || inputs.size() != ReferenceViewSlot.canonicalOrder().size()) return false;
        for (int index = 0; index < inputs.size(); index++) {
            if (inputs.get(index) == null || inputs.get(index).viewSlot() != ReferenceViewSlot.canonicalOrder().get(index)) return false;
        }
        return true;
    }
}
