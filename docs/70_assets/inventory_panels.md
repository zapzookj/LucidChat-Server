# 채팅 패널 내부 실측 (운영 스냅샷 fe/src, 읽기 전용)

기준 경로: `...\scratchpad\fe\src`. 줄 번호는 이 스냅샷 기준. 문구는 원문 그대로. 못 읽은 것은 [미확인].
요약 먼저: 이전 목업이 놓친 핵심 사실
- 상태창은 **수치 막대/레이더가 아니다.** 축마다 "서술 한 줄 + 구간명 + 변화배지 + 5칸 위치마커"다. 숫자는 접힘("숫자로 보기") 안에만 있다.
- **동적 관계 태그(dynamicRelationTag)는 BiometricStatusPanel에 표시되지 않는다.** prop으로 받지만 destructure에 없다(BiometricStatusPanel.jsx:97-111). 스토리의 히로인 셀렉터 카드(StoryV2HeroineSelector.jsx:107)와 엔딩 크레딧 등에서만 보인다.
- 심박은 **숫자 없이 3단 라벨**(잔잔/두근/쿵쾅)이다. emotion에서 파생.
- 속마음은 서버 필드 `hasInnerThought`가 true인 턴에만, 캐릭터 머리 근처 **잠금 말풍선**(💭+자물쇠, 호버 시 "⚡ -1")으로 뜬다. 클릭=에너지 1 소모 해금. 해금되면 대사창에 "대사/속마음" 탭이 생긴다. 상태창의 "속마음"(characterThought)은 **별개 기능**(무료, 방 단위 최신 한 줄)이다.
- 자유 채팅의 chatMode는 SANDBOX이고 SANDBOX도 "스토리 모드 기능 게이트"를 통과한다(ChatPage.jsx:232, ChatPageV2.jsx:320). 즉 자유/스토리 모두 속마음 있음.
- V2(스토리)에는 **프로필 패널 진입점이 없다**(CharacterProfileView 호출 0건, onOpenProfile 미전달). V1(ChatPage)에만 있다.
- V2의 지난 대화 패널에는 **신고(Flag) 버튼이 없다**. V1에만 있다. 어느 쪽에도 "다시 듣기" 버튼은 히스토리 안에 없다(대사창의 VoiceListenButton만 존재).

---------------------------------------------------------------------------------------------------

## 1. BiometricStatusPanel (상태창)

파일: `components/BiometricStatusPanel.jsx` 1-393, 카피·구간 로직 `utils/relationNarrative.js` 전체, 스타일 `styles/aurora-chat.css:89-149`.
호출: ChatPage.jsx:2663-2685 / ChatPageV2.jsx:3601-3620.

### 컨테이너
| 구분 | 내용 |
|---|---|
| 데스크톱 | 좌측 슬라이드 패널 `fixed left-3 sm:left-5 z-[65]`, top 88px / bottom 28px, width `min(370px, 42vw)`, role=dialog aria-label=`{이름} 상태창`. 상단 2px 그라데이션 라인(관계 단계 accent색, opacity .75). 우상단 X 버튼 aria-label "상태창 닫기". 바깥 mousedown으로 닫힘(excludeRef 토글 버튼 제외). 스크롤바 숨김. |
| 모바일(useDeviceProfile.isMobile) | `BottomSheet` title="우리 사이" zIndex 70 maxHeight 78vh. 같은 body를 그대로 재사용. 드래그 다운 120px 초과 시 닫힘, 백드롭 탭 닫기(열림 250ms 가드). |
| 모바일 CSS 차이 | aurora-chat.css:147-149: 섹션 padding 18px 0, 헤더 padding-right 0, 박동 pill margin-left:auto. 데스크톱 CSS(:100-109)는 섹션 padding 20px, 헤더 min-height 74px·padding-right 64px(X 버튼 자리), 이름 16px, 접힘 summary를 44px 높이 박스형(+/− 아이콘)으로 스타일. |

### 섹션 순서와 표시 요소
| # | 섹션 | 제목 원문(아이콘) | 표시 요소 | 데이터 필드 | 조건 |
|---|---|---|---|---|---|
| 0 | 헤더 | (제목 없음) | 캐릭터 이름 + 우측 pill `심박 · {label}` + 박동 점 | `characterName`, `pulse` | 항상. title=`심박 · {label}` |
| 1 | 지금 이 관계 | 💫 "지금 이 관계" | 관계 단계명 카드(타인/지인/친구/연인/적대) + 세리프 한 문장 | `statusLevel`, 8축 stats | 항상 |
| 2 | 마음 | 🫧 "마음" | 일반 5축 AxisRow ×5 + "숫자로 보기" 접힘 | stats 5축, 직전 스냅샷 | untouched면 빈 카피 |
| 3 | 비밀 | 🔒 "비밀" | 시크릿 3축 AxisRow ×3 **또는** 봉인 카드 | stats 3축, `isSecretMode` | 항상(내용이 분기) |
| 4 | 속마음 | 💭 "속마음" | 이탤릭 세리프 한 문단 | `characterThought` | **있을 때만**(없으면 섹션 자체 숨김) |

### 관계 단계 표시(RELATION_THEME, :39-45)
STRANGER 타인 #94a3b8 / ACQUAINTANCE 지인 #34d399 / FRIEND 친구 #60a5fa / LOVER 연인 #f472b6 / ENEMY 적대 #ef4444. 카드는 테두리 `${accent}40`, 배경 `${accent}12`, 단계명은 12px black uppercase tracking .14em.
문장: `headline(statusLevel, stats)` = `{HEAD_STAGE} — {HEAD_WARM|HEAD_COLD[지배축]}.`
- HEAD_STAGE: 타인 "아직 아무것도 아니다" / 지인 "이름을 부르는 사이가 됐다" / 친구 "곁에 두는 게 자연스러워졌다" / 연인 "선을 넘은 사이다" / 적대 "돌아선 사이다"
- HEAD_WARM: intimacy "말수가 늘었고, 침묵이 덜 어색하다" / affection "눈이 마주치는 시간이 길어졌다" / dependency "먼저 기대오는 쪽이 됐다" / playfulness "농담이 먼저 나온다" / trust "숨기는 게 줄었다"
- HEAD_COLD(지배축 값<0 또는 ENEMY): intimacy "말이 짧아졌고, 침묵이 길다" / affection "눈을 맞추지 않는다" / dependency "혼자 결정하고 통보한다" / playfulness "농담이 통하지 않는다" / trust "말끝마다 확인이 붙는다"
- 지배축: 일반 5축 중 양수가 있으면 최댓값, 전부 음수/0이면 최솟값.
- untouched(8축 전부 0): 문장 대신 "아직 아무것도 아니에요 — 몇 마디 나눠 봐야 알 수 있어요."
- 마음 섹션 untouched: "아직 읽을 게 없어요. 몇 번 더 이야기를 나누면 여기에 채워집니다."

### 스탯 8축 (relationNarrative.js:AXES)
| key | 한국어 라벨(상태창) | 색 | 시크릿 |
|---|---|---|---|
| intimacy | 친밀도 | #60a5fa | 아니오 |
| affection | 호감도 | #f472b6 | 아니오 |
| dependency | 의존도 | #a78bfa | 아니오 |
| playfulness | 장난기 | #34d399 | 아니오 |
| trust | 믿음 | #fbbf24 | 아니오 |
| lust | 음란도 | #ef4444 | 예 |
| corruption | 타락도 | #8b5cf6 | 예 |
| obsession | 집착도 | #ec4899 | 예 |

- 값 범위: 코드 주석상 -100~+100 하드 클램프(bandOf 주석). "숫자로 보기"는 `{값} / 100`으로 표기(음수도 그대로).
- 표기 불일치: 대사창 스탯 토스트(DialogueBox.jsx:30)는 trust를 **"신뢰도"**로 표기, 상태창은 **"믿음"**.
- 구간(bandOf): v<=-40 → 0 / <=9 → 1 / <=39 → 2 / <=79 → 3 / 그 이상 → 4.
  - 일반축 구간명 BAND_NORMAL: 냉각, 거리, 보통, 가까움, 밀착
  - 시크릿축 구간명 BAND_SECRET: 닫힘, 잠듦, 희미, 짙음, 삼킴

### AxisRow 한 줄의 구성(:70-95)
1행: 색 점 7px · 축 라벨(12px 800) · 구간명 pill(냉각이면 빨강 톤) · 우측 변화배지.
2행: 서술 한 줄(13px, leading 1.7, aurora CSS에서 14px #d4d6e4).
3행: BandMarker — 5개 가로 칸, 현재 구간만 높이 5px+글로우, 나머지 3px 회색. 냉각(0구간)이면 빨강 #f87171. 즉 **누적 채움 게이지가 아니라 눈금 위 한 점**.
변화배지(trendOf): "직전 턴 ↑"(에메랄드) / "직전 턴 ↓"(빨강) / "변화 없음"(회색). 패널이 자체로 직전 스냅샷을 추적(값 비교, characterId/이름이 바뀌면 비교 폐기). 첫 렌더는 "변화 없음".

### 서술 40문장(전문, `{N}`=이름+은/는)
- intimacy: 0 `{N} 대화를 서둘러 끝낸다 — "그럼, 이만." 용건이 끝나면 자리를 뜬다.` / 1 `{N} 필요한 말만 한다 — 대화가 끊겨도 굳이 잇지 않는다.` / 2 `{N} 무난하게 대화를 이어간다 — 묻는 말에는 답하지만 먼저 화제를 꺼내지는 않는다.` / 3 `{N} 사소한 이야기까지 먼저 꺼낸다 — 오늘 있었던 일, 별것 아닌 투정이 늘었다.` / 4 `{N} 침묵도 편하게 견딘다 — "딱히 할 말은 없는데, 그냥 있어." 곁에 있는 것 자체가 대화가 됐다.`
- affection: 0 `{N} 거리를 먼저 벌린다 — "가까이 오지 마." 손이 닿을 자리를 미리 비운다.` / 1 `{N} 당신을 이성으로 의식하지 않는다 — 거리가 좁혀져도 표정이 그대로다.` / 2 `{N} 가끔 당신을 의식한다 — 눈이 마주쳐도 먼저 피하지는 않는다.` / 3 `{N} 말끝을 자주 흐린다 — 칭찬에 대답이 늦고, 가까워지면 목소리가 작아진다.` / 4 `{N} 감정을 숨기지 못한다 — "...그렇게 보지 마." 얼굴이 붉어지는 걸 스스로도 안다.`
- dependency: 0 `{N} 당신 손을 빌리지 않는다 — "됐어, 내가 해." 도움을 제안하면 경계부터 한다.` / 1 `{N} 혼자서 다 해결한다 — 도움을 제안하면 정중히 사양한다.` / 2 `{N} 필요할 때만 손을 빌린다 — 부탁에 굳이 이유를 덧붙인다.` / 3 `{N} 결정을 앞두면 당신을 먼저 찾는다 — 사소한 선택까지 의견을 구한다.` / 4 `{N} 당신 없이는 갈피를 못 잡는다 — "네가 정해줘." 고르는 일을 통째로 넘긴다.`
- playfulness: 0 `{N} 당신 앞에서 웃지 않는다 — "웃겨?" 농담은 그대로 흘러간다.` / 1 `{N} 진지한 대화를 선호한다 — 농담에는 짧게 웃고 만다.` / 2 `{N} 가끔 농담을 받아친다 — 분위기가 풀리면 표정이 부드러워진다.` / 3 `{N} 먼저 장난을 건다 — 티키타카가 길어지고, 받아치는 속도가 붙었다.` / 4 `{N} 하루 종일 당신을 골린다 — "또 속았네?" 진지한 얘기도 장난으로 시작한다.`
- trust: 0 `{N} 당신의 말을 곧이듣지 않는다 — "그 말, 몇 번째지?" 의심이 먼저 나온다.` / 1 `{N} 당신의 말을 한 번 더 재본다 — 확답을 피하고 여지를 남긴다.` / 2 `{N} 대체로 당신을 믿는다 — 다만 중요한 일은 스스로 확인한다.` / 3 `{N} 확인하지 않고 넘어간다 — 되묻는 일이 눈에 띄게 줄었다.` / 4 `{N} 문을 잠그지 않는다 — "…이건 아무한테도 안 한 얘긴데." 말해도 되는지 재지 않는다.`
- lust(시크릿): 0 `{N} 그런 낌새 자체를 끊는다 — "그만." 농담이 그쪽으로 기울면 바로 화제를 자른다.` / 1 `{N} 그런 낌새를 읽지 않는다 — 아슬아슬한 말에도 표정이 그대로다.` / 2 `{N} 가끔 아슬아슬한 농담에 반응한다 — 웃고 나서 바로 화제를 돌린다.` / 3 `{N} 닿는 거리를 피하지 않는다 — 머무는 시간이 길어지고 숨이 얕아진다.` / 4 `{N} 먼저 선을 넘으려 한다 — "...계속 참으라고?" 물러설 생각이 없다.`
- corruption(시크릿): 0 `{N} 자기 원칙을 더 단단히 붙든다 — "그건 안 돼." 흔들릴 자리를 미리 피한다.` / 1 `{N} 자기 원칙을 지킨다 — 애매한 부탁에는 선을 그어 답한다.` / 2 `{N} 예외를 만들기 시작했다 — 당신 앞에서만 규칙이 느슨해진다.` / 3 `{N} 스스로도 달라진 걸 안다 — 예전이라면 하지 않았을 말을 먼저 꺼낸다.` / 4 `{N} 되돌아갈 생각이 없다 — "이게 나야. 네가 만든." 후회를 입에 담지 않는다.`
- obsession(시크릿): 0 `{N} 당신을 셈에서 지운다 — "누구였더라." 이름을 일부러 흐린다.` / 1 `{N} 당신의 시간을 존중한다 — 답이 늦어도 재촉하지 않는다.` / 2 `{N} 연락이 없으면 조금 신경 쓴다 — 먼저 묻지는 않고 읽은 시간만 확인한다.` / 3 `{N} 당신의 하루를 알고 싶어한다 — 누구를 만났는지 은근히 캐묻는다.` / 4 `{N} 당신을 독차지하려 든다 — "나만 보면 되잖아." 다른 이름이 나오면 말이 짧아진다.`
- 카피 계약: 구조 `{이름}은/는 ⟨판정⟩ — ⟨증거⟩`, 최고·최저 구간에만 큰따옴표 예시 대사, 수치·축 이름을 문장에 노출하지 않음.

### "숫자로 보기" 접힘
`<details>` summary 원문 "숫자로 보기". 내용: 일반 5축(+시크릿 모드일 때만 3축) 각 행 `{라벨} {값} / 100`, tabular-nums. (untouched면 접힘 자체가 없음)

### 속마음 섹션(상태창)
💭 "속마음" — `characterThought`를 italic 13px, `'Noto Serif KR'`, text-white/60으로 표시. 값이 없으면 섹션 통째 숨김. 해금/에너지와 무관(무료). 데이터 흐름은 2장 참고.

### 시크릿 모드에서 달라지는 것
- `isSecretMode`(roomInfo.secretModeActive)가 true: "비밀" 섹션에 시크릿 3축 AxisRow(음란도/타락도/집착도, 구간명 닫힘~삼킴) 표시, "숫자로 보기"에 3축 추가.
- false: **봉인 카드**(점선 빨강 테두리 `border-dashed border-red-500/40 bg-red-500/[0.07]`, 자물쇠 아이콘 17px):
  - "시크릿 모드에서만 보이는 마음이 있어요."
  - (secretProductsEnabled일 때만) "한 번 해금하면 **전 캐릭터에 영구 적용**돼요."
  - CTA 있으면(secretProductsEnabled && onUnlockSecret) 카드 전체가 버튼, 문구 "해금하고 보기 →" → 클릭 시 상태창 닫고 스토어 secret 탭 오픈.
  - CTA 없으면 안내 전용: secretProductsEnabled면 "상점의 시크릿에서 해금할 수 있어요." 아니면 "지금은 준비 중이에요."
  - 판정은 `useSecretStatus` 공용 스토어(서버 노브 bm.secret-products-enabled).
- 박동 보정: 시크릿 ON && lust>=60이면 박동 최소 "두근".

### 박동(심박) 규칙 — relationNarrative.js:derivePulse
| 단계 | 라벨 | 색 | 박동 주기(beatSec) |
|---|---|---|---|
| CALM | 잔잔 | #f9a8d4 | 1.05s |
| FLUTTER | 두근 | #f472b6 | 0.72s |
| RACING | 쿵쾅 | #ef4444 | 0.46s |

EmotionTag 15종 → 단계: 잔잔(0)=NEUTRAL, RELAX, SAD, SULKING, DISGUST, DUMBFOUNDED / 두근(1)=SHY, JOY, FLIRTATIOUS, PLEADING, SURPRISE / 쿵쾅(2)=HEATED, PANIC, ANGRY, FRIGHTENED. 미지값은 잔잔. 보정: 직전 턴 |스탯 델타| 합>=6이면 한 단계 위(최대 쿵쾅), 시크릿 ON && lust>=60이면 최소 두근. 이 값을 상위(ChatPage)는 pulse prop으로 안 넘기고 emotion/statChanges/isSecretMode/lust를 넘겨 각 컴포넌트가 같은 인자로 계산(D-32). 숫자(BPM)는 화면에 없다.

### 애니메이션
- 데스크톱 패널: framer `initial {opacity:0,x:-30}` → `animate {opacity:1,x:0}`, exit 반대, `transition {type:"spring", stiffness:280, damping:26}`.
- 모바일 BottomSheet: y "100%"→0, spring stiffness 320 damping 34(reduced-motion이면 duration .12). 백드롭 opacity 페이드(기본 전환).
- 박동 점: CSS `.lucid-pulse-dot` (index.css:118-133) `animation-name: lucid-beat; ease-in-out; infinite`, duration은 인라인으로 1.05/0.72/0.46s. keyframes `lucid-beat`: 0% scale 1 → 15% 1.25 → 35% 1 → 50% 1.1 → 100% 1. `prefers-reduced-motion`에서 정지.
- 축 행/게이지에는 애니메이션 없음(정적). 값 변화 시 전환 효과 없음.
- aurora-icon-close 등은 `transition`만.

### 관찰된 문제
1. `dynamicRelationTag` prop을 ChatPage/V2가 넘기지만 패널이 읽지 않는다(죽은 prop). "동적 관계 태그"는 상태창에 안 나온다.
2. 변화 표기가 "직전 턴 ↑/↓/변화 없음"뿐 — 얼마나 변했는지 크기는 상태창에선 안 보인다(크기는 대사창 토스트에만).
3. "믿음"(상태창) vs "신뢰도"(스탯 토스트) 용어 불일치.
4. V2에서는 상태창이 곧바로 열리지 않고 히로인 셀렉터를 거친다(4장).
5. 패널 첫 마운트는 직전 스냅샷이 없어 모든 축이 "변화 없음". 패널을 닫았다 열어도 추적은 컴포넌트가 계속 살아 있으면 유지(언마운트되지 않음, isOpen만 토글).
6. 데스크톱 패널 top 88px가 상단 버튼 클러스터/Lobby 버튼과 겹치지 않도록 잡힌 값 [겹침 실검증 미확인].

---------------------------------------------------------------------------------------------------

## 2. InnerThoughtBubble 및 속마음 전체

파일: `components/InnerThoughtBubble.jsx` 1-261, `components/DialogueBox.jsx:98-196,512-513,751-756,830-836`, 호출 ChatPage.jsx:2654-2659 / ChatPageV2.jsx:3592-3597.

### 트리거 조건
- 서버 응답(SSE `final_result` 및 시간넘기기 등)의 `hasInnerThought`(= resHasThought)가 true이고, `assistantLogId`(resLogId)를 받는다. 필드: `hasInnerThought`, `assistantLogId`, `characterThought`(상태창용), 해금 API 응답 `innerThought`, `energyCost`.
- 가드: `if (isStoryMode) { setHasInnerThought(!!resHasThought); setThoughtUnlocked(false); setCurrentInnerThought(null); setCurrentAssistantLogId(resLogId) } else { setHasInnerThought(false); … }` (ChatPage.jsx:1775-1782, ChatPageV2.jsx:2741-2748). isStoryMode: V1 = chatMode STORY||SANDBOX(ChatPage.jsx:232), V2 = STORY 전용이지만 대사창 쪽은 `directorEligible`(STORY||SANDBOX)로 게이트.
- 버블 `visible={hasInnerThought && !thoughtUnlocked}`. 말풍선 자체에는 모드 게이트가 없고 hasInnerThought 설정 쪽에서 게이트됨.
- 새 턴이 오면 `setHasInnerThought(!!resHasThought); setThoughtUnlocked(false); setCurrentInnerThought(null)`로 매 턴 초기화. 방 복원 시(V2:1481-1483)는 마지막 ASSISTANT 로그의 hasInnerThought/thoughtUnlocked/innerThought로 복구. 리플레이 중엔 숨김(`replayView ? false`).

### 위치/모양
| 항목 | 값 |
|---|---|
| 위치 | `absolute z-30`, 컨테이너 안 `top:12%; right:18%`. 부모는 `div.absolute.inset-0.z-0`(캐릭터 디스플레이 래퍼, ChatPage.jsx:2619 / V2 동일). 즉 **화면 전체 기준** 우상단 근처이지 캐릭터 머리 좌표에 실제로 붙지 않는다(주석은 "캐릭터 머리 우측 상단 근처"). 씬 일러 무대(SceneIllustrationStage) 위, 대사창(z-20) 위. |
| 본체 | rounded-2xl, px-4 py-3, 최소 52×44px, 배경 `linear-gradient(135deg, rgba(88,28,135,0.75), rgba(126,34,206,0.6))`, blur(12px), 보라 테두리 `rgba(192,132,252,0.3)`, 호버 시 글로우 강화 |
| 내용 | 💭(text-lg) + 자물쇠 아이콘 16px(`Lock`, 호버 시 좌우 흔들림). **문구 텍스트 없음.** 아이콘만. |
| 호버 | 아래에 pill `⚡ -1`(10px, 노랑) 표시. 호출 비용 안내는 이것뿐 |
| 꼬리 | 아래 삼각형(border 6/8px, `rgba(88,28,135,0.65)`) |
| 로딩 | 해금 API 중 보라 스피너 16px로 아이콘 교체 |
| 접근성 | 클릭 영역이 div(motion) + onClick. role/aria-label/키보드 접근 없음 [코드상 확인: 없음] |

### 머무는 시간 / 닫는 법
- **자동 소멸 없음.** 새 턴이 오거나(visible 재평가) 해금될 때까지 계속 떠 있음(플로팅 + 펄스 링 무한 반복).
- 닫는 방법: 클릭(해금). 클릭 → 파티클 12개(✨💫⭐🔓✦·, 반경 40-70px, 0.7s) 시작 → 300ms 후 `onUnlock()` 호출 → 파티클 800ms 후 완료 콜백에서 `isDismissed=true`로 버블 퇴장. 별도 "X"/무시 버튼 없음. 무시하면 계속 떠 있다가 다음 턴에 교체/삭제.
- 해금 실패(에너지 부족) 시: 토스트 "에너지가 부족합니다!"(error) / 기타 "속마음 해금에 실패했습니다."(error). 그런데 버블 쪽 `isDismissed`는 이미 true가 되어(파티클 끝) **실패해도 버블이 사라진다**(visible 값이 바뀌지 않으면 isDismissed 리셋 effect도 안 돈다) [코드 정독 기반 추정 — 실동작 미관측].

### 해금 후(자유 채팅·스토리 공통)
`handleUnlockInnerThought`(ChatPage.jsx:1924-1962 / V2:2890-2928): POST `/chat/rooms/{roomId}/logs/{assistantLogId}/unlock-thought` → `{innerThought, energyCost}` → `currentInnerThought`, `thoughtUnlocked=true`, `energy -= (energyCost||1)`, 히스토리 해당 메시지 갱신, 토스트 **"💭 속마음이 해금되었습니다!"**(success).
이후 DialogueBox: `showThoughtTabs = isStoryMode && thoughtUnlocked && innerThought`(DialogueBox.jsx:513) → 화자 네임플레이트 옆에 탭 2개 "대사"(MessageSquare)/"속마음"(Eye) (`aurora-dialogue-tabs`, aria-pressed). "속마음" 탭이면 `InnerThoughtView`:
- 헤더 `💭 {characterName}의 속마음`(12px, purple-300, uppercase tracking-widest, opacity .5)
- 본문 `"{타이핑 텍스트}"` 18px italic, 색 rgba(216,180,254,.9), Noto Serif KR, textShadow 보라, 40ms/글자 타이핑 + 깜빡이는 `|` 커서(opacity [1,0], 0.6s 무한)
- 등장 `initial {opacity:0,y:20} → {1,0}`, exit y:-20, `duration .35 easeOut`. 패널 클래스 `aurora-dialogue-panel--thought`로 톤 변경. 새 씬 오면 자동으로 "대사" 탭으로 리셋.
- 속마음 탭에서는 박스 클릭으로 다음 씬 진행 불가(`handleBoxClick`이 return).

### 상태창의 characterThought(별개)
데이터 흐름:
- 방 입장: ChatPage.jsx:1153 `if (roomRes.data.characterThought) setCharacterThought(...)`. V2: 첫 히로인(:1394), roomRes(:1546), 히로인 선택 시 `heroine.characterThought || null`(:2407).
- 턴 응답: `onFinalResult`의 `characterThought: newThought` → `if (newThought) setCharacterThought(newThought)`(ChatPage.jsx:2253, V2:3215) / 메인 전송 경로(ChatPage.jsx:1661-1686, V2:2643-2668)도 같은 방식. 방 재조회(ChatPage.jsx:1905 / V2:2871)에서 값이 다르면 갱신.
- 초기화(스토리 리셋 등): ChatPage.jsx:2486, V2:3425 `setCharacterThought(null)`.
- 표시: BiometricStatusPanel 맨 아래 "속마음" 섹션(1장). 에너지 소모 없음. 스토리 엔딩 크레딧(StoryV2EndingCredits.jsx:346)은 `heroine.thoughtUnlocked && heroine.characterThought`일 때 "💭 {…}"를 italic 보라로 표시.
- 지난 대화 패널: 해금 전 `속마음 엿보기`+`⚡-1` 링크 버튼(해금 가능), 해금 후 💭 + 따옴표 이탤릭 보라 텍스트. 실패 토스트 "해금에 실패했습니다.". 5장 참조.

### 자유 채팅 vs 스토리 차이
- 코드상 둘 다 동일 경로(ChatPage.jsx / ChatPageV2.jsx가 같은 로직 복제). 차이는 게이트 이름뿐: V1 `isStoryMode`(STORY||SANDBOX), V2 페이지는 속마음 설정부는 `isStoryMode`(= STORY만, V2:317)이고 대사창 탭 게이트는 `directorEligible`(STORY||SANDBOX). 즉 **V2 페이지에서 SANDBOX 방이 열리면 hasInnerThought 설정부가 STORY 전용이라 버블이 안 뜨고(else 분기) 해금 탭 게이트만 열려 있는 불일치** [V2 페이지가 SANDBOX 방을 폴백 렌더하는 경우에 한함, 실관측 아님].
- V2 멀티 히로인: 속마음 버블/탭은 현재 화자 기준 단일 로그에 붙음(히로인별 구분 UI 없음).

### 관찰된 문제
1. 버블에 텍스트가 없어 "무엇인지" 모르는 초심자는 자물쇠만 보인다. 호버 전엔 비용(⚡-1)도 안 보이고, **터치 기기엔 호버가 없어 비용 고지가 사실상 없다**.
2. 위치가 화면 비율 고정(top 12%/right 18%) — 레이아웃/일러 크기와 무관, 모바일(portrait)·씬 일러 무대 위에서 머리 위치와 어긋날 수 있다 [실기기 미확인].
3. 닫기/무시 수단이 없고 무한 펄스 → 지속적 주의 요구(reduced-motion 처리 없음, `useReducedMotion` 미사용 [코드 확인]).
4. 키보드/스크린리더 접근 불가.
5. 해금 실패 시에도 버블이 사라질 수 있음(위 추정).

### 애니메이션 값 요약
- 등장: spring stiffness 260 damping 20, **delay 0.8s**(대사 타이핑 후), initial `{opacity:0, scale:.3, y:10}` → `{1,1,0}`, exit `{0, .5, y:-20}`.
- 플로팅: y [0,-6,0], 3s, easeInOut, 무한.
- 펄스 링: boxShadow `0 0 0 0px rgba(168,85,247,.3)` → `0 0 0 8px rgba(168,85,247,0)`, 2s, repeatDelay 1s, easeOut, 무한.
- 호버 scale 1.08 / 탭 .92 (spring 400/15). 비용 pill 0.15s. 자물쇠 흔들림 rotate [-5,5,-5,5,0] 0.4s. 파티클 0.7s easeOut.

---------------------------------------------------------------------------------------------------

## 3. CharacterProfileView

파일: `components/CharacterProfileView.jsx` 1-1028. 데이터: `api/ProfileApi.fetchCharacterProfile(characterId)` ([ProfileApi 내부 미확인]), 난이도 `utils/difficultyMeta.js`.

### variant 4종
| variant | 용도 | 형태 |
|---|---|---|
| panel | **채팅 인게임**(ChatPage.jsx:2811-2818, `onStartChat={null}`) | 우측 사이드 패널 fixed z-[65], right-3 sm:right-5, top 72px / bottom 72px, width `min(330px, 42vw)` |
| card | 로비 선택 | 중앙 글래스 모달, z-[100], max-w 920px. 데스크톱 좌 40% 일러 + 우 정보, 모바일 세로 스택 |
| immersive | A안 첫 만남 | 풀스크린, 풀블리드 일러 + 스크림 |
| dossier | B안 인물 기록 | 풀스크린 문서 무드 |

### panel 표시 요소(섹션 순서)
| 순서 | 요소 | 필드 | 문구/조건 |
|---|---|---|---|
| 0 | 상단 2px 앰버 장식 라인 | — | 항상 |
| 1 | 일러 배너 h-44 (object-cover object-top) | `defaultImageUrl || thumbnailUrl` | 없으면 User 아이콘. 좌상단 모노 `PROFILE`, 우상단 X(aria "닫기") |
| 2 | 배너 하단 이름 | `name` (20px 800) | |
| 3 | 나이·역할 | `age`, `role` | `{age}세 · {role}` (있는 것만 " · "로 연결) |
| 4 | 난이도 배지 | `difficulty` | `공략 {쉬움/보통/어려움/극한} {★☆☆☆~★★★★}` (DIFFICULTY_META에 있을 때만) |
| 5 | 무드 칩 | `moodTags[]` | 앰버 칩 9px. 없으면 영역 생략 |
| 6 | 세계관 칩 | `worldName` | `🌙 {worldName}` 바이올렛 칩 |
| 7 | 신상 레코드 4행 | `height`, `likes`, `dislikes`, `hobby` | 라벨 **"키" / "좋아하는 것" / "싫어하는 것" / "취미"**. 값 null이면 "기록 없음"(회색) |
| 8 | 인용구 blockquote | `profileQuote || introTeaser` | 세리프 이탤릭 13px, 좌측 앰버 선. 없으면 "기록 없음" |
| 9 | 창작자 | `ugc`, `creatorNickname` | `창작자 · {nickname}` (ugc이고 닉네임 있을 때만) |
| 10 | 외형·복장 접이식 | `appearance`, `clothing` | 토글 문구 "외형·복장 자세히 보기" / "외형 서술 접기". 펼치면 소제목 "외형" "복장" + 본문(11px, whitespace-pre-line). 둘 다 없으면 영역 없음 |
| 11 | 하단 CTA(고정 푸터) | — | 버튼 `MessageCircle` + `ctaLabel`. onStartChat 없으면 **"대화로 돌아가기"**(단순 닫기), 있으면 "대화 시작하기", 처리 중 "입장 중…" |

panel에는 **없는 것**: 나이 행(헤더 문장으로만), slug, characterId, 세계관 상세, 첫 인사 발췌(greetingExcerpt), 난이도 설명. 호감도/관계 같은 라이브 상태 정보도 없음(정적 설정 프로필만).
- 로딩: 앰버 스피너 w-8 h-8 중앙. 에러: 서버 message 우선, 없으면 "프로필을 불러오지 못했어요." 토스트(하단 중앙 z-[9999]) 후 1.8초 뒤 자동 닫힘.
- 닫기: X, ESC, 바깥 mousedown(열림 250ms 가드, excludeRef=프로필 버튼 제외), CTA.
- 사운드: 열림 `sfx.wooshLight`, 닫기/CTA `sfx.click`, 호버 `sfx.hover`.

### 다른 variant와의 차이
- **card(로비)**: 첫 줄 라벨 "첫 인사를 나누기 전에", 이름 30-36px, 나이·역할, 난이도 배지(lg), 무드 칩+(모바일에서만)세계관 칩, 인용구 큰 따옴표 박스, 소제목 "조금 더 알아보기" + 같은 4행, 외형·복장 접힘("외형·복장 자세히 보기"/"외형·복장 접기"), 창작자, 일러 위 배지 `CREATOR CHARACTER`/`LUCID ORIGINAL`, 하단 세계관(MapPin), 풀너비 CTA(ArrowUpRight). 배경은 `getCharacterPresentation().backgroundUrl`.
- **immersive**: 풀블리드 이름 36-48px, 신상 2×2 카드 라벨 `키 · Height` / `취미 · Hobby` / `좋아하는 것 · Likes` / `싫어하는 것 · Dislikes`, CTA 큼.
- **dossier**: `CHARACTER FILE / NO.{id 3자리}`, 사각 초상(thumbnailUrl 우선), slug, 스탬프 칩(기울임), 레코드 행 "나이/역할/공략 난이도/키/좋아하는 것/싫어하는 것/취미/세계관(/크리에이터)", `FIRST GREETING — 발췌`(`profileQuote || greetingExcerpt`).

### 애니메이션(panel)
- 패널: `initial {opacity:0,x:30}` → `{1,0}`, exit 반대, `spring stiffness 280 damping 26`(상태창과 거울 대칭).
- 외형 접힘: height 0→auto + opacity, 0.25s.
- 에러 토스트: spring damping 25 stiffness 300, y 30→0, scale .9→1.
- 로딩 스피너 1s linear 무한.

### 관찰된 문제
1. 인게임 패널인데 "지금 이 아이와의 관계/호감" 같은 라이브 정보가 없어 상태창과 역할이 분리되어 있지만 서로 링크는 없다.
2. 값이 없을 때 "기록 없음"이 4행 모두에 반복될 수 있다(UGC).
3. 패널 우측 고정(330px)과 상태창 좌측(370px)이 동시에 열리면 42vw 두 개로 중앙을 가림 — 동시 오픈 차단 로직 [미확인: ChatPage가 한쪽을 열 때 다른 쪽을 닫는지 코드 확인 못 함].
4. V2(스토리)에는 진입점 자체가 없다.

---------------------------------------------------------------------------------------------------

## 4. StoryV2HeroineSelector

파일: `components/story-v2/StoryV2HeroineSelector.jsx` 1-149. 호출 ChatPageV2.jsx:4952-4962. 진입: V2에서 대사창 "관계" 버튼/심박 pill/모바일 배지 → `onOpenStatusPanel`이 `closeStatusPanel(); setShowHeroineSelector(true)`(ChatPageV2.jsx:3719-3723).

### 컨테이너
좌측 드로어 `aurora-drawer fixed inset-y-0 left-0 w-full md:w-[400px] z-[60] border-r`, role=dialog aria-label "캐릭터 관계 선택". 헤더: ♥ + **"누구의 마음이 궁금한가요?"**, X(aria "캐릭터 관계 닫기"). 본문 스크롤 `p-5 space-y-3`.
애니메이션: 드로어 `x:"-100%"→0`, `tween 0.3s easeOut`.

### 카드(히로인 1명)
| 요소 | 필드 | 비고 |
|---|---|---|
| 초상 | `profileImageUrl` | 폭 w-24, 카드 높이 전체(self-stretch), object-cover object-top, 우측으로 검정 그라데이션 페이드. 없으면 "?" |
| 이름 | `name` | 18px bold white truncate |
| 관계 태그 | `dynamicRelationTag` | 있을 때만. pill, italic, 히로인 팔레트 accent색. (예: 백엔드 기본값 "이야기 진행 중"이 올 수 있음 — StoryV2RoomCard 주석 참고) |
| 게이지 | `statAffection` | 0~100 클램프(`Math.max(0, Math.min(100, …))`) — **음수는 0으로 잘림**. 막대 h-1.5, rose 그라데이션, 폭 `{affection}%` |
| 게이지 위 수치 | 좌 `호감 {affection}`, 우 `친밀 {statIntimacy}` | 12px white/40. statIntimacy는 클램프 없이 raw(음수 가능) |
| 우측 어포던스 | ChevronRight 18px | 호버 시 밝아짐 |
| 색 | `getHeroinePaletteByCharacterId(characterId, heroines)` → `palette.bubble`(카드 배경/테두리), `palette.accent`(태그색) | 히로인별 rose/sky/emerald/amber/violet |

- **정렬**: 별도 정렬 없음 — `heroines` 배열 순서 그대로(v2Room.heroines).
- 빈 상태: "아직 만난 캐릭터가 없어요.<br />이야기가 시작되면 이곳에서 마음을 살펴보세요."
- 현재 화자 강조는 제거됨(`currentSpeakerCharacterId` 수신만).
- 선택 후 흐름: 카드 클릭 → `handleHeroineSelectedV2(h)`(ChatPageV2.jsx:2391-2410): roomInfo를 해당 히로인으로 매핑(characterId/Name/Slug/statusLevel, secretModeActive), 상태창 스탯을 `heroineToStats`(statIntimacy~statObsession 8개)로 교체, `dynamicRelationTag`, `characterThought`, `affection` 세팅, 선택 고정(`statsPinnedHeroineIdRef`), **셀렉터 닫고 BiometricStatusPanel 오픈**. 상태창을 닫으면 고정 해제(`closeStatusPanel`) — "셀렉터로 돌아가지 않고 메인으로". 다른 히로인을 보려면 관계 버튼을 다시 눌러 셀렉터부터.
- 이 흐름은 모바일에서도 같다: 셀렉터가 풀너비 드로어(md 미만 w-full)로 뜨고, 이후 상태창이 BottomSheet로 뜬다.

### 애니메이션
- 카드 진입: `initial {opacity:0,x:-20}` → `{1,0}`, delay `i*0.05`. 호버 scale 1.015, 탭 .985. 초상 hover scale-110 500ms.
- 게이지: width 0→{affection}%, duration .7 easeOut, delay `0.15 + i*0.05`.

### 관찰된 문제
1. 카드에 "관계 단계"(타인/지인/…)는 없고 호감 수치와 자유 문구 태그만 있다. 단계 정보(statusLevel)는 상태창에서만.
2. 음수 호감(적대)은 게이지 0으로 숨겨지고 수치만 "호감 0"이 아니라 0으로 클램프 — 적대 관계가 구분되지 않음. (수치 라벨은 클램프된 affection을 쓰므로 -30도 "호감 0"으로 표시.)
3. 상태창을 보려면 항상 2단계(셀렉터→상태창). 히로인이 1명뿐인 방에서도 셀렉터를 거치는지 [분기 미확인 — onOpenStatusPanel이 isV2이면 무조건 셀렉터].
4. 정렬 없음, 현재 화자 표시 없음 → 어느 히로인이 방금 말했는지 카드로는 모름.

---------------------------------------------------------------------------------------------------

## 5. 지난 대화(히스토리) 패널

파일: ChatPage.jsx:3378-3696(V1) / ChatPageV2.jsx:4350-4694(V2). 공용: `SceneHistoryMarker.jsx`, `buildSceneHistoryIndex`(import 경로 [미확인], 호출만 확인). 열기: 상단 메뉴/모바일 메뉴시트의 `onOpenHistory`(→`setShowHistory(true)`).

### 컨테이너
우측 드로어 `fixed inset-y-0 right-0 w-full md:w-[480px] bg-black/90 backdrop-blur-2xl z-50 border-l`, `x:"100%"→0`, `tween 0.3s easeOut`. 헤더 💬 아이콘 + **"지난 대화 기록"** + X. 본문 `overflow-y-auto p-4 space-y-6 custom-scrollbar`. 푸터 영역.

### 항목 종류 (role별)
| role | 표시 | 상호작용 |
|---|---|---|
| SYSTEM | 가운데 pill(인디고→퍼플 그라데이션, ✨ 노랑 아이콘, 12px 텍스트). V2는 감싼 `*` 제거 정규화, V1은 원문 그대로 | pill 클릭=그 장면 리플레이(title "이 장면 다시 보기"). `logId`가 있을 때만 휴지통(title "이 나레이션 삭제", hover 시 노출) |
| NPC | 위에 `👤 {speaker || "???"}`(빨강 톤), 말풍선 빨강 그라데이션 | 클릭=리플레이. `*…*` 줄은 12px 흐린 나레이션 |
| ASSISTANT | 위에 화자 이름(`msg.speaker || roomInfo.characterName || "캐릭터"`, indigo-400), 말풍선 `#2a2a35`+border. V2는 히로인별 팔레트 `v2Palette.bubble`/accent(매칭 실패는 SYSTEM_BUBBLE_PALETTE) | 클릭=리플레이 |
| USER | 오른쪽 정렬, 이름 "나"(pink-400), 말풍선 pink-600 | 클릭=리플레이 |

- 유저/캐릭터 말풍선 안에서 `*나레이션*`은 12px italic 흐린 색, 일반 대사는 14px. 한 메시지는 줄바꿈으로 `나레이션\n대사` 구조(`cleanContent`).
- 속마음 영역(ASSISTANT && hasInnerThought): 말풍선 아래 보라 구분선. 해금됨 → 💭 + `"{innerThought}"` italic 14px rgba(192,132,252,.7) Noto Serif KR. 미해금 → 링크 버튼 💭 **"속마음 엿보기"** + `⚡-1`, 클릭 시 해금 API(성공 토스트 "💭 속마음이 해금되었습니다!", 실패 "해금에 실패했습니다.").
- 액션 행(마지막 USER 메시지/마지막 ASSISTANT 메시지에만, logId 있을 때만, `opacity-0 group-hover:opacity-100` — **호버 전용, 터치에선 안 보임**):
  - ASSISTANT: 좋아요(ThumbsUp, title "좋아요") / 싫어요(title "싫어요" → 사유 모달) / **신고 Flag(title "이 응답 신고") — V1만** / 구분선 / 삭제(Trash2, title "삭제")
  - USER: 삭제만
  - 삭제 확인문: `이 {내 메시지|이벤트 나레이션|캐릭터 응답}을(를) 삭제하시겠습니까?`, 성공 "삭제되었습니다.", 실패 "삭제에 실패했습니다."
- 싫어요 사유 모달("어떤 점이 아쉬웠나요?"): 🎭 말투/성격이 어색해요 / 🧠 이전 대화를 잊었어요 / 😴 대답이 지루해요 / 🔄 비슷한 말만 반복해요 / ❓ 문맥에 안 맞아요 / 💬 기타, 취소.
- 신고 모달(V1만): 제목 "이 응답 신고", 안내 "부적절하거나 문제가 있는 응답을 운영팀에 신고합니다. 해당 대화 정보가 함께 전달돼요. (단순 품질 피드백은 좋아요/싫어요를 이용해주세요.)", 입력 placeholder "신고 사유 (선택)", 버튼 "신고하기"/"접수 중…".
- **장면 구분/마커**:
  - 씬 일러 마커(`SceneHistoryMarker`): 해당 로그 ordinal 메시지 직후, 80×48 썸네일 + `이 장면의 씬 일러` + `눌러서 무대에서 다시 보기`, 클릭=일러 무대 해당 턴으로 점프(리플레이 종료 후 `sceneStage.goToTurn`, 패널 닫힘). 일러 있는 턴만.
  - 이식 구분선(V2만, 자유→스토리 이식 기록 `imported`): 가로선 사이 `자유 모드에서 이어진 기록 · 여기부터 이 세계`(시안 톤, role=separator).
  - "선택지" 항목은 **히스토리에 없다**(선택지는 대사창 StoryV2 `dialogueOptions`로만; 선택하면 USER 메시지로 기록됨).
  - "다시 듣기": 히스토리에는 없음 [grep 0건]. 대사창 네임플레이트 옆 `VoiceListenButton`만 있다.
- 행 클릭 = `replay.enter(idx)` → 성공하면 패널 닫고 그 시점 씬 리플레이(SceneReplayOverlay).
- 상단/하단 상태: 로딩 "이전 기록 불러오는 중..." (스피너 0.8s linear), 끝 `─── 첫 번째 기록 ───`, 비었을 때 "기록이 없습니다."
- 푸터: `roomInfo.endingReached`면 버튼 `🎬 엔딩 다시 보기` + (`"{endingTitle}"`), V1은 `모든 대화 기록 삭제 (초기화)` + "초기화 시 호감도와 기억이 모두 사라집니다."(V2는 `!isV2`일 때만 — 스토리는 설정 모달의 "스토리 초기화"로 대체).

### buildHistoryEntries / expandLogWithScenes 구조
`buildHistoryEntries(scenes, resLogId, resHasThought[, ctx])` (V1 ChatPage.jsx:783 / V2:1015-1045): 라이브 SSE 씬 배열 → 씬당 1엔트리.
```
{ role: 'SYSTEM'|'NPC'|'ASSISTANT', cleanContent, speaker, logId(마지막 씬만 resLogId),
  parentLogId(모든 씬이 원본 logId 공유 → 일괄 삭제용), sceneIndex,
  hasInnerThought(마지막 씬만), thoughtUnlocked:false, innerThought:null,
  emotionTag, expressionId, expressionImageUrl, outfit }
```
- 분류(V2): 시스템 화자(`isSystemSpeakerName` — "null"/공백 흡수) → SYSTEM(cleanContent=나레이션만, speaker null); 히로인 이름과 일치 → ASSISTANT; 그 외 → NPC. cleanContent = `*나레이션*` + `\n` + 대사.
`expandLogWithScenes(log, ctx)` (V2:1074-1134): 서버 로그(ChatLogResponse)를 복원. `ASSISTANT && scenesJson`이면 씬별로 분리(위와 같은 필드 + `ordinal`(방 내 절대 서수, 마커 매핑 키), `imported`, hasInnerThought/thoughtUnlocked/innerThought를 로그에서 복사). V2는 `scene.speaker` 기준 SYSTEM/NPC/ASSISTANT 분류, V1 폴백은 `speaker !== characterName`이면 NPC. 파싱 실패/scenesJson 없으면 `[log]` 그대로(USER 로그 포함).
- 주의: `thoughtUnlocked`/`innerThought`는 씬마다 복사되지만 `hasInnerThought`/`logId`는 마지막 씬에만 있다.

### 페이지네이션/스크롤
- 초기: 최신 page 0 로드(init), `historyPage` 초기값 1.
- 무한 스크롤(위로): 컨테이너 `scrollTop <= 50`이면 `GET /chat/rooms/{roomId}/logs?page={historyPage}&size=50` → 응답 `content` reverse → 씬별 확장 → `messages` 앞에 prepend, 스크롤 위치 보정(requestAnimationFrame), 50개 미만이면 `hasMoreHistory=false`. 
- 패널이 열릴 때/메시지 추가 시 하단으로 자동 스크롤(`logsEndRef`, ChatPage.jsx:1393-1396).

### 애니메이션
드로어 tween 0.3s easeOut. 항목 자체 진입 애니메이션 없음. 호버: brightness 110/125%, 액션 행 opacity 0→1 0.2s, 삭제 버튼 hover 색 전환. 로딩 스피너 0.8s linear.

### 관찰된 문제
1. 액션 행이 `group-hover` 전용이라 **터치 기기에서 좋아요/싫어요/신고/삭제에 접근할 방법이 없다**(마지막 메시지에만 나타나는 것은 의도, 호버 의존이 문제) [실기기 미확인, 코드 기준].
2. V2에 신고 버튼 없음(V1만) — 동일 기능 불일치.
3. 말풍선 클릭이 곧 리플레이(title로만 안내). 클릭 가능하다는 시각 단서는 hover brightness뿐.
4. 화자 구분이 이름 텍스트+색뿐, 장면(장소/시간) 구분 헤더 없음. 씬 마커는 일러가 있는 턴에만.
5. 히스토리 안에서 선택지·이벤트 결과·스탯 변화·관계 단계 승급 기록은 보이지 않는다.
6. 무한 스크롤 트리거가 `onScroll`만 — 패널이 처음부터 스크롤 불가 높이면(메시지 적음) 추가 로드 불가 [기록이 적으면 어차피 전부 로드된 상태일 수 있음].

---------------------------------------------------------------------------------------------------

## 6. 대사창 위 HUD (DialogueBox.jsx)

파일: `components/DialogueBox.jsx` 데스크톱 HUD :549-710, `MobileInfoBar` :239-293. 스타일 `aurora-chat-hud` (aurora-chat.css:47-62). 위치: `aurora-dialogue absolute bottom-0 w-full z-20` 안, `max-w-4xl` 스택 최상단 한 줄(`flex justify-end items-center px-2 gap-2`).

### 데스크톱 HUD (좌→우 순서)
| 순서 | 요소 | 문구 | 조건/동작 |
|---|---|---|---|
| 1 | 부스트 배지 | `Boost` / `Pro Model` (+비구독이면 `x5`) | `boostMode`일 때만. cyan, Rocket 아이콘이 [0,15,-15,0]deg 2s 무한 회전. AnimatePresence(scale .8, x 10) |
| 2 | **프로필 버튼** | 아이콘 User + 텍스트 `프로필`(sm 이상에서만) | `onOpenProfile` 전달 시만(= V1 ChatPage, V2는 없음). 앰버 테두리, title "캐릭터 프로필" |
| 3 | **관계 버튼** | 아이콘 Activity + `관계`(sm 이상에서만) | 항상. 보라 테두리, title "캐릭터 상태창". `onOpenStatusPanel` 호출(V1=상태창, V2=셀렉터). 이 버튼 위쪽에 스탯 변화 토스트가 뜸 |
| 4 | **심박 pill** | 점 + `심박 · {잔잔\|두근\|쿵쾅}` | 항상. 빨강 테두리, 클릭=상태창/셀렉터(관계 버튼과 동일). aria-label `{이름}의 심박 · {label} — 상태창 열기`. 점은 `lucid-pulse-dot`로 라벨별 박동 |
| 5 | 에너지 | `에너지` 라벨 + 바 + 숫자(+충전분 `+{n}`) | 호버 시 툴팁(자유 1/스토리 2 에너지, 부스트 비구독 5/10, 회복 속도 "5분마다 +1"/"10분마다 +1", 최대 보유량 등). 에너지<20이면 번개 pulse |
- 심박 라벨 규칙: 1장의 derivePulse. 대사창은 `pulse` prop 또는 `emotion`, `deltaSumOfChanges(statChanges)`, `isSecretMode`, `lust`로 계산 — 상태창과 같은 규칙. 실질 입력: **직전 턴 emotion(EmotionTag 15종)**, 직전 변화 합계 >=6이면 한 단계↑, 시크릿 && 음란도>=60이면 최소 "두근". 값 매핑: 잔잔(NEUTRAL/RELAX/SAD/SULKING/DISGUST/DUMBFOUNDED) · 두근(SHY/JOY/FLIRTATIOUS/PLEADING/SURPRISE) · 쿵쾅(HEATED/PANIC/ANGRY/FRIGHTENED).
  - 주의: 상태창 쪽의 delta는 패널이 추적한 직전 스냅샷 차이, 대사창은 `latestStatChanges`(3.5초 후 null) — 3.5초 지나면 deltaSum이 0이 되어 **같은 화면 두 곳의 심박이 시간차로 어긋날 수 있다**(pulse prop은 ChatPage가 넘기지 않음 — ChatPage.jsx:2764-2810에 `pulse=` 없음) [코드 확인].

### MobileInfoBar (mobile=true, 375px)
`aurora-chat-hud--mobile`, 전체 행이 상태창 토글 ref(바깥클릭 판정 제외). 우측 정렬, gap 1.5. 순서:
1. 프로필 버튼(원형 40×40, User 아이콘, aria-label "캐릭터 프로필") — onOpenProfile 있을 때만
2. 부스트 배지(`Boost`) — boostMode
3. 심박 pill(h-40, 점 + `{label}`만, "심박 · " 접두어 없음), aria-label `심박 · {label} — 상태창 열기`
4. 에너지 pill(번개 + 숫자 `+{paid}`), aria-label `에너지 {n} · 충전하기`, **클릭=스토어 에너지 탭**(데스크톱은 툴팁뿐, 클릭 동작 없음)
5. 상태창 원형 버튼(Activity, aria-label "상태창")
- 스탯 변화 토스트도 이 행 위에 표시. 모바일에는 "관계" 텍스트 라벨 버튼이 없고 심박 pill과 Activity 아이콘이 둘 다 상태창을 연다(중복).

### 스탯 변화 토스트(StatChangeToasts, :36-95) — 7장과 연결
행 위(`absolute bottom-full left-1/2 mb-2 z-50`)에 세로 스택.

### 관찰된 문제
1. 심박 pill과 관계 버튼이 **같은 곳을 연다**(중복 진입).
2. 심박 라벨이 어떤 의미("잔잔=무관심?")인지 설명이 hover 툴팁에도 없다(title은 상태창 쪽만 `심박 · {label}`).
3. 에너지 pill: 모바일은 탭하면 충전, 데스크톱은 클릭 불가(호버 툴팁만) — 비대칭.
4. 프로필 버튼은 V2 스토리에서 사라진다(진입 불일치).
5. 부스트 배지의 `x5`는 비구독자 소모량 배수 안내, 라벨 "Pro Model"은 영문.
6. 대사창 `statChanges`가 3.5초 후 null이라 심박 보정 델타가 바로 사라짐(위).

---------------------------------------------------------------------------------------------------

## 7. 스탯·관계 변화 피드백

### 7-1. 스탯 변화 토스트 (StatChangeToasts, DialogueBox.jsx:24-95)
- 트리거: 서버 `final_result`의 `stats` 객체를 이전 `characterStats`와 키별 비교해 달라진 키만 `{key, value: new-old}` 배열 → `setLatestStatChanges(changes)` 후 **3500ms 뒤 null**(ChatPage.jsx:1679-1680, 2247-2248 / V2:2661-2662, 3209-3210). 리셋(방 초기화) 시 null.
- 표시: 값이 0인 항목 제외, **600ms 간격으로 순차** 띄움(i*600), 항목당 **2200ms** 노출 후 제거. 대사창 HUD "관계" 버튼 바로 위 pill:
  `{아이콘} {라벨} {+n|-n}` — 라벨/아이콘 STAT_META: 친밀도 💬 / 호감도 💕 / 의존도 🫂 / 장난기 😜 / **신뢰도** 🤝 / 음란도 🔥 / 타락도 🌑 / 집착도 ⛓️ (색은 축 색 `${color}18` 배경, `${color}30` 테두리). 양수 emerald-400, 음수 rose-400, text-sm black.
- 애니메이션: `layout`, `initial {opacity:0,y:12,scale:.7}` → `{1,0,1}`, exit `{0,y:-10,scale:.8}`, `spring stiffness 350 damping 22`, AnimatePresence popLayout.
- 이유 문구 없음("왜 올랐는지" 없음), 시크릿 축 변화도 시크릿 모드 여부와 무관하게 키가 오면 표시되는지는 [서버가 stats에 3축을 항상 보내는지 미확인].

### 7-2. 호감 증가 알림 (affection 변화)
- DialogueBox.jsx:468-479: `affection` prop(숫자)이 이전보다 커지면 `sfx.affection()`(L4 라이브러리 SFX "chime" 계열), 작아지면 `sfx.thud()`. **시각 효과 없음** — 소리만. 호감 수치 자체는 토스트의 "호감도 +n"으로 보임.
- 기타 호감 문구 `호감도가 더 쉽게 오릅니다.`는 설정/상점 안내 문구(ChatPage.jsx:3291) — 피드백 아님.

### 7-3. 관계 단계 승급 오버레이 "Relationship Up" (ChatPage.jsx:2911-3035 / ChatPageV2.jsx:3842~)
- 트리거: SSE 최종 결과 `promotionEvent`가 있고 `status === 'SUCCESS'`일 때만(`handlePromotionEvent`, 승급 시험 폐지 후 SUCCESS만 옴). → `promotionOverlay='SUCCESS_PENDING'` → **씬 큐 소진 && currentScene 있음 && !isTyping** 이 되면 **800ms 뒤** `'SUCCESS'`로 전환(대사를 다 읽은 뒤에 뜸).
- 화면: `fixed inset-0 z-[200] bg-black/85 backdrop-blur-lg`, 전체 클릭으로 닫힘(`dismissPromotionOverlay`). **자동으로 닫히지 않음.**
  - 컨페티 40개(색 5종, 3-6초 무한 반복 낙하·회전, delay 0-2s)
  - 왕관 원(Crown 44px, 96px 원, 관계 색 그라데이션+링): spring stiffness 200, delay .3, scale 0→1 + rotate -180→0
  - 소제목 **"Relationship Up"** (노랑, uppercase tracking .3em) delay .6
  - `{promotionResult.targetDisplayName}` (3xl bold) delay .8
  - `{캐릭터이름}와의 관계가 깊어졌습니다` delay 1.0 (이름 없으면 "캐릭터")
  - (unlocks 있을 때) 소제목 "New Unlocks" delay 1.2, 카드마다 아이콘(장소 MapPin/복장 Shirt) + 라벨 `장소 해금`/`복장 해금` + `{unlock.displayName}` + 열린 자물쇠, 등장 `x -30→0`, spring 200, delay `1.4 + idx*0.25`
  - 하단 "화면을 터치하여 계속"(opacity .4) delay `2.0 + unlocks수*0.25`
- 관계 색(getRelationColor): ACQUAINTANCE emerald→teal / FRIEND blue→indigo / LOVER rose→pink / 그 외(ENEMY 등) 회색.
- 오버레이 전환 opacity 0→1 기본 전환.
- V2(ChatPageV2.jsx:3842) 같은 구현, 대상 히로인 이름은 `roomInfo.characterName`(현재 화자/선택 히로인 파생) [멀티 히로인에서 승급한 히로인과 일치하는지 미확인].

### 7-4. 일반 토스트(showToast, ChatPage.jsx:381 / 렌더 :3040-3058)
`fixed top-10 left-1/2 z-[100]`, pill, min-w 300px, 타입별 색(error 빨강/success 초록/기타 indigo) + 아이콘, 3000ms 후 제거, 타입별 sfx(success chime/error thud/warning thud/info 작은 chime). 승급과 별개. 예: "💭 속마음이 해금되었습니다!", "에너지가 부족합니다!", "이전 응답을 받는 중입니다. 잠시만요.".

### 7-5. StoryV2NotificationToast (components/story-v2/StoryV2NotificationToast.jsx 1-51)
- 용도: **스탯 변화가 아니라** 현재 장소에 없는 다른 히로인이 보낸 메시지(오프스크린 알림) 표시. V2에서만 `isV2 && v2Room`일 때 StoryV2TopIndicator 아래 마운트(ChatPageV2.jsx:4069).
- 데이터: `fetchUnreadNotifications(roomId)` — 방 초기화(:1503)와 턴 응답 후(:2070, :2201)에 가져옴. 항목 `{notificationId, fromCharacterName, content}`.
- 위치: `absolute top-20 left-1/2 -translate-x-1/2 z-40`, max-w-xs, **최신 3개만**(`slice(0,3)`), pointer-events는 카드만.
- 표시: 카드(`aurora-story-toast`: 그라데이션 `rgb(46 45 67/97%)`→`rgb(30 46 59/97%)`, 보라 테두리) — 상단 `✉ {fromCharacterName}`(12px amber uppercase) + 본문 `{content}`(12px, line-clamp-2).
- 지속: **자동 소멸 없음.** 클릭 = `markNotificationRead` 성공 시 목록에서 제거(sfx.click). 실패하면 남음. 4개 이상이면 오래된 것은 "알림 패널"에서 확인(StoryV2NotificationPanel — 내용 [미확인]).
- 애니메이션: `initial {opacity:0,y:-10,scale:.95}` → `{1,0,1}`, exit 반대, `duration .25`.

### 7-6. 기타 변화 피드백
- 장소 해금/전환: LocationTransition [내용 미확인, 이번 범위 밖].
- 업적 해금: AchievementUnlockModal [미확인].
- 박동 점 속도/색 변화: 변화 직후 pulse가 바뀌면 점 색·속도가 즉시 바뀜(전환 애니메이션 없음).
- 상태창의 "직전 턴 ↑/↓" 배지(1장)는 패널을 열었을 때 보이는 정적 피드백.

### 관찰된 문제
1. 호감/관계 상승 시 **시각 피드백은 작은 토스트(+n)뿐**이고 호감은 소리만 별도. 단계 승급만 풀스크린 세리머니 — 중간 사이(구간명이 "거리"→"보통"으로 바뀌는 순간 등)의 구간 전환 피드백은 없다.
2. 토스트가 600ms 간격 큐라 변화 축이 5개 이상이면 마지막 항목은 3초 후에 뜨고 3.5초에 `statChanges`가 null이 되며 effect cleanup으로 **대기 중이던 타이머가 취소**된다(cleanup이 `showTimersRef`를 clearTimeout) — 즉 축이 6개 이상이면 뒤쪽 항목(i*600 >= 3500ms, i>=6)은 표시되지 않을 수 있다 [코드 기반 추정; 실제로는 일반 턴에서 변화 축이 5개 내외라 영향이 작을 것 — 실관측 아님].
3. 승급 오버레이는 자동으로 안 닫히고 항상 화면 터치가 필요(컨페티 무한 반복).
4. 변화 이유·원인(어떤 발언이 호감을 올렸는지)은 어디에도 없음.
5. V2 승급 이름 표기 불확실(위).

---------------------------------------------------------------------------------------------------

## 부록: 확인하지 못한 것 / 후속 확인 후보
- `api/ProfileApi.js` 응답 필드 전체(`profile.*` 중 panel이 안 쓰는 필드), `buildSceneHistoryIndex` 구현, `StoryV2NotificationPanel`, `StoryV2MobileMenuSheet` 항목, `LocationTransition`, `AchievementUnlockModal`: [미확인].
- V1에서 상태창(좌 370px)과 프로필(우 330px) 동시 오픈 여부, 터치 기기에서의 실제 노출(호버 전용 요소들), 해금 실패 시 버블 거동: [실기기·실행 관측 필요].
