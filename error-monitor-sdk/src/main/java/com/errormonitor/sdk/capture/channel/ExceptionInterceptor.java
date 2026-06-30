package com.errormonitor.sdk.capture.channel;

import com.errormonitor.sdk.capture.ErrorCaptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;

// 2. Spring MVC 인터셉터 채널
@RequiredArgsConstructor
public class ExceptionInterceptor implements HandlerInterceptor {
    private static final String DISPATCHER_EXCEPTION_ATTR = "org.springframework.web.servlet.DispatcherServlet.EXCEPTION";
    private final ErrorCaptor errorCaptor;
    private final List<String> ignoreUrls;

    @Override
    public void afterCompletion(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception ex
    ) {
        // ignoreUrls 체크
        String requestUri = request.getRequestURI();
        if (ignoreUrls.stream().anyMatch(requestUri::startsWith)) {
            return;
        }

        Exception exception = ex;

        if (exception == null) {
            Object attr = request.getAttribute(DISPATCHER_EXCEPTION_ATTR);
            if (attr instanceof Exception) {
                exception = (Exception) attr;
            }
        }

        if (exception != null) {
            // 4xx 제외
            if (response.getStatus() >= 400 && response.getStatus() < 500) return;
            if (HttpStatusExceptionUtils.is4xxException(exception)) return;

            errorCaptor.captureException(exception, request);
        }
    }
}
