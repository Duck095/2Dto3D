package com.exe.morphia3d.design;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CreateDesignProjectRequest(
        @NotBlank @Size(max = 24) String productType,
        @Size(max = 16) String keychainVariant,
        @NotBlank @Size(max = 64) String styleId,
        @NotBlank @Size(max = 16) String inputMode,
        @Size(max = 4000) String originalIdea,
        List<@Size(max = 64) String> clientSlots,
        List<@Size(max = 16) String> viewHints,
        Boolean save,
        @jakarta.validation.constraints.Positive Integer expectedRevision,
        @Size(max = 8) List<java.util.UUID> inputIds) {
    public CreateDesignProjectRequest(String productType, String keychainVariant, String styleId, String inputMode,
            String originalIdea, List<String> clientSlots, List<String> viewHints) {
        this(productType, keychainVariant, styleId, inputMode, originalIdea, clientSlots, viewHints, null, null, null);
    }
}
