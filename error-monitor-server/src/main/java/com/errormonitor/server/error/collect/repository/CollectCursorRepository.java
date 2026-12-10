package com.errormonitor.server.error.collect.repository;

import com.errormonitor.server.error.collect.CollectCursor;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CollectCursorRepository extends JpaRepository<CollectCursor, String> {
}
