package com.exe.morphia3d.repository;

import com.exe.morphia3d.entity.DesignConversationRevision;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface DesignConversationRevisionRepository extends JpaRepository<DesignConversationRevision, UUID> {
    Optional<DesignConversationRevision> findByProjectIdAndOwnerUserIdAndRevisionNo(UUID projectId, Integer ownerId, Integer number);
    Optional<DesignConversationRevision> findByProjectIdAndOwnerUserIdAndIdempotencyKey(UUID projectId, Integer ownerId, String key);
    @org.springframework.data.jpa.repository.Query("""
        select r from DesignConversationRevision r, DesignConversationState s
        where s.projectId = r.projectId and s.ownerUserId = :ownerId and r.ownerUserId = :ownerId
          and r.projectId in :ids and r.revisionNo = coalesce(s.savedRevision, s.workingRevision)
        """)
    List<DesignConversationRevision> historyDrafts(Integer ownerId, List<UUID> ids);
}
