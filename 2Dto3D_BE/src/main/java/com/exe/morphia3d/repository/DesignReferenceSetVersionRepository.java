package com.exe.morphia3d.repository;

import com.exe.morphia3d.entity.DesignReferenceSetVersion;
import com.exe.morphia3d.entity.DesignConversationRevision;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DesignReferenceSetVersionRepository extends JpaRepository<DesignReferenceSetVersion, UUID> {
    @Query("""
            select r from DesignConversationRevision r, DesignReferenceSetVersion v
             where v.id = :referenceId and v.projectId = :projectId and v.ownerUserId = :ownerId
               and r.id = v.conversationRevisionId and r.projectId = v.projectId and r.ownerUserId = v.ownerUserId
            """)
    Optional<DesignConversationRevision> findSourceRevision(
            UUID referenceId, UUID projectId, Integer ownerId);

    Optional<DesignReferenceSetVersion> findByIdAndOwnerUserId(UUID id, Integer ownerUserId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from DesignReferenceSetVersion v where v.id = :id and v.ownerUserId = :ownerId")
    Optional<DesignReferenceSetVersion> findLockedByIdAndOwnerUserId(@Param("id") UUID id,
                                                                      @Param("ownerId") Integer ownerUserId);
    Optional<DesignReferenceSetVersion> findTopByReferenceSetIdOrderByVersionNumberDesc(UUID referenceSetId);
    Optional<DesignReferenceSetVersion> findTopByReferenceSetIdAndOwnerUserIdOrderByVersionNumberDesc(UUID referenceSetId, Integer ownerUserId);
    List<DesignReferenceSetVersion> findByReferenceSetIdAndOwnerUserIdOrderByVersionNumberAsc(UUID referenceSetId, Integer ownerUserId);
    List<DesignReferenceSetVersion> findByProjectIdAndOwnerUserIdOrderByVersionNumberAsc(UUID projectId, Integer ownerUserId);
    @Query("select v from DesignReferenceSetVersion v where v.ownerUserId = :ownerId and v.projectId in :projectIds "
            + "and v.versionNumber = (select max(latest.versionNumber) from DesignReferenceSetVersion latest "
            + "where latest.projectId = v.projectId and latest.ownerUserId = :ownerId)")
    List<DesignReferenceSetVersion> findLatestByProjectIdsAndOwnerUserId(@Param("ownerId") Integer ownerId,
                                                                         @Param("projectIds") List<UUID> projectIds);
}
