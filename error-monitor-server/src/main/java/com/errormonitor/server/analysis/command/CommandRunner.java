package com.errormonitor.server.analysis.command;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

// git과 claude 같은 프로그램을 실행하여 결과(종료 코드, 출력)를 받아오는 클래스
@Slf4j
@Component
public class CommandRunner {
    public CommandResult run(
            List<String> command,
            Path workDir,
            Map<String, String> env,
            String stdin,
            Duration timeout
    ) {
        Path stdoutFile = null;
        Path stderrFile = null;
        Process process = null;

        try {
            stdoutFile = Files.createTempFile("error-monitor-cmd-out", ".log");
            stderrFile = Files.createTempFile("error-monitor-cmd-err", ".log");

            ProcessBuilder builder = new ProcessBuilder(command)
                    .directory(workDir.toFile())
                    .redirectOutput(stdoutFile.toFile())
                    .redirectError(stderrFile.toFile());
            builder.environment().putAll(env);

            process = builder.start();
            writeStdin(process, stdin);

            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException(command.get(0) + " 실행 시간 초과 (" + timeout.toSeconds() + "초)");
            }

            return new CommandResult(
                    process.exitValue(),
                    Files.readString(stdoutFile, StandardCharsets.UTF_8),
                    Files.readString(stderrFile, StandardCharsets.UTF_8)
            );
        } catch (IOException e) {
            throw new UncheckedIOException(command.get(0) + " 실행 실패: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(command.get(0) + " 실행 중 인터럽트 발생", e);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            deleteQuietly(stdoutFile);
            deleteQuietly(stderrFile);
        }
    }

    // 프로세스가 입력을 읽기 전에 끝나면 쓰기가 실패할 수 있어, 실패 원인은 종료 코드와 stderr로 판단
    private void writeStdin(Process process, String stdin) {
        try (OutputStream in = process.getOutputStream()) {
            if (stdin != null) {
                in.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            log.warn("프로세스 표준 입력 쓰기 실패 - 종료 코드와 stderr로 원인을 확인합니다", e);
        }
    }

    private void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("임시 파일 삭제 실패 - {}", file, e);
        }
    }

    @Getter
    @RequiredArgsConstructor
    public static class CommandResult {
        private final int exitCode;
        private final String stdout;
        private final String stderr;
    }
}
