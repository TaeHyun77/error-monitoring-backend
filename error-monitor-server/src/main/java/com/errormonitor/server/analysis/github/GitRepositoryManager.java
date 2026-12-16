package com.errormonitor.server.analysis.github;

import com.errormonitor.server.analysis.command.CommandRunner;
import com.errormonitor.server.analysis.command.CommandRunner.CommandResult;
import com.errormonitor.server.analysis.properties.GitHubProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 분석마다 원격 기본 브랜치의 최신 커밋을 전용 worktree 폴더에 꺼냄
 * - 저장소(clone-dir/owner/repo)는 한 번 clone해 두고 fetch만 반복 / worktree는 그 .git 데이터를 공유
 * - 분석마다 폴더가 따로라 같은 저장소의 분석도 서로의 파일을 바꾸지 않고 동시에 진행
 * - .git을 바꾸는 작업(clone, fetch, worktree 추가와 삭제)만 저장소 단위 락으로 직렬화하고, 분석 자체는 락 밖에서 실행
 */
@Slf4j
@RequiredArgsConstructor
@Component
public class GitRepositoryManager {
    // 저장소 이름이 그대로 경로와 URL에 쓰이므로 owner/repo 형식만 허용한다 (경로 조작 방지)
    private static final Pattern REPO_PATTERN = Pattern.compile("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");
    private static final Duration GIT_TIMEOUT = Duration.ofMinutes(2);
    private static final int MAX_STDERR_LENGTH = 500;
    // GitHub 사용자명은 점으로 시작할 수 없어 저장소 디렉터리(owner/repo)와 겹치지 않는다
    private static final String WORKTREES_DIR = ".worktrees";

    private final GitHubProperties properties;
    private final CommandRunner commandRunner;

    private final Map<String, Object> repoLocks = new ConcurrentHashMap<>();

    // 분석 중 서버가 내려가 남은 worktree 폴더를 지운다. git 쪽 기록은 다음 worktree 추가 전 prune이 정리
    // 분석 워커가 시작되기 전(@PostConstruct)이라 사용 중인 폴더는 없음
    @PostConstruct
    public void removeLeftoverWorktrees() {
        Path worktreesDir = worktreesRoot();
        if (!Files.exists(worktreesDir)) {
            return;
        }
        // 하위 경로부터 지우도록 역순으로 정렬한다
        try (Stream<Path> paths = Files.walk(worktreesDir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(GitRepositoryManager::delete);
            log.info("[Git] 이전 실행에서 남은 worktree 정리 - {}", worktreesDir);
        } catch (IOException | UncheckedIOException e) {
            // 남은 폴더는 디스크만 차지하고 분석에는 영향이 없어 기동을 막지 않는다
            log.warn("[Git] 남은 worktree 정리 실패 - {}", worktreesDir, e);
        }
    }

    public <T> T withCheckout(String repo, Function<Path, T> action) {
        String normalizedRepo = validate(repo).toLowerCase(Locale.ROOT);
        Path repoDir = cloneRoot().resolve(normalizedRepo);
        Path worktree = worktreesRoot().resolve(normalizedRepo).resolve(UUID.randomUUID().toString());
        Object lock = repoLocks.computeIfAbsent(normalizedRepo, key -> new Object());

        synchronized (lock) {
            sync(normalizedRepo, repoDir);
            addWorktree(repoDir, worktree);
        }
        try {
            return action.apply(worktree);
        } finally {
            synchronized (lock) {
                removeWorktree(repoDir, worktree);
            }
        }
    }

    private String validate(String repo) {
        String trimmed = repo == null ? "" : repo.trim();
        boolean hasDotSegment = List.of(trimmed.split("/")).stream()
                .anyMatch(segment -> segment.equals(".") || segment.equals(".."));

        if (!REPO_PATTERN.matcher(trimmed).matches() || hasDotSegment) {
            throw new IllegalArgumentException("GitHub 저장소 형식이 올바르지 않습니다 (owner/repo): " + repo);
        }
        return trimmed;
    }

    private void sync(String repo, Path repoDir) {
        if (!Files.isDirectory(repoDir.resolve(".git"))) {
            createDirectories(repoDir.getParent());
            git(repoDir.getParent(), "clone", "--depth", "1", "https://github.com/" + repo + ".git", repoDir.toString());
            log.info("[Git] 저장소 clone 완료 - repo: {}", repo);
        }
        // 원격 HEAD를 받으면 기본 브랜치 이름(main/master)을 몰라도 된다. 결과 커밋은 FETCH_HEAD에 남는다
        git(repoDir, "fetch", "--depth", "1", "origin", "HEAD");
    }

    // 같은 커밋을 여러 worktree에 꺼낼 수 있도록 브랜치 없이(--detach) 꺼냄
    private void addWorktree(Path repoDir, Path worktree) {
        // 서버가 분석 중 내려가 폴더만 지워진 worktree의 기록을 정리한다
        git(repoDir, "worktree", "prune");
        createDirectories(worktree.getParent());
        git(repoDir, "worktree", "add", "--detach", worktree.toString(), "FETCH_HEAD");
    }

    private void removeWorktree(Path repoDir, Path worktree) {
        try {
            git(repoDir, "worktree", "remove", "--force", worktree.toString());
        } catch (RuntimeException e) {
            log.warn("[Git] worktree 삭제 실패 - 다음 기동 때 정리합니다. worktree: {}", worktree, e);
        }
    }

    private Path cloneRoot() {
        return Path.of(properties.getCloneDir()).toAbsolutePath().normalize();
    }

    private Path worktreesRoot() {
        return cloneRoot().resolve(WORKTREES_DIR);
    }

    private static void delete(Path path) {
        try {
            Files.delete(path);
        } catch (IOException e) {
            throw new UncheckedIOException("삭제 실패: " + path, e);
        }
    }

    private void createDirectories(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException("디렉터리 생성 실패: " + dir, e);
        }
    }

    private void git(Path workDir, String... args) {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));

        CommandResult result = commandRunner.run(command, workDir, gitEnv(), null, GIT_TIMEOUT);
        if (result.getExitCode() != 0) {
            throw new IllegalStateException("git " + args[0] + " 실패: " + abbreviate(result.getStderr().trim()));
        }
    }

    private Map<String, String> gitEnv() {
        Map<String, String> env = new HashMap<>();
        // 인증 실패 시 자격 증명 입력을 기다리며 멈추지 않게 한다
        env.put("GIT_TERMINAL_PROMPT", "0");

        String token = properties.getToken();
        if (token != null && !token.isBlank()) {
            // 토큰이 clone URL이나 .git/config에 남지 않도록 환경변수 설정으로 요청 헤더에만 넣는다 (git 2.31 이상)
            String credential = Base64.getEncoder()
                    .encodeToString(("x-access-token:" + token).getBytes(StandardCharsets.UTF_8));
            env.put("GIT_CONFIG_COUNT", "1");
            env.put("GIT_CONFIG_KEY_0", "http.https://github.com/.extraheader");
            env.put("GIT_CONFIG_VALUE_0", "AUTHORIZATION: basic " + credential);
        }
        return env;
    }

    private String abbreviate(String text) {
        return text.length() > MAX_STDERR_LENGTH ? text.substring(0, MAX_STDERR_LENGTH) + "..." : text;
    }
}
