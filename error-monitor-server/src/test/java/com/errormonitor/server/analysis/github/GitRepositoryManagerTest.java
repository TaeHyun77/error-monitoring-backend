package com.errormonitor.server.analysis.github;

import com.errormonitor.server.analysis.command.CommandRunner;
import com.errormonitor.server.analysis.properties.GitHubProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 실제 git으로 확인한다. GitHub 대신 로컬 저장소를 origin으로 둔 clone을 미리 만들어 fetch만 일어나게 한다
class GitRepositoryManagerTest {
    private static final String REPO = "owner/repo";

    @TempDir
    Path root;

    private Path origin;
    private Path repoDir;
    private GitRepositoryManager manager;

    @BeforeEach
    void setUp() throws Exception {
        origin = root.resolve("origin");
        Files.createDirectories(origin);
        git(origin, "init", "-b", "main");
        commit("README.md", "v1");

        Path cloneDir = root.resolve("clones");
        repoDir = cloneDir.resolve(REPO);
        Files.createDirectories(repoDir.getParent());
        git(root, "clone", "--depth", "1", "file://" + origin, repoDir.toString());

        GitHubProperties properties = new GitHubProperties();
        properties.setCloneDir(cloneDir.toString());
        manager = new GitRepositoryManager(properties, new CommandRunner());
    }

    // 락이 분석까지 감싸면 두 번째 분석은 첫 번째가 끝날 때까지 들어오지 못해 대기가 시간 초과로 끝난다
    @Test
    void 같은_저장소의_분석_두_건이_서로를_기다리지_않고_각자의_폴더에서_동시에_실행된다() throws Exception {
        CountDownLatch bothInside = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Path>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> manager.withCheckout(REPO, worktree -> {
                    bothInside.countDown();
                    try {
                        assertThat(bothInside.await(10, TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    assertThat(worktree.resolve("README.md")).hasContent("v1");
                    return worktree;
                })));
            }

            Path first = results.get(0).get(20, TimeUnit.SECONDS);
            Path second = results.get(1).get(20, TimeUnit.SECONDS);
            assertThat(first).isNotEqualTo(second);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 분석이_끝나면_worktree_폴더와_git_기록을_지운다() throws Exception {
        Path worktree = manager.withCheckout(REPO, dir -> dir);

        assertThat(worktree).doesNotExist();
        assertThat(git(repoDir, "worktree", "list").lines()).hasSize(1);
    }

    @Test
    void 분석이_실패해도_worktree를_지운다() {
        List<Path> used = new ArrayList<>();

        assertThatThrownBy(() -> manager.withCheckout(REPO, dir -> {
            used.add(dir);
            throw new IllegalStateException("분석 실패");
        })).hasMessage("분석 실패");

        assertThat(used).hasSize(1);
        assertThat(used.get(0)).doesNotExist();
    }

    @Test
    void 매_분석은_원격의_최신_커밋으로_꺼낸다() throws Exception {
        manager.withCheckout(REPO, dir -> dir);
        commit("README.md", "v2");

        String content = manager.withCheckout(REPO, dir -> read(dir.resolve("README.md")));

        assertThat(content).isEqualTo("v2");
    }

    @Test
    void 기동_시_이전_실행에서_남은_worktree_폴더를_지운다() throws Exception {
        Path leftover = root.resolve("clones/.worktrees/owner/repo/stale");
        Files.createDirectories(leftover);
        Files.writeString(leftover.resolve("file.txt"), "x");

        manager.removeLeftoverWorktrees();

        assertThat(root.resolve("clones/.worktrees")).doesNotExist();
        assertThat(repoDir).exists();
    }

    private void commit(String file, String content) throws Exception {
        Files.writeString(origin.resolve(file), content);
        git(origin, "add", file);
        git(origin, "-c", "user.name=test", "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false",
                "commit", "-m", content);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String git(Path dir, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).as("git %s: %s", args, output).isZero();
        return output;
    }
}
