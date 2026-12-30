# 74. LLM 라우팅 — Google AI Studio 직결 추가 + 호출 지점별 1·2·3순위 (2026-12-15)

> 종원 요청(원문): "현재 앱의 LLM 라우팅 방식은 OpenRouter, Cluade API가 있는데 여기에 Google AI Studio API의 라우팅을 추가했으면 한다. (…) 각 모드나 토글 별 1순위, 2순위(폴백), 3순위(폴백) 경로를 어드민 페이지에서 직접 설정할 수 있었으면 한다."
>
> 상태: **2026-12-31 2차 — Google 직결이 기본 1순위(채팅 Helium, 무거운 작업 Neon), 운영 반영됨. 자세한 것은 §8.** 1차(채팅 8칸 라우팅·어드민 화면)는 2026-12-15 구현. BE 워크트리 `MuseLab\aichat-llm-routing`, 어드민 워크트리 `LucidChat-Front\LucidChat-Admin-llm-routing` (둘 다 브랜치 `feature/llm-routing`). 목업(종원 컨펌 2026-12-15) `docs/74_assets/llm_routing_admin_mockup.html`.

## 1. 현행 실측 (2026-12-15, `origin/master` b263f88 코드 기준)

종원의 기억 "기본 Claude, 폴백 OpenRouter, 모드·토글별 차이"는 **스트리밍 채팅의 일반 칸에만 맞다.** 나머지는 전부 OpenRouter 단독이다.

| 호출 지점 | 지금 1순위 | 폴백 | 근거 |
|---|---|---|---|
| 자유·스토리 채팅 — 일반 | Claude 직결 `claude-sonnet-5-5`(적응형 사고, effort low) | OpenRouter `openai.model`(yml `google/gemini-3-flash-preview`) — AI Studio 고정 → 첫 토큰 초과 시 Vertex 재시도 | `ChatModelChain.run`, `SlotCodeDefaults.compute` |
| 자유·스토리 채팅 — 부스트 | OpenRouter `openai.pro-model`(Claude 없음 — `claude-console.boost-model` 공란) | 같은 모델 Vertex 재시도 | 위와 같음, docs/57 |
| 자유·스토리 채팅 — 시크릿 / 시크릿+부스트 | OpenRouter `openai.model` / `pro-model`(Claude는 코드로 항상 건너뜀) | 같은 모델 Vertex 재시도 | `SlotResolver`(시크릿 칸 Claude 제거) |
| 극장 배치 | OpenRouter — 캐릭터 `llm_model_name` → 부스트·분기 직후·마지막 챕터는 pro → 그 밖 기본 | 없음(잘림 시 예산 2배 1회) | `TheaterModelResolver`, `TheaterBatchGenerator` |
| 극장 분기 선택지·엔딩·명령 분류 | OpenRouter 기본 또는 pro(코드 규칙) | 없음 | `TheaterBranchService` 등 |
| 기억 요약·히로인 기억·스토리 이월·디렉터·속마음·엔딩 변환 | OpenRouter `openai.sentiment-model` | 없음(HTTP 401·429·5xx 3회 재시도) | `MemoryService` 등, `OpenRouterClient.chatCompletion` |
| 씬 일러 프롬프트 | OpenRouter `SCENE_DIRECTOR_MODEL` 없으면 기본 | 없음 | `SceneDirectorService` |
| UGC 제작(구조화·심사 확정·루틴·그림 판독) | OpenRouter(제작 설정 모델) | 없음 | `service/ugc/*` |
| 음성 대본 정리 | OpenRouter(TTS 설정 모델) | 없음 | `TtsInputFormatter` |
| 도우미 노아 | Claude 직결 `claude-haiku-5-5`(SDK + 도구 호출) | 없음(장애 시 정적 응답) | `HelperLlmClient` |
| 술배틀(플레이그라운드) | master에 없음(브랜치 `claude/playground-stage-c6ca6b`) | — | — |

- 이미 있는 "AI Studio"는 **OpenRouter 안의 업스트림 고정**(`provider.order=["Google AI Studio"]`)이다. 이번에 추가한 것은 OpenRouter를 거치지 않는 **Gemini API 직결**이다.
- **[미확인] 운영 `.env`**: `OPENAI_PRO-MODEL`이 지금도 부스트 모델을 정하는지(메모리 기록상 2026-11-14 `google/gemini-3.1-pro-preview`)는 이번 세션에서 프로드 SSH가 auto mode에 거부돼 확인하지 못했다. 운영 `.env` 키 이름 목록도 같은 이유로 미확인.
- 운영 프롬프트 실험실에 라이브 버전이 있으면 위 "코드 기본값" 위에 칸별 오버라이드가 얹힌다(어드민 화면의 "지금 적용되는 경로" 열은 그 실효값을 보여 준다).

## 2. 설계 결정 (권고안 — 구현에 반영)

### 2-1. 프롬프트 실험실과의 관계 → **화면·저장소 분리, 라우팅이 "어디로·무슨 모델"을, 실험실이 "어떻게"를 정한다**

- 라우팅을 정한 호출 지점: 순서·프로바이더·모델 = 라우팅. 사고·effort·최대 토큰·온도·패널티·JSON 모드·OpenRouter 서킷 라우팅 = 실험실 칸 실효값(없으면 코드값). 실험실의 `claude.model`·`openrouter.model`은 그 호출 지점에서 무시된다.
- 라우팅을 안 정한 호출 지점: **지금과 똑같다**(실험실 체인 그대로).
- 합치지 않은 이유: 실험실 저장은 모드 단위 버전 + 9단계 게이트(LLM 8~10콜)다. 라우팅은 장애 때 30초 안에 바꿔야 하는 운영 손잡이라 게이트가 가벼워야 하고, 실험실이 다루지 않는 호출 지점(보조 호출)까지 넓혀야 한다.
- 남는 일: 실험실 모델 탭에 "이 칸은 라우팅이 관리 중" 표시(어드민 구현 때 같이).

### 2-2. 폴백 발동 조건

| 상황 | 동작 |
|---|---|
| HTTP 오류(4xx·429·5xx)·연결 실패·첫 토큰 데드라인 초과·쿨다운 중 | 다음 순위 |
| 끝까지 받았지만 못 쓰는 응답(거절·안전 차단·잘림·빈 응답·채팅 JSON 아님) | 다음 순위 |
| 스트리밍 도중 끊김 — 첫 씬이 유저에게 나가기 전 | 다음 순위(유저는 모른다) |
| 스트리밍 도중 끊김 — 첫 씬이 이미 나간 뒤 | 다음 순위로 가되 첫 씬·이벤트 상태는 다시 쏘지 않는다(기존 Claude→OpenRouter 폴백과 같은 규칙. 첫 씬과 뒤 씬의 작성 모델이 달라질 수 있다) |
| 모든 순위 실패 | 턴 실패(기존 보상 롤백·오류 SSE 그대로) |

- OpenRouter 순위 안에서는 기존 서킷(AI Studio 고정 → 첫 토큰 초과 시 Vertex)이 그대로 돈다. 순위의 모델이 코드 기본 단계와 다르면 전역 서킷에 실패를 기록하지 않는다(실험실 단계와 같은 격리).
- Google 직결 쿨다운: 키 문제 600초(경로 전체), 429·5xx·시간 초과 30초(그 모델), 요청 오류 3연속 600초(그 모델). 저장·되돌리기 때 초기화.

### 2-3. 모델 이름

순위마다 **그 프로바이더의 모델 ID를 그대로 적는다**(자동 변환 없음). 검증이 꼴을 본다: Claude `claude-…`, AI Studio는 `/` 없음(`gemini-3-flash-preview`), OpenRouter는 `제공사/모델`. 화면은 추천 목록을 주되 직접 입력을 허용한다.

OpenRouter 순위의 제공사 고정: `google/…` 모델은 칸의 라우팅(기본 서킷 = AI Studio 고정 → TTFT 초과 시 Vertex)을 그대로 쓰고, 그 밖의 모델(`anthropic/…` 등)은 자동 라우팅으로 보낸다(AI Studio 고정을 실으면 404).

Claude 순위의 사고·effort·maxTokens는 그 칸의 Claude 모델과 **같은 모델일 때만** 칸 값을 쓴다. 다른 모델이면 코드 규칙(모델명 규칙·properties·모드 기본값).

극장(THEATER) 방의 난입 턴은 자유 모드 칸을 빌려 쓰지만 라우팅을 타지 않는다(`run(…, routable=false)`).

### 2-4. 비었을 때 = 현행과 바이트 동일

`ChatModelChain.run`은 그 호출 지점에 라우팅이 없으면 예전 코드를 한 글자도 바꾸지 않고 탄다. `LlmRouteChainTest.noRouteForPoint_sendsTodaysBytes`가 (라우팅 없음 / 빈 설정 / 킬 스위치 / 다른 칸만 설정) × 8칸의 실제 전송 바이트를 기존 오라클 문자열과 대조한다.

### 2-5. 즉시 반영·감사·되돌리기·저장 차단

- 저장 = `llm_route_versions`에 새 행(불변) → 커밋 뒤 메모리 교체(다음 턴부터). 감사 로그 `LLM_ROUTE_SAVE|REVERT|CLEAR`.
- 되돌리기 = 그 버전 설정을 새 버전으로 다시 저장. "전부 비우기" = 빈 설정 저장.
- 저장 차단(정적 검증): 모르는 호출 지점·프로바이더, 모델 공란·꼴 불일치, **서버에 키 없는 프로바이더**, 시크릿 칸의 Claude, 시크릿 칸의 허용 목록 밖 OpenRouter 모델(`PROMPT_LAB_SECRET_MODEL_PREFIXES`), 같은 순위 중복, 4순위 이상, 사유 공란, 낡은 base 버전(409).
- 저장 전 연결 시험: 새로 들어온 (프로바이더, 모델, 사고 수준)마다 실제 호출 1회. 키·권한·없는 모델·잘못된 요청(4xx)이면 저장 차단, 429·5xx·시간 초과는 경고만(장애 중에 폴백 순위를 바꾸는 저장을 막지 않는다). 되돌리기는 연결 시험을 하지 않는다. 화면의 수동 연결 시험(`/ping`)도 발행자만, 정적 검증을 통과한 순위만 보낸다(유료 실제 호출).
- 쓰기 권한 = 실험실과 같은 `PROMPT_LAB_PUBLISHERS`.

## 3. Google AI Studio 직결 — 실측 (2026-12-15, 개발기 키로 실서버 호출)

공식 문서는 2026-12 현재 새 Interactions API 중심으로 다시 쓰여 있어 `generateContent`의 세부는 실측으로 확정했다.

| 항목 | 실측 결과 | 구현 |
|---|---|---|
| 엔드포인트 | `POST /v1beta/models/{model}:streamGenerateContent?alt=sse` / `:generateContent` 200 | 키는 헤더 `x-goog-api-key`(URL에 넣지 않음) |
| 스트림 형식 | `data: {응답 JSON}` 줄 나열, **`[DONE]` 없이 종료**, 마지막 청크에 `finishReason` | 스트림 끝 = 종료, `finishReason` 없으면 부분 응답 |
| usage | 모든 청크에 누적 `usageMetadata`. `thoughtsTokenCount`는 `candidatesTokenCount`에 **미포함**(76+72+221=369) | 출력 토큰 = 보이는 출력 + 사고(과금 기준) |
| 패널티 | `frequencyPenalty`·`presencePenalty` → **400 "Penalty is not enabled for this model"**(3-flash·3.1-pro·3.8-flash) | 보내지 않음 |
| 온도 | 문서: 3.6 Flash 이후 무시(곧 400), 그 전 Gemini 3은 기본값 권고 | 보내지 않음 |
| 사고 수준 | `thinkingConfig.thinkingLevel: "LOW"` 200 | 항상 명시(기본 low, 순위별 minimal·low·medium·high) |
| JSON 모드 | `responseMimeType: application/json`(스키마 없이) 200, 유효 JSON | 칸 JSON 모드가 none이 아니면 켬 |
| 같은 role 연속 | 200 | Claude 변환과 같은 규칙으로 병합해 보냄 |
| 안전 설정 | 4범주 `OFF` 200 | 항상 명시(문서상 2.5 이후 기본도 Off) |
| 잘못된 키 | **HTTP 400** `INVALID_ARGUMENT` + `details[].reason=API_KEY_INVALID`(401 아님) | 키 오류로 분류 → 경로 전체 600초 쿨다운 |
| 없는 모델 | 404 `NOT_FOUND` | 요청 오류 |
| 모델 ID | `models.list`: `gemini-3-flash-preview`, `gemini-3.1-pro-preview`, `gemini-3.8-flash`, `gemini-3.6-flash`, `gemini-3.5-flash-lite` 등 — OpenRouter ID에서 `google/`만 뗀 것과 같다 | 추천 목록 |

- 새 Java 클라이언트로 실호출(스트림+일반): `gemini-3-flash-preview` 첫 토큰 3.3초, `gemini-3.1-pro-preview` 4.2초, `gemini-3.8-flash` 1.8초(사고 low, 프롬프트 140토큰 — 운영 프롬프트 크기에서는 미측정).
- **[확인필요: 실응답 미관측]** 안전 차단(`promptFeedback.blockReason`, `finishReason=SAFETY|PROHIBITED_CONTENT`)·429·5xx 본문. 코드는 "STOP이 아닌 종료 = 못 쓰는 응답"으로만 처리한다. 시크릿(성인 수위) 프롬프트에서 직결 경로가 OpenRouter 경유와 같은 통과율을 보이는지 **미측정**.
- 문서 기준 주의: 프리뷰 모델은 최소 2주 전 고지 후 내려간다(`gemini-3-pro-preview`는 이미 종료). 사용량 한도는 키가 아니라 프로젝트 단위, 등급(무료·Tier 1~3)에 따라 다르다.
- docs/61 지적 4건: 사고 수준 미지정 → 직결은 항상 명시(해결) / 온도 권고 위반 → 직결은 온도 미전송(해결) / usage 미기록 → 실행 기록에 입력·출력(사고 포함) 토큰 기록(해결) / 한국어 대사 지시 부재 → 프롬프트 문제라 범위 밖. OpenRouter 경유 경로는 손대지 않았다(바이트 동일 유지).

## 4. 구현 (BE)

| 파일 | 역할 |
|---|---|
| `config/GoogleAiStudioProperties` | 프리픽스 `google-ai-studio`, 키 `GOOGLE_AI_STUDIO_API_KEY`(프리픽스 `gemini`·`google` 금지 — 개발기에 `GEMINI_API_KEY`가 전역 등록돼 있다) |
| `external/GoogleAiClient` | 스트림(`tryStream`, 던지지 않음)·일반(`generate`)·쿨다운·오류 분류 |
| `service/llmroute/LlmRouteConfig`·`Catalog`·`Validator` | 설정 형식·호출 지점 8개·정적 검증 |
| `service/llmroute/LlmRouteRuntime` | 라이브 스냅샷(기동 로드, 커밋 뒤 교체, 검증 탈락 호출 지점만 코드 경로) |
| `service/llmroute/LlmRouteStats` | 호출 지점별 24시간 집계(메모리 — 재시작하면 0) |
| `service/llmroute/LlmRouteAdminService` + `controller/admin/AdminLlmRouteController` | `/api/v1/admin/llm-routes/{state,versions,validate,ping,live,revert}` |
| `service/promptlab/ChatModelChain.runRouted` | 저장된 순위대로 시도·폴백 |
| `db/migration/V50__llm_routing.sql`(2026-12-31 V45에서 옮김) | `llm_route_versions` |

**어드민(LucidChat-Admin)**

| 파일 | 역할 |
|---|---|
| `src/pages/LlmRoutesPage.jsx` | `/llm-routes` 화면 — 호출 지점별 순위 표, 순위별 연결 시험, 저장(사유)·변경 이력·되돌리기·전부 비우기. 판정은 전부 서버(`/validate`, 저장 시 연결 시험) |
| `src/components/llmroute/api.js` | API 모듈·오류 본문 해석(`issues`·`pings`는 본문 최상위) |
| `src/components/llmroute/RoutingNotice.jsx` | 프롬프트 실험실 모델 탭의 "라우팅이 관리 중인 칸" 안내 |

목업과 다른 점: 극장·보조 호출 행은 서버에 없어 표에서 빼고 문구로 대신했다(§6-1). 순위마다 "연결 시험" 버튼과 변경 이력의 "설정 보기"를 더했다.

설정 JSON 예:

```json
{"routes":{"FREE.BOOST":[{"provider":"GOOGLE","model":"gemini-3.1-pro-preview","thinking":"low"},
                         {"provider":"OPENROUTER","model":"google/gemini-3.1-pro-preview"}]}}
```

## 5. 런북

**켜기**
1. 종원: AI Studio에서 키 발급 → 운영 `/opt/lucid/.env`에 `GOOGLE_AI_STUDIO_API_KEY=…` 한 줄(백업 `cp -p .env .env.bak-<날짜>-google-ai`) → `docker compose -f docker-compose.prod.yml up -d app`. 기동 로그 `[GOOGLE-AI] 직결 경로 활성` 확인.
2. 어드민 → LLM 라우팅 → 호출 지점의 순위 선택 → 저장(사유 필수). 저장 전 연결 시험이 돈다.
3. 확인: 그 모드로 1턴 → 화면의 "최근 24시간" 열, 서버 로그 `[GOOGLE-AI] Complete` 또는 `[V1-ROUTE] … 응답`.

**되돌리기(빠른 순)**
1. 어드민 변경 이력에서 "이 버전으로 되돌리기" 또는 "전부 비우기" — 다음 턴부터.
2. 어드민이 안 되면: `.env`에 `LLM_ROUTING_ENABLED=false` → app 재생성. 저장된 라우팅을 읽지도 적용하지도 않는다(전 호출 지점 코드 경로).
3. 키만 빼기: `GOOGLE_AI_STUDIO_API_KEY` 삭제 → 재생성. Google 순위가 든 호출 지점은 로드 검증에서 탈락해 코드 경로로 내려간다(화면에 탈락 표시).
4. 스키마: **코드를 먼저 되돌린 뒤** `DROP TABLE llm_route_versions;`(참조 없음) + `flyway_schema_history`의 V50 행 삭제. ⚠ 운영은 `ddl-auto: validate`라 이 코드가 떠 있는 채로 테이블만 지우면 엔티티 검증에서 기동이 실패한다.

**알아둘 것**
- 라우팅을 탄 턴도 실험실 실행 기록·조기 감시에 그 칸의 실험실 버전 번호로 들어간다. 라우팅을 바꾼 직후의 실패율 변화는 실험실 버전 탓이 아닐 수 있다 — `fallback_reason`이 `route:`로 시작하면 라우팅을 탄 턴이다.
- 마이그레이션 번호는 V50이다(운영 최신 V49, 2026-12-31 확인). 술배틀 브랜치의 V45는 이제 V51 이상으로 올려야 한다(운영 Flyway는 out-of-order 꺼짐).

**env**

| 이름 | 기본 | 뜻 |
|---|---|---|
| `GOOGLE_AI_STUDIO_API_KEY` | (없음) | 없으면 Google 직결 꺼짐 — 라우팅에서 고를 수 없다 |
| `GOOGLE_AI_STUDIO_FIRST_TEXT_DEADLINE_MS` | 20000 | 연결+사고+첫 텍스트 상한 |
| `LLM_ROUTING_ENABLED` | true | 킬 스위치 |
| `PROMPT_LAB_PUBLISHERS` | (기존) | 라우팅 쓰기 권한도 이 목록 |

## 6. 범위 밖·열린 항목 (종원 결정 필요)

1. **극장 배치·보조 호출 라우팅(목업의 아래 두 묶음)** — 극장 배치·엔딩은 §8에서 기본 1순위만 붙었다(어드민에서 순위를 고르는 칸은 아직 없다). 아래는 1차 때의 메모. 이 호출들은 스트리밍이 아니라 Claude 비스트림 경로가 따로 필요하고(없음), 호출부 25곳을 공용 진입점으로 모아야 한다. 권고: 2차로 OpenRouter ↔ AI Studio 두 경로만 먼저.
2. **도우미 노아** — §8에서 Google → Claude 순서가 됐다. 어드민에서 고르는 칸은 없다.
3. **술배틀·스토리 시뮬레이터** — master 합류 때 `ChatModelChain`을 쓰면 자동으로 라우팅을 탄다. 별도 클라이언트를 쓰면 대상 아님.
4. **마이그레이션 번호** — V50으로 정리(§5).
5. **OSIV** — 저장 시 연결 시험(최대 수십 초) 동안 요청 스레드가 DB 커넥션을 쥘 수 있다(open-in-view 기본). 관리자 1명의 드문 저장이라 그대로 뒀다.
6. **폴백 집계는 메모리** — 재시작하면 0. 채팅 턴은 `prompt_lab_runs.fallback_reason`에 `route:claude=…>google=…`로도 남는다(14일).
7. 시크릿 칸의 직결 경로 약관: 2026-12-31에 읽었다 → §8-5.

## 7. 검증 기록

| 항목 | 결과 |
|---|---|
| 미설정 시 기존과 동일 | `LlmRouteChainTest.noRouteForPoint_sendsTodaysBytes` 통과(4가지 라우팅 상태 × 8칸, 실제 전송 바이트) + 기존 `ModelChainRequestIdentityTest` 통과 |
| 폴백 순서 | 1순위 Claude 실패 → 2순위 Google 실패 → 3순위 OpenRouter 응답 / 2순위 응답 시 3순위 미호출 / 전부 실패 = 턴 실패 / 첫 씬 중복 없음 — 테스트 통과(1·2순위 실패는 모의, 3순위는 실제 OpenRouter 클라이언트가 로컬 서버로) |
| Google 직결 실제 호출 | 통과 — 3개 모델 스트림+일반(`GoogleAiClientLiveTest`, 개발기 키) |
| Google 클라이언트 파싱 | 실서버 캡처(`src/test/resources/google-ai`) 재생 통과. 차단·잘림 본문은 합성(미관측) |
| Claude 직결·OpenRouter 실제 호출 | 통과(2026-12-15, 개발기 키) — 어드민 연결 시험으로 `claude-haiku-5-5`·`claude-sonnet-5-5`, `google/gemini-3-flash-preview`·`google/gemini-3.8-flash`, `anthropic/claude-haiku-5.5`(자동 라우팅) 응답. 운영 키로는 배포 후 연결 시험으로 다시 확인 |
| 실제 서버에서의 폴백(1순위 강제 실패) | 통과(2026-12-15, 로컬 워크트리 서버 + 격리 DB 복제본, 실제 채팅 턴) — 저장된 순위 Google → Claude → OpenRouter에서 ① Google 키를 틀리게 넣고 기동: 1순위 `auth` 실패 → 2순위 Claude 응답, 실행 기록 `fallback_reason=route:google=auth` ② 바로 다음 턴: 1순위 `key_cooldown`으로 건너뜀 → 2순위 응답 ③ Claude 키도 틀리게: `route:google=auth>claude=auth` → 3순위 OpenRouter 응답. 세 턴 모두 유저 쪽 SSE는 `first_scene` 1회 + `final_result` 1회. 화면 집계(2순위로·3순위로·마지막 사유)도 맞게 올랐다. 운영 서버에서는 미측정 |
| 어드민 API·화면 통합(실 DB) | 통과(로컬, 격리 DB) — 화면에서 순위 입력 → 서버 검증 표시 → 순위별 연결 시험 → 저장(v1) → 재기동 후 로드 → 없는 모델 저장 차단(PING_FAILED) → 다른 저장과 충돌(409) → 되돌리기(v3) → 읽기 전용 계정(입력 전부 잠김, 연결 시험 거절). V45 SQL은 격리 DB에 직접 적용해 생성 확인(Flyway 경유 적용은 운영 배포 때 처음) |
| 스프링 컨텍스트 기동(빈 연결) | 통과 — `AichatApplicationTests.contextLoads`(로컬 DB, Flyway 끔·더미 JWT 비밀). 로그 `[LLM-ROUTE] 런타임 켜짐`·`GOOGLE_AI_STUDIO_API_KEY 없음 — 직결 경로 비활성` 확인. 로컬 DB에 `llm_route_versions`가 ddl-auto로 생겼다 |
| 전체 테스트 | 1037건 중 실패 2 — 둘 다 기존 환경 문제(로컬 DB Flyway 체크섬, CRLF 픽스처 `StoryDirectorPromptAssemblerContractTest`). 검토 반영 뒤에는 대상 묶음만 재실행(통과) |
| 별도 컨텍스트 검토 | Opus 검토 1회 — 지적 13건 중 11건 코드 반영(극장 턴 제외·비Google OpenRouter 고정 해제·스트림 누수·연결 시험 권한/검증·사고 수준 재시험·실패 결과의 프로바이더 표기·TTFT 재시도 사유 보존·강등 뒤 409 등), 2건은 문서화(조기 감시 귀속, 시크릿 칸 Google 직결 약관 — §6). 미설정 경로·서킷·트랜잭션·키 노출에서는 지적 없음 |
| 어드민 화면 별도 검토 | Opus 검토 1회 — 높음 2건(새로 고침 뒤 남의 저장을 되돌릴 수 있음, 프로바이더를 바꾸면 뒤 순위가 지워짐)·중간 7건 전부 반영, 낮음 8건 중 6건 반영. 안 한 것: 탈락한 저장 순위를 칸에 미리 표시(배너와 "적용 안 됨" 칩으로만 보인다), 뒤로 가기 버튼에 대한 미저장 경고(앱이 BrowserRouter라 링크 클릭만 잡는다). 읽기 전용·킬 스위치·강등 화면 중 킬 스위치·강등은 **미측정**(코드만) |
| Google 시간 초과·쿨다운(429·5xx) | **미측정** — 테스트 없음(실응답 미관측) |

## 8. 2차 (2026-12-31) — Google 직결을 기본 1순위로

> 종원 결정(원문): "급한대로 Google AI Studio 루트를 1순위로 설정하자(채팅 모델은 Gemini Helium, 무거운 작업은 Neon으로)"
>
> 까닭: Anthropic 콘솔 크레딧이 바닥나 Claude 직결만 쓰던 기능(작품 모드·노아·만약에)이 멈췄다.

### 8-1. 모델 (공식 문서와 실제 호출로 확인, 2026-12-31)

| | Helium | Neon |
|---|---|---|
| ID | `gemini-helium` | `gemini-4-neon` |
| 문맥 / 출력 한도 | 1,048,576 / 65,536 (출력 한도에 사고 토큰 포함) | 같음 |
| 사고 수준 | minimal·low·medium·high·xhigh | low·medium·high·xhigh (minimal은 400) |
| 구조화 출력(`responseJsonSchema`) | 됨 | 됨 |
| 100만 토큰당 입력 / 출력 / 캐시 읽기 | $1.50 / $7.50 / $0.075 | $3.00 / $15.00 / $0.15 |
| 무료 등급 | 있음 | **없음** — 결제가 켜진 키여야 한다 |

`gemini-4-helium`도 응답하지만 문서에는 없고 응답의 모델 이름이 `gemini-helium`이다. temperature·top_p는 받아도 무시된다. 2027-01-12부터 Gemini 4의 캐시 쓰기가 1.25배가 된다.

### 8-2. 순서가 정해지는 법

1. 어드민에 저장된 순위(채팅 8칸) — 있으면 그대로.
2. 프롬프트 실험실에서 그 칸의 **모델을 직접 골랐으면** 그 모델(온도·길이·프롬프트만 바꾼 설정은 해당 없음).
3. **기본 1순위 = Google**(`service/llmroute/GoogleFirst`). 실패하면 원래 경로(Claude → OpenRouter, 또는 OpenRouter)를 그대로 탄다.

키가 없거나 스위치가 꺼져 있으면 3이 통째로 없다 — 원래 경로의 요청은 바이트까지 예전과 같다. 시크릿 턴은 3을 타지 않는다(8-5).

### 8-3. 호출 지점 전수표

| 묶음 | 호출 지점 | 1순위 | 다음 |
|---|---|---|---|
| 채팅 | 자유·스토리 일반 | Helium, 사고 low | Claude Sonnet 5.5 → OpenRouter |
| 채팅 | 자유·스토리 부스트 | Helium, 사고 medium | OpenRouter(부스트 모델) |
| 채팅 | 작품 모드 장면·주인공 후보·들어가는 까닭·장면 끝 | Helium | Claude |
| 채팅 | 만약에(시뮬레이터) 보조 호출 6종 | Helium | Claude → 정적 폴백 |
| 채팅 | 도우미 노아 | Helium(도구 호출 변환 `HelperGoogleBridge`) | Claude |
| 무거운 작업 | 작품 모드 제안·살 붙이기·설계도·장 쓰기·결말·다시 쓰기 | Neon | Claude |
| 무거운 작업 | 극장 배치·극장 엔딩 | Neon, 사고 low, 60초 | OpenRouter |
| 무거운 작업 | UGC 캐릭터·세계관 구조화, 루틴 | Neon | OpenRouter |
| 그대로 | **시크릿 턴 전부**(채팅·극장·만약에) | OpenRouter(만약에는 Claude) | — |
| 그대로 | 극장 방 난입 턴, 극장 분기 선택지·명령 분류 | 원래 경로 | — |
| 그대로 | 기억 요약·히로인 기억·스토리 이월·디렉터·속마음·V1 엔딩, 씬 일러 디렉터, UGC 심사·그림 판독, TTS 대본, 검열 게이트 | OpenRouter | — |

"그대로"에 둔 까닭: Claude를 쓰지 않아 지금도 돌고 있고, 기억 요약 묶음은 시크릿 대화가 섞일 수 있다. 부스트의 사고 수준을 medium으로 둔 것은 일반과 모델이 같아졌기 때문이다(유료 기능의 차이를 남기려고 — 작업자 판단).

알아둘 것: 시크릿을 켰다가 끈 방은 지난 시크릿 대화가 맥락에 남은 채 일반 칸으로 나간다. Claude 직결 때부터 같던 동작이고 이번에 바꾸지 않았다.

### 8-4. 끊겼을 때

- 채팅: 1순위가 첫 장면을 내보낸 뒤 끊겨도 원래 경로가 이어받고, 첫 장면은 다시 나가지 않는다. 실행 기록 `fallback_reason = route:google=<까닭>>…`.
- 작품 모드: 글이 이미 나간 뒤에는 그 호출 안에서 공급자를 바꾸지 않는다(문장이 섞이므로). 다시 부르면 60초 동안 Claude부터. 429·5xx·연결 오류는 2번까지 다시 부르되, 장면은 15초가 지났으면 바로 다음 경로로.
- 작품 모드의 "거절"은 내용 때문에 막힌 것(SAFETY·PROHIBITED_CONTENT·BLOCKLIST·SPII)만이다. 그 밖의 중단은 잘림으로 보고 다시 시도한다.
- 노아: 채팅과 쿨다운을 나눠 갖지 않는다. 한 번 실패하면 60초 동안 Claude부터, Claude가 시작한 턴은 끝까지 Claude.
- 무거운 JSON: 오류·시간 초과·잘림·JSON 아님·장면 0개면 원래 경로.

### 8-5. 안전 설정과 약관

- **안전 설정**: 조절할 수 있는 4가지(괴롭힘·혐오·성적·위험)를 모두 `OFF`로 보낸다. 우리가 더 막는 것은 없다. 아동 안전 같은 내장 보호는 끌 수 없고, 거기 걸리면 "차단"으로 오고 다음 경로로 넘어간다.
- **시크릿**: Google의 생성형 AI 금지 사용 정책은 노골적 성적 내용 생성을 금지한다. 성인 인증이나 픽션이라는 예외가 없다(2027-01-05 개정판도 같다). 그래서 **시크릿은 직결로 보내지 않는다.** 기존 시크릿 경로(OpenRouter가 부르는 Gemini)도 같은 정책이 걸릴 수 있다 — 종원 판단 대기.
- **나이**: Gemini API 약관은 18세 미만이 대상이거나 접근할 가능성이 큰 서비스에서의 사용을 금지한다. 우리 서비스는 성인 전용이 아니다 — 종원 판단 대기.
- **키 종류**: 결제가 꺼진 키로 보낸 글은 학습과 사람 검토에 쓰일 수 있다. 결제가 켜진 키는 아니다.

### 8-6. 스위치

| env | 기본 | 뜻 |
|---|---|---|
| `LLM_GOOGLE_FIRST_CHAT` / `LLM_GOOGLE_FIRST_HEAVY` | true | false면 그 묶음은 예전 순서 |
| `LLM_GOOGLE_CHAT_MODEL` / `LLM_GOOGLE_HEAVY_MODEL` | gemini-helium / gemini-4-neon | |
| `LLM_GOOGLE_CHAT_THINKING` / `LLM_GOOGLE_BOOST_THINKING` / `LLM_GOOGLE_HEAVY_THINKING` | low / medium / low | 작품 모드는 자기 설정(`novel.*-effort`)을 쓴다 |
| `LLM_ROUTING_ENABLED` | true | false면 저장된 순위도 기본 1순위도 없음 |

Claude 크레딧을 채운 뒤 예전 순서로 돌아가려면 위 두 줄을 `false`로 넣고 app을 다시 만든다. 채팅만이라면 어드민에서 순위를 저장해도 된다.

### 8-7. 확인한 것 (2026-12-31, 개발기 키)

| 항목 | 결과 |
|---|---|
| 앱 기동 | 통과 — 격리 DB 복제본(V42)에 V43~V50이 Flyway로 적용되고 기동. 로그 `[GOOGLE-FIRST] 채팅 1순위 (gemini-helium) · 무거운 작업 1순위 (gemini-4-neon)` |
| 실제 채팅 한 턴(앱 전체) | 통과 — 첫 장면 5.9초, 끝까지 7.6초, 입력 9,143 / 출력 679(사고 473). 다른 키는 전부 가짜여서 Google이 답한 것이 확실하다 |
| 작품 모드 20장 설계도(인물 6명) | 통과 — Neon 270초, 출력 34,688(사고 21,317), 약 $0.52. 인물 15명은 **미측정**(출력 한도 65,536에 더 가까워진다) |
| 작품 모드 장 쓰기 / 주인공 후보 | 통과 — Neon 55.7초 / Helium 10.8초 |
| 극장 크기 JSON(장면 7개) | 통과 — Neon low 23~25초 |
| 노아 도구 왕복 | 통과 — Helium 2라운드 |
| 전체 시험 | 검토 반영 뒤 1140건 중 실패 2 — 둘 다 전부터 있던 이 PC 환경 문제(로컬 DB의 V42 체크섬 때문에 못 뜨는 컨텍스트 시험, CRLF 픽스처) |
| 별도 검토(Opus) | 6건 지적, 모두 반영 — 만약에의 시크릿 누출(높음), 일시적 중단을 거절로 본 것, 노아가 채팅 쿨다운을 건드린 것, 실험실 모델 무시, 짧은 호출의 사고 여유, 장면 재시도 시간 |
| 운영 반영(2026-12-31 04:25 KST) | `f672cfe`(라우팅 커밋 `820dbf9` 포함)가 운영에서 돈다. GitHub이 실행 서버를 배정하지 않아 다른 세션이 같은 커밋의 이미지를 서버에서 만들어 올렸다. V50 적용, 기동 로그 `[GOOGLE-FIRST]` 확인, 오류 로그 0건(기동 뒤 6분) |
| 운영 키로 실제 응답 | 통과 — 운영 서버에서 운영 키로 짧은 호출 1회씩: `gemini-helium` 200(1.5초), `gemini-4-neon` 200(3.1초) |
| 운영 앱을 거친 실제 턴 | **미확인** — 배포 뒤 아직 아무도 대화하지 않았다. 한 턴 뒤 로그 `[GOOGLE-AI] Complete`와 `prompt_lab_runs.provider = google`로 본다 |
| 실제 429·5xx에서 넘어가기 | **미측정**(모의 시험만) |
| 글의 품질(Sonnet·Opus와 비교) | **미측정** — 사람이 읽어 봐야 한다 |
