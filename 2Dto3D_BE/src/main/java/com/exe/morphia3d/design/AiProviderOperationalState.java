package com.exe.morphia3d.design;

import java.time.Instant;

public record AiProviderOperationalState(
        AiProviderKey providerKey,
        boolean dispatchEnabled,
        boolean emergencyStopped,
        Integer updatedByUserId,
        Instant updatedAt,
        long version) {
}
