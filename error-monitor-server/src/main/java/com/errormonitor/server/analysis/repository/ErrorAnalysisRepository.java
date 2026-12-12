package com.errormonitor.server.analysis.repository;

import com.errormonitor.server.analysis.AnalysisStatus;
import com.errormonitor.server.analysis.ErrorAnalysis;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ErrorAnalysisRepository extends JpaRepository<ErrorAnalysis, Long> {
    Optional<ErrorAnalysis> findByErrorEventId(Long errorEventId);

    Optional<ErrorAnalysis> findFirstByStatusOrderByIdAsc(AnalysisStatus status);

    List<ErrorAnalysis> findByStatus(AnalysisStatus status);
}
