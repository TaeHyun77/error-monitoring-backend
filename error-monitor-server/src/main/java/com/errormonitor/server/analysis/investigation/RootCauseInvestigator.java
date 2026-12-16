package com.errormonitor.server.analysis.investigation;

import com.errormonitor.server.analysis.context.ErrorContext;
import com.errormonitor.server.analysis.properties.AnalysisProperties;
import com.errormonitor.server.analysis.usage.ClaudeUsageRecorder;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * 원인을 한 번에 추론하지 않고, 가설을 세운 뒤 가설마다 별도 검증자가 독립적으로 확인하거나 반증하게 함
 * - 한 라운드: 가설 2~3개 생성 → 가설별 검증을 병렬 실행 → 확인됨 / 반증됨 / 확인 불가
 * - 확인된 가설이 있으면 루트 분석가가 하나를 골라 심층 분석함. 가설과 일치하면 원인을 확정하고 해결책을 작성
 * - 확인된 가설이 없거나 심층 분석이 부적합 판정을 내면, 판정과 근거를 넘겨 가설을 다시 세움
 * - MAX_ROUNDS 안에 확정하지 못하면 원인 미확정으로 끝냄
 * 검증자는 가설 하나만 보므로 증상 전체를 설명하는지는 심층 분석에서 다시 확인
 * 하나의 에이전트가 처음 세운 가설에 머물러 틀린 원인을 확정하는 문제를 막기 위한 구조
 */
@Slf4j
@Component
public class RootCauseInvestigator {
    private static final int MAX_ROUNDS = 3;
    private static final int MAX_HYPOTHESES = 3;

    private final ClaudeCliClient claudeCliClient;
    private final ExecutorService verificationPool;

    public RootCauseInvestigator(ClaudeCliClient claudeCliClient, AnalysisProperties analysisProperties) {
        this.claudeCliClient = claudeCliClient;
        AtomicInteger threadNumber = new AtomicInteger();
        this.verificationPool = Executors.newFixedThreadPool(MAX_HYPOTHESES * analysisProperties.getWorkerCount(),
                task -> new Thread(task, "hypothesis-verifier-" + threadNumber.incrementAndGet()));
    }

    @PreDestroy
    public void shutdown() {
        verificationPool.shutdownNow();
    }

    // 실패로 끝나도 호출 사용량이 남도록, 사용량은 반환값이 아닌 usage에 호출마다 기록됨
    public InvestigationResult investigate(Path repoDir, ErrorContext context, ClaudeUsageRecorder usage) {
        List<HypothesisVerification> results = new ArrayList<>();
        List<RootCauseReview> reviews = new ArrayList<>();
        for (int round = 1; round <= MAX_ROUNDS; round++) {
            List<Hypothesis> hypotheses = claudeCliClient.generateHypotheses(
                    repoDir, context, round, List.copyOf(results), List.copyOf(reviews), usage);
            List<HypothesisVerification> roundResults = verifyAll(repoDir, context, round, hypotheses, usage);
            results.addAll(roundResults);
            log.info("[가설 검증] {}라운드 판정 - {}", round, roundResults.stream()
                    .map(verification -> verification.getResult().getVerdict().getLabel())
                    .collect(Collectors.joining(", ")));

            if (roundResults.stream().noneMatch(HypothesisVerification::isConfirmed)) {
                continue;
            }

            RootCauseReview review = claudeCliClient.reviewRootCause(repoDir, context, round, roundResults, usage);
            reviews.add(review);
            log.info("[가설 검증] {}라운드 심층 분석 - {}", round, review.isConsistent() ? "일치" : "부적합");
            if (review.isConsistent()) {
                JsonNode output = claudeCliClient.writeSolution(repoDir, context, review, results, usage);
                JsonNode solutions = output.path("solutions");
                return new InvestigationResult(true, output.path("rootCause").asText(),
                        solutions.toString(), recommendedTitle(solutions), results, reviews);
            }
        }
        return new InvestigationResult(false, undeterminedSummary(results, reviews), "[]", null, results, reviews);
    }

    private String recommendedTitle(JsonNode solutions) {
        for (JsonNode solution : solutions) {
            if (solution.path("recommended").asBoolean()) {
                return solution.path("title").asText();
            }
        }
        return null;
    }

    // 검증자 하나의 실패(시간 초과 등)는 그 가설만 확인 불가로 두고, 모두 실패하면 판단 근거가 없어 분석을 실패시킴
    private List<HypothesisVerification> verifyAll(Path repoDir, ErrorContext context, int round,
                                                   List<Hypothesis> hypotheses, ClaudeUsageRecorder usage) {
        List<Future<VerificationResult>> futures = hypotheses.stream()
                .map(hypothesis -> verificationPool.submit(
                        () -> claudeCliClient.verifyHypothesis(repoDir, context, round, hypothesis, usage)))
                .toList();

        List<HypothesisVerification> results = new ArrayList<>();
        int failed = 0;
        Throwable lastFailure = null;
        for (int i = 0; i < hypotheses.size(); i++) {
            VerificationResult result;
            try {
                result = futures.get(i).get();
            } catch (ExecutionException e) {
                failed++;
                lastFailure = e.getCause();
                log.warn("[가설 검증] {}라운드 {}번째 가설 검증 실패 - 확인 불가로 처리합니다", round, i + 1, e.getCause());
                result = new VerificationResult(Verdict.UNVERIFIABLE,
                        "검증 실행 실패: " + e.getCause().getMessage(), "검증자를 실행하지 못해 판단하지 않았습니다.");
            } catch (InterruptedException e) {
                futures.forEach(future -> future.cancel(true));
                Thread.currentThread().interrupt();
                throw new IllegalStateException("가설 검증 대기 중 인터럽트 발생", e);
            }
            results.add(new HypothesisVerification(round, hypotheses.get(i), result));
        }

        if (failed == hypotheses.size()) {
            throw new IllegalStateException(round + "라운드 가설 " + failed + "개의 검증이 모두 실패했습니다.", lastFailure);
        }
        return results;
    }

    private String undeterminedSummary(List<HypothesisVerification> results, List<RootCauseReview> reviews) {
        StringBuilder sb = new StringBuilder("원인 미확정 - ")
                .append(MAX_ROUNDS).append("라운드 동안 검토한 가설 ").append(results.size())
                .append("개 중 검증과 심층 분석을 모두 통과한 가설이 없습니다.\n");
        results.forEach(verification -> sb.append("\n- [")
                .append(verification.getResult().getVerdict().getLabel())
                .append("] ")
                .append(verification.getHypothesis().getStatement()));
        reviews.forEach(review -> sb.append("\n\n심층 분석 부적합 (").append(review.getRound()).append("라운드): ")
                .append(review.getMismatchReason()));
        return sb.toString();
    }

    // causeConfirmed가 false면 solutions는 빈 배열이고 recommendedSolution은 null이다
    @Getter
    @RequiredArgsConstructor
    public static class InvestigationResult {
        private final boolean causeConfirmed;
        private final String rootCause;
        private final String solutions;
        // 결과 알림에 넣는 추천 해결책 제목
        private final String recommendedSolution;
        private final List<HypothesisVerification> verifications;
        private final List<RootCauseReview> reviews;
    }
}
