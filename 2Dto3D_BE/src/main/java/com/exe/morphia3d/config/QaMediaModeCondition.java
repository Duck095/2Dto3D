package com.exe.morphia3d.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import com.exe.morphia3d.config.QaMediaActivation.Mode;

public class QaMediaModeCondition implements Condition {
    public enum Expected { NON_QA, QA_DISABLED, QA_LIVE, PERSISTENT_TEST_DISABLED }

    private final Expected expected;

    public QaMediaModeCondition(Expected expected) {
        this.expected = expected;
    }

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        QaMediaActivation.Mode mode = QaMediaActivation.resolve(context.getEnvironment()).mode();
        return mode.name().equals(expected.name());
    }

    public static final class NonQa extends QaMediaModeCondition {
        public NonQa() { super(Expected.NON_QA); }

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return super.matches(context, metadata) && !LocalDevMediaCondition.isLocalOnly(context.getEnvironment());
        }
    }

    public static final class QaDisabled extends QaMediaModeCondition {
        public QaDisabled() { super(Expected.QA_DISABLED); }
    }

    public static final class QaLive extends QaMediaModeCondition {
        public QaLive() { super(Expected.QA_LIVE); }
    }

    public static final class PersistentTestDisabled extends QaMediaModeCondition {
        public PersistentTestDisabled() { super(Expected.PERSISTENT_TEST_DISABLED); }
    }

    public static final class CloudinaryEnabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Mode mode = QaMediaActivation.resolve(context.getEnvironment()).mode();
            return (mode == Mode.NON_QA || mode == Mode.QA_LIVE)
                    && !LocalDevMediaCondition.isLocalOnly(context.getEnvironment());
        }
    }

    public static final class LocalDev implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return LocalDevMediaCondition.isEnabled(context.getEnvironment());
        }
    }
}
