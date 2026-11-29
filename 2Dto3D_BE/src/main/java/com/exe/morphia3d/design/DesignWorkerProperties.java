package com.exe.morphia3d.design;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Worker lease settings independent of Meshy polling. */
@Component
@ConfigurationProperties(prefix = "app.design.worker")
public class DesignWorkerProperties {
    private Duration referenceLease = Duration.ofMinutes(15);

    public Duration getReferenceLease() { return referenceLease; }
    public void setReferenceLease(Duration value) { referenceLease = value; }

    @PostConstruct
    public void validate() {
        if (referenceLease == null || referenceLease.isNegative() || referenceLease.isZero()) {
            throw new IllegalStateException("DESIGN_REFERENCE_LEASE_INVALID");
        }
    }
}
