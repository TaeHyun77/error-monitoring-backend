### AI 기반 에러 분석 파이프라인
---
Spring Boot 기반 애플리케이션에서 발생하는 에러를 SDK를 통해 자동 수집하고, 중앙 Error Server에서 저장·그룹화·분석·알림까지 수행하는 통합 에러 모니터링 플랫폼입니다.

분산된 서비스 환경에서 발생하는 에러를 하나의 서버에서 통합 관리할 수 있도록 설계하였으며, Slack 실시간 알림과 AI 기반 원인 분석 기능을 통해 장애 대응 과정을 자동화하는 것을 목표로 하였습니다.

또한, 스택 트레이스와 GitHub 소스코드를 기반으로 AI가 원인 및 해결 방안을 분석하고, 향후에는 자동 코드 수정 PR 생성 기능까지 확장하는 것을 목표로 하고 있습니다.<br><br>

### 에러 감지 방식
---
SDK는 애플리케이션의 여러 지점에서 예외를 감지하며, 동일한 예외가 여러 경로에서 감지되더라도 중복 제거를 통해 한 번만 전송합니다.<br><br>

**동기 (요청 스레드) 예외**

요청을 처리하는 스레드에서는 다음과 같은 위치에서 예외를 감지합니다.

* Filter: Security 등 필터 체인에서 발생한 예외를 체인의 최외곽에서 포착합니다.
  
* Interceptor: MVC 및 컨트롤러 처리 과정에서 발생한 예외를 감지합니다.
  
* Logback Appender: log.error()로 기록된 예외를 감지합니다. 이미 Filter나 Interceptor에서 수집한 예외와 동일한 경우에는 중복 전송하지 않습니다.<br><br>


⇒ 의도된 클라이언트 오류(4xx)는 수집 대상에서 제외하며, 서버 장애를 의미하는 5xx 계열의 예외만 전송합니다.<br><br>

**비동기( 별도 스레드 ) 예외**

비동기 환경에서는 실행 방식에 따라 예외 감지 여부가 달라집니다.

* @Async의 void 메서드와 @Scheduled 작업에서 발생한 예외는 프레임워크가 ERROR 로그를 남기며, 이를 Logback Appender가 감지합니다.

* new Thread 또는 Executor.execute()로 생성한 비관리 스레드에서 발생한 예외는 전역 UncaughtExceptionHandler를 통해 감지하며, 기존에 등록된 핸들러는 그대로 유지합니다.

* 반면 CompletableFuture, ExecutorService.submit(), @Async의 Future 반환 메서드에서 발생한 예외는 Future 내부에 저장되므로 자동으로 감지되지 않습니다. 이러한 경우에는 .exceptionally(), .handle(), .whenComplete() 등으로 사용자가 직접 예외를 처리해야 합니다.<br><br>

⇒ 비관리 스레드의 예외 감지는 error-monitor.uncaught-capture-enabled=false 설정을 통해 비활성화할 수 있습니다.<br><br>


### Architecture 
---
<pre>
[각 서비스 (Spring Boot)]
        │
        │ (SDK가 에러 감지)
        ▼
[error-monitor-sdk]
        │
        │ ErrorReport (JSON)
        ▼
[error-monitor-server]
        │
        ├─ 1. DB 저장 (ErrorEvent 저장 및 그룹화)
        │
        ├─ 2. Slack 알림 (신규/재발 에러 발생 알림)
        │
        ├─ 3. AI 분석 수행 (비동기)
        │      ├─ 스택 트레이스 정제
        │      ├─ GitHub 코드 조회
        │      └─ 원인 및 해결 방법 도출
        │
        ├─ 4. 분석 결과 DB 저장
        │
        ├─ 5. 대시보드 출력
        │      ├─ 에러 목록
        │      ├─ 상세 스택 트레이스
        │      └─ AI 분석 결과
        │
        └─ 6. Slack 추가 알림
               ├─ 근본 원인 요약
               └─ 해결 방법 3가지 제공
</pre><br><br>

### 작동 흐름
---
<pre>
예외 발생
→ SDK 자동 감지
→ ErrorEvent 생성
→ fingerprint 생성
→ 비동기 전송
→ Error Server 저장
→ 에러 그룹화
→ Slack 알림
→ AI 분석 수행
→ Dashboard 표시
</pre><br><br>

### AI 분석 흐름
---
<pre>
Error 발생
→ StackTrace 수집
→ StackTrace 정제
→ GitHub 코드 조회
→ AI 분석 요청
→ 근본 원인 분석
→ 해결 방안 생성
→ Dashboard / Slack 표시
</pre><br><br>

에러 발생 → SDK 수집 → 서버 저장 → 그룹핑 → 알림 및 AI 분석 → AI 기반 조회<br><br>
