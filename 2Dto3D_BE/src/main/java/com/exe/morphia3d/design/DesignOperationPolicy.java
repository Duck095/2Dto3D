package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.DesignModelVersion;
import java.time.Instant;
import java.util.Locale;

/** Shared fail-closed eligibility rules for owner commands and worker dispatch. */
public final class DesignOperationPolicy {
    private DesignOperationPolicy() { }

    public static long credits(DesignOperationType type) {
        return type == DesignOperationType.ANALYZE_PRINTABILITY ? 0 : 10;
    }

    public static boolean isAdvancedOperation(DesignOperationType type) {
        return type == DesignOperationType.RETEXTURE || type == DesignOperationType.SPLIT
                || type == DesignOperationType.REPAIR;
    }

    public static boolean hasUnresolvedProviderSubmission(String providerTaskReference, String safeErrorCode) {
        return (providerTaskReference == null || providerTaskReference.isBlank())
                && "PROVIDER_SUBMISSION_STARTED".equals(safeErrorCode);
    }

    public static void requirePaidConfirmation(DesignOperationType type, boolean confirmed) {
        if (type != DesignOperationType.ANALYZE_PRINTABILITY && !confirmed) {
            throw new DesignProjectException("DESIGN_PAID_OPERATION_CONFIRMATION_REQUIRED");
        }
    }

    public static String splitIneligibility(DesignModelVersion source, Instant now) {
        if (source == null || source.getArtifactKey() == null || source.getSha256() == null) return "SOURCE_ARTIFACT_UNAVAILABLE";
        if (source.getProviderTaskRef() == null || source.getProviderTaskRef().isBlank()) return "SOURCE_TASK_UNAVAILABLE";
        if (source.getProviderTaskExpiresAt() == null || !source.getProviderTaskExpiresAt().isAfter(now)) return "SOURCE_TASK_EXPIRED";
        String model = source.getProviderModel();
        if (model == null || !(model.toLowerCase(Locale.ROOT).startsWith("meshy-6")
                || model.toLowerCase(Locale.ROOT).startsWith("meshy-7"))) return "SOURCE_MODEL_UNSUPPORTED";
        if (source.getFaceCount() == null || source.getFaceCount() > 8_000_000L) return "FACE_COUNT_UNSUPPORTED";
        if (!("MODEL_MESH".equals(source.getOperationType()) || "RETEXTURE".equals(source.getOperationType()))) {
            return "SOURCE_OPERATION_UNSUPPORTED";
        }
        return null;
    }

    public static void requireByColorInput(String mode, String inputMode) {
        if ("by_color".equalsIgnoreCase(mode)
                && !("IMAGE".equalsIgnoreCase(inputMode) || "MULTI".equalsIgnoreCase(inputMode))) {
            throw new DesignProjectException("DESIGN_SPLIT_BY_COLOR_UNSUPPORTED");
        }
    }
}
