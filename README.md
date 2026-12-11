### AI 기반 에러 분석 파이프라인
---
Spring Boot 기반 애플리케이션에서 발생하는 에러를 SDK를 통해 자동 수집하고, 중앙 Error Server에서 저장·그룹화·분석·알림까지 수행하는 통합 에러 모니터링 플랫폼입니다.

분산된 서비스 환경에서 발생하는 에러를 하나의 서버에서 통합 관리할 수 있도록 설계하였으며, Slack 실시간 알림과 AI 기반 원인 분석 기능을 통해 장애 대응 과정을 자동화하는 것을 목표로 하였습니다.

또한, 스택 트레이스와 GitHub 소스코드를 기반으로 AI가 원인 및 해결 방안을 분석하고, 향후에는 자동 코드 수정 PR 생성 기능까지 확장하는 것을 목표로 하고 있습니다.<br><br>

### 기술 스택
---
Backend : Java, Spring Boot, Spring Security, Spring Data JPA, Spring AOP

Database : PostgreSQL

AI : Claude Code CLI

Infra : Docker, Docker Compose

ETC : GitHub API, Slack API, LLM API 연동<br><br>

### 아키텍처
---
<img width="1862" height="788" alt="image" src="https://github.com/user-attachments/assets/d34cad8e-4622-4a5b-859d-222ddc38ce7c" />


**동작 흐름**

<pre>
ERROR 로그 기록 → Loki 주기 조회(1분) → ErrorEvent 저장 → Fingerprint로 에러 그룹화 → 새 그룹이면 Slack 알림 + AI 분석 예약 → Dashboard 표시
</pre><br>

**AI 분석 흐름**

<pre>
StackTrace 수집 → StackTrace 정제 → GitHub 코드 조회 → AI 분석 요청 → 근본 원인 분석 → 해결 방안 생성 → Dashboard / Slack 알림
</pre><br>

### 에러 그룹화
---
같은 원인의 에러를 하나의 그룹(ErrorGroup)으로 묶고, **그룹이 처음 생길 때만** Slack 알림과 AI 자동 분석을 수행합니다. 같은 에러가 반복되면 이벤트는 모두 저장하지만 알림과 분석은 다시 만들지 않으므로, 알림 폭주와 하루 분석 상한 소진을 막습니다.<br><br>

**그룹 기준 (Fingerprint)**

아래 값을 이어 붙여 SHA-256으로 해시하고, 값이 같으면 같은 그룹으로 봅니다.

| 기준 | 출처 | 예시 |
|---|---|---|
| 프로젝트, 서비스 | 설정값, Loki `service` 라벨 | `ecommerce`, `payment-service` |
| 예외 타입 | 스택 트레이스 첫 줄 (없으면 errorCode, 로거 이름) | `java.lang.IllegalStateException` |
| 원인 예외 | 들여쓰기 없는 마지막 `Caused by:` | `java.net.ConnectException` |
| 발생 위치 | 첫 앱 코드 프레임의 클래스.메서드 (없으면 로거 이름) | `PaymentService.approve` |
| 정규화 메시지 | 스택과 errorCode가 모두 없을 때만, 메시지 앞 200자 | `[서킷] paymentService 상태 변경 CLOSED -> OPEN 실패율=?` |

* 줄 번호와 람다 번호(`lambda$approve$0`의 `$0`)는 코드 수정이나 배포 때마다 바뀌므로 기준에서 제외합니다.
  
* 메시지는 요청마다 다른 값(주문번호 등)이 섞이므로 기본적으로 제외합니다. 스택과 errorCode가 없는 로그만 같은 클래스가 남긴 다른 문제를 구분하기 위해 사용하며, `key=값`의 값, UUID, 긴 16진수, 숫자는 `?`로 바꿉니다.
  
* 원인 예외는 예외를 감싸서 다시 던질 때 원인이 다른 에러가 한 그룹이 되지 않도록 바깥 예외와 함께 사용합니다.<br><br>

⇒ 같은 메서드 안에서 원인이 다른 같은 종류의 예외는 한 그룹으로 묶입니다. 그룹을 잘게 나누면 알림이 늘어나므로, 반복에 강한 기준을 우선했습니다.<br><br>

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
