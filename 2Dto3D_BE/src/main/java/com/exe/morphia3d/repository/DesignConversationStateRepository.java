package com.exe.morphia3d.repository;

import com.exe.morphia3d.entity.DesignConversationState;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface DesignConversationStateRepository extends JpaRepository<DesignConversationState, UUID> {
    List<DesignConversationState> findByOwnerUserIdAndProjectIdIn(Integer ownerId, Collection<UUID> projectIds);
    Optional<DesignConversationState> findByProjectIdAndOwnerUserId(UUID projectId, Integer ownerId);
}
