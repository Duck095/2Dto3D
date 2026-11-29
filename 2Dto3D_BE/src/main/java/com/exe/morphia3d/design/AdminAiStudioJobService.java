package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.DesignPipelineJob;
import com.exe.morphia3d.entity.DesignUsageReservation;
import com.exe.morphia3d.repository.DesignPipelineJobRepository;
import com.exe.morphia3d.repository.DesignUsageReservationRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.UUID;

@Service
public class AdminAiStudioJobService {
    public record JobRow(UUID operationId, String operationType, UUID projectId, Integer ownerUserId,
                         UUID sourceModelVersionId, UUID outputModelVersionId, String status,
                         String providerTaskReference, String safeErrorCode, Long creditsReserved,
                         Long creditsConsumed, String reservationStatus, Instant createdAt, Instant updatedAt) { }
    public record JobPage(java.util.List<JobRow> content, int page, int size, long totalElements, int totalPages) { }
    private final DesignPipelineJobRepository jobs;
    private final DesignUsageReservationRepository reservations;
    public AdminAiStudioJobService(DesignPipelineJobRepository jobs, DesignUsageReservationRepository reservations) {
        this.jobs = jobs; this.reservations = reservations;
    }

    @Transactional(readOnly = true)
    public JobPage list(String operationType, String status, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new DesignProjectException("DESIGN_ADMIN_PAGE_INVALID");
        DesignStage stage = null; DesignPipelineJobStatus jobStatus = null;
        try { if (operationType != null && !operationType.isBlank()) stage = DesignStage.valueOf(operationType); }
        catch (IllegalArgumentException invalid) { throw new DesignProjectException("DESIGN_ADMIN_FILTER_INVALID"); }
        try { if (status != null && !status.isBlank()) jobStatus = DesignPipelineJobStatus.valueOf(status); }
        catch (IllegalArgumentException invalid) { throw new DesignProjectException("DESIGN_ADMIN_FILTER_INVALID"); }
        var result = jobs.findAdminPage(stage, jobStatus, PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt")));
        var rows = result.getContent().stream().map(this::row).toList();
        return new JobPage(rows, result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }

    private JobRow row(DesignPipelineJob job) {
        DesignUsageReservation reservation = reservations.findByJobId(job.getId()).orElse(null);
        long reserved = reservation != null && reservation.getStatus() == DesignUsageReservationStatus.RESERVED
                ? reservation.getReservedUnits() : 0;
        UUID output = job.getSourceModelVersionId() != null && job.getSourceModelVersionId().equals(job.getModelVersionId())
                ? null : job.getModelVersionId();
        return new JobRow(job.getId(), job.getStage().name(), job.getProjectId(), job.getOwnerUserId(),
                job.getSourceModelVersionId(), output, job.getStatus().name(), job.getProviderTaskRef(),
                job.getSafeErrorCode(), reserved, job.getProviderCreditsConsumed(),
                reservation == null ? null : reservation.getStatus().name(), job.getCreatedAt(), job.getUpdatedAt());
    }
}
