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
ERROR 로그 기록 → Loki 주기 조회(1분) → ErrorEvent 저장 → Fingerprint로 에러 그룹화 → 그룹 상태와 쿨다운으로 Slack 알림 판단 (새 그룹, 재발이면 AI 분석 예약) → Dashboard 표시
</pre><br>

**AI 분석 흐름**

<pre>
워커가 PENDING 분석 선점 → StackTrace 정제·같은 요청 로그 조회 → 저장소 최신 커밋을 분석 전용 worktree로 꺼냄 → 가설 생성·병렬 검증·심층 분석 (최대 3라운드) → 원인·해결 방안과 Claude 사용량 저장 → Dashboard 표시 / Slack 결과 알림
</pre><br>

**AI에 전달하는 정보**

AI는 전달받은 정보와 clone한 저장소 코드만 볼 수 있으므로, 런타임 정보는 서버가 빠짐없이 넘겨야 합니다.

| 항목 | 내용 |
|---|---|
| 에러 정보 | 서비스, 로그 레벨, 로거, 예외 타입(예외 없이 남긴 로그는 "없음"), 메시지, errorCode, 요청 메서드와 URI |
| 스택 트레이스 | 30줄을 넘으면 예외 블록마다 앱 패키지(`monitor.projects[].app-package`) 프레임을 우선해 5개만 남김 |
| 같은 요청의 로그 | 같은 requestId로 **모든 서비스**가 남긴 WARN/ERROR 로그 (발생 5분 전 ~ 1분 후, 최대 20건, 에러 자신의 줄은 제외) |
| 소스 코드 | GitHub 저장소 기본 브랜치의 최신 커밋을 분석마다 전용 worktree로 꺼내고, AI가 Read·Grep·Glob으로 직접 탐색 |

* 같은 요청의 로그에 에러가 난 서비스 자신의 로그도 포함하는 이유는, 서킷 OPEN처럼 원인이 같은 서비스의 직전 호출 실패 로그에 있는 경우가 있기 때문입니다.<br><br>

### 분석 실행 방식
---
AI 분석은 한 건에 수 분이 걸리므로, 예약된 분석(PENDING)을 여러 워커가 나눠 동시에 실행합니다.<br><br>

**동시 실행**

| 설정 | 기본값 | 환경변수 | 설명 |
|---|---|---|---|
| `analysis.worker-count` | 2 | `ANALYSIS_WORKER_COUNT` | 동시에 실행할 분석 수 |
| `analysis.poll-interval` | 5초 | `ANALYSIS_POLL_INTERVAL` | 할 일이 없는 워커가 PENDING을 다시 확인하는 간격 |

* 워커는 PENDING을 조건부 UPDATE(`PENDING`일 때만 `IN_PROGRESS`로 변경)로 선점하므로, 여러 워커가 같은 분석을 동시에 꺼내도 한 워커만 실행합니다.
  
* 같은 저장소의 분석도 분석마다 별도 worktree를 쓰므로 서로의 파일을 바꾸지 않습니다. 저장소는 한 번 clone한 뒤 fetch만 반복하고, worktree는 분석이 끝나면 지웁니다.
  
* 분석 한 건은 가설 검증에서 Claude CLI를 최대 3개까지 동시에 실행합니다. 워커 수를 늘릴 때는 구독 사용량 한도와 서버 메모리를 함께 고려해야 합니다.<br><br>

**Claude 사용량과 결과 알림**

* CLI 호출마다 단계, 라운드, 토큰(캐시 읽기·쓰기 포함), 비용, 소요 시간을 기록하고 분석 상세 화면에 호출별 표와 합계로 보여 줍니다. 실패한 분석도 그때까지 쓴 사용량을 남깁니다.
  
* 비용은 API 정가로 환산한 값이라 구독 요금제의 실제 청구액과 다릅니다. 사용량은 분석이 끝날 때 저장하므로, 분석 도중 서버가 재시작되면 그 건의 사용량은 남지 않습니다.
  
* 분석이 끝나거나 실패하면 Slack으로 결과를 알립니다. 알림에는 원인, 추천 해결책, 가설 판정 수, 사용량, 소요 시간이 담기며, 해결책 본문과 가설 내용은 Dashboard에서 확인합니다.
  
* 분석 한 건이 CLI를 여러 번 호출하므로 기본 모델은 `claude-sonnet-5-5`입니다. 환경변수 `CLAUDE_MODEL`로 바꿀 수 있습니다.<br><br>

### 에러 그룹화
---
같은 원인의 에러를 하나의 그룹(ErrorGroup)으로 묶고, 알림과 AI 자동 분석은 에러 한 건이 아니라 **그룹 단위**로 판단합니다. 같은 에러가 반복되면 이벤트는 모두 저장하지만 알림은 쿨다운 간격으로만 보내므로, 알림 폭주와 같은 원인의 중복 분석을 막습니다.<br><br>

**그룹 기준 (Fingerprint)**

아래 값을 이어 붙여 SHA-256으로 해시하고, 값이 같으면 같은 그룹으로 봅니다.

| 기준 | 출처 | 예시 |
|---|---|---|
| 프로젝트, 서비스 | 설정값, Loki `service` 라벨 | `ecommerce`, `payment-service` |
| 예외 타입 | 스택 트레이스 첫 줄 (없으면 errorCode, 로거 이름) | `java.lang.IllegalStateException` |
| 원인 예외 | 들여쓰기 없는 마지막 `Caused by:` | `java.net.ConnectException` |
| 발생 위치 | 첫 앱 코드 프레임의 클래스.메서드 (없으면 로거 이름), gateway 로그는 대상 하위 서비스(`route`)를 덧붙임 | `PaymentService.approve`, `RoutingLogFilter@member-service` |
| 정규화 메시지 | 스택과 errorCode가 모두 없을 때만, 메시지 앞 200자 | `[서킷] paymentService 상태 변경 CLOSED -> OPEN 실패율=?` |

* 줄 번호와 람다 번호(`lambda$approve$0`의 `$0`)는 코드 수정이나 배포 때마다 바뀌므로 기준에서 제외합니다.
  
* 메시지는 요청마다 다른 값(주문번호 등)이 섞이므로 기본적으로 제외합니다. 스택과 errorCode가 없는 로그만 같은 클래스가 남긴 다른 문제를 구분하기 위해 사용하며, `key=값`의 값, UUID, 긴 16진수, 숫자는 `?`로 바꿉니다.
  
* 원인 예외는 예외를 감싸서 다시 던질 때 원인이 다른 에러가 한 그룹이 되지 않도록 바깥 예외와 함께 사용합니다.<br><br>

⇒ 같은 메서드 안에서 원인이 다른 같은 종류의 예외는 한 그룹으로 묶입니다. 그룹을 잘게 나누면 알림이 늘어나므로, 반복에 강한 기준을 우선했습니다.<br><br>

**알림 정책**

그룹은 `OPEN`(기본), `RESOLVED`(해결됨), `IGNORED`(무시됨) 상태를 가지며, 에러가 들어올 때 상태와 쿨다운으로 알림을 정합니다.

| 상황 | Slack 알림 | AI 분석 |
|---|---|---|
| 새 그룹 | 새 에러 발생 | 예약 |
| `RESOLVED` 그룹에 새 에러 (재발) | 해결된 에러 재발 (쿨다운 무시, 그룹은 `OPEN`으로 전환) | 다시 예약 |
| `OPEN` 그룹, 마지막 알림 후 쿨다운이 지남 | 에러 계속 발생 + 지난 알림 이후 건수 | 없음 |
| `OPEN` 그룹, 쿨다운 안 | 없음 (저장만) | 없음 |
| `IGNORED` 그룹 | 없음 (저장만) | 없음 |

* 쿨다운은 `collector.alert-cooldown`(기본 1시간, 환경변수 `COLLECTOR_ALERT_COOLDOWN`)으로 설정합니다.
  
* 쿨다운은 서버 시각이 아니라 **로그 발생 시각** 기준입니다. 서버 재시작 후 밀린 로그를 따라잡을 때 알림이 몰리지 않습니다.
  
* 별도의 휴면 기간은 두지 않습니다. 잠잠하던 에러가 다시 나면 쿨다운이 지나 있으므로 다시 알림이 갑니다.<br><br>

**그룹 상태 변경**

Slack 알림의 그룹 ID(또는 이벤트 조회 응답의 `errorGroupId`)로 상태를 바꿉니다.

```bash
# 수정 배포 후 해결됨으로 표시 → 다시 발생하면 재발 알림과 AI 재분석
curl -X PATCH http://localhost:8090/api/error-groups/{groupId}/status \
  -H 'Content-Type: application/json' -d '{"status": "RESOLVED"}'

# 원인을 알고 있어 알림만 끄고 싶을 때 (이벤트는 계속 저장)
curl -X PATCH http://localhost:8090/api/error-groups/{groupId}/status \
  -H 'Content-Type: application/json' -d '{"status": "IGNORED"}'
```
<br>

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
