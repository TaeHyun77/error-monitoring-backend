package com.errormonitor.sdk.capture.channel;

import com.errormonitor.sdk.capture.ErrorCaptor;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

// 1. 서블릿 필터 채널
@RequiredArgsConstructor
public class FilterExceptionCaptureFilter extends OncePerRequestFilter {
    private final ErrorCaptor errorCaptor;
    private final List<String> ignoreUrls;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            filterChain.doFilter(request, response);

        // 4xx가 아니면 captureException(e, request) 호출 후 throw e로 재던짐
        } catch (RuntimeException e) {
            if (!HttpStatusExceptionUtils.is4xxException(e)) {
                errorCaptor.captureException(e, request);
            }
            throw e;
        } catch (IOException | ServletException e) {
            if (!HttpStatusExceptionUtils.is4xxException(e)) {
                errorCaptor.captureException((Exception) e, request);
            }
            throw e;
        }
    }
}
