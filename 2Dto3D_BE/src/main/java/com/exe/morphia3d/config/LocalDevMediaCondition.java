package com.exe.morphia3d.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.type.AnnotatedTypeMetadata;

public final class LocalDevMediaCondition implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return isEnabled(context.getEnvironment());
    }

    static boolean isEnabled(Environment environment) {
        return isLocalOnly(environment) || Admin3dMixedMediaCondition.isEnabled(environment);
    }

    static boolean isLocalOnly(Environment environment) {
        String[] active = environment.getActiveProfiles();
        return active.length == 1 && "local".equals(active[0])
                && environment.acceptsProfiles(Profiles.of("local"))
                && "local-dev".equals(environment.getProperty("media.storage.provider", "cloudinary"));
    }
}
