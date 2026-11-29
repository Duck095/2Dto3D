package com.exe.morphia3d.repository;

import com.exe.morphia3d.entity.DesignConversationInput;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface DesignConversationInputRepository extends JpaRepository<DesignConversationInput, UUID> {
    List<DesignConversationInput> findByRevisionIdAndOwnerUserIdOrderByInputOrder(UUID revisionId, Integer ownerId);
    Optional<DesignConversationInput> findByIdAndProjectIdAndOwnerUserId(UUID id, UUID projectId, Integer ownerId);
}
