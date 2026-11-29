package com.exe.morphia3d.design;

/** Fresh database-backed provider gate; implementations must fail closed on read errors. */
public interface ProviderDispatchGate {
    boolean isEnabled(AiProviderKey provider, boolean deploymentCapabilityEnabled);

}
