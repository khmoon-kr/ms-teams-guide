# `teams-notify` — MS Teams 알림·서명 링크 Java 17 라이브러리 & 데모 콘솔

어떤 Java 17 / Spring Boot 3 서비스에서든 바로 가져다 쓸 수 있는 **범용 MS Teams 알림 전송 · 듀얼 웹훅 · 6종 멀티 포맷 조립 · `HMAC-SHA256` 서명 링크 검증 라이브러리(`TeamsNotifier`)**와, 이를 빌링(결제) 운영 시나리오로 검증하는 **데모 콘솔(`teams-demo-app`)** 멀티 모듈 프로젝트입니다.

> **사내 공용 라이브러리 개발·기여 기준**: [10대 필수 기준 및 감사 체크리스트 (`./docs/CODING_RULES.md`)](./docs/CODING_RULES.md)

## 목차

- **[Part 1. 라이브러리 소개 및 연동 가이드 (`teams-core` / `teams-spring-boot-starter`)](#part-1-라이브러리-소개-및-연동-가이드)**
  - [1. 멀티 모듈 아키텍처](#1-멀티-모듈-아키텍처)
  - [2. `HMAC-SHA256` 서명 링크 유입 검증 원리](#2-hmac-sha256-서명-링크-유입-검증-원리)
  - [3. 5분 빠른 시작 (Quick Start)](#3-5분-빠른-시작-quick-start)
  - [4. 설정 프로퍼티(`teams.*`) & 핵심 API 레퍼런스](#4-설정-프로퍼티teams--핵심-api-레퍼런스)
- **[Part 2. 검증용 데모 콘솔 & REST API 가이드 (`teams-demo-app`)](#part-2-검증용-데모-콘솔--rest-api-가이드)**
  - [5. 데모 서버 실행 및 웹 콘솔 3종 화면](#5-데모-서버-실행-및-웹-콘솔-3종-화면)
  - [6. 데모 REST API 목록 & Postman 자동 검증](#6-데모-rest-api-목록--postman-자동-검증)

---

# Part 1. 라이브러리 소개 및 연동 가이드

## 1. 멀티 모듈 아키텍처

도메인 종속 코드나 웹 컨트롤러가 소비 서비스로 전이되지 않도록 엄격한 3-계층으로 분리되어 있습니다.

```mermaid
flowchart LR
    Core["teams-core\n(순수 Java 17 JAR)\nSpring·도메인 의존성 0개"]
    Starter["teams-spring-boot-starter\n(Spring Boot 3 JAR)\nAutoConfiguration · teams.*"]
    Demo["teams-demo-app\n(실행형 Fat JAR)\n빌링 데모 콘솔 · REST API"]
    Consumer["타 사내 서비스\n(Order / Auth / Batch 등)"]

    Starter --> Core
    Demo --> Starter
    Consumer --> Starter
    Consumer -. "순수 Java / 배치" .-> Core
```

| 모듈 | 패키징 산출물 | 런타임 의존성 | 역할 |
| :--- | :--- | :--- | :--- |
| **`teams-core`** | `.jar`, `-sources.jar`, `-javadoc.jar` | JDK 17, `jackson-databind`, `jackson-datatype-jsr310`, `slf4j-api` | `TeamsNotifier` Facade, `TeamsSettings`, Adaptive Card v1.4/6종 포맷 팩토리, `HMAC-SHA256` 서명·검증기, 듀얼 웹훅 `HttpClient` |
| **`teams-spring-boot-starter`** | `.jar`, `-sources.jar`, `-javadoc.jar` | `teams-core`, `spring-boot-autoconfigure` | `teams.*` 프로퍼티 바인딩, `teams.enabled` On/Off 스위치, `@ConditionalOnMissingBean` 자동 구성, IDE 메타데이터 |
| **`teams-demo-app`** | 실행형 Fat JAR *(외부 참조 금지)* | `teams-spring-boot-starter`, `web`, `thymeleaf`, `validation` | 빌링 시나리오 검증 콘솔(`/ops`), 6종 포맷 비교(`/ops/formats`), Adaptive Card 6종 스타일 쇼케이스 |

---

## 2. `HMAC-SHA256` 서명 링크 유입 검증 원리

Teams 데스크톱·모바일 앱에서 카드 링크(`Action.OpenUrl`)를 클릭하면 OS 기본 브라우저가 열리며 HTTP `Referer` 헤더가 전달되지 않습니다. 이 라이브러리는 카드 생성 시 **`resourceId|src|cardType|action|iat|exp` 원문을 서버 비밀키로 서명한 `sig` 파라미터**(구분자 `%`, `|`, `\r`, `\n` 이스케이프 및 `#fragment` 보존)를 부착해 정식 Teams 유입 여부를 판별합니다.

```mermaid
sequenceDiagram
    participant App as 백엔드 서비스 (TeamsNotifier)
    participant Teams as MS Teams 채널/채팅
    participant User as 운영자 브라우저
    participant Server as 웹 진입 컨트롤러/API

    App->>App: createSignedUrl(id, cardType, action)<br/>HMAC-SHA256 서명 및 TTL(exp) 부여
    App->>Teams: Adaptive Card / HTML 메시지 발송
    User->>Teams: 링크/버튼 클릭 (Referer 헤더 소실)
    Teams->>User: 외부 브라우저로 URL 오픈 (?src=msteams&...&sig=...)
    User->>Server: GET /admin/orders/{id}?src=msteams&...&sig=...
    Server->>Server: verifySignedLink / verifySignedQueryMap<br/>상수 시간(MessageDigest.isEqual) + exp 판별
    Server-->>User: VERIFIED_TEAMS일 때만 승인/변경 액션 활성화
```

### 검증 결과 4단계 (`LinkVerificationStatus`)

| 상태 코드 | 판별 조건 | 권장 화면·API 동작 |
| :--- | :--- | :--- |
| **`VERIFIED_TEAMS`** | `src=msteams` + 서명 일치 + `iat > 0` + `iat <= exp` + `now <= exp` | 초록 배너 **"Teams 공식 링크 검증 완료"** · 승인/변경 액션 활성화 |
| **`DIRECT_UNVERIFIED`** | `src`, `sig`, `iat`, `exp` 없이 직접 접속 | 황색 배너 **"일반 직접 접속"** · 읽기 전용 조회만 허용 |
| **`EXPIRED`** | 서명은 일치하나 `exp`(기본 60분) 경과 | 적색 배너 **"만료된 Teams 카드 링크"** · 변경 액션 잠금 |
| **`INVALID_SIGNATURE`** | 필수값 누락, 비정상 시각, `src` 불일치, 파라미터 1글자라도 변조 | 적색 배너 **"서명 불일치 / 파라미터 위변조 감지"** · 변경 액션 잠금 |

---

## 3. 5분 빠른 시작 (Quick Start)

### 3.1 로컬/사내 저장소에 라이브러리 빌드 및 설치

```bash
cd teams-notify
mvn clean install
```

빌드 시 `teams-core`와 `teams-spring-boot-starter` 모두 **`release=17` 호환 JAR**, **`-sources.jar`**, 그리고 **`doclint=all` 검증 완료된 `-javadoc.jar`**가 함께 생성됩니다.

### 3.2 Spring Boot 3 프로젝트 연동 (`teams-spring-boot-starter`)

#### 1) 의존성 추가

**Maven (`pom.xml`)**
```xml
<dependency>
    <groupId>com.example</groupId>
    <artifactId>teams-spring-boot-starter</artifactId>
    <version>0.1.0</version>
</dependency>
```

**Gradle (`build.gradle` / `build.gradle.kts`)**
```groovy
// build.gradle (Groovy)
dependencies {
    implementation 'com.example:teams-spring-boot-starter:0.1.0'
}
```
```kotlin
// build.gradle.kts (Kotlin DSL)
dependencies {
    implementation("com.example:teams-spring-boot-starter:0.1.0")
}
```

#### 2) `application.yml` 설정

```yaml
teams:
  enabled: true                                 # false로 설정 시 자동 구성 전체 비활성화
  webhook-url: ${TEAMS_WEBHOOK_URL:}            # 1번: Adaptive Card 전용 Workflows URL (빈 값이면 Dry-Run)
  message-webhook-url: ${TEAMS_MESSAGE_WEBHOOK_URL:} # 2번: 일반 텍스트/HTML 메시지 전용 Workflows URL
  base-url: https://admin.our-service.com
  entry-path-template: /admin/orders/{id}       # 실제 서비스의 상세 화면 경로로 지정
  link-secret: ${TEAMS_LINK_SECRET}             # 최소 16바이트 이상 필수 (운영 환경변수 주입)
  link-ttl-minutes: 30
  max-outbox-size: 0                            # 실서비스에서 메모리 이력 보관이 불필요하면 0
  display-zone: Asia/Seoul
```

#### 3) 비즈니스 코드에서 `TeamsNotifier` 주입 및 사용

```java
@Service
public class OrderAlertService {

    private final TeamsNotifier teams;

    public OrderAlertService(TeamsNotifier teams) {
        this.teams = teams;
    }

    public void notifyOrderCompleted(String orderNo, String title, String amountText) {
        AdaptiveCardSpec spec = AdaptiveCardSpec.builder()
                .eventType("ORDER_COMPLETED")
                .bannerStyle(BannerStyle.GOOD)
                .badgeLabel("ORDER COMPLETED · 주문 확정")
                .headline(amountText)
                .headlineColor(TextColor.GOOD)
                .subtitle(title + " 주문 처리가 완료되었습니다.")
                .addFact("주문번호", orderNo)
                .addAction(teams.cards().signedEntryButton("어드민 상세 열기", orderNo, "ORDER_COMPLETED", "view"))
                .build();

        // 1) Adaptive Card 발송 (1번 웹훅 URL 사용)
        TeamsDispatchRecord cardRes = teams.sendCard(orderNo, spec);
        if (cardRes.isError()) {
            // 본체 트랜잭션을 깨뜨리지 않고 실패 상태만 안전하게 분기
        }

        // 2) 일반 텍스트 / HTML 메시지 발송 (2번 웹훅 URL 사용)
        String signedUrl = teams.createSignedUrl(orderNo, "HTML_MESSAGE", "view");
        teams.sendMessage(orderNo, "[주문 완료] " + orderNo,
                "<b>주문 확정</b> — <a href=\"" + signedUrl + "\">상세 보기</a>", signedUrl);
    }
}
```

### 3.3 순수 Java 17 / 배치 프로젝트 연동 (`teams-core`)

Spring 의존성 없이 `teams-core`만 추가해 사용할 수 있습니다.

```java
TeamsNotifier teams = TeamsNotifier.create(
        TeamsSettings.builder()
                .webhookUrl(System.getenv("TEAMS_WEBHOOK_URL"))
                .messageWebhookUrl(System.getenv("TEAMS_MESSAGE_WEBHOOK_URL"))
                .baseUrl("https://admin.our-service.com")
                .entryPathTemplate("/admin/orders/{id}")
                .linkSecret(System.getenv("TEAMS_LINK_SECRET"))
                .maxOutboxSize(0)
                .build()
);

// 컨트롤러/필터에서 쿼리 파라미터 Map만 전달해 4단계 검증
LinkVerificationResult result = teams.verifySignedQueryMap("ORD-1001", queryParamMap);
if (result.isVerified()) {
    // 정식 Teams 알림 유입 확인
}
```

---

## 4. 설정 프로퍼티(`teams.*`) & 핵심 API 레퍼런스

> [!NOTE]
> **왜 웹훅 URL을 2개(듀얼 웹훅)로 분리하나요?**
> Power Automate Teams Workflows에서:
> - **1번 웹훅 (`teams.webhook-url`)**: 기본 템플릿(`Post card in a chat or channel`)이 **`type: "message", attachments: [...]` Adaptive Card 봉투**를 기대합니다.
> - **2번 웹훅 (`teams.message-webhook-url`)**: `Post message in a chat or channel` 액션이 **`{"message": "<b>HTML...</b>"}` 단순 본문**을 `triggerBody()?['message']`로 수신합니다.
>
> 두 URL을 분리 설정하면 `sendCard(...)`와 `sendMessage(...)`가 각기 알맞은 워크플로로 자동 라우팅됩니다.

### 4.1 전체 설정 프로퍼티 (`TeamsProperties` ↔ `spring-configuration-metadata.json` 1:1 일치)

| 프로퍼티 키 | 타입 | 기본값 | 운영 권장값 | 설명 |
| :--- | :--- | :--- | :--- | :--- |
| `teams.enabled` | `Boolean` | `true` | `true` *(필요 시 `false`)* | 자동 구성 활성화 여부 (`false` 시 모든 빈 미등록) |
| `teams.webhook-url` | `String` | `""` | 환경변수 주입 | 1번: Adaptive Card 전용 Workflows Webhook URL (공백 시 Dry-Run) |
| `teams.message-webhook-url` | `String` | `""` | 환경변수 주입 | 2번: 일반/HTML 메시지 전용 Workflows Webhook URL (공백 시 Dry-Run) |
| `teams.base-url` | `String` | `http://localhost:8080` | 서비스 실도메인 (`https://...`) | 서명 링크의 기준 도메인 (`http`/`https` 검증) |
| `teams.entry-path-template` | `String` | `/ops/items/{id}` | 서비스 상세 경로 | `{id}` 플레이스홀더를 치환할 기본 진입 경로 |
| `teams.link-secret` | `String` | *(개발용 기본키)* | 32B+ 랜덤 환경변수 | `HMAC-SHA256` 서명 비밀키 (**최소 16바이트 필수**) |
| `teams.link-ttl-minutes` | `Long` | `60` | `15`~`60` | 서명 링크 유효시간(분) |
| `teams.outgoing-webhook-secret` | `String` | `""` | 발급된 Base64 토큰 | 표준 채널 Outgoing Webhook `Authorization: HMAC` 검증 키 |
| `teams.connect-timeout-seconds` | `Integer` | `5` | `3`~`5` | HTTP TCP 연결 타임아웃(초) |
| `teams.request-timeout-seconds` | `Integer` | `10` | `5`~`10` | HTTP 응답 대기 타임아웃(초) |
| `teams.max-outbox-size` | `Integer` | `50` | **`0`** | 인메모리 Outbox 최대 보관 개수 (`0`이면 메모리 보관 비활성화) |
| `teams.display-zone` | `String` | `Asia/Seoul` | 서비스 표준 시간대 | 알림 내 시각 문자열 포맷팅용 `ZoneId` |

### 4.2 `TeamsNotifier` 주요 API 치트시트

| 분류 | 메서드 | 설명 |
| :--- | :--- | :--- |
| **카드 발송 (1번)** | `sendCard(resourceId, spec \| builtCard)` | `AdaptiveCardSpec` 또는 조립 완료 카드를 `webhook-url`로 발송 |
| **카드 분기 발송** | `sendCardTo(targetWebhookUrl, resourceId, spec)` | 지정한 별도 채널 웹훅 URL로 카드 발송 |
| **메시지 발송 (2번)** | `sendMessage(resourceId, message)` / `sendMessage(id, summary, msg, signedUrl)` | `{"message": "..."}` 페이로드를 `message-webhook-url`로 발송 |
| **메시지 분기 발송** | `sendMessageTo(targetWebhookUrl, id, summary, message)` | 지정한 별도 메시지 웹훅 URL로 발송 |
| **커스텀 전송** | `sendRawPayload(resourceId, eventType, summary, payload)` | 임의의 JSON 맵 페이로드 직접 전송 |
| **링크 서명** | `createSignedUrl(id, cardType, action)` / `signCustomUrl(url, id, cardType, action)` | 기본 경로 또는 임의 URL(`#fragment` 보존)에 `HMAC-SHA256` 서명 부착 |
| **링크 검증** | `verifySignedLink(...)` / `verifySignedQueryMap(id, queryMap)` | 4단계 `LinkVerificationResult` 반환 (`isVerified()` 제공) |
| **하위 도구 접근** | `cards()`, `formats()`, `linkSigner()`, `outgoingWebhookVerifier()`, `webhookClient()`, `settings()` | 세부 팩토리·검증기·Outbox 제어 접근 |

> **발송 결과 판별 (`TeamsDispatchRecord`)**: `record.isSuccess()` (2xx 또는 Dry-Run), `record.isDryRun()`, `record.isError()` (4xx/5xx/429/네트워크 오류) 메서드로 안전하게 분기할 수 있습니다. 28,000바이트 초과 페이로드와 비정상 HTTP 응답(429 `Retry-After` 포함)은 자동으로 `WARN` 로그에 기록됩니다.

---

# Part 2. 검증용 데모 콘솔 & REST API 가이드

## 5. 데모 서버 실행 및 웹 콘솔 3종 화면

> **IntelliJ IDEA 사용자**: 하위 Maven 모듈 인식, JDK 17 및 환경변수 설정 방법은 [`./docs/INTELLIJ_RUN_GUIDE.md`](./docs/INTELLIJ_RUN_GUIDE.md)를 참고하세요.

### 5.1 실행 방법

**Dry-Run 모드 (웹훅 URL 없이 바로 시뮬레이션)**
```bash
cd teams-notify
mvn clean package
java -jar teams-demo-app/target/teams-demo-app-0.1.0.jar
```

**실제 MS Teams 듀얼 웹훅 연동 모드**
```bash
export TEAMS_WEBHOOK_URL="https://defaultxxxx.environment.api.powerplatform.com:443/.../card-flow..."
export TEAMS_MESSAGE_WEBHOOK_URL="https://defaultxxxx.environment.api.powerplatform.com:443/.../msg-flow..."
export APP_BASE_URL="https://admin.company.com"
export TEAMS_LINK_SECRET="prod-32byte-random-hmac-secret-key"

java -jar teams-demo-app/target/teams-demo-app-0.1.0.jar
```

### 5.2 제공 웹 화면

| URL 경로 | 화면 설명 |
| :--- | :--- |
| **`http://localhost:8080/ops`** *(또는 `/`)* | 빌링 이벤트 시뮬레이터, 1번(카드)·2번(HTML 메시지) 발송 테스트, **6종 Adaptive Card 레이아웃 쇼케이스**, 로컬 Outbox 확인 |
| **`http://localhost:8080/ops/formats`** | 6종 Teams 알림 방식(Adaptive / HTML / Activity Feed / Urgent / Receipt / Hero) 시각 비교 및 2번 웹훅 HTML 즉시 발송 |
| **`http://localhost:8080/ops/transactions/{txId}`** | `HMAC-SHA256` 서명 링크 4단계 검증(정상·변조·만료·직접 접속) 및 검증 통과 시 매입/환불 액션 잠금 해제 확인 |

---

## 6. 데모 REST API 목록 & Postman 자동 검증

### 6.1 Postman 컬렉션 바로 가져오기 (`postman/`)

- **컬렉션**: [`./postman/teams-notify-local.postman_collection.json`](./postman/teams-notify-local.postman_collection.json) (19개 시나리오 및 자동 변수 저장·검증 스크립트)
- **환경변수 (선택)**: [`./postman/teams-notify-local.postman_environment.json`](./postman/teams-notify-local.postman_environment.json) (`baseUrl = http://localhost:8080`)

**사용 방법**: 데모 서버 기동 → Postman **Import** → `1-1. 결제 승인 (Authorize)` 실행 시 `txId` 및 서명 파라미터 자동 저장 → **Run collection**으로 전체 자동 검증.

### 6.2 전체 REST API 엔드포인트 요약

| 분류 | Method & Path | 설명 |
| :--- | :--- | :--- |
| **빌링 이벤트** | `POST /api/v1/billing/events/authorize` | 결제 승인(`PAYMENT_AUTHORIZED`) 카드 발송 |
| **빌링 이벤트** | `POST /api/v1/billing/events/capture` | 매입 완료/실패(`CAPTURE_SUCCEEDED` / `CAPTURE_FAILED`) 카드 발송 |
| **빌링 이벤트** | `POST /api/v1/billing/events/refund` | 환불 요청(50만 원↑ 또는 `requireApproval: true`) / 즉시 환불 카드 발송 |
| **카드 스타일 쇼케이스** | `GET /api/v1/teams/card-styles` | Adaptive Card v1.4 레이아웃 6종 목록(`kpi-dashboard`, `receipt`, `incident-timeline`, `approval-form`, `release-changelog`, `compact-digest`) |
| **카드 스타일 쇼케이스** | `POST /api/v1/teams/card-styles/{styleId}/send` | 지정 스타일 카드를 1번 웹훅(`teams.webhook-url`)으로 발송 |
| **카드 스타일 쇼케이스** | `POST /api/v1/teams/card-styles/send-all` | 6종 스타일 카드 일괄 발송 |
| **6종 포맷 비교** | `GET /api/v1/teams/formats` | 지원 알림 포맷 6종 메타데이터 조회 |
| **6종 포맷 비교** | `GET /api/v1/teams/formats/compare-all?txId=...` | 지정 거래 기준 6종 JSON 페이로드 일괄 생성 |
| **6종 포맷 비교** | `POST /api/v1/teams/formats/html-message` | 리치 HTML 표 + `@멘션` 페이로드 생성 |
| **6종 포맷 비교** | `POST /api/v1/teams/formats/html-message/send` | **2번 웹훅(`teams.message-webhook-url`)으로 HTML 표 메시지 실제 발송** |
| **6종 포맷 비교** | `POST /api/v1/teams/formats/activity-feed` | 활동 피드(🔔) 푸시 페이로드 생성 |
| **6종 포맷 비교** | `POST /api/v1/teams/formats/urgent-alert` | `importance: "urgent"` 반복 알림 + `@팀태그` 페이로드 생성 |
| **6종 포맷 비교** | `POST /api/v1/teams/formats/receipt-card` | 영수증 카드(`card.receipt`) 페이로드 생성 |
| **6종 포맷 비교** | `POST /api/v1/teams/formats/hero-card` | 심플 요약 카드(`card.hero`) 페이로드 생성 |
| **검증 · 콜백 · 조회** | `GET /api/v1/teams/verify-link` | SPA/외부 프론트엔드용 서명 링크 4단계 JSON 검증 API |
| **검증 · 콜백 · 조회** | `POST /api/v1/teams/callbacks/refund-decision` | 고액 환불 승인/반려 콜백 처리 |
| **검증 · 콜백 · 조회** | `POST /api/v1/teams/outgoing-webhook` | 채널 `@빌링조회 TX-...` Outgoing Webhook 동기 카드 응답 |
| **검증 · 콜백 · 조회** | `GET /api/v1/teams/outbox` | 인메모리 Outbox 최근 발송 이력 조회 |

### 6.3 대표 `curl` 호출 예시

```bash
# 1) 결제 승인 이벤트 & Adaptive Card 생성 (1번 웹훅)
curl -X POST http://localhost:8080/api/v1/billing/events/authorize \
  -H "Content-Type: application/json" \
  -d '{
    "orderId": "ORD-20261119-0042",
    "merchantName": "클라우드 빌링 엔터프라이즈",
    "amount": 320000,
    "paymentMethod": "현대카드 (4009-****-****-1190)"
  }'

# 2) Adaptive Card 6종 스타일 중 KPI 대시보드형 발송 (1번 웹훅)
curl -X POST http://localhost:8080/api/v1/teams/card-styles/kpi-dashboard/send

# 3) 리치 HTML 표 메시지 발송 (2번 웹훅)
curl -X POST http://localhost:8080/api/v1/teams/formats/html-message/send \
  -H "Content-Type: application/json" \
  -d '{ "txId": "TX-20261119-1000", "note": "일일 정산 대사 확인" }'

# 4) Outgoing Webhook (@빌링조회) 동기 카드 조회 테스트
curl -X POST http://localhost:8080/api/v1/teams/outgoing-webhook \
  -H "Content-Type: application/json" \
  -d '{ "type": "message", "text": "<at>빌링조회</at> TX-20261119-1000" }'
```
