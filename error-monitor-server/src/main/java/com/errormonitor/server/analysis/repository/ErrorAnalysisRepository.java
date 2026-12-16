package com.errormonitor.server.analysis.repository;

import com.errormonitor.server.analysis.AnalysisStatus;
import com.errormonitor.server.analysis.ErrorAnalysis;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ErrorAnalysisRepository extends JpaRepository<ErrorAnalysis, Long> {
    Optional<ErrorAnalysis> findByErrorEventId(Long errorEventId);

    Optional<ErrorAnalysis> findFirstByStatusOrderByIdAsc(AnalysisStatus status);

    List<ErrorAnalysis> findByStatus(AnalysisStatus status);

    // 상태가 expected일 때만 바꾸고 바뀐 행 수를 돌려준다. 여러 워커가 같은 건을 꺼내려 할 때 한쪽만 1을 받는다
    // 벌크 UPDATE는 Auditing을 거치지 않아 modifiedAt을 직접 넣는다
    @Modifying
    @Query("update ErrorAnalysis a set a.status = :next, a.modifiedAt = :now where a.id = :id and a.status = :expected")
    int updateStatusIf(@Param("id") Long id, @Param("expected") AnalysisStatus expected,
                       @Param("next") AnalysisStatus next, @Param("now") LocalDateTime now);
}
