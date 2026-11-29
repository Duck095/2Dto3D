package com.exe.morphia3d.design;

import jakarta.validation.constraints.Size;

public record ReferenceGenerationCommand(java.util.UUID sourceReferenceVersionId,
                                         @Size(max = 16) String viewSlot,
                                         @Size(max = 2000) String revisionFeedback,
                                         @jakarta.validation.constraints.Positive Integer expectedRevision) { }
