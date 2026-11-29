package com.exe.morphia3d.design;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Deployment-only switch for post-processing and Final Design, separate from provider dispatch controls. */
@ConfigurationProperties(prefix = "app.design.advanced-operations")
public class DesignAdvancedOperationProperties {
    private boolean enabled;

    public DesignAdvancedOperationProperties() { }

    public DesignAdvancedOperationProperties(boolean enabled) { this.enabled = enabled; }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
}
