package com.exe.morphia3d.repository;

import com.exe.morphia3d.entity.DesignProject;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import java.util.Optional;
import java.util.UUID;

public interface DesignProjectRepository extends JpaRepository<DesignProject, UUID> {
    @Query("""
        select p from DesignProject p left join DesignConversationState s on s.projectId = p.id
        where p.ownerUserId = :ownerUserId and
          (s.projectId is null or s.savedRevision is not null or p.status = 'COMPLETED'
            or exists (select j.id from DesignPipelineJob j where j.projectId = p.id and j.ownerUserId = p.ownerUserId
                and j.status in ('PENDING','PROCESSING'))
            or exists (select m.id from DesignModelVersion m where m.projectId = p.id and m.ownerUserId = p.ownerUserId)
            or exists (select r.id from DesignReferenceSetVersion r where r.projectId = p.id and r.ownerUserId = p.ownerUserId
                and r.status in ('READY_FOR_REVIEW','APPROVED','CHANGES_REQUESTED'))
            or exists (select i.id from DesignProjectInput i where i.projectId = p.id and i.ownerUserId = p.ownerUserId))
        """)
    Page<DesignProject> findByOwnerUserId(Integer ownerUserId, Pageable pageable);
    Optional<DesignProject> findByIdAndOwnerUserId(UUID id, Integer ownerUserId);
    Optional<DesignProject> findByOwnerUserIdAndCreateIdempotencyKey(Integer ownerUserId, String key);
    @Query(value = "select 1 from pg_advisory_xact_lock(:ownerId, hashtext(:key))", nativeQuery = true)
    int lockCreationKey(Integer ownerId, String key);

    @Query("""
        select distinct j.projectId from DesignPipelineJob j where j.ownerUserId = :ownerId
          and j.projectId in :ids and j.status in ('PENDING','PROCESSING')
        """)
    java.util.List<UUID> activeProjectIds(Integer ownerId, java.util.Collection<UUID> ids);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from DesignProject p where p.id = :id and p.ownerUserId = :ownerId")
    Optional<DesignProject> findLockedByIdAndOwner(@Param("id") UUID id, @Param("ownerId") Integer ownerId);
}
