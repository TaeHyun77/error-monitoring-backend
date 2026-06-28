package com.errormonitor.server.analysis.github;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;

// GitHub 저장소의 특정 파일 내용을 가져오는 클래스
@Slf4j
@Component
public class GitHubApiClient {
    private final GitHubProperties properties;
    private final HttpClient httpClient;

    public GitHubApiClient(GitHubProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    // 깃허브 리포로부터 코드 가져오기
    public String getFileContent(String repo, String filePath, String branch) {
        try {
            // 브랜치와 리포 url 파악
            String ref = (branch != null && !branch.isBlank()) ? branch : "main";
            String encodedPath = Arrays.stream(filePath.split("/"))
                    .map(segment -> URLEncoder.encode(segment, StandardCharsets.UTF_8))
                    .reduce((a, b) -> a + "/" + b)
                    .orElse("");
            String url = String.format("https://api.github.com/repos/%s/contents/%s?ref=%s", repo, encodedPath, ref);

            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Accept", "application/vnd.github.v3.raw")
                    .header("User-Agent", "ErrorMonitor")
                    .timeout(Duration.ofSeconds(15))
                    .GET();

            // private 저장소에서는 명시적으로 토큰 값을 설정해야 함
            if (properties.getToken() != null && !properties.getToken().isBlank()) {
                requestBuilder.header("Authorization", "Bearer " + properties.getToken());
            }

            HttpResponse<String> response = httpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                String content = response.body();
                log.info("[GitHub] 파일 조회 성공 - repo: {}, path: {}", repo, filePath);
                if (content.length() > properties.getMaxFileLength()) {
                    return content.substring(0, properties.getMaxFileLength()) + "\n... (truncated)";
                }
                return content;
            } else if (response.statusCode() == 404) {
                log.warn("[GitHub] 파일 없음 - repo: {}, path: {}", repo, filePath);
                return "File not found: " + filePath;
            } else {
                log.warn("[GitHub] 조회 실패 - repo: {}, path: {}, status: {}", repo, filePath, response.statusCode());
                return "Error fetching file (HTTP " + response.statusCode() + "): " + filePath;
            }
        } catch (Exception e) {
            log.error("GitHub API 호출 실패 - repo: {}, path: {}", repo, filePath, e);
            return "Error: Failed to fetch file - " + e.getMessage();
        }
    }
}
