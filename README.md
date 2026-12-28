# MS Teams 알림 연동 가이드 & Java 공용 라이브러리

Microsoft Teams의 **채널(Channel)** 및 **그룹 채팅(Group Chat)** 에 알림·액션 카드·Adaptive Card를 송수신하기 위한 **저장소 허브**입니다. 이 저장소는 아래 **두 가지 축**으로 구성되어 있습니다.

| 구분 | 경로 | 대상 독자 | 핵심 제공물 |
| :--- | :--- | :--- | :--- |
| **① 스펙 & Workflows 가이드** | [`docs/`](./docs/) | 모든 언어의 백엔드 개발자, 운영자 | Workflows/Bot/Graph JSON 규격(`01`~`03`), UI 클릭·수식(`fx`) 가이드(`04`~`06`) |
| **② Java 17 공용 라이브러리 & 데모** | [`teams-notify/`](./teams-notify/) | Java 17 / Spring Boot 3 개발자 | `TeamsNotifier` 코어 JAR, Boot Starter, 듀얼 웹훅·서명 링크·6종 카드 레이아웃 쇼케이스 데모 |

---

## 1. 상황별 빠른 길잡이 (5초 탐색)

| 지금 하고 싶은 일 | 바로 열 문서 |
| :--- | :--- |
| **Java / Spring Boot 서비스에 Teams 알림 라이브러리 붙이기** | [`teams-notify/README.md` (Part 1)](./teams-notify/README.md#part-1-라이브러리-소개-및-연동-가이드) |
| **IntelliJ IDEA에서 데모 콘솔 바로 띄우기 (Dry-Run / 듀얼 웹훅)** | [`teams-notify/docs/INTELLIJ_RUN_GUIDE.md`](./teams-notify/docs/INTELLIJ_RUN_GUIDE.md) |
| **사내 공용 라이브러리 10대 코딩 규칙·감사 결과 확인하기** | [`teams-notify/docs/CODING_RULES.md`](./teams-notify/docs/CODING_RULES.md) |
| **Teams UI 클릭부터 `Parse JSON`·수식(`fx`)까지 따라하기** | [`docs/06_workflows_ui_and_expressions_step_by_step.md`](./docs/06_workflows_ui_and_expressions_step_by_step.md) |
| **단순 단방향 Webhook 알림 JSON 구조 빠르게 확인하기** | [`docs/01`](./docs/01_backend_message_and_webhook_json.md) + [`docs/04`](./docs/04_workflows_webhook_and_messaging_guide.md) |
| **버튼 클릭·승인/반려 같은 양방향 카드 액션 구현하기** | [`docs/02`](./docs/02_card_types_and_action_cards_json.md) + [`docs/03`](./docs/03_adaptive_cards_and_backend_handling_json.md) |
| **채널·그룹 채팅을 동적으로 자동 생성하고 알림 보내기** | [`docs/05_workflows_create_channel_and_group_chat.md`](./docs/05_workflows_create_channel_and_group_chat.md) |

---

## 2. 디렉터리 구조

```text
ms-teams-guide/
├── docs/                                # [언어 무관] MS Teams 백엔드 JSON 스펙 & Workflows 가이드 (01~06)
└── teams-notify/                        # [Java 17 / Spring Boot 3] 공용 라이브러리 & 데모 콘솔
    ├── README.md                        # Part 1: 라이브러리 연동 가이드 / Part 2: 데모 콘솔 & API
    ├── AGENTS.md                        # 라이브러리 개발·수정 시 AI/개발자 핵심 준수 규칙
    ├── docs/
    │   ├── CODING_RULES.md              # 사내 공용 라이브러리 10대 필수 기준 & 감사 체크리스트
    │   └── INTELLIJ_RUN_GUIDE.md        # IntelliJ IDEA 실행 및 듀얼 웹훅 환경변수 설정 가이드
    ├── postman/                         # 로컬 데모 API 자동 검증용 Postman 컬렉션 (19개 시나리오)
    ├── teams-core/                      # 순수 Java 17 범용 JAR (Spring·도메인 의존성 0개)
    ├── teams-spring-boot-starter/       # Spring Boot 3 AutoConfiguration 스타터 JAR
    └── teams-demo-app/                  # 빌링 시나리오 테스트용 REST API & 검증 웹 콘솔
```

---

## 3. 어떤 연동 방식을 선택해야 할까요?

> [!IMPORTANT]
> **Office 365 Connectors(레거시 Incoming Webhook) 은퇴 안내**
> Microsoft Teams의 기존 Office 365 Connectors 기반 Incoming Webhook은 **2026년 5월 완전히 은퇴(Retired)** 되었습니다.
> 신규 연동은 **Teams Workflows 앱(Power Automate 기반)**, **Teams Bot(Teams SDK / Bot Framework)**, **Microsoft Graph API**를 사용하세요.

```mermaid
flowchart TD
    Start["MS Teams 알림 연동 방식 선택"] --> Q1{"채널/채팅에서 버튼 응답이나\n대화형 봇이 필요한가요?"}
    Q1 -- "아니오 (단방향 알림 위주)" --> Q2{"채널/그룹 채팅을\n동적으로 생성하거나\n@태그·Urgent 푸시가 필요한가요?"}
    Q1 -- "예 (양방향)" --> Q3{"단순 승인/반려 응답인가요?\n(또는 @웹훅 멘션 조회)"}

    Q2 -- "아니오" --> W1["Workflows Incoming Webhook\n(teams-notify 기본 지원 · 듀얼 웹훅)"]
    Q2 -- "예" --> G1["Workflows 커넥터 / Graph API\n(Create chat/channel · importance: urgent)"]

    Q3 -- "승인/반려 대기" --> W2["Workflows\n(Post adaptive card and wait for a response)"]
    Q3 -- "채널 @멘션 즉시 조회" --> OW["Outgoing Webhook\n(5초 이내 동기 HTTP 응답)"]
    Q3 -- "고도화된 UI/동적 갱신" --> BOT["Teams Bot\n(Action.Execute / User-Specific Views)"]
```

| 연동 방식 | 전송 대상 | 카드 지원 범위 | 양방향(사용자 응답) | 주요 용도 |
| :--- | :--- | :--- | :--- | :--- |
| **Workflows Incoming Webhook** | 채널, 그룹 채팅, 1:1 채팅 | Adaptive Card(최대 v1.6), MessageCard(렌더링만) | 단독 불가 → Workflows 응답 대기 액션 조합 필요 | CI/CD, 운영 알림, 외부 시스템 Webhook 연동 |
| **Workflows (Power Automate 커넥터)** | 표준/공유 채널, 그룹 채팅, 1:1 채팅 | 텍스트/HTML, Adaptive Card | `Post adaptive card and wait for a response` 등 | 노코드 승인 플로우, **동적 채널/그룹 채팅 생성** |
| **Teams Bot (Bot Framework / Teams SDK)** | 채널(스레드), 그룹 채팅, 1:1 채팅 | 전체 카드(Adaptive, Hero, Thumbnail, List, Receipt 등) | `Action.Execute`, `Action.Submit`, `task/fetch` | 맞춤형 챗봇, 동적 카드 갱신(User-Specific Views) |
| **Outgoing Webhook** | 표준 채널 (`@멘션` 호출) | Adaptive Card, Hero, Thumbnail 등 (동기 응답) | `@웹훅이름` 멘션 시 HTTP POST → 5초 내 응답 | 사내 단순 질의응답, 원장 즉시 조회 |
| **Microsoft Graph API** | 채널(비공개 포함), 그룹 채팅 | HTML 본문, 첨부 카드(`attachments`), `@mention` | Change Notifications(`POST /subscriptions`) | 엔터프라이즈 백엔드 직접 연동, `Urgent` 경보 |

---

## 4. 문서 전체 카탈로그

### 4.1 MS Teams 공통 스펙 · Workflows 가이드 (`docs/`)

| 번호 | 문서 | 핵심 내용 |
| :---: | :--- | :--- |
| **01** | [01_backend_message_and_webhook_json.md](./docs/01_backend_message_and_webhook_json.md) | Workflows Webhook, Bot Activity, Graph `chatMessage`, Outgoing Webhook 요청/응답 JSON 및 크기·Rate Limit 제한 |
| **02** | [02_card_types_and_action_cards_json.md](./docs/02_card_types_and_action_cards_json.md) | `MessageCard`, `Hero`, `Thumbnail`, `List`, `Receipt`, `Sign-in`, `Carousel` JSON 예시 및 지원 매트릭스 |
| **03** | [03_adaptive_cards_and_backend_handling_json.md](./docs/03_adaptive_cards_and_backend_handling_json.md) | Adaptive Card 입력 폼·레이아웃·Teams 확장(`msteams` 폭 확장, `@mention`), `Action.Submit` vs `Action.Execute`, `refresh` |
| **04** | [04_workflows_webhook_and_messaging_guide.md](./docs/04_workflows_webhook_and_messaging_guide.md) | Webhook 트리거 설정·보안·`Parse JSON` 매핑, 카드 전송 및 양방향 응답 대기, 실무 주의사항(Gotchas) |
| **05** | [05_workflows_create_channel_and_group_chat.md](./docs/05_workflows_create_channel_and_group_chat.md) | `Create a chat`, `Create a channel`, 멤버 추가, 동적 ID 바인딩 및 E2E 시나리오 |
| **06** | [06_workflows_ui_and_expressions_step_by_step.md](./docs/06_workflows_ui_and_expressions_step_by_step.md) | Teams 채팅에서 워크플로 생성 클릭 순서, 흐름 편집기 조작, 동적 콘텐츠(`⚡`) vs 수식(`fx`) 치트시트 |

### 4.2 Java 17 / Spring Boot 3 알림 라이브러리 (`teams-notify/`)

| 문서 | 핵심 내용 |
| :--- | :--- |
| **[teams-notify/README.md](./teams-notify/README.md)** | **Part 1**: `TeamsNotifier` 연동(Maven/Gradle, 듀얼 웹훅, 12개 `teams.*` 프로퍼티, `HMAC-SHA256` 서명 링크) · **Part 2**: 데모 콘솔(`/ops`, `/ops/formats`), 6종 Adaptive Card 쇼케이스 및 전체 REST API |
| **[teams-notify/docs/INTELLIJ_RUN_GUIDE.md](./teams-notify/docs/INTELLIJ_RUN_GUIDE.md)** | IntelliJ IDEA 멀티 모듈 인식, JDK 17 설정, 듀얼 웹훅(`TEAMS_WEBHOOK_URL`, `TEAMS_MESSAGE_WEBHOOK_URL`) 실행 구성 및 트러블슈팅 |
| **[teams-notify/docs/CODING_RULES.md](./teams-notify/docs/CODING_RULES.md)** | **사내 공용 라이브러리 10대 필수 기준**: 도메인 중립성, 3-계층 무의존성, `Clock`/`Locale` 독립성, `teams.enabled`, 보안 위생, `release=17`·`-sources`/`-javadoc` 패키징, 메타데이터 1:1 검증 및 코드 감사 매트릭스 |
