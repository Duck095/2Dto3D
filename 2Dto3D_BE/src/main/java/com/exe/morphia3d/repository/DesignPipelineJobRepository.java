package com.exe.morphia3d.repository;

import com.exe.morphia3d.design.DesignPipelineJobStatus;
import com.exe.morphia3d.design.DesignStage;
import com.exe.morphia3d.entity.DesignPipelineJob;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DesignPipelineJobRepository extends JpaRepository<DesignPipelineJob, UUID> {
    Optional<DesignPipelineJob> findByOwnerUserIdAndStageAndIdempotencyKey(Integer ownerUserId, DesignStage stage, String idempotencyKey);
    List<DesignPipelineJob> findBySourceModelVersionIdAndStage(UUID sourceModelVersionId, DesignStage stage);
    List<DesignPipelineJob> findByProjectIdAndOwnerUserIdOrderByCreatedAtAsc(UUID projectId, Integer ownerUserId);

    @Query(value = "select j from DesignPipelineJob j where (:stage is null or j.stage = :stage) "
            + "and (:status is null or j.status = :status) order by j.createdAt desc",
            countQuery = "select count(j) from DesignPipelineJob j where (:stage is null or j.stage = :stage) "
            + "and (:status is null or j.status = :status)")
    org.springframework.data.domain.Page<DesignPipelineJob> findAdminPage(@Param("stage") DesignStage stage,
            @Param("status") DesignPipelineJobStatus status, org.springframework.data.domain.Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from DesignPipelineJob j where j.id = :jobId")
    Optional<DesignPipelineJob> lockByIdForUpdate(@Param("jobId") UUID jobId);

    // V26 requires this transaction-local marker before a worker can increment the claim attempt.
    @Query(value = "select pg_catalog.set_config('app.design_pipeline_revision_worker', 'on', true)", nativeQuery = true)
    String enableRevisionAwareClaim();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from DesignPipelineJob j where j.status = :status and (j.nextAttemptAt is null or j.nextAttemptAt <= :now) and (j.leaseUntil is null or j.leaseUntil < :now) order by j.createdAt")
    List<DesignPipelineJob> lockClaimable(@Param("status") DesignPipelineJobStatus status, @Param("now") Instant now,
                                          org.springframework.data.domain.Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from DesignPipelineJob j where j.stage = :stage and j.status = :status "
            + "and (j.nextAttemptAt is null or j.nextAttemptAt <= :now) "
            + "and (j.leaseUntil is null or j.leaseUntil < :now) order by j.createdAt")
    List<DesignPipelineJob> lockClaimableForStage(@Param("stage") DesignStage stage,
            @Param("status") DesignPipelineJobStatus status, @Param("now") Instant now,
            org.springframework.data.domain.Pageable pageable);

}
