# 동작 플로우

1. `com.errormonitor.sdk.capture.channel`의 4개 채널이 에러/예외를 감지합니다.
   - FilterExceptionCaptureFilter : 서블릿 필터 ( 4xx 제외 후 재던짐 )
   - ExceptionInterceptor : Spring MVC 인터셉터 ( afterCompletion, 4xx 제외 )
   - LogbackErrorAppender : log.error 로그 채널 ( ERROR 레벨만, SDK 자기 로그 제외 )
   - UncaughtExceptionCaptor : JVM 전역 미처리 예외 채널 ( Error는 제외, 기존 핸들러 체이닝 )

2. 감지된 예외는 `ErrorCaptor.captureException()`으로 전달됩니다.
   - ignoreExceptions 대상이면 무시
   - WeakHashMap 기반으로 동일 예외 객체의 중복 캡처 방지
   - 예외를 ErrorEvent로 가공 ( 스택 트레이스 파싱, 핑거프린트 생성, 요청 컨텍스트 수집 시 민감정보 필터링 )

3. 가공된 `ErrorEvent`는 전용 데몬 스레드 풀( ThreadPoolExecutor )에 ErrorSendTask로 비동기 전송됩니다.

4. `ErrorSendTask`가 `HttpErrorTransport.send()`로 에러 서버에 전송합니다.
   - 전송 실패(4xx/5xx) 시 → FileBackupTransport가 JSON 파일로 로컬 백업
   - 큐 포화로 reject 시 → BackupOnRejectHandler가 즉시 백업

5. `BackupReplayScheduler`가 주기적으로 백업 파일을 읽어 재전송합니다.
   - 성공 → 백업 파일 삭제
   - 4xx → dead-letter 디렉토리로 이동
   - 5xx → 배치 중단, 다음 주기에 재시도

