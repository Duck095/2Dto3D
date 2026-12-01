package com.exe.morphia3d.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Restricts mixed LOCAL_DEV/Cloudinary access to the explicitly enabled local Admin3D DEV profile. */
public final class Admin3dMixedMediaCondition implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return isEnabled(context.getEnvironment());
    }

    static boolean isEnabled(Environment environment) {
        String[] active = environment.getActiveProfiles();
        return active.length == 1 && "local".equals(active[0])
                && environment.acceptsProfiles(Profiles.of("local"))
                && environment.getProperty("media.storage.mixed-mode-enabled", Boolean.class, false)
                && "cloudinary".equals(environment.getProperty("media.storage.provider", "cloudinary"));
    }
}
