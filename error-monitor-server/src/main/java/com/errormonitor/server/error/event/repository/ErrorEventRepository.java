package com.errormonitor.server.error.event.repository;

import com.errormonitor.server.error.event.ErrorEvent;
import com.errormonitor.server.error.group.ErrorGroup;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface ErrorEventRepository extends JpaRepository<ErrorEvent, Long> {
    List<ErrorEvent> findByProjectIdOrderByCreatedAtDesc(String projectId);

    boolean existsByLogKey(String logKey);

    long countByErrorGroup(ErrorGroup errorGroup);

    long countByErrorGroupAndOccurredAtGreaterThan(ErrorGroup errorGroup, LocalDateTime occurredAt);
}
