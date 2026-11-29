package com.exe.morphia3d.design;

/** Provider dispatch or reads have been administratively paused before this request was sent. */
public final class ProviderDispatchPausedException extends RuntimeException {
    public ProviderDispatchPausedException(String code) {
        super(code);
    }
}
