# 사내 공용 라이브러리(Java 17 / Spring Boot 3 Starter) 10대 필수 기준 및 코딩 규칙

일반 서비스 애플리케이션과 달리 **여러 프로젝트가 의존성(`dependency`)으로 가져다 쓰는 공용 라이브러리**는 한 번 잘못 설계된 클래스명, 전이 의존성(Transitive Dependency), 전역 상태 변경, 보안 취약점이 라이브러리를 참조하는 모든 서비스에 전파됩니다.

이 문서는 [`teams-notify`](../README.md)를 비롯한 사내 공용 Java 17 / Spring Boot 3 Starter 라이브러리가 반드시 갖추어야 할 **10대 필수 기준, 현재 코드베이스 감사(Audit) 결과, 그리고 PR 체크리스트**를 정의합니다.

---

## 한눈에 보는 10대 필수 기준 요약

| # | 영역 | 핵심 요구사항 | 자동 검증 수단 |
| :---: | :--- | :--- | :--- |
| **1** | **네이밍 & 도메인 중립성** | 역할 중심 이름(`TeamsNotifier`, `teams.*`), 특정 서비스 도메인 용어 금지, 비침투 `*Spec` 입력 | `CoreDependencyRuleTest` |
| **2** | **모듈 분리 & 최소 의존성** | `core` / `starter` / `demo-app` 3-계층 분리, Split Package·`repackage` 금지, `slf4j-api` 단일화 | `CoreDependencyRuleTest`, `pom.xml` |
| **3** | **공개 API · 불변성 · 환경 독립성** | 단일 진입점 Facade, 불변 객체/방어적 복사, `Clock` 주입, `Locale.ROOT`/`Locale` 명시 | 단위 테스트, 코드 리뷰 |
| **4** | **AutoConfiguration & On/Off 제어** | `@ComponentScan` 금지, 전 빈 `@ConditionalOnMissingBean`, `ObjectProvider` 존중, `teams.enabled` 지원 | `LibraryArchitectureRulesTest`, `TeamsAutoConfigurationTest` |
| **5** | **스레드 안전성 · 장애 격리 · 메모리 보호** | 락 보호 O(1) Outbox, 연결/요청 타임아웃, 상태 판별 메서드(`isDryRun`/`isSuccess`/`isError`), 인터럽트 복원 | `TeamsWebhookClientTest` |
| **6** | **보안 위생 (Security Hygiene)** | 상수 시간 HMAC 비교, 구분자(`|`, `%`) 이스케이프, `#fragment` 보존, HTML 완전 이스케이프(`'`), URI 스키마 검증, `toString()` 마스킹, 비정상 응답/28KB 초과 `WARN` | `TeamsLinkSignerTest`, `OutgoingWebhookVerifierTest`, `TeamsCardAndFormatFactoryTest` |
| **7** | **빌드 재현성 & 배포 아티팩트 표준** | `<maven.compiler.release>17</maven.compiler.release>`, `-sources.jar`·`-javadoc.jar` 자동 생성 | `mvn clean package` |
| **8** | **문서화 & IDE 메타데이터 동기화** | 전 패키지 `package-info.java`, `doclint=all` 무경고 Javadoc, `TeamsProperties` ↔ metadata 1:1 일치 | `LibraryArchitectureRulesTest`, `maven-javadoc-plugin` |
| **9** | **다계층 자동화 테스트** | `core` 단위·동시성·내장 HTTP 전송 테스트, `starter` 자동 설정 테스트, `demo-app` E2E 통합 테스트 | `mvn clean package` |
| **10** | **하위 호환성 & 문서 분리** | `@Deprecated(since, forRemoval)` 사이클, 라이브러리 연동 가이드와 데모 가이드 명확히 분리 | 코드 리뷰, 문서 검토 |

---

## 1. 네이밍 & 도메인 중립성 (Naming & Domain Neutrality)

### 1.1 특정 서비스·도메인 접두어 금지
라이브러리를 처음 도입한 프로젝트가 '빌링'이나 '주문'이더라도, 라이브러리 클래스명·패키지명·설정 키(`prefix`)·Javadoc 주석에 특정 비즈니스 도메인 이름을 넣지 않습니다.

- **Bad (도메인 종속 · 장황함)**
  - 클래스: `BillingTeamsNotifier`, `BillingTeamsProperties`, `TeamsMultiFormatNotificationFactory`
  - 프로퍼티: `billing.teams.webhook-url`
  - 아티팩트: `billing-teams-spring-boot-starter`
- **Good (역할 중심 · 간결함)**
  - 클래스: `TeamsNotifier`, `TeamsProperties`, `TeamsFormatFactory`, `TeamsWebhookClient`
  - 프로퍼티: `teams.webhook-url`, `teams.message-webhook-url`
  - 아티팩트: `teams-core`, `teams-spring-boot-starter`

### 1.2 소비자 엔티티 비침투 (Consumer-Agnostic `*Spec` 입력)
호출 측 서비스의 JPA Entity나 내부 DTO가 라이브러리 전용 가변 클래스를 상속하거나 구현하도록 강제하지 않습니다.
- 입력 모델은 도메인 중립적인 **불변 `*Spec` 클래스 + Builder/Record** 쌍으로 제공합니다.
  - Adaptive Card: `AdaptiveCardSpec` (+ `AdaptiveCardSpec.Builder`, `Fact`, `ActionButton`)
  - 멀티 포맷 알림: `HtmlMessageSpec`, `ActivityFeedSpec`, `UrgentAlertSpec`, `ReceiptCardSpec`, `ReceiptItem`, `HeroCardSpec`

---

## 2. 모듈 분리 & 의존성 최소화 (Zero-Bloat Dependencies)

### 2.1 3-모듈 분리 원칙
공용 라이브러리는 반드시 아래 3개 계층으로 분리합니다.

| 모듈 | 패키징 | 허용 의존성 | 금지 사항 |
| :--- | :--- | :--- | :--- |
| **`*-core`** | 일반 JAR | JDK 17 표준 라이브러리, `jackson-databind`, `jackson-datatype-jsr310`, `slf4j-api` | `org.springframework.*`, `jakarta.servlet.*`, 웹 서버, DB 드라이버 전이 금지 |
| **`*-spring-boot-starter`** | 일반 JAR | `*-core`, `spring-boot-autoconfigure` | 비즈니스 로직 직접 구현 금지(빈 조립·프로퍼티 바인딩만 담당), Boot Fat JAR 패키징 금지 |
| **`*-demo-app`** | 실행형 Fat JAR | `*-spring-boot-starter`, `spring-boot-starter-web` 등 | 다른 서비스가 이 모듈을 `<dependency>`로 참조하는 것 금지 |

> [!CAUTION]
> **Split Package 및 `spring-boot-maven-plugin` (`repackage`) 금지**
> - 모듈 간 패키지 충돌(Split Package)이 발생하지 않도록 Starter 전용 클래스(`TeamsProperties`, `TeamsAutoConfiguration`)는 `com.example.teams.autoconfigure`에 일원화합니다.
> - `*-core`와 `*-spring-boot-starter`의 `pom.xml`에는 절대 `spring-boot-maven-plugin`의 `repackage`를 선언하면 안 됩니다. 클래스가 `BOOT-INF/classes` 아래로 말려 들어가 다른 프로젝트에서 `import` 시 컴파일 에러가 발생합니다.

### 2.2 로깅 추상화 단일화
- 라이브러리 코드는 오직 `org.slf4j.Logger`(`slf4j-api`)만 사용합니다.
- `logback-classic`, `log4j-core` 같은 로깅 구현체는 반드시 `<scope>test</scope>`로만 선언하여 소비 애플리케이션의 로깅 프레임워크와 충돌(`SLF4J Multiple bindings`)하지 않게 합니다.
- `System.out.println` / `System.err.println` / `e.printStackTrace()` 사용을 금지합니다.

---

## 3. 공개 API 설계 · 불변성 · 환경 독립성 (Public API & Determinism)

### 3.1 최소 공개 원칙 (Minimize Public Surface)
- 한 번 `public`으로 공개된 클래스와 메서드는 외부 프로젝트가 호출하는 순간 **하위 호환성 계약**이 됩니다.
- 외부에 노출할 대표 진입점(`TeamsNotifier` 등 Facade)과 확장 포인트만 `public`으로 두고, 내부 파서·이스케이프·직렬화 헬퍼 메서드는 `package-private` 또는 `private`으로 제한합니다.

### 3.2 불변 객체(Immutable) 및 Builder 패턴
- 설정 객체(`TeamsSettings`), 스펙(`AdaptiveCardSpec`), 결과 레코드(`FormatMessage`, `CardBuildResult`, `TeamsDispatchRecord`, `LinkVerificationResult`)는 생성 이후 상태가 바뀌지 않는 **불변 구조**로 작성합니다.
- 내부 `List`/`Map` 필드는 `List.copyOf` 및 `Collections.unmodifiableMap(new LinkedHashMap<>(...))`로 방어적 복사를 수행합니다 (`setter`는 Spring `@ConfigurationProperties` 바인딩 클래스인 `TeamsProperties`에만 허용).
- 선택적 설정값이 3개 이상인 객체는 생성자 오버로딩 대신 `Builder` 패턴을 제공합니다.

### 3.3 하드코딩 제거 및 `Clock` · `Locale` 독립성
- URL 경로(`/ops/items/{id}`), 타임아웃, TTL, 표시 시간대(`displayZone`) 등 환경별 가변 값은 `TeamsSettings`의 기본값 + 오버라이드 옵션으로 열어 둡니다.
- 시간 의존 로직(`TeamsLinkSigner`, `TeamsFormatFactory`, `TeamsWebhookClient`, `TeamsNotifier.create`)은 `java.time.Clock` 주입을 지원해 `Thread.sleep()` 없이 결정론적 테스트가 가능해야 합니다.
- 대소문자 변환, 날짜/시간 포맷팅, 통화/숫자 포맷팅에는 OS·컨테이너 기본 로케일 영향을 받지 않도록 **명시적 `Locale`**(`Locale.ROOT`, `Locale.ENGLISH`, `Locale.KOREA` 등)을 지정합니다.

---

## 4. Spring Boot AutoConfiguration 에티켓 & On/Off 제어

### 4.1 `@ComponentScan` 절대 금지
Starter에서 `@ComponentScan`을 선언하면 소비 애플리케이션의 컴포넌트 스캔 경계를 오염시키고 슬라이스 테스트(`@WebMvcTest` 등)를 깨뜨립니다.
- 모든 빈은 `@AutoConfiguration` 클래스(`TeamsAutoConfiguration`) 내부에 명시적인 `@Bean` 메서드로만 등록합니다.
- `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 파일에 자동 설정 클래스를 등록합니다.

### 4.2 전 빈 `@ConditionalOnMissingBean` & `ObjectProvider` 인프라 존중
- 모든 `@Bean` 메서드에 `@ConditionalOnMissingBean`을 선언하여 소비 앱이 원하는 빈만 선택적으로 재정의할 수 있어야 합니다.
- 소비 앱에 이미 등록된 `Clock`, `ObjectMapper`, `HttpClient` 빈은 `ObjectProvider<T>`로 우선 조회해 재사용합니다.

### 4.3 `teams.enabled` 프로퍼티를 통한 프로필별 비활성화
- `@ConditionalOnProperty(prefix = "teams", name = "enabled", havingValue = "true", matchIfMissing = true)`를 `TeamsAutoConfiguration`에 선언하여, 로컬/배치/테스트 프로필에서 `teams.enabled: false`만으로 스타터 전체를 손쉽게 끌 수 있어야 합니다.

---

## 5. 스레드 안전성 · 장애 격리 · 메모리 보호 (Resilience & Safety)

### 5.1 무상태(Stateless) & JVM 전역 상태 변경 금지
- 라이브러리 싱글톤 빈(`TeamsNotifier`, `TeamsWebhookClient`, `TeamsLinkSigner`)의 인스턴스 필드에 요청별 가변 상태를 저장하지 않습니다.
- `TimeZone.setDefault(...)`, `Locale.setDefault(...)`, `System.setProperty(...)` 등 JVM 전역 상태를 절대 변경하지 않습니다.

### 5.2 동시성 안전 Bounded Outbox (O(1))
- 디버깅용 발송 내역(`outbox`) 등 인메모리 컬렉션에는 반드시 상한(`maxOutboxSize`)과 완전 비활성화 옵션(`maxOutboxSize = 0`)을 둡니다.
- 멀티스레드 동시 적재·제거 시 `IndexOutOfBoundsException` 경합 조건이 발생하지 않도록 `synchronized` 락으로 보호되는 `ArrayDeque` 기반 O(1) 구조로 구현하고, 조회 시 불변 스냅샷(`List.copyOf`)을 반환합니다.

### 5.3 본체 트랜잭션 격리 · 타임아웃 강제 · 상태 판별 API
- 모든 외부 HTTP 호출(`HttpClient`)에는 `connectTimeout`과 `requestTimeout`을 강제합니다.
- `InterruptedException` 발생 시 반드시 `Thread.currentThread().interrupt()`로 인터럽트 플래그를 복원합니다.
- 발송 실패 시 예외를 외부로 전파해 본체 비즈니스 트랜잭션을 깨뜨리지 않고 `TeamsDispatchRecord`를 반환하며, 호출 측이 결과를 명확히 분기할 수 있도록 **`isDryRun()` / `isSuccess()` / `isError()`** 헬퍼 메서드를 제공합니다.
- 비정상 HTTP 응답(4xx/5xx/429) 및 MS Teams 권장 페이로드 크기(`28,000`바이트) 초과는 반드시 `WARN` 레벨 로그로 가시화합니다 (`429` 응답의 `Retry-After` 헤더 안내 포함).

---

## 6. 보안 위생 (Security Hygiene)

1. **상수 시간 서명 검증**: HMAC 서명 비교 시 타이밍 공격 방지를 위해 `String.equals()` 대신 `MessageDigest.isEqual(expected, actual)`을 사용합니다.
2. **정규화 원문 구분자 주입(Delimiter Collision) 차단**: 서명 원문을 파이프(`|`)로 결합할 때 각 필드의 `%`, `|`, `\r`, `\n` 문자를 이스케이프(`%25`, `%7C`, `%0D`, `%0A`)하여 필드 경계 위조 공격을 원천 차단합니다.
3. **타임스탬프 무결성 및 RFC 3986 `#fragment` 보존**:
   - 서명 발급 시 `resourceId` 공백 및 `exp < iat` 역전 시각을 거부(`IllegalArgumentException`)하고, 검증 시 `iat <= 0 || exp <= 0 || exp < iat`를 `INVALID_SIGNATURE`로 차단합니다.
   - `signCustomUrl`은 `#fragment`가 포함된 URL에서도 쿼리 파라미터를 `#` 앞에 부착하고 `#fragment`를 보존합니다.
4. **HTML 본문·속성 완전 이스케이프**: HTML 메시지/긴급 알림 생성 시 `&`, `<`, `>`, `"`, `'`(작은따옴표)를 모두 이스케이프하며 `<a href="...">` 속성값에도 이스케이프를 적용합니다.
5. **생성 시점 Fail-Fast 검증**:
   - `linkSecret`이 `null`/공백이거나 UTF-8 기준 16바이트 미만이면 즉시 예외를 발생시킵니다.
   - `webhookUrl`, `messageWebhookUrl`(비어 있지 않을 때), `baseUrl`(필수)은 `http`/`https` 스키마와 유효한 호스트를 가진 URI인지 생성 시점에 검증합니다.
6. **민감정보 마스킹 (`toString()` 및 예외 로그)**:
   - 토큰이 포함된 전체 Webhook URL, `linkSecret`, `outgoingWebhookSecret`, `Authorization` 헤더 원문은 로그·예외 메시지·`toString()` 출력에 절대 노출하지 않습니다. (`TeamsSettings#toString()`, `TeamsProperties#toString()`, `TeamsWebhookClient#sanitizeErrorMessage`)
7. **Teams Workflows 헤더 규칙 준수**: Power Automate `Anyone` 웹훅 트리거 호출 시 불필요한 `Authorization` 헤더를 붙이지 않고 `Content-Type: application/json; charset=UTF-8`만 전송합니다.

---

## 7. 빌드 재현성 & 배포 아티팩트 표준 (Build & Publishing Standards)

- 상위 JDK(예: JDK 21+)에서 빌드하더라도 Java 17 표준 라이브러리 ABI 호환성이 깨지지 않도록 부모 `pom.xml`에 `<maven.compiler.release>17</maven.compiler.release>`를 선언합니다.
- 소비 프로젝트 개발자가 IDE에서 소스 디버깅과 Javadoc 툴팁을 즉시 볼 수 있도록 `teams-core` 및 `teams-spring-boot-starter` 모듈의 `package` 페이즈에서 다음 아티팩트를 자동 생성합니다:
  - `*-{version}.jar` (일반 라이브러리 JAR)
  - `*-{version}-sources.jar` (`maven-source-plugin`)
  - `*-{version}-javadoc.jar` (`maven-javadoc-plugin`, `doclint=all`, `failOnWarnings=true`, UTF-8)

---

## 8. 코드 문서화 & IDE 설정 메타데이터 동기화

1. **모든 라이브러리 패키지에 `package-info.java` 필수 작성**:
   - 패키지 책임 범위, 스레드 안전성, 주요 진입 클래스(`@see`) 및 사용 예시를 명시합니다.
2. **공개(`public`) API 전수 Javadoc (`doclint=all`, 경고 0건)**:
   - 모든 `public` 타입·상수·열거형 상수·`record`(컴포넌트 설명 포함)·생성자·메서드에 완전한 Javadoc을 작성합니다.
   - 본문 내 `<`, `>`, `&` 문자는 반드시 `{@code ...}`로 감싸고, `@param`, `@return`, `@throws`를 누락하지 않습니다.
3. **Spring Boot 설정 메타데이터 1:1 정합성**:
   - `teams-spring-boot-starter`의 `META-INF/spring-configuration-metadata.json`은 `TeamsProperties`의 모든 바인딩 프로퍼티(`get*`/`is*` + 대응 `set*` 쌍)와 **1:1로 정확히 일치**해야 하며, `LibraryArchitectureRulesTest`로 빌드 시 자동 검증합니다.

---

## 9. 다계층 자동화 테스트 & 아키텍처 가드레일

코드 변경 시 아래 3계층 테스트가 모두 통과해야 합니다.

1. **`teams-core` 순수 단위·동시성·아키텍처 테스트**:
   - Spring 무의존성, 도메인 금지어, `package-info.java`, 전역 상태 미변경 검증 (`CoreDependencyRuleTest`)
   - 서명/검증, 구분자 충돌 방어, `#fragment` 보존, 역전 타임스탬프 검증 (`TeamsLinkSignerTest`)
   - Outgoing Webhook HMAC 헤더 검증 (`OutgoingWebhookVerifierTest`)
   - 내장 JDK `HttpServer` 기반 실제 HTTP 전송(202/429/500), 듀얼 웹훅 라우팅, URL 마스킹, 멀티스레드 Outbox 경합 안전성 검증 (`TeamsWebhookClientTest`)
   - `TeamsSettings` URI/마스킹, `AdaptiveCardSpec`, 6종 포맷 및 HTML 이스케이프 검증 (`TeamsCardAndFormatFactoryTest`)
2. **`teams-spring-boot-starter` 자동 설정 및 아키텍처 테스트**:
   - `ApplicationContextRunner` 기반 `teams.*` 바인딩, `teams.enabled=false` 비활성화, `@ConditionalOnMissingBean` 백오프, `ObjectMapper`/`HttpClient` 빈 재사용 검증 (`TeamsAutoConfigurationTest`)
   - `@ComponentScan` 미사용, 전 빈 `@ConditionalOnMissingBean`, `TeamsProperties` ↔ `spring-configuration-metadata.json` 1:1 동기화 검증 (`LibraryArchitectureRulesTest`)
3. **`teams-demo-app` 통합 테스트**:
   - 실제 소비자 입장에서 Starter를 의존해 전체 빌링 이벤트, 서명 링크 4단계 검증, 6종 포맷·스타일 쇼케이스, 듀얼 웹훅 Dry-Run을 검증 (`TeamsDemoIntegrationTest`, `TeamsFormatControllerTest`)

---

## 10. 하위 호환성 & 사용자 중심 문서 분리

- 이미 배포된 `public` 메서드 시그니처를 변경·제거할 때는 즉시 삭제하지 않고 최소 1개 마이너 버전 동안 `@Deprecated(since = "0.x.0", forRemoval = true)`와 대체 메서드 위임을 유지합니다.
- 저장소 설명서(`README.md`, `teams-notify/README.md`)는 **라이브러리 연동 가이드(Part 1)**와 **테스트용 데모 콘솔/REST API 가이드(Part 2)**를 명확히 분리하여, 외부 서비스 개발자가 데모 도메인 설명을 건너뛰고도 5분 안에 연동할 수 있어야 합니다.

---

## 코드베이스 감사(Audit) 및 개선 이력

| 점검 항목 | 기존 상태 | 조치 내역 |
| :--- | :---: | :--- |
| `CODING_RULES.md §1.2` 문서 정합성 | 미일치 (`TransactionView`/`TransactionSnapshot` 미존재) | 실제 `*Spec` + Builder/Record 패턴으로 정정 |
| `TeamsSettings` URI 스키마 검증 & `toString()` 마스킹 | 누락 | `http`/`https` 호스트 Fail-Fast 검증 및 마스킹 `toString()` 구현 |
| `TeamsWebhookClient` Outbox 멀티스레드 경합 안전성 | 취약 (`CopyOnWriteArrayList` 비동기화 trim) | `synchronized` 보호 `ArrayDeque` O(1) 구조로 교체 |
| `TeamsDispatchRecord` 상태 판별 편의 메서드 | 누락 | `isDryRun()`, `isSuccess()`, `isError()` 추가 |
| `TeamsWebhookClient` 비정상 HTTP/28KB 초과 경고 & `Locale.ROOT` | 미흡 (`info` 로깅, 크기 미검사) | `WARN` 로깅, `Retry-After` 표기, 28KB 초과 경고, `Locale.ROOT` 명시 |
| `TeamsLinkSigner` 구분자(`|`) 주입·`#fragment`·역전 시각 검증 | 취약 | 필드 이스케이프, `#fragment` 보존, `exp < iat`/`iat <= 0` 검증 추가 |
| `TeamsCardFactory` / `TeamsFormatFactory` 로케일·HTML 이스케이프 | 일부 누락 (`'` 미이스케이프, `href` 원문) | `Locale.ENGLISH`/`Locale.KOREA` 명시, `&#39;` 및 `href` 이스케이프 적용 |
| `TeamsFormatController` `req.note()` HTML 중복 결합 | 결함 (미이스케이프 중복 삽입) | 중복 `<p>` 결합 제거 |
| `TeamsAutoConfiguration` On/Off 제어 & `TeamsProperties.toString()` | 누락 | `teams.enabled` `@ConditionalOnProperty` 및 마스킹 `toString()` 추가 |
| `maven.compiler.release=17` 및 `-sources`/`-javadoc` JAR 패키징 | 누락 | 부모/라이브러리 `pom.xml` 플러그인 설정 완료 |
| `core` 전송/동시성/포맷 테스트 및 metadata 1:1 검증 테스트 | 미흡 | 신규 단위·동시성·내장 HTTP·메타데이터 동기화 테스트 대폭 확충 |

---

## PR 셀프 체크리스트

- [ ] 클래스명·설정 키·Javadoc에 특정 서비스 도메인 용어(`Billing*`, `Order*` 등)가 섞이지 않았는가?
- [ ] `teams-core`에 `org.springframework.*` 등 프레임워크 의존성이 추가되지 않았는가?
- [ ] 새로 추가한 패키지·`public` 타입/상수/메서드에 `package-info.java`와 `doclint=all` 무경고 Javadoc이 작성되었는가?
- [ ] `TeamsProperties` 변경 시 `META-INF/spring-configuration-metadata.json`을 1:1로 동기화했는가?
- [ ] 새로 추가한 Starter `@Bean`에 `@ConditionalOnMissingBean`이 붙어 있고 `@ComponentScan`을 사용하지 않았는가?
- [ ] 외부 HTTP 호출에 타임아웃·인터럽트 복원·비정상 응답 `WARN` 로그가 있고, 인메모리 컬렉션이 락 보호 및 크기 제한(`0` 비활성화 포함)을 갖추었는가?
- [ ] 시크릿 키·전체 웹훅 URL이 로그, 예외 메시지, `toString()`에 노출되지 않는가?
- [ ] 로케일 의존 포맷/대소문자 변환에 명시적 `Locale`을 지정했는가?
- [ ] `mvn clean package` 실행 시 전 모듈 테스트, `doclint=all` Javadoc, `-sources.jar`·`-javadoc.jar` 패키징이 모두 통과하는가?
