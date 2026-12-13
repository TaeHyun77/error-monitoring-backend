package com.errormonitor.server.analysis.github;

import com.errormonitor.server.analysis.CommandRunner;
import com.errormonitor.server.analysis.CommandRunner.CommandResult;
import com.errormonitor.server.analysis.properties.GitHubProperties;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

// 분석 전에 저장소를 원격 기본 브랜치의 최신 커밋으로 맞춘다. Claude는 이 디렉터리 안만 읽을 수 있다
@Slf4j
@RequiredArgsConstructor
@Component
public class GitRepositoryManager {
    // 저장소 이름이 그대로 경로와 URL에 쓰이므로 owner/repo 형식만 허용한다 (경로 조작 방지)
    private static final Pattern REPO_PATTERN = Pattern.compile("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");
    private static final Duration GIT_TIMEOUT = Duration.ofMinutes(2);
    private static final int MAX_STDERR_LENGTH = 500;

    private final GitHubProperties properties;
    private final CommandRunner commandRunner;

    // 한쪽의 fetch/reset이 다른 쪽이 읽는 중인 파일을 바꾸지 않도록 저장소 단위로 직렬화한다
    private final Map<String, Object> repoLocks = new ConcurrentHashMap<>();

    public <T> T withCheckout(String repo, Function<Path, T> action) {
        // GitHub 저장소 이름은 대소문자를 구분하지 않아, 같은 저장소가 다른 디렉터리·락을 쓰지 않도록 소문자로 맞춘다
        String normalizedRepo = validate(repo).toLowerCase(Locale.ROOT);

        synchronized (repoLocks.computeIfAbsent(normalizedRepo, key -> new Object())) {
            Path repoDir = Path.of(properties.getCloneDir()).toAbsolutePath().normalize().resolve(normalizedRepo);
            sync(normalizedRepo, repoDir);
            return action.apply(repoDir);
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
        if (Files.isDirectory(repoDir.resolve(".git"))) {
            // 원격 HEAD를 받으면 기본 브랜치 이름(main/master)을 몰라도 된다
            git(repoDir, "fetch", "--depth", "1", "origin", "HEAD");
            git(repoDir, "reset", "--hard", "FETCH_HEAD");
            log.info("[Git] 저장소 갱신 완료 - repo: {}", repo);
            return;
        }

        try {
            Files.createDirectories(repoDir.getParent());
        } catch (IOException e) {
            throw new UncheckedIOException("clone 디렉터리 생성 실패: " + repoDir.getParent(), e);
        }
        git(repoDir.getParent(), "clone", "--depth", "1", "https://github.com/" + repo + ".git", repoDir.toString());
        log.info("[Git] 저장소 clone 완료 - repo: {}", repo);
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
