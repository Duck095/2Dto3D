package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.DesignModelVersion;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class DesignOperationPolicyTest {
    @Test void onlyPaidPostProcessingOperationsAreAdvanced() {
        assertTrue(DesignOperationPolicy.isAdvancedOperation(DesignOperationType.RETEXTURE));
        assertTrue(DesignOperationPolicy.isAdvancedOperation(DesignOperationType.SPLIT));
        assertTrue(DesignOperationPolicy.isAdvancedOperation(DesignOperationType.REPAIR));
        assertFalse(DesignOperationPolicy.isAdvancedOperation(DesignOperationType.ANALYZE_PRINTABILITY));
    }

    @Test void lockedWorkerOnlyReleasesJobsWithNoPossibleProviderSubmission() {
        assertFalse(DesignOperationPolicy.hasUnresolvedProviderSubmission(null, null));
        assertTrue(DesignOperationPolicy.hasUnresolvedProviderSubmission(null, "PROVIDER_SUBMISSION_STARTED"));
        assertFalse(DesignOperationPolicy.hasUnresolvedProviderSubmission("provider-task", "PROVIDER_SUBMISSION_STARTED"));
    }

    @Test void paidOperationsRequireExplicitConfirmationButAnalysisDoesNot() {
        assertDoesNotThrow(() -> DesignOperationPolicy.requirePaidConfirmation(DesignOperationType.ANALYZE_PRINTABILITY, false));
        assertThrows(DesignProjectException.class,
                () -> DesignOperationPolicy.requirePaidConfirmation(DesignOperationType.RETEXTURE, false));
        assertDoesNotThrow(() -> DesignOperationPolicy.requirePaidConfirmation(DesignOperationType.RETEXTURE, true));
    }

    @Test void splitFailsClosedUnlessTaskModelExpiryAndFaceCountAreKnownAndSupported() {
        DesignModelVersion source = new DesignModelVersion();
        source.setArtifactKey("artifact.glb"); source.setSha256("a".repeat(64)); source.setProviderTaskRef("task");
        source.setProviderTaskExpiresAt(Instant.parse("2030-01-01T00:00:00Z")); source.setProviderModel("meshy-7.1");
        source.setFaceCount(8_000_000L); source.setOperationType("MODEL_MESH");
        assertNull(DesignOperationPolicy.splitIneligibility(source, Instant.parse("2029-01-01T00:00:00Z")));
        source.setFaceCount(8_000_001L);
        assertEquals("FACE_COUNT_UNSUPPORTED", DesignOperationPolicy.splitIneligibility(source, Instant.parse("2029-01-01T00:00:00Z")));
        source.setFaceCount(2L); source.setProviderTaskExpiresAt(Instant.parse("2028-01-01T00:00:00Z"));
        assertEquals("SOURCE_TASK_EXPIRED", DesignOperationPolicy.splitIneligibility(source, Instant.parse("2029-01-01T00:00:00Z")));
    }

    @Test void byColorRequiresImageOrMultiInput() {
        assertDoesNotThrow(() -> DesignOperationPolicy.requireByColorInput("by_color", "MULTI"));
        assertThrows(DesignProjectException.class, () -> DesignOperationPolicy.requireByColorInput("by_color", "TEXT"));
        assertDoesNotThrow(() -> DesignOperationPolicy.requireByColorInput("auto", "TEXT"));
    }
}
