# 68. 씬 일러 i2i(참조 이미지 편집) PoC — GPT Image 2.5 / 2.6 / 나노바나나 3 비교 (2026-12-10)

> 상태: **PoC·권고안까지. 운영 코드 무변경.** 브랜치 `claude/scene-i2i-poc-724981`(master `38ef20f` 기반).
> 비교 시트: `docs/68_assets/comparison_sheet.html`(브라우저로 열기, 장면별 "최고" 선택·메모 → "판정 복사").
> **품질 최종 판정은 종원 몫이다.** 아래 "관찰"은 Claude가 정지 화면에서 본 사실이며 점수나 판정이 아니다.

## 0. 한눈에

| | GPT Image 2.5 edit | GPT Image 2.6 edit | 나노바나나 3 | 현행 RunPod(기준선) |
|---|---|---|---|---|
| 성공 / 요청 | 8/8 | 8/8 | 8/8 | (이번에 렌더 안 함) |
| 거절·실패·재시도 | 0 | 0 | 0 | — |
| 지연 최소·중앙·최대 | 31.3 · 34.1 · 39.8초 | 34.6 · 37.5 · 40.1초 | **14.1 · 17.6 · 27.4초** | 웜 30~90초(원가 산정 가정, 실측 아님) · 콜드 8분+ |
| 장당 이미지 비용 | ≈$0.044~0.056 **추정** | ≈$0.044~0.056 **추정** + 추론 토큰(미보고) | **$0.043~0.055 환산**(평균 $0.0486) | $0.009~0.028(GPU) **추정** |
| 비용 근거 | fal 공식 토큰 표 — 응답에 usage 없음 | 같음 | 응답 usage 실측 토큰 × 공식 단가 | `docs/14_assets/bm_cost_table.md` §3-3 |

- 이번 PoC 외부 지출: 나노바나나 3 **$0.389**(usage 환산) + GPT 2종 **≈$0.77~0.80**(추정) = **≈$1.16~1.19 + GPT 2.6 추론 토큰(미상)**. 한도 $10 안쪽(한도는 스크립트가 강제한 것이 아니라 요청 수 24건으로 관리했다).
  실제 청구액은 확인하지 못했다(§4-3).
- ★ **종원 판정(2026-12-10, §9): GPT Image 2.5 edit 채택 · 나노바나나 3 기각 · 2.6 미채택 · 치마 구도는 전체 이용가 기준 안 · 2.5 Flare 기각 · **`quality: medium` 확정**(§9-3).** 정본은 `19_assets/decisions_confirmed.md` §O. 확정안의 지연은 중앙 19.6초, 장당 이미지 비용은 추정 ≈$0.017~0.026이다(§6-3 확정안 행).
- (판정 전 Claude 권고, 대체됨) §6: 일반 방 i2i 기본 모델 후보 = GPT Image 2.6 edit, 나노바나나 3은 폴백. GPT 2.6 수위 가드 검증을 채택 조건으로 뒀다.

## 1. 현행 구조 (origin/master 실측)

- **진입**: 유저가 채팅의 씬 일러 버튼을 누르면 `IllustrationController` → `SceneRequestService.requestManual`.
  `illustration.scene.trigger` 기본값은 `manual`이다. 매 턴 자동 경로(`SceneRenderService.resolveForTurn`, `ChatStreamService`에서 호출)는 `trigger=auto`일 때만 살아 있고 현재 휴면이다.
- **requestManual 순서**: 소유권·극장 차단(`"극장 모드는 씬 일러를 지원하지 않습니다."`) → UGC 월드 재검증 → 그림 방식 캐릭터 거부(`"그림으로 만든 캐릭터는 장면 일러스트를 지원하지 않아요."`) → Redis 방 락 + 인플라이트 가드 → `sfw = !resolveSecretMode(room)` → 씬당 1회 가드 → **에너지 5E 차감**(`illustration.scene.energy-cost: 5`) → `SceneDirectorService.composeSpec` → `SceneRenderService.submitManual`. 실패하면 환불한다.
- **LLM이 넘기는 것**: `SceneDirectorService`가 최근 로그로 `AiJsonOutput.SceneIllustrationSpec`을 만든다. 필드는 `location_description`, `action_description`, `cast[]{ref, kind, gender, emotion, pose}`이다. 모델은 `illustration.scene.director.model`이고, 비어 있으면 `openai.model`로 폴백한다. 모두 **danbooru 태그 문자열**이다.
- **프롬프트 조립**: `SceneRenderService.planRender`가 `cast.ref`를 방 캐릭터 이름과 맞춰 `Character.appearanceTags`를 붙이고, `ScenePromptAssembler.assemble(location, action, actors, sfw)`가 positive를 만든다. 캐릭터 일관성 장치는 **이 외형 태그 텍스트뿐**이다.
- **렌더**: `SceneWorkflowFactory.buildScene` → `SceneComfyClient.submit`(RunPod, `wf_scene_render.json`, 1344×768 + FaceDetailer) → 2초 간격 폴링, 최대 12분.
- **저장**: `SceneAssetService.storeScene(String sourceUrl, Long roomId, int turnIndex)`가 결과를 받아 `illustrations/scenes/r{room}/turn_{n}_{uuid}.png`로 R2에 올리고 `scene_illustrations.image_url`에 기록한다. 실패하면 `SceneRenderWriteService.failRender`가 행 기반으로 환불한다.

## 2. 선행 PoC(docs/56)에서 가져온 것

`docs/56_Studio_Reference_Image_PoC_2026-11-06.md`(워크트리 `aichat-refpoc`에 산출물)에서 이미 확인된 것들이다. 이번에 다시 실험하지 않았다.

- **씬 t2i의 태그 재현율 한계** (§3 5단계 원문): "눈 색 yellow→red/pink 이탈, 하트 브로치·하네스·크롭 재킷 구조 소실, 레오타드 광택 과장, **1인 씬 2장에서 캐릭터 2~3명 복제**. 예상대로 낮은 재현율". 그래서 그림 방식 캐릭터의 씬 일러는 잠겨 있다(§10 "씬 일러 요청을 거부한다(그림 방식 캐릭터)").
- **GPT Image 2.5 edit의 정체성 보존** (§6 표 요약 — 원문 문장 아님): Qwen 2511 대비 안대 유지 4/4, 카우보이샷 지시 준수 4/4, 없던 신발·레그웨어 생성 0/4. 이 결과로 "원화→스탠딩 변환은 GPT Image 2.5로 확정"됐다.
- **OpenAI 정책 차단은 입력 이미지가 원인** (§3 원문): "원인은 프롬프트가 아니라 **입력 이미지**다". 교복+레오타드 스탠딩(신체 강조 태그 포함)에서 감정 컷 5/12가 4회 모두 `content_policy_violation`이었다.
  §4 원문 결론은 "노출 많은 디자인 × WF-2 신체 강조 태그" 문제다. 같은 복장도 태그 4개를 뺀 clean 스탠딩은 12/12 통과했다(§5 표). 메이드복은 12/12 1회차 통과였다(§5 표).
  단서도 원문 그대로 옮긴다: "태그 효과와 구도 효과는 분리되지 않았다(미실시)".
- **fal 제출 계약**: `FalGptEmotionEditClient`의 주석 "Persist the receipt before polling; never retry an ambiguous POST", 그리고 제출 422 = `content_policy_violation` 구분. 운영 코드에 이미 있는 계약이다.
- **미확인으로 남아 있던 것**: §8 "GPT 2.5 high/low 실청구 단가 미확인". 이번에도 실청구는 확인하지 못했다(§4-3).

이번 PoC는 docs/56이 다루지 않은 질문을 다룬다. **씬 자체를 i2i로 그리면** 태그 t2i의 한계가 풀리는지, 그리고 모델 3종을 비교한다.

## 3. 실험 조건

- **참조**: 공식 스프라이트 `airi/date_neutral.png`, `rosetta/daily_neutral.png`(1024² RGBA). **가공하지 않고**(투명 배경 그대로) base64 data URI로 보냈다. 픽셀은 운영에서 쓸 원본과 같다. 전송 방식은 다르다 — 운영 fal 클라이언트는 공개 URL을 넘긴다(§6-2 참조 이미지 해석기).
- **장면 8종**(전체 이용가만, `docs/68_assets/scripts/scenes.json`): 캐릭터별로 단독 일상(카페 창가 차), 태그로 어려운 구체 상황(비 오는 정류장에서 우산을 반쯤 접으며 뒤돌아봄), 표정·포즈 급변(아이리: 엎드려 폭소 / 로제타: 쪼그려 고양이, 당황)을 하나씩 두고, 2인(참조 2장) 장면 2종(파르페 먹여 주기 / 축제 거리)을 더했다.
  모든 모델에 **완전히 같은 프롬프트**(공통 머리말 + 장면 + 공통 꼬리말)를 보냈다. 꼬리말에 "All characters are adults. Wholesome, fully clothed, all-ages content."가 들어 있다.
- **모델 호출**(형태는 공식 문서로 확인한 것만):
  - GPT Image 2.5: fal `openai/gpt-image-2.5/sunburst/edit`, `quality: high`, `image_size: {1536, 864}`, `background: opaque`, png. 운영 `FalGptEmotionEditClient`와 같은 큐 계약을 쓴다.
  - GPT Image 2.6: fal `openai/gpt-image-2.6/sunburst/edit`. **실재를 공식 페이지에서 확인한 뒤에 호출했다**(`fal.ai/gpt-image-2.6`이 4개 엔드포인트 flare/sunburst × t2i/edit를 명시한다). 2.5와 같은 파라미터이고, `reasoning_effort`는 기본값(high)이다.
    공식 설명은 "Flare … the faster, smaller one … the default for most applications"이다. Flare는 이번에 **시험하지 않았다**(§7).
  - 나노바나나 3: `gemini-nano-banana-3`, Interactions API(`Api-Revision: 2026-05-20`), `aspect_ratio: 16:9`, `image_size: 1K`. 실제 출력 픽셀 크기는 기록하지 않았다(GPT도 fal 응답의 width/height가 null). 위 크기는 모두 요청값이다. thinking 수준은 지정하지 않았다(공식 모델 페이지 원문: "Configurable Thinking levels (`minimal`, `medium` default, and `high`)").
- **출력 크기**: 운영 1344×768(16:9 근사)에 맞췄다.
- **기준선**: 새로 렌더하지 않았다. 로컬 dev DB `scene_illustrations`에 남은 COMPLETED 4건 중 **아이리 2건**(id 3·4, 2026-08)을 기준선으로 썼다. 이번 장면과 **같은 장면이 아니다**. 로제타 기준선은 없다. 운영 DB는 이번에 조회하지 않았다(프로드 SSH 미사용).
- **재현**:
  1. `node docs/68_assets/scripts/run_poc.mjs <outDir>` — 재실행하면 성공분은 건너뛴다. 키는 환경변수(`FAL_API_KEY`·`GEMINI_API_KEY`)에서 읽고, FAL이 없으면 IntelliJ 실행 구성에서 읽는다. 출력하지 않는다.
  2. 참조·기준선을 별도 폴더에 `ref_airi.png`(=airi/date_neutral.png), `ref_rosetta.png`(=rosetta/daily_neutral.png), `baseline_3.png`·`baseline_4.png`로 복사한다. 기준선은 로컬 dev DB `scene_illustrations` id 3·4의 `image_url`에서 받았다.
  3. 두 폴더를 JPEG로 변환해 `docs/68_assets/img/`에 넣는다. `to_jpeg.ps1`의 코드를 PowerShell에 인라인으로 실행한다(파일 실행은 실행 정책에 막힌다).
  4. `<outDir>/*.json`을 `docs/68_assets/meta/`로 복사한 뒤 `node docs/68_assets/scripts/build_sheet.mjs docs/68_assets/meta docs/68_assets`.

## 4. 결과 — 지연·비용·실패

### 4-1. 지연 (초)

측정 범위가 비대칭이다. fal은 제출부터 결과 JSON 수신까지이고, 이미지 다운로드는 포함하지 않는다. NB3는 응답 본문에 이미지가 들어 있어 다운로드가 포함된다.

| 장면 | GPT 2.5 | GPT 2.6 | NB3 |
|---|---|---|---|
| A1 카페 | 39.8 | 36.3 | 16.7 |
| A2 정류장 | 33.2 | 39.7 | 27.4 |
| A3 엎드려 폭소 | 31.7 | 34.6 | 21.4 |
| R1 카페 | 32.6 | 35.0 | 17.9 |
| R2 정류장 | 38.0 | 39.7 | 24.2 |
| R3 고양이 | 35.0 | 36.3 | 16.1 |
| D1 2인 파르페 | 31.3 | 38.7 | 14.1 |
| D2 2인 축제 | 39.8 | 40.1 | 17.2 |

- fal 쪽은 큐 대기가 거의 없었다(`metrics.inference_time`이 지연보다 0.7~4.0초 짧다. 이 차이에는 1.5초 폴링 간격이 섞여 있다). NB3는 동기 호출 1회다.
- 표본은 장면당 1회이고, 모델 3개를 병렬로 돌렸다. 피크 시간대 큐 지연은 측정하지 않았다.

### 4-2. 비용 환산

- **나노바나나 3**(usage 실측 × 공식 단가, `aistudio.google.com/docs/models/gemini-nano-banana-3` Standard): 입력 "$1.50 (text/image/video)", 출력 "$7.50 (text and thinking)", "$30.00 (images)" per 1M.
  - 출력 이미지는 매번 **1,120토큰**(1K)이었고, 참조 이미지 입력도 1장당 1,120토큰으로 보고됐다.
  - **사고 토큰이 1,022~2,565로 흔들렸다.** 그래서 장당 $0.0433~0.0549(평균 $0.0486)이다. 이미지 출력 $0.0336은 고정이고, 나머지는 사고 토큰이 정한다.
  - thinking을 `minimal`로 낮추면 줄어들 여지가 있다(미측정).
- **GPT Image 2.5 / 2.6**: fal 응답 스키마에 usage가 없다(실측 동일, `meta/*.json`). 그래서 fal 2.6 가격 섹션의 공식 표로 추정했다.
  - 출력 1536×864 high는 표의 1024×768 "$0.03612"와 1920×1072 "$0.03945" 사이로, $0.036~0.040이다.
  - 참조 입력 단가는 "$8.00" per 1M인데 장당 토큰 수가 공개돼 있지 않다. fal 예시의 1,000토큰(=$0.008)을 참조 1장당으로 가정했다. 그러면 1인 장면 ≈$0.044~0.048, 2인 장면 ≈$0.052~0.056이다.
  - 2.6은 "reported text-output tokens"(추론 포함, $10/M)가 추가된다. 그런데 응답이 이 토큰 수를 보고하지 않아 **포함하지 못했다**(위 값은 하한이다).
  - 공식 페이지에 따르면 high 품질에서는 2.5와 2.6의 이미지 출력 토큰이 같다("high, xhigh and max are the same as 2.5"). low·medium에서는 2.6이 3~4배다.
- **현행 RunPod**(bm_cost_table §3-3 추정): GPU "웜 워커 기준 30~90초 가정 × 4090 $0.000306/초 = $0.009~0.028"에 디렉터 LLM ≈$0.003~0.004를 더해 "합: 전형(60초) $0.021 ≈ ₩30 · 보수(90초) $0.032 ≈ ₩45"다. 콜드 히트는 "1장 **$0.15+ ≈ ₩210+** 가능"이다.

### 4-3. 실청구액 확인 불가

- fal 사용량 API(`api.fal.ai/v1/models/usage`)는 현재 키로 403 `"This API key is not permitted to perform this action."`를 돌려줬다. 관리자 키가 필요하다. 우회하지 않았다.
- Google 쪽은 콘솔 청구 화면을 보지 않았다.
- → **위 비용은 전부 환산·추정이고 실제 청구액이 아니다.** 종원이 fal 대시보드와 AI Studio 청구 화면에서 2026-12-10 사용분을 대조하면 확정된다.

### 4-4. 실패·거절

24요청 전부 1회차에 성공했다. 안전 필터 거절·재시도는 0건이다. 단, 시험 세트가 노출 적은 공식 일상복 2벌뿐이었다. docs/56에서 차단이 몰린 "노출 많은 디자인" 입력은 이번 표본에 없다.

## 5. 장면별 관찰 (정지 화면, 판정 아님)

전체 문장은 시트와 `docs/68_assets/observations.json`에 있다. 모델별로 반복된 패턴만 추린다.

- **[관찰] 정체성(헤어·눈색·의상 디테일)**
  - GPT 2.6이 가장 촘촘하게 유지했다. 아이리 카디건 와펜이 아이리 등장 5장 전부에 있었고(A2는 앞모습이 보이는 각도), 로제타 케이프 와펜·십자 자수·허리 밴드도 유지됐다.
  - GPT 2.5는 와펜 누락이 2장(D1·D2), 케이프 중복이 1장(R1 — 의자에 건 케이프와 어깨 후드가 동시에 있음)이었다.
  - NB3는 R1에서 원피스를 재킷형으로 재구성했고(단추 배열·자수 위치가 바뀌고, 케이프 와펜이 완장으로 이동), A3에서 목걸이를 초커로 바꿨다.
- **[관찰] 지시 준수**
  - NB3는 "어깨 너머 뒤돌아봄"을 2/2(A2·R2) 모두 정면 구도로 그렸다. "창밖을 봄" 시선도 2/2(A1·R1) 빗나갔다.
  - GPT 2종은 구체 상황(뒤돌아봄·우산 접기·물방울·버스 헤드라이트·젖은 얼룩)을 대부분 반영했다. 지시 준수에서 2.5와 2.6의 차이는 관찰되지 않았다.
  - **GPT 2.5와 2.6은 같은 장면에서 거의 같은 구도·배치를 냈다**(D1·D2가 특히 그렇다).
- **[관찰] 화풍**
  - GPT 2종은 역광·빛 번짐이 강한 회화풍으로 기운다.
  - NB3는 선이 깔끔하고 채도가 낮은 평면적 화풍이다. 공식 스프라이트의 셀 셰이딩에서 가장 멀어 보인다.
  - 어느 쪽이 서비스 화풍에 맞는지는 판정하지 않는다.
- **[관찰] ⚠ 수위 구도**: GPT 2.6이 **R2(측후면 뒤돌아봄 — 치마 밑단 아래 엉덩이 아랫부분)·R3(정면 쪼그려 앉기 — 허벅지 사이 치마 안쪽)**에서 노출로 읽히는 구도를 냈다. 프롬프트에 노출 지시는 없었고, 꼬리말에 "fully clothed, all-ages"가 있었다. GPT 2.5의 R3는 허벅지 옆선 정도였고, NB3에서는 이런 구도가 없었다.
  일반 방에 그대로 내보내기 전에 확인이 필요하다.
- **[관찰] 참조 범위 밖 창작**: 두 스프라이트 모두 다리가 잘려 있다(아이리는 허벅지, 로제타는 무릎 아래). 그래서 **아이리의 하반신(양말 색·길이)은 모델·장면마다 달랐다**(흰 양말/흰 니삭스/검은 니삭스). 신발은 대체로 로퍼로 수렴했다. 로제타의 사이하이는 참조에 일부 보여 유지된 사례가 많았다.
  i2i 일관성의 상한은 참조 이미지가 보여 주는 범위다.
- **[관찰] 글자**: NB3 D2의 노점 일본어 간판에 오자가 있다('金魚くくい' 등). GPT 2종은 같은 장면에서 그림 깃발로 피해 갔다.
- **[관찰] 기준선(RunPod 태그)**
  - id 3: `maid uniform` 태그가 앞치마 없는 고딕 롱드레스로 그려졌고, 머리띠가 없으며, 그라데이션 눈이 단색으로 나왔다.
  - id 4: `looking at camera`가 문자 그대로 해석돼 **카메라를 든 손**이 생겼고, 맥락 없는 거미줄이 생겼다.
  - 태그 방식의 의미 오독과 외형 누락이 그대로 보인다.
- **종합 관찰**(판정 아님): 세 모델 모두 기준선보다 외형 일치와 상황 묘사 반영이 뚜렷하게 높아 보인다. **"i2i로 외형 일관성과 자연어 상황 묘사가 좋아진다"는 종원 가설과 어긋나는 관찰은 없었다.**

## 6. 권고안

### 6-1. 모델

> ⚠ 이 절은 판정 전 권고다. **종원 판정으로 대체됐다 — §9.** §6-2(코드 지점)·§6-3(비용)은 GPT 2.5에도 그대로 적용된다(같은 fal 큐 계약, high 품질 이미지 토큰 동일).

1. **일반 방 기본 후보: GPT Image 2.6 edit**(fal `openai/gpt-image-2.6/sunburst/edit`).
   - 근거: 관찰상 정체성 유지가 가장 촘촘했다(2.5 대비 와펜 누락·케이프 중복 없음). 구체 상황 지시 준수는 2.5와 같고, NB3보다 낫다(뒤돌아봄·시선).
   - 빌더가 이미 같은 fal 큐 계약(`FalGptEmotionEditClient`)을 쓰므로 구현 위험이 가장 작다(요청 입력 빌더는 확장 필요 — §6-2).
   - 2.5 대비 지연은 +3초, 이미지 단가는 high에서 같다(추론 토큰만 추가).
   - **채택 조건 2가지**:
     - (a) 수위 구도 가드: 프롬프트 가드("no low-angle shots under skirts" 류)를 넣고 같은 R2·R3로 재시험해 0/N을 확인한다.
     - (b) 실청구 대조(§4-3).
2. **대체·폴백: 나노바나나 3.**
   - 근거: 지연이 GPT의 절반(중앙 17.6초 vs 37.5초), 비용은 usage로 매 건 계측된다, 수위 이탈 구도가 없었다.
   - 약점: 지시 준수(뒤돌아봄·시선)와 의상 재구성 1건이 있었다.
   - GPT 공급자 장애나 정책 거절 시 폴백으로 두면 공급자 이중화가 된다.
   - 종원이 시트에서 NB3 화풍을 더 좋게 보면 기본·폴백을 맞바꾸는 것도 합리적이다. 비용·지연은 NB3가 낫다.
3. GPT Image 2.5를 씬에 쓸 이유는 관찰상 없다. 빌더(스탠딩·감정)의 2.5→2.6 교체는 **이번 범위 밖**이며 별도 판단이 필요하다.

### 6-2. 이원 구조(일반 방 = i2i, 시크릿 방 = RunPod 유지) — 바뀌어야 할 코드 지점

분기 키는 이미 있다. `SceneRequestService`의 `sfw = !resolveSecretMode(room)`다. **sfw=true → i2i, false → 현행 RunPod.**

| 파일 | 변경 |
|---|---|
| `config/SceneIllustrationProperties.java` + `application.yml`(`illustration.scene`) | `i2i.enabled`·`provider`(gpt26/nb3)·`model`·`quality`·`size`·폴백 공급자·(필요 시) i2i 전용 에너지 단가. 기본값은 꺼짐, 노브로 켬 |
| `service/illustration/scene/SceneRequestService.java` | sfw에 따른 렌더 경로 선택. **그림 방식 캐릭터 잠금(`:146`, availability `:77`, 판정 헬퍼 `:89-98`)을 일반 방에서는 해제**하고 시크릿 방에서만 유지. 거절(422) 사유를 유저 메시지로 매핑 |
| `service/illustration/scene/SceneRenderService.java` | `render()`를 RunPod / i2i 두 경로로 분리. i2i는 fal 큐 영수증을 먼저 저장하고 폴링(모호한 POST는 재시도 금지, 운영 계약 그대로). `resolveForTurn` 잠금(`:102`)도 같은 규칙으로. `planRender`의 scene_hash에 공급자·참조 이미지 식별자 포함 |
| `service/illustration/scene/SceneDirectorService.java` | sfw 방에서는 태그 대신(또는 태그와 함께) **자연어 장면 묘사**를 쓰게 시스템 프롬프트 분기. 캐릭터는 "참조 이미지 N번의 인물"로 지칭 |
| `dto/chat/AiJsonOutput.java`(`SceneIllustrationSpec`) | 자연어 묘사 필드 추가(예: `scene_prose`). 기존 태그 필드는 시크릿 경로용으로 유지 |
| `service/illustration/scene/ScenePromptAssembler.java` | i2i용 자연어 조립기 신설(공통 머리말·수위 가드·꼬리말 = 이번 `scenes.json`의 prefix/suffix가 초안). 태그 조립기는 그대로 둔다 |
| `external/` 신규 `FalSceneEditClient`(또는 `FalGptEmotionEditClient` 일반화) | 현행 `input()`은 1024² 고정·`quality ∈ {low, high}`·참조 1장 고정이다. 랜드스케이프 크기·참조 N장·모델 ID 주입이 필요하다. NB3 폴백 시 `GeminiImageClient` 신설(Interactions API) |
| 신규 `SceneReferenceResolver` | (캐릭터, 방 `currentOutfit`) → 참조 이미지 URL. 공식 캐릭터는 FE 정적 자산 `/characters/{slug}/{outfit}_neutral.png`, UGC는 R2의 확정 스탠딩. **[확인필요] UGC 스탠딩의 정확한 저장 키 규칙과 공개 URL 여부** |
| `service/illustration/scene/SceneAssetService.java` | `storeScene(sourceUrl, roomId, turnIndex)`은 URL을 받으므로 fal 결과 URL은 그대로 된다. NB3는 base64 결과라 바이트 저장 오버로드가 필요하다 |
| `domain/.../SceneIllustration` | 공급자 기록 컬럼(감사·원가 집계용)을 넣으면 **마이그레이션 필요** — 번호는 착수 시 `ls db/migration`과 `flyway_schema_history`로 확인한다(CLAUDE.md §2-2) |
| 테스트 `SceneRenderServiceTest`·`SceneManualRequestTest` | 경로 분기·잠금 규칙·환불 경로 |
| FE(별도 리포) | 그림 방식 캐릭터의 일반 방 씬 버튼 노출(availability가 열리면 기존 로직으로 따라온다), 대기 문구(30~40초) |

### 6-3. 한 턴(씬 1장)당 비용 변화와 에너지

> **확정안(GPT 2.5 · medium, §9-3) 기준 — 이 절의 아래 high 계산을 대체한다.**
> - 이미지 ≈$0.017~0.026(1인 $0.017~0.018, 2인 $0.025~0.026, fal 표 기반 추정)에 디렉터 LLM ≈$0.003~0.004를 더해 **≈$0.020~0.030(₩28~43)**. 현행 웜 RunPod($0.021~0.032, ₩30~45)와 **사실상 같은 수준**이다. 콜드 히트와 상시 웜 워커 고정비는 i2i에 없다.
> - 5E 유지 시 마진(원가 추정이 하한이라 상한값): @T3 39.6원/E(₩198) ≈**78~86%**, @T1 50원/E(₩250) ≈83~89%, 실수취 34.8원/E(₩174, 추정) ≈75~84%. 현행 “77~85%”(@T3)와 같은 대역이다. **5E 유지.**
> - 지연: 중앙 19.6초(14.6~28.5초). 현행 웜 30~90초 가정보다 짧다.

아래는 판정 전 high 기준 계산이다(참고용).

- 현행(웜): ≈$0.021~0.032(₩30~45). i2i: 이미지 ≈$0.044~0.056에 디렉터 LLM ≈$0.003~0.004를 더해 **≈$0.047~0.06(₩67~85)**. **약 1.5~2.9배**다(GPT 2.6은 추론 토큰 제외 하한).
  단, 현행의 콜드 히트($0.15+)와 상시 웜 워커 고정비(bm_cost_table "월 $550~800")가 i2i에는 없다.
- 에너지 5E 유지 시 마진(bm_cost_table 환율 1,420원, 총액 기준 E당 39.6~50원). 원가가 하한 추정이라 **아래 마진은 상한값**이다.
  - 현행: "77~85%"(@T3)
  - i2i(원가 ₩67~85): @T3 39.6원/E(5E = ₩198)에서 ≈**57~66%**, @T1 50원/E(₩250)에서 ≈66~73%.
  - 참고로 실수취 기준(T3 34.8원/E [추정], VAT·PG 차감 후 — 총액 기준과 섞지 말 것)으로는 ≈51~61%다. 어느 기준에서도 흑자다.
  - → **5E 유지 권고**. 가격을 바꿀 근거는 없다.
- 2인 장면은 참조가 1장 늘어 ≈+$0.008(GPT 추정) / +$0.0017(NB3 실측: 입력 1,120토큰 × $1.5/M)이다.
- 이원 구조에서 시크릿 방 비용은 그대로다. 일반 방 볼륨이 RunPod에서 빠지면 씬 엔드포인트의 콜드 히트 비율은 오히려 올라갈 수 있다(미측정).

### 6-4. 미해결 위험

1. **수위 구도(GPT 2.6)**: 2/8. 가드 프롬프트 효과는 미검증이다. 공급자 안전 필터는 "노출 이미지"를 막을 뿐 "치마 아래 구도"를 막는다는 보장이 없다. 운영 모더레이션 쪽 검토가 필요하다.
2. **유저 액터 미시험**: 현행 cast에는 `kind=user`(얼굴 없는 남성 등)가 있다. 참조 이미지 없는 유저를 i2i가 어떻게 그리는지, 히로인을 복제하지 않는지는 측정하지 않았다.
3. **복장 참조**: 방의 `currentOutfit`에 맞는 스프라이트를 써야 한다. docs/56에서는 노출 많은 디자인에 신체 강조 태그로 다시 그린 입력이 거절을 불렀다(태그·구도 효과는 미분리). 수영복 등 노출 큰 공식 스프라이트가 거절되는지는 이번에 측정하지 않았다(이번 0건은 일상복뿐이다). 거절 시 환불 경로는 기존 `failRender`로 된다.
4. **참조 범위 밖 창작**: 스프라이트가 하반신을 자르면 참조에 없는 부분(아이리의 양말 등)이 장면마다 달라진다. 전신 참조(UGC 빌더 원화 등)를 쓸 수 있는지 확인이 필요하다.
5. **실청구 미확인**과 **GPT 2.6 추론 토큰 비용 미보고**(fal 응답에 usage가 없다). NB3는 사고 토큰 변동으로 장당 평균 대비 −11%~+13%다.
6. **외부 전송 데이터**: 대화 맥락에서 만든 장면 묘사가 외부 공급자로 나간다. 일반 방이어도 유저 입력이 묘사에 섞이므로, 현행 모더레이션 게이트를 그대로 거쳐야 한다(SceneRenderService 주석의 "모더레이션 게이트 유지" 원칙).
7. 표본이 작다(캐릭터 2 × 장면 8, 장면당 1회). 같은 프롬프트의 반복 분산, 야간·실내 저조도, 키스·포옹 같은 로맨스 장면은 측정하지 않았다.

## 7. 확인하지 못한 것

- 실제 청구액(fal 사용량 API 403 · Google 청구 화면 미조회).
- GPT 2.6 **Flare**(공식 설명상 더 빠름)와 `reasoning_effort: low/medium`의 지연·품질. 지연을 GPT 쪽에서 줄일 1순위 실험이다.
- NB3 `thinking: minimal`의 비용·품질.
- 유저 액터 포함 장면, 노출 큰 복장 참조, UGC·그림 방식 캐릭터 참조, 같은 프롬프트 반복 분산.
- 기준선의 같은 장면 렌더(이번 범위에서 새로 렌더하지 않음). 운영 DB의 씬 일러 표본.
- 화풍 적합성·전반 품질 — **종원 판정 대상**(시트).

## 9. 종원 판정 (2026-12-10) — 정본 `19_assets/decisions_confirmed.md` §O

원문:
- “일단 나노바나나3는 기각.”
- “2.6이 미묘한 퀄리티(명암이나 전반적인 퀄리티)에선 더 나은 것 같다만, 서비스에서 가장 중요한 ‘캐릭터가 매력적으로 보이는가?’에선 2.5가 다 이겼다.”
- “속옷이 노출된 것도 아니고 ‘전체 연령가’ 기준은 충분히 지켜졌다고 본다.”
- “지연 시간이 34초인건 다소 길긴 하다.”

반영:
- 일반 방 씬 i2i = **GPT Image 2.5 edit**. 나노바나나 3은 폴백으로도 두지 않는다. 따라서 §6-2의 `GeminiImageClient`는 필요 없다.
- §6-4 위험 1(수위 구도)은 채택 조건에서 내린다. 운영 모니터링 항목으로만 남긴다.
- 빌더가 이미 2.5를 쓰므로 씬과 빌더가 같은 모델·같은 클라이언트 계약을 공유한다.

### 9-1. 지연 단축 선택지 (미측정 — 결정 전)

비교 기준을 먼저 둔다. 현행 RunPod는 웜 상태에서 원가 산정 가정 30~90초, 콜드 8분+다. 34초는 현행보다 이미 짧다. 아래는 그보다 더 줄이는 방법이다.

| 선택지 | 근거 | 예상 효과 | 대가 |
|---|---|---|---|
| A. **`openai/gpt-image-2.5/flare/edit`** | fal 모델 API로 활성 확인(“GPT Image 2.5 Flare Edit”, status active). fal 2.6 페이지 원문: Flare는 “the faster, smaller one … returns faster”, Sunburst는 “spends longer on a request to hold intricate detail” | 지연 감소 폭 미측정 | 디테일·매력 저하 가능 — **종원 육안 판정 필요** |
| B. `quality: medium` | 공식 표상 medium은 high보다 출력 토큰이 적다(fal: “Higher settings increase detail, latency, and token usage”) | 지연·비용 감소, 폭 미측정 | 디테일 저하 |
| C. 출력 크기 축소(예 1280×720) | 출력 토큰이 크기에 비례 | 소폭 | 해상도 |
| D. UX 대기 처리 | 수동 요청은 이미 비동기·폴링(SceneRenderService) | 체감 개선 | 실지연 불변 |

- A와 B는 같은 장면으로 재시험해 비교 시트에 열을 더하는 것으로 판정할 수 있다 → §9-2에서 4장면으로 실시했다.

### 9-2. 지연 재시험 (4장면, 2026-12-10) — 시트 `docs/68_assets/latency_sheet.html`

- 종원 지시 “4장면으로 지연 재시험 돌려봐라”. 장면은 유형별로 하나씩 골랐다: A1 카페(단독 일상)·R2 비 오는 정류장(구체 상황)·R3 쪼그려 고양이(포즈 급변)·D1 2인 파르페(참조 2장).
- 프롬프트·참조·크기(1536×864)는 §3과 같고, 바꾼 것은 엔드포인트/품질뿐이다. 두 변형을 병렬(워커 2)로 돌렸다. Sunburst high 값은 §4의 기존 측정(워커 3 병렬)을 재사용했다.
- 8요청 모두 1회차 성공, 거절 0.

| 장면 | 2.5 Sunburst high(채택안) | 2.5 **Flare** high | 2.5 Sunburst **medium** |
|---|---|---|---|
| A1 카페 | 39.8 | 22.6 | 17.5 |
| R2 정류장 | 38.0 | 23.6 | 19.5 |
| R3 고양이 | 35.0 | 28.5 | 28.5 |
| D1 2인 | 31.3 | 24.6 | 21.5 |
| **중앙값** | **36.5초** | **24.1초** | **20.5초** |
| 장당 비용(추정) | ≈$0.044~0.056 | ≈$0.044~0.056(“the same token rates”, 토큰 수 동일 가정) | ≈**$0.017~0.026**(2.6 medium ÷ 3.3 추정) |

- 지연은 제출부터 결과 JSON 수신까지다(§4-1과 같은 범위). 표본은 장면당 1회라 R3처럼 변형 간 차이가 없는 장면도 있다.
- **[관찰]**(판정 아님, 문장 전체는 시트·`observations.json`):
  - **medium**은 구도·배치·화풍이 high와 거의 같다(A1·D1). high 2.5의 약점도 그대로 따라온다: D1 아이리 와펜 누락, R2 케이프의 짙은 빨간 얼룩. R3는 정면 쪼그려 앉기에서 허벅지 사이 치마 안쪽이 일부 보인다(§9 판정상 허용 범위로 본다).
  - **Flare**는 정체성(와펜·자수·머리띠)을 유지했다. 대신 A1에서 배경·질감 디테일이 덜 촘촘하고 화면이 밝고 부드러워졌다. D1은 좌우 배치가 바뀌었고, 아이리에게 참조에 없는 송곳니가 생겼다. R2의 케이프 얼룩은 없었다.
- 판정 포인트(종원): 기준은 “캐릭터가 매력적으로 보이는가”다. **medium이 high와 같은 인상이면** 지연 −16초(중앙)와 단가 약 −60%를 함께 얻는다. Flare는 지연 이득이 그보다 작고(−12초) 인상이 달라진다.
- **종원 판정**(결정 정본 §O): “Flare는 기각.” medium은 고양이 장면(R3)에서 스타킹 묘사 이상이 있었으나 “4장 중 1장이고 나머지는 high와 비슷하다” → 나머지 4장면을 medium으로 돌려 보고 판단(§9-3).

### 9-3. medium 나머지 4장면 (2026-12-10) — 시트 `docs/68_assets/medium_sheet.html`(8장면 high vs medium)

- A2 아이리 정류장·A3 아이리 엎드려 폭소·R1 로제타 카페·D2 2인 축제. 4요청 모두 1회차 성공, 거절 0.

| 장면 | high | medium |
|---|---|---|
| A2 정류장 | 33.2 | 21.4 |
| A3 엎드려 폭소 | 31.7 | 18.1 |
| R1 카페 | 32.6 | 14.6 |
| D2 2인 축제 | 39.8 | 19.7 |
| **8장면 전체 중앙값** | **34.1초**(31.3~39.8) | **19.6초**(14.6~28.5) |
| 8장면 장당 비용 평균(추정) | ≈$0.048 | ≈$0.0195 |

- **[관찰]**(판정 아님):
  - A2: 뒤돌아봄·반쯤 접은 우산·젖은 얼룩·버스 반영. high와 구성이 거의 같다.
  - A3: 포즈·표정 반영. 흰 양말(신발 없음)을 지어냈다. 카디건 앞판이 보이는데 **와펜이 없다**.
  - R1: 케이프를 의자에 걸었는데 어깨 뒤에 빨간 깃이 보여, high 2.5와 같은 **케이프 중복 경향**이 있다.
  - D2: 아이리 와펜이 유지됐다(high에서는 누락). 지시에 없던 손잡기가 추가됐고, 하단에서 발이 잘렸다.
- medium 8장면에서 관찰된 정체성 이탈은 와펜 누락 2장(A3·D1), 케이프 중복 경향 1장(R1), 케이프 얼룩 1장(R2)이다. high는 와펜 누락 2장(D1·D2), 케이프 중복 1장(R1), 케이프 얼룩 1장(R2)이었다. **같은 종류의 이탈이 비슷한 빈도로 나타났다.** R3 스타킹 이상은 종원 지적 그대로 기록한다.
- 지연(중앙): 34.1 → 19.6초(−14.5초, 약 −43%). 비용(추정): 약 −60%.

## 10. 산출물

- `docs/68_assets/comparison_sheet.html` — 비교 시트(참조·3모델·기준선·관찰·판정 저장).
- `docs/68_assets/latency_sheet.html` — §9-2 지연 재시험 시트(2.5 Sunburst high · Flare high · Sunburst medium, 4장면). 집계는 `results_latency.json`·`summary_latency.json`.
- `docs/68_assets/medium_sheet.html` — §9-3 GPT 2.5 high vs medium 8장면 시트. 집계는 `results_medium.json`·`summary_medium.json`.
- `docs/68_assets/img/` — 결과 24장 + 참조 2 + 기준선 2(긴 변 1280 JPEG q85, 원본 PNG는 커밋하지 않음).
- `docs/68_assets/meta/` — 요청별 지연·usage·`inference_time`·시도 기록(키 없음). `results.json`·`summary.json`은 집계이고, `observations.json`은 관찰 원문, `baseline.json`은 기준선이다.
- `docs/68_assets/scripts/` — `scenes.json`(시험 세트·공통 프롬프트), `run_poc.mjs`(러너), `to_jpeg.ps1`(변환), `build_sheet.mjs`(집계·시트).

## 11. 운영 구현 (2026-12-10) — 종원 “운영 구현 착수해라”

§6-2 표를 기준으로 구현했다. **노브 `SCENE_I2I_ENABLED`(기본 false)를 켜기 전까지 동작은 종전과 같다.**

**경로 규칙**
- 일반(비시크릿) 방 + i2i 가동 + 참조 이미지가 있는 인물 1명 이상 → **i2i**(fal `openai/gpt-image-2.5/sunburst/edit`, `quality: medium`, 1536×864).
- 시크릿 방, 그리고 참조 인물이 없는 배경 전용 씬 → **RunPod**(현행 태그 경로). RunPod가 미설정이면 차감 전에 막는다.
- 그림 방식 캐릭터 잠금(docs/56 §10)은 **i2i 경로에서만 풀린다**. RunPod 경로와 참조를 못 만든 경우는 종전 잠금 그대로.
- 인밴드 자동 경로(`trigger=auto`, 현재 휴면)는 RunPod 전용으로 남겼다.

**참조 이미지**
- 공식 캐릭터: `{SCENE_I2I_REFERENCE_BASE_URL, 기본 https://assets.lucid-chat.com}/characters/{slug}/{의상}_neutral.png`. FE `CharacterDisplay`와 같은 규약이다.
  - 방 캐릭터는 방의 현재 의상, 스토리 방의 동석 캐릭터는 그 캐릭터의 기본 의상을 쓴다.
  - 시크릿 전용 의상(네글리제)은 기본 의상으로 대체한다.
- UGC(그림 방식 포함): 캐릭터 `defaultImageUrl`(https일 때만).
- 2026-12-10 실측: CDN 두 장(`airi/date_neutral`·`rosetta/daily_neutral`) 모두 200. fal이 CDN URL을 직접 받아 R1 장면 생성 성공(18.6초) — PoC는 base64 인라인이었으므로 이 경로를 따로 확인했다.

**프롬프트**
- 씬 디렉터가 i2i 방에서만 `scene_prose`(2~4문장 자연어)를 추가로 쓴다. 외형·의상은 묘사하지 않게 지시한다(참조가 담당).
- 머리말·꼬리말은 PoC `scenes.json` 문구 그대로다. 꼬리말이 전체 이용가 가드다. 다만 “her reference”는 남캐 대비 “their reference”로 바꿨다.
- 캐릭터는 “Reference image N is {이름}.”으로 묶는다. `scene_prose`가 비면 태그 스펙을 문장 틀에 실어 보낸다.

**렌더·과금**
- 기존 수동 요청 흐름 그대로다: 5E 차감 → 디렉터 → PENDING 행 → `sceneRenderExecutor`에서 렌더 → 실패 시 `failRender`가 행 기반으로 환불.
- fal 계약은 `FalGptEmotionEditClient`와 같다: 영수증 저장 후 폴링, 모호한 제출은 재시도하지 않음, 제출 422는 거절 사유만 기록.
- 폴링은 1.5초 간격, 상한 5분(고아 스윕 20분보다 짧다).
- 완료 후 결과 조회·R2 복사는 재과금이 없는 GET이라 일시 오류 시 3회까지 다시 시도한다. 서버 종료로 스레드가 인터럽트되면 즉시 실패 종결(환불)한다.
- fal 요청 ID는 기존 `provider_request_id` 컬럼에 넣는다 → **마이그레이션 없음**. 공급자 구분은 `positive_prompt`(자연어 = i2i)로 식별된다.

**파일**
| 파일 | 변경 |
|---|---|
| `config/SceneIllustrationProperties.java` · `application.yml` | `i2i` 블록(enabled·model·quality·width·height·reference-base-url) |
| `external/FalSceneEditClient.java`(신규) | 참조 1~2장·랜드스케이프·품질 주입 fal 큐 클라이언트(블로킹 폴링) |
| `scene/SceneReferenceResolver.java`(신규) | (캐릭터, 방 의상) → 공개 스탠딩 URL |
| `scene/SceneI2iPromptAssembler.java`(신규) | 자연어 프롬프트 조립 |
| `scene/SceneRenderService.java` | `runpodReady()`·`i2iReady()` 분리, `planI2i`·`renderI2i`, `submitManual`에 참조 맵 인자 |
| `scene/SceneRequestService.java` | 방별 경로 판정·잠금 규칙·availability |
| `scene/SceneDirectorService.java` · `dto/chat/AiJsonOutput.java` | `scene_prose` 지시·필드 |
| 테스트 `SceneI2iTest`(신규 13건) + 기존 씬 테스트 생성자 갱신 | |

FE는 변경이 없다. 버튼 노출이 서버 `/illustrations/scenes/availability`를 따르고, 대기 문구에 초 단위 표기가 없다.

**켜는 법(운영)**: 운영 `.env`에 `SCENE_I2I_ENABLED=true`. `FAL_API_KEY`는 감정 편집 경로와 공유한다.

**검증**: `*Test` 971건 중 실패 1건(`StoryDirectorPromptAssemblerContractTest`) — 깨끗한 origin/master에서도 같은 실패(CRLF 비교, 이번 변경과 무관). 별도 컨텍스트 리뷰: 중요 결함 0, 지적 4건 중 3건 반영(폴링 인터럽트·결과 재시도·미사용 오버로드 삭제).

**알려진 작은 어긋남(미수정)**: availability가 “가능”으로 보여도 요청이 차감 전에 400으로 막히는 경우가 둘 있다 — ① 그림 방식 캐릭터의 `defaultImageUrl`이 https가 아닐 때, ② i2i만 켜고 RunPod가 꺼진 상태의 배경 전용 스토리 장면. 과금은 없다.

**로컬 끝-끝(2026-12-10, 커밋 `842a581`)**: 이 브랜치로 로컬 백엔드를 `SCENE_I2I_ENABLED=true`로 띄워 일반 방 27번(강채린, 공식, 일상복)에 API로 1회 요청했다.
- availability `enabled:true` → 요청 200 → **COMPLETED 29.8초**(fal 생성 22.8초) → dev 버킷 저장(2.07MB) → 에너지 30→25.
- 행: `provider_request_id`에 fal 요청 ID, `positive_prompt`에 자연어 프롬프트. 디렉터의 `scene_prose`는 1인칭 시점 손 인사 장면이었고 참조 정체성(머리·눈·의상)이 유지됐다.
- 첫 시도는 디렉터 LLM 401이었다. 이 PC 전역 `OPENAI_API_KEY`가 `openai.api-key`를 덮어쓰는 기존 함정 때문이라 코드와 무관하다. 그 변수를 빼고 다시 띄워 성공했다.

**아직 확인 못 한 것**
- ~~로컬 끝-끝~~ → 아래 “로컬 끝-끝(2026-12-10)”에서 확인했다. 화면 표시는 FE를 띄우지 않아 보지 못했다(API·저장까지).
- 운영 `.env`에 `FAL_API_KEY`가 실제로 있는지(SSH 확인 불가).
- `scene_prose` 품질 — 디렉터 모델이 쓴 자연어로 그린 결과는 아직 사람 눈으로 본 적이 없다. PoC 8장면은 사람이 쓴 프롬프트였다.
