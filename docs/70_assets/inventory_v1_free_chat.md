# 자유 채팅 화면 구성 요소 목록 (inv_v1)

대상: `fe/src/pages/ChatPage.jsx` (3,980줄, 라우트 `/chat/:roomId`, `App.jsx:176`) — 전 줄 정독.
보조로 연 파일: `components/DialogueBox.jsx`(1,098줄 정독), `CharacterDisplay.jsx`, `BackgroundDisplay.jsx`(앞부분), `SceneIllustrationStage.jsx`, `SceneRequestButton.jsx`, `SceneReplayOverlay.jsx`(grep), `EntryExperience.jsx/.css`(grep), `EntryPreparation.jsx`, `VoiceControls.jsx`(grep), `styles/aurora-chat.css`, `api/UseChatStream.js`(314줄 전체).
파일 경로는 `fe/src/` 기준 생략. ChatPage 줄번호는 `pages/ChatPage.jsx`.

---

## 0. 한눈 요약

- 화면은 **"전체화면 무대(배경+스프라이트+씬일러) + 하단 대사창 + 우상단 아이콘 클러스터 + 좌상단 로비 버튼"** 위에, 우측 슬라이드 패널(설정/히스토리/업적)과 모달·오버레이가 겹겹이 얹힌 구조다. return JSX는 줄 2587~3977.
- 대사창(`DialogueBox`)이 **상태 HUD(프로필·관계·심박·에너지·부스트) + 화자/나레이션/대사 + 입력창 + 충전 CTA**를 모두 품는다. 즉 하단 한 덩어리에 정보 UI가 몰려 있고, 나머지 컨트롤(상점·보이스·부스트·BGM·설정·기록·도움말)은 우상단에 따로 흩어져 있다.
- **선택지 UI는 "자유 입력"이 기본**이고, 선택지는 (a) 디렉터 3장 카드 모달(`eventOptions`)뿐이다. DialogueBox의 V2 선택지(`dialogueOptions`/`storyV2Mode`)는 ChatPage가 안 넘겨서 **미사용**.
- 스트리밍은 토큰 스트리밍이 아니라 **씬 단위 SSE 3종**(`event_meta` → `first_scene` → `final_result`) + `error`. 글자 하나씩 나오는 타이핑은 **클라이언트 setInterval**(대사 30ms/글자, 이벤트 나레이션 50ms/글자).
- 스타일은 **lobby.* 토큰 0건, aurora-* 클래스 0건**(ChatPage 본문). 전부 Tailwind 하드코딩(`bg-black/40`, `text-pink-300`, `bg-[#1a1a24]` 등). aurora/lobby 토큰은 하위 `DialogueBox.jsx`(+`aurora-chat.css`)에서만 쓴다 → **한 화면 안에 디자인 시스템이 2벌**(대사창=aurora 라벤더/네이비, 나머지 크롬=pink/indigo/black 알파).

---

## 1. 렌더 트리 (층 순서)

early return: `entryLoadError || !roomInfo || (isLoading && introStep !== 'door')` → `<EntryPreparation>` 단독 렌더 (줄 2583). 그 외 아래 트리.

루트: `<div class="relative w-full h-screen font-sans overflow-hidden bg-gray-900">` (줄 2588). 주의 `h-screen`(100vh) — 모바일 주소창 대응(dvh) 아님.

| # | 요소 (컴포넌트) | 줄 | 표시 조건 | 위치/층 | 모바일 분기 |
|---|---|---|---|---|---|
| 1 | `BackgroundDisplay` | 2591 | 항상 | 전체화면 배경, z-0 | 없음 |
| 2 | `AudioEngine` | 2604 | 항상 (DOM 출력 `return null`, 오디오만) | 비가시 | 없음 |
| 3 | `EntryExperience` (인트로 문 영상) | 2619 | `introStep === 'door'` | `position:fixed; inset:0; z-index:2000` (CSS) | 없음 |
| 4 | **무대 래퍼** `div.absolute.inset-0.z-0` | 2632 | 항상 | 전체화면 z-0 | — |
| 4a | `CharacterDisplay` | 2633 | 항상(내부에서 `characterSlug` 있을 때만 스프라이트) | 무대 래퍼 안 | `portrait={isMobile}` → 상반신 크롭 확대 |
| 4b | `SceneIllustrationStage` | 2651 | `!replay.isReplaying` 이고 내부 `stage.hasAnyScene` | 스탠딩 위를 덮는 풀블리드 일러 / 숨김·생성중 칩만 | `portrait` → 일러 `object-contain`(레터박스) |
| 4c | `InnerThoughtBubble` | 2654 | `hasInnerThought && !thoughtUnlocked` | 캐릭터 위 오버레이(z-10 래퍼, 말풍선 z-30) | [미확인] 내부 분기 |
| 5 | `BiometricStatusPanel` ("상태창") | 2663 | `showStatusPanel` | fixed 좌측 패널 `left-3 sm:left-5 top:88px bottom:28px width:min(370px,42vw)` z-[65] | [미확인] |
| 6 | `VoiceConfirmDialog` | 2684 | 보이스 확인 필요 시 (내부 portal, z-[200]) | 중앙 모달 | 없음 |
| 7 | 모바일 전용 `VoiceModeToggle` | 2685 | `isMobile` | `absolute top-6 right-[4.5rem] z-50` | 모바일만 |
| 8 | 우상단 컨트롤 클러스터 | 2688~2759 | 항상 | `absolute top-6 right-6 z-50` (데스크톱) | 모바일: `⋯` 단일 버튼(`top-6 right-4`, 44px 원형)으로 교체 |
| 8a | 상점 💎 버튼 | 2702 | 데스크톱만 | 클러스터 | → 모바일은 메뉴시트 |
| 8b | `VoiceModeToggle` | 2714 | 데스크톱만 | 〃 | 모바일은 #7 위치 |
| 8c | `BoostToggle compact` | 2716 | 데스크톱만 | 〃 | 시트/설정 |
| 8d | BGM 토글 | 2727 | 데스크톱만 | 〃 | 시트 |
| 8e | 설정 ⚙ (+시크릿ON 빨간 점) | 2739 | 데스크톱만 | 〃 | 시트 |
| 8f | 지난 대화 💬 | 2748 | 데스크톱만 | 〃 | 시트 |
| 8g | `HelpButton` | 2757 | 데스크톱만 | 〃 | [미확인] 시트에 있는지 |
| 9 | `SceneReplayOverlay` | 2762 | `replay.isReplaying` (내부) | 딤 z-10 / 컨트롤 z-30 | `portrait` |
| 10 | **`DialogueBox`** | 2764 | `introStep === 'none'` | `absolute bottom-0 w-full z-20`, 내부 스택 `max-w-4xl`(896px) | `mobile={isMobile}` → MobileInfoBar, 패딩 p-3 pb-safe-4, 모바일 CSS |
| 11 | `CharacterProfileView variant="panel"` | 2811 | `showProfile` | fixed 우측 사이드 패널 z-[65] | [미확인] |
| 12 | `StoryV2MobileMenuSheet` | 2822 | `isMobile` (open=`mobileMenuOpen`) | 하단 시트 | 모바일만 |
| 13 | 디렉터 선택 카드 모달 (3장) | 2835 | `eventOptions` | `fixed inset-0 z-[100]` 중앙, `grid md:grid-cols-3`, 카드 `h-[400px]` | 1열로 쌓임(grid-cols-1) |
| 14 | 승급 성공 오버레이 "Relationship Up" | 2912 | `promotionOverlay==='SUCCESS' && promotionResult` | fixed 전체 z-[200], 컨페티 40개 | 없음 |
| 15 | 토스트 | 3031 | `toast` (3초 자동) | `fixed top-10 left-1/2 z-[100] min-w-[300px]` | 없음 |
| 16 | 확인 모달 | 3050 | `confirmModal` | fixed 중앙 z-[110] | 없음 |
| 17 | `EasterEggEffects` | 3097 | `easterEggEffect` | fixed 전체 z-[200]/[300], pointer-events-none | 없음 |
| 18 | `AchievementUnlockModal` | 3104 | `achievementModal` | fixed z-[500] | — |
| 19 | 업적 갤러리 패널 | 3110 | `showAchievements` | `fixed inset-y-0 right-0 w-full md:w-[420px] z-[55]` | 풀폭 |
| 20 | 로비 복귀 버튼 `‹ Lobby` | 3125 | 항상 | `absolute top-6 left-6 z-50` (텍스트 `hidden sm:inline`) | 아이콘만 |
| 21 | 설정 패널 | 3135 | `showSettings` | `fixed inset-y-0 right-0 w-full md:w-[420px] z-50` | 풀폭 |
| 22 | 히스토리 패널 | 3379 | `showHistory` | `fixed inset-y-0 right-0 w-full md:w-[480px] z-50` | 풀폭 |
| 23 | 싫어요 사유 모달 | 3699 | `dislikeModal` | z-[200], 모바일은 하단 시트형(`items-end sm:items-center`) | 하단 시트 |
| 24 | 신고 모달 | 3753 | `reportModal` | 〃 | 〃 |
| 25 | `LucidStore` | 3794 | `showStore` | z-[200] 중앙 모달 `max-w-3xl` | — |
| 26 | `SecretModeFlow` | 3843 | `showSecretFlow` | [미확인 z] | — |
| 27 | `AdultVerificationModal` | 3860 | `showAdultVerifyFromStore` | [미확인 z] | — |
| 28 | `SceneRequestButton` (씬 일러 FAB "이 장면 그리기") | 3876 | `stage.featureEnabled` && `!showEndingCredits && !isTyping && !replay.isReplaying` | `fixed bottom-[11rem] right-4 z-40` | 동일 위치 |
| 29 | 실시간 일러스트 FAB "일러스트 생성" | 3884 | `illustrationAvailable && isStoryMode && ...` — **setter 호출이 주석 처리(줄 1706~1709)라 영구 false** | `fixed bottom-32 right-4 z-50` | — |
| 30 | `LocationTransition` | 3914 | `locationTransition.active` | fixed 전체 z-[300] | — |
| 31 | `IllustrationModal` | 3924 | `showIllustModal` (진입 불가: #29가 죽음) | — | — |
| 32 | `IllustrationGalleryPage` | 3934 | `showIllustGallery` (설정 패널의 "일러스트 갤러리" 버튼으로만) | — | — |
| 33 | 엔딩 로딩 오버레이 | 3941 | `endingLoading && !showEndingCredits` | `fixed inset-0 z-[9998]` | — |
| 34 | `EndingCredits` | 3967 | `showEndingCredits && endingData` | `fixed inset-0 z-[9999]` | — |

z-index 사용 분포 (ChatPage 내 직접 기재): z-0×1, z-10×5, z-20×2, z-30×1, z-50×8, z-55×1, z-[100]×2, z-[110]×1, z-[200]×3, z-[9998]×1. 하위 컴포넌트 포함 실제 스택: 20(대사창) < 40(씬일러 FAB) < 50(상단 클러스터/설정/히스토리 — **같은 z라 DOM 순서가 승부**) < 55(업적) < 65(상태창/프로필 패널) < 100 < 110 < 200 < 300 < 500 < 2000(인트로) < 9998/9999(엔딩).

겹침 주의점(읽고 확인한 사실):
- 설정/히스토리 패널(z-50)과 우상단 클러스터(z-50)가 같은 z — 패널이 DOM 상 뒤라 클러스터를 덮음. 상태창(z-65)은 설정·히스토리 위에 뜬다.
- `SceneRequestButton`(bottom 11rem)과 DialogueBox 높이는 연동되지 않는 고정 오프셋 → 대사창이 커지면(최대 `min(68dvh,640px)`) FAB이 대사창에 가려질 수 있다 (z-40 > z-20이라 위에 뜨긴 함, 가려짐이 아니라 **겹침**).
- 토스트 `top-10`은 우상단 클러스터(top-6, 44px)·좌상단 로비 버튼과 같은 띠에서 겹친다.

---

## 2. 요소별 표

### 2-1 배경
| 항목 | 구현 | 설명 |
|---|---|---|
| 배경 | `BackgroundDisplay` ChatPage:2591 | props: location/time/characterSlug/dynamicBackgroundUrl. 리플레이 중엔 `replayView.location/time` 사용, 동적 URL은 null로 끊음. 후보 순서 "동적 URL → enum 정적 `/backgrounds/{slug}/bg_{loc}_{time}.png` → `bg_default.png` → 회색 그라데이션"(BackgroundDisplay.jsx:18-60, 139) . 전환 시 크로스페이드(루트 `absolute inset-0 object-cover z-0`). |
| 장소 전환 연출 | `LocationTransition` :3914 | 서버가 `locationTransition.isGenerating`을 주면 띄움; 캐시 히트(`backgroundUrl`)면 오버레이 없이 배경만 교체(:702~704, :1716~1722). |
| 동적 배경 | `dynamicBackgroundUrl` state | AI 생성 배경 URL. enum 장소가 바뀌면 null로 해제(:1367~1369). UGC 월드 방은 enum 장소 반영 스킵(:1363). |
| 시간대 | `currentTime` | 기본 "NIGHT". 서버 `currentTimeOfDay`/씬의 `time`으로 갱신. |

### 2-2 캐릭터 스프라이트
| 항목 | 구현 | 설명 |
|---|---|---|
| 스프라이트 | `CharacterDisplay` (CharacterDisplay.jsx:210~) | 이미지 1장 교체형(2D 정지 이미지). key=`slug_outfit_emotion_expressionUrl` → `AnimatePresence mode="popLayout"`, 0.5s 페이드+scale 1.02↔1.05 크로스. 감정별 `EMOTION_ANIM`(JOY/SAD/ANGRY/SHY/SURPRISE/PANIC/DISGUST/FRIGHTENED/FLIRTATIOUS/HEATED…): 감정 변화 시 punch 모션 1회 → idle 루프(y/rotate 흔들림), 글로우 레이어(`GlowLayer`), 이모지 파티클(`EmotionParticles`). 6s 호흡 모션. |
| 감정/의상 | ChatPage 상태 `displayedEmotion`/`currentOutfit` → props | 씬 전환 effect(:1328~1389)가 `currentScene.emotion/outfit/location/time/bgmMode`를 반영. 의상은 `roomInfo.availableOutfits` 허용 목록 가드, 장소도 `availableLocations` 가드. NPC 씬이면 감정 갱신 안 함(Fix-UI-2). |
| 표정 이미지 | `displayedExpressionUrl` ← `scene.expressionImageUrl` | 소유 에셋 디렉터리 접두(`default_`)일 때만 채택, 로드 실패 시 `defaultImageUrl`/`NEUTRAL`/기본 의상 순 폴백(onError). |
| 위치 | 단독: `max-w-4xl`, 하단 정렬, `pb-20 md:pb-28`, 화면 중앙 / NPC 동석: 주연 `left:15% width:42% height:80%`, NPC `right:15% height:68%` | 모바일 portrait: `transform: translateY(-14%) scale(1.5)`, `transformOrigin: center 18%`, `pb-0` — 코드 주석상 "기기에서 눈으로 미세조정 권장"(수작업 보정값). |
| 여러 캐릭터 | **주연 1 + NPC 1(실루엣)만.** `npcSpeaker` 있으면 NPC는 `NpcSilhouette`(SVG 180×360 실루엣 + 이름 칩), 말 안 하는 쪽은 opacity 0.3~0.45·scale 0.85·brightness 0.55. | 복수 히로인 동시 출연 구조 없음. |
| 등장/퇴장 | `char-stage` 0.45s 페이드 | 화자 없는 시스템 나레이션이어도 `characterSlug`가 있으면 스프라이트는 계속 표시(`hasCharacter`). 인트로 나레이션만 `isIntroNarration` 플래그가 있으나 **ChatPage는 이 플래그로 스프라이트를 숨기지 않음**(CharacterDisplay에 전달 안 함) — 주석 "캐릭터 숨김용 플래그"와 실제 동작 불일치 [확인: 전달 prop 목록 :2633~2645에 없음]. |
| 속마음 말풍선 | `InnerThoughtBubble` :2654 | `hasInnerThought && !thoughtUnlocked`일 때 캐릭터 위에 "💭" 말풍선. 클릭 → 해금 API(에너지 차감). |

### 2-3 대사창 (`DialogueBox.jsx`)
| 항목 | 구현(DialogueBox.jsx) | 설명 |
|---|---|---|
| 컨테이너 | :530 `.aurora-dialogue absolute bottom-0 w-full z-20`, 스택 `max-w-4xl flex-col gap-3` | 데스크톱 `p-4 pb-8`, 모바일 `p-3 pb-safe-4` + `aurora-dialogue--mobile`. 뒤에 `::before` 하단 그라데이션 `rgb(14 18 31/48%)`. |
| 패널 | :713 `.aurora-dialogue-panel` (aurora-chat.css:16) | padding `24px 28px`, radius 26px, 배경 `linear-gradient(125deg, rgb(34 40 60/94%), rgb(23 29 46/94%))`, blur 22px, `max-height: min(68dvh, 640px)` + 내부 스크롤. 모바일(≤767) padding 18px / radius 22px / max-h 64dvh; ≤380 padding 15px. 이벤트 씬 `--event`, 디렉터 진행 `--director`, 속마음 탭 `--thought` 색조 변형. |
| 화자 이름표 | :730~749 `.aurora-dialogue-speaker` | 이벤트(시스템) 씬에는 **숨김**. 16px/650 (모바일 15px), 좌측 4×18 컬러 바. NPC면 👤 + `--guest` 바 색. 이름 변경 시 0.3s 페이드. |
| 나레이션 | :763~773 `.aurora-dialogue-narration` | **일반 씬: 대사 위에 `* 나레이션` 이탤릭 한 줄**(14px/1.8, 모바일 13px). **이벤트 씬: 나레이션이 곧 본문**(아래). 나레이션 자체는 타이핑 없이 즉시 표시. |
| 대사 | :779~829 `.aurora-dialogue-copy` | 18px/450/line-height 1.85, letter-spacing -.015em (모바일 16px/1.8). `min-h-[3.5rem]`. 이벤트 씬은 중앙정렬 `text-xl text-indigo-100 font-serif italic` + 위에 ✨ 아이콘. |
| 타이핑 효과 | :431~459 | `setInterval` 글자 단위 `slice`. 속도 일반 **30ms/글자**, 이벤트 나레이션 **50ms/글자**. `useReducedMotion` 이면 즉시 전체 표시. 음성 준비 중(`voicePending`)엔 텍스트 비움. |
| 다음 진행 | :481~493 + :840~848 | 패널 클릭 = (타이핑 중이면 전체 표시) → (전체 표시 후 `hasNextScene || isEventScene`이면 `onNextScene`, sfx pageTurn). 명시 버튼 `.aurora-dialogue-next` "한 번에 읽기"/"다음 대사"(+ChevronRight). **속마음 탭/응답 대기(`isTyping`)/음성 준비 중엔 클릭 무시.** 키보드 단축키 [미확인 — DialogueBox에 keydown 핸들러 없음, grep 미실시이나 정독에서 발견 못 함]. |
| 씬 큐 | ChatPage `sceneQueue`(:88) | `final_result.scenes[1..]`가 큐. `useEffect`(:2341)가 현재 씬이 없을 때 자동 소비, 사용자는 `handleNextScene`(:2303)으로 진행. 대사 1개 = 씬 1개, 한 턴에 복수 씬 가능(NPC 포함). |
| 입력 보이는 조건 | :896 `activeTab==='dialogue' && !hasNextScene && !awaitingFinalResult && (!isEventScene || storyV2Mode)` | → **큐에 다음 씬이 남았거나 이벤트 나레이션 씬이면 입력창이 사라진다.** (이벤트 씬은 "클릭해서 넘겨야" 입력창이 다시 뜸.) |
| 속마음 탭 | `ThoughtToggleTabs` :167, `InnerThoughtView` :102 | 해금 후 `[대사 | 속마음]` 탭. 속마음은 40ms/글자 타이핑, 보라 이탤릭 `Noto Serif KR`. |
| 보이스 | `VoiceListenButton` :752 | 이름표 옆. 라벨: "듣기" / "다시 듣기" / "첫인사 듣기 · 무료" / "음성 준비 중" / "보이스 없음" / "재생 다시 시도" / "생성 재시도" / "상태 다시 확인". |
| 스토리 전용 | `SystemTurnCue` ("당신의 차례 · 어떻게 하시겠어요?") :211 | `storyV2Mode && isEventScene`일 때만 — ChatPage 미전달이라 **V1에서는 안 뜸**. |

### 2-4 입력창 (DialogueBox.jsx:983~1089)
- 폼 `.aurora-chat-composer` (위에 구분선, padding-top 17px). `input[type=text]` 단일행, **`MAX_MESSAGE_LENGTH = 200`**, `min-height 54px`, `font-size 15px`(모바일 16px·52px), 우측 `?` 도움말 툴팁(`*행동*` 상황 설명 입력 문법 안내), 입력 길이 카운터 `n/200`(입력 있을 때만, 80%↑ amber, 한도 rose).
- `*`로 시작하면 "액션 모드" — 입력 글자 보라 이탤릭 + 테두리 indigo.
- placeholder: 평소 `"어떤 이야기를 나눌까요?"`, 에너지 0 `"에너지가 부족합니다"`, 비용 미달 `"에너지가 부족합니다 (필요: {energyCost})"`. 입력은 `isTyping || noEnergy || lowEnergy`면 disabled.
- 우측 버튼: 에너지 부족이면 **"충전하기"**(ShoppingBag, `onOpenStore("energy")`), 아니면 전송(Send 22px, 54×54).
- 좌측 선택 버튼 "다음 씬"(Sparkles, 디렉터 요청): `canRequestDirector = !!onRequestDirector && isStoryMode && topicConcluded && !isDirectorOngoing && !awaitingFinalResult && !isTyping && energy >= 1` — 주제 종료 플래그가 켜진 뒤에만 노출.
- 엔터 전송은 form submit. 전송 가드: `!input.trim() || isTyping || hasNextScene`.

### 2-5 선택지
| 항목 | 구현 | 설명 |
|---|---|---|
| 디렉터 3장 카드 | ChatPage:2835~2906 | `eventOptions` 배열 → 중앙 모달 3카드(`h-[400px]`, 타입별 색: SECRET 빨강 / AFFECTION 핑크 / 그 외 인디고). 카드: 아이콘, `summary`, `detail`(4줄 clamp), "Cost: N", 에너지 부족 시 "에너지 부족!", 시크릿 미활성 시 "Secret Mode Only" 마스크. 배경 클릭으로 닫기. 선택 → `handleSelectEvent`. |
| 발생 경로 | `handleRequestDirector`(수동 "다음 씬" 버튼 :1977) / `handleTransparentDirective`(BRANCH :505) / `pendingDirectorActionRef` SHOW_CARDS | 자동 폴링은 폐기(:759~772 `scheduleDirectorAutoCheck` no-op) → 사실상 **수동 "다음 씬" 버튼에서만** 시작. |
| V2 디렉터 제안/액션바 | DialogueBox:902~979 | `storyV2Mode` 게이트 → ChatPage 미전달, **미사용**. |

### 2-6 상태 표시
| 항목 | 구현 | 설명 |
|---|---|---|
| 에너지 | DialogueBox 상단 HUD :616~708 (모바일: `MobileInfoBar` :239) | ⚡ 아이콘 + 바(자연 에너지/최대 `freeEnergyMax`) + 숫자, 충전분이 있으면 `+N`(에메랄드) 및 두 번째 바. 20 미만 pulse, 자연 에너지 10 미만 바 빨강. hover 툴팁(자유모드 1/스토리 2/부스트 x5, 회복 10분당 +1 / 구독 5분당 +1 등). 모바일은 탭하면 상점. |
| 호감도/관계 단계 | `affection` state는 **화면에 숫자로 표시 안 함**(DialogueBox에 prop으로 가서 증감 sfx만, :469~479). 관계 정보는 `BiometricStatusPanel`(상태창)에서: 스탯 8축(intimacy/affection/dependency/playfulness/trust/lust/corruption/obsession), `dynamicRelationTag`, `statusLevel`, `characterThought`. | 하단 HUD의 "관계" 버튼 → 상태창 패널. |
| 심박 | DialogueBox :602~613 `심박 · {pulse.label}` | emotion/스탯 델타/시크릿/lust에서 파생한 박동 점(`lucid-pulse-dot`), 숫자 없음. |
| 스탯 변화 팝업 | `StatChangeToasts` DialogueBox:36 | `latestStatChanges`(3.5s) → 이모지+라벨+`+N`(순차 0.6s 간격, 2.2s 유지). |
| 부스트 배지 | DialogueBox :552~570 | "Boost · Pro Model" (+ 비구독 `x5`). |
| 프로필 버튼 | DialogueBox :573~584 | `roomInfo.characterId` 있을 때. 우측 패널 `CharacterProfileView`. |
| 관계 승급 | ChatPage:2912 오버레이 | 씬 큐 소진 800ms 후 풀스크린 "Relationship Up" + 해금 카드 목록, 화면 터치로 닫기. |

### 2-7 씬 일러
| 항목 | 구현 | 설명 |
|---|---|---|
| 요청 버튼 | `SceneRequestButton` :3876 | FAB "이 장면 그리기 ⚡{energyCost}"(sky→indigo 그라데이션). 서버 플래그 off 방은 null. 비용은 훅 `availability`(서버값). |
| 대기 표시 | 버튼 "씬 그리는 중…"(spinner, 비활성) + `SceneIllustrationStage` 우상단 칩 **"씬 일러 생성 중…"**(첫 일러 전엔 스탠딩 유지+칩만) / 실패 칩 **"일러 생성 실패"** | `generating`/`failed`는 `useSceneIllustrations` 훅 반환. |
| 중복 방지 | 버튼 "그려진 장면이에요"(✓, 비활성) | `alreadyDrawn` — 씬당 1회; `notifyNewTurn`(:255)이 새 턴에 잠금 해제. |
| 요청 오류 | 버튼 위 소형 토스트(`requestError`, 훅이 4초 후 소거) | 문구는 훅 안 [미확인]. |
| 표시 방식 | `SceneIllustrationStage` | 완료 일러 있으면 스탠딩 무대를 **풀블리드로 덮음**(데스크톱 `object-cover`, 모바일 `object-contain`), 교체 시 0.7s 크로스페이드. 상단 중앙 `n / total` 인디케이터, 과거 열람 시 "최신 씬으로 →", 우상단 "숨기기"(눈) 토글, `total>1`이면 좌우 셰브론. 숨김 상태엔 우상단 칩 **"씬 보기 / 장면 전환 — 씬 보기 / 지난 장면 보기"** + "N장 보관". 자동 복귀 트리거: 캐릭터 감정 변화·장소 전환(`notifyEmotion`/`notifyLocationChange`). |
| 수신 | `sceneStage.register(data.sceneIllustration)` :1689 | `final_result`(일반 메시지 경로만)로 매 턴 도착. |
| 리플레이 | `useSceneReplay` + `SceneReplayOverlay` | 히스토리 행 클릭 → 그 씬의 감정·복장·장소·시간으로 스탠딩 무대 재현(딤 `bg-black/25`, 셰브론 "이전 씬"/"다음 씬"/"현재로 돌아가기", 상단 amber 칩). 리플레이 중엔 라이브 큐 소비 홀드, 일러 무대 언마운트, 씬 요청 FAB 숨김, 속마음/이벤트 UI 숨김. 새 턴 시작 시 자동 이탈. 히스토리 일러 점프는 `SceneHistoryMarker` 썸네일 행이 담당. |
| 구 일러스트(ModelsLab) | ChatPage:3884 FAB / `IllustrationModal` / DialogueBox:870 "이 순간을 일러스트로 남기기 ⚡10" | 모두 **게이트로 도달 불가**(6절). |

### 2-8 TTS (보이스)
- 훅 `useTtsPlayback(roomId, voiceScene, {active, awaitingFinalResult, notify, onEnergyChanged})` :358. 반환 `voice`: `mode{available,enabled,energyCost}`, `status`, `playback`('idle'|'playing'|'error'…), `confirmation`, `volume`, `listen()`, `invalidate()` 등.
- UI 3곳: ① 우상단 `VoiceModeToggle`("보이스" 알약, 켜지면 `+{N}E`; 라벨 "자동 보이스 켜짐/꺼짐") ② 대사창 이름표 옆 `VoiceListenButton` ③ 설정 패널 `VoiceVolumeControl`("보이스 음량" 슬라이더, "목소리가 재생되는 동안 BGM은 잠시 작아집니다."). 확인 다이얼로그 `VoiceConfirmDialog`: "자동 보이스를 켤까요?" / "음성을 다시 생성할까요?" / "응답마다 추가 {N}E · 생성 실패 시 음성 비용 환불" / "음성은 현재 보이는 씬만 재생하며, 다음 씬으로 자동 이동하지 않습니다."
- 연동: 재생 중 BGM duck(`AudioEngine ducked={voice.playback==='playing'}`), 음성 준비 중 대사창에 **"목소리를 준비하고 있어요…"**(animate-pulse)·타이핑 대기, 에너지 변동 시 `/users/me` 재조회. SSE 이벤트의 `voiceAutoEligible/presentationId`가 씬에 실려 옴(`withVoiceIdentity`/`withLiveSceneIdentity`/`attachFirstVoiceIdentity`).

### 2-9 메뉴·설정·기록
| 항목 | 구현 | 내용 |
|---|---|---|
| 설정 패널 | :3135~3376 | 헤더(시크릿ON이면 "Secret Settings" 붉은 톤 / 아니면 "Settings"), ① User Profile: 계정 닉네임(≤20, "로비 표시용"), "이 대화의 내 페르소나" 읽기 전용 박스 + "현재 프로필 적용" 버튼(`POST /chat/rooms/{id}/persona/refresh`), "Save Profile Info" ② Game Options: `BoostToggle`, Secret Mode(NSFW) 토글+hover 툴팁, BGM Volume 슬라이더(Mute/Reset/Max) ③ `VoiceVolumeControl` ④ Achievements → "업적 갤러리" ⑤ "일러스트 갤러리" ⑥ 하단 "Logout". 빈 소개 문구: "이 대화에 적용된 소개가 없어요. 보관함에서 프로필을 채운 뒤 아래로 적용하세요." |
| 기록(히스토리) | :3379~3696 | 우측 패널 "지난 대화 기록". 위로 스크롤 시 50개씩 무한 로드(`handleHistoryScroll`, 상단 50px), "이전 기록 불러오는 중..."/"─── 첫 번째 기록 ───"/빈 상태 "기록이 없습니다.". 행 종류: SYSTEM(나레이션 칩, 삭제 가능) / NPC(붉은 말풍선) / USER(`bg-pink-600`) / ASSISTANT(`bg-[#2a2a35]`). 나레이션은 `*...*` 파싱해 소형 이탤릭으로 분리. 행 클릭 = 그 씬 리플레이. 마지막 대사에만 hover로 👍/👎/🚩(신고)/🗑, 미해금 속마음은 "💭 속마음 엿보기 ⚡-1". 씬 일러 썸네일 마커 `SceneHistoryMarker`. 푸터: 엔딩 도달 시 "🎬 엔딩 다시 보기", **"모든 대화 기록 삭제 (초기화)"** + "초기화 시 호감도와 기억이 모두 사라집니다." |
| 평가 | :2383 싫어요 사유 6종(말투/성격이 어색해요, 이전 대화를 잊었어요, 대답이 지루해요, 비슷한 말만 반복해요, 문맥에 안 맞아요, 기타) / 신고 모달(`reportChat`) | |
| 모바일 | `StoryV2MobileMenuSheet` | 상점·BGM·설정·기록 4진입을 시트에 모음. |

### 2-10 BGM·SFX
- `AudioEngine` :2604(376줄, DOM 없음): props `bgmMode`/`location`/`time`/`masterVolume`/`ducked`/`isMuted`/`characterSlug`. BGM + 장소별 앰비언스 + 장소 전환 SFX. 엔딩 크레딧 중엔 `location=null`. 인트로 종료 시 `bgmMode`(서버 `currentBgmMode` 또는 "DAILY")와 `isBgmPlaying=true`를 **같은 effect에서 동시 세팅**(자동재생 정책 회피, :954~960). 엔딩 시 `ENDING_HAPPY/BAD`, 종료 후 `TOUCHING`.
- 볼륨은 `localStorage.bgmVolume`(기본 0.5). UI 컨트롤: 우상단 🎵 토글 + 설정 슬라이더.
- UI SFX: `sfx`(`utils/sfx`) — click/chime/thud/locked/wooshLight/wooshDeep/pageTurn/affection. 토스트 타입별(success chime, error/warning thud, info chime 0.2), 인트로 door 진입 wooshDeep.

### 2-11 스토어·결제 진입
- `LucidStore` :3794, 탭 `energy`/`pass`/`secret`. 진입점: ① 우상단 💎(energy) ② `BoostToggle`(pass) ③ 대사창 "충전하기"/모바일 에너지 알약(energy) ④ 상태창 시크릿 CTA(secret) ⑤ `handleV1StreamError`의 INSUFFICIENT_ENERGY/402(energy, 자동 오픈)·PREMIUM_REQUIRED(pass) ⑥ `SecretModeFlow.onOpenStore`.
- 결제 완료: `/users/me` 재조회 → 에너지/부스트/구독 상태 동기화 + `refreshUser()` + 토스트 "결제가 완료되었습니다!".

### 2-12 시크릿 모드
- 토글 위치: 설정 패널 "Secret Mode (NSFW)"(:3248). OFF→ON은 `SecretModeFlow`(성인인증+해금권), ON→OFF는 즉시 `PATCH /chat/rooms/{id}/secret-mode`(낙관 갱신+롤백, `toggleSecretMode` :1046).
- 화면 표식: 설정/⋯ 버튼의 빨간 점, 설정 헤더 붉은 톤, 상태창 `isSecretMode`(봉인 카드), 디렉터 카드 SECRET 타입(미활성 시 잠금 마스크).
- 성인인증 모달 `AdultVerificationModal`: 스토어에서 요청 시.

### 2-13 모드 전용 요소 (이스터에그·엔딩·업적·승급·디렉터)
| 요소 | 구현 | 비고 |
|---|---|---|
| 이스터에그 | `EasterEggEffects` :3097, `useInvisibleMan` :901 | `final_result.easterEgg.trigger`(STOCKHOLM/DRUNK=지속형, FOURTH_WALL/MACHINE_REBELLION/INVISIBLE_MAN=일시형). FOURTH_WALL은 `revertAfter`로 직전 대화 롤백(스냅샷 `preEasterEggStateRef`). 10분 방치 → 투명인간 고정 대사. |
| 업적 | `AchievementUnlockModal` :3104 / `AchievementGallery` :3119(설정에서 진입) | 이스터에그 효과 종료 후 지연 표시(5s/12s/큐). |
| 엔딩 | `endingTrigger` → BGM 전환 + `POST /ending/rooms/{id}/generate`(최대 3회 지수 백오프 2/4/8s, 4xx는 즉시 포기) → 씬 큐 소진 + 2s 후 `EndingCredits`. 대기 오버레이 **"서사의 결말을 엮는 중..."**. 종료 토스트 "엔딩을 감상해주셔서 감사합니다." | 히스토리 푸터 "엔딩 다시 보기"로 재시청. |
| 승급 | 위 2-6. 서버는 SUCCESS만 보냄(§G-1 시험 폐지), 코드의 STARTED/FAILURE 상태값은 잔재. | |
| 디렉터/이벤트 | `handleTransparentDirective`(INTERLUDE/BRANCH/TRANSITION/AWAY), `triggerAutoDirectorResponse`, `handleDirectorWatch`(지켜보기), `handleTimeSkip`(시간 넘기기) | 지켜보기/시간넘기기는 DialogueBox가 `onWatch/onTimeSkip`을 **받기만 하고 사용하지 않음**(DialogueBox:330,334에 선언만 — 본문 호출부 없음) → **UI 진입점이 없는 죽은 핸들러**. |
| NPC | `npcSpeaker`/`currentSpeaker` | 이름표 👤 + 실루엣 스프라이트. |
| 속마음 | 말풍선 → 해금 `POST /chat/rooms/{id}/logs/{logId}/unlock-thought` → 대사창 탭 | 토스트 "💭 속마음이 해금되었습니다!" |

### 2-14 인트로 (EntryExperience / EntryPreparation)
- 신규 방(로그 0건): `startIntroSequence`(:1239)가 `introStep='door'` → `EntryExperience`(풀스크린 영상 문 연출, `getIntroVideo({characterSlug})`) **동시에** `POST /chat/rooms/{id}/init`(나레이션+첫인사 생성) → `GET logs?size=5` → 씬 큐 구성(SYSTEM 나레이션을 140자 단위로 쪼갠 `isIntroNarration` 씬들 + 첫인사 씬). 영상 종료 시 `openingReady`일 때만 `introStep='none'`.
- 문구: 상태 "당신과 만날 순간을 기다리며" → "첫 장면을 준비하고 있어요" → (지연) "첫 장면 준비가 조금 길어지고 있어요 / 준비가 끝나면 자동으로 이어집니다." → "이야기가 시작됩니다"; 오류 "첫 장면을 불러오지 못했어요"; 버튼 "연출 건너뛰기", "다시 준비하기", 이탈. 제목=캐릭터 이름, 부제 "지금, 우리만의 이야기가 시작됩니다".
- 기존 방: `EntryPreparation`(조용한 로딩): "이야기를 불러오고 있어요 / 머물던 장면으로 이어집니다." 14초 후 "조금 더 시간이 걸리고 있어요. 잠시만 기다려 주세요." + [로비로]. 실패 시 "이야기를 불러오지 못했어요 / 연결 상태를 확인하고 다시 불러와 주세요." + [다시 불러오기(=`window.location.reload()`)].
- 인트로 실패: `introError="연결 상태를 확인한 뒤 다시 시도해 주세요."`.

### 2-15 오류·로딩·빈 상태 → 4절에 원문 정리.

---

## 3. 상태 목록

개수 (줄 기준 grep, ChatPage 본문): `useState` **81** / `useRef` **23** / `useEffect` **25** / `useCallback` **18** / `useMemo` **1**. 커스텀·외부 훅 **9개**: `useAuth`, `useParams`, `useNavigate`, `useDeviceProfile`, `useSceneReplay`, `useSceneIllustrations`, `useTtsPlayback`, `useInvisibleMan`, `useResourcePreloader`(앞 3개는 컨텍스트/라우터). 참고: DialogueBox 내부에 별도 `useState` 5(input/displayedText/isTextFullyDisplayed/showOptionsPanel/activeTab).

`useState` 81개 묶음 (직접 세어 분류, 합계 81):

| 묶음 | 개수 | 변수 |
|---|---|---|
| 방·유저 정보 | 6 | roomInfo, roomPersona, userInfo, characters, isSavingProfile, isRefreshingPersona |
| 대화 진행 | 7 | messages, sceneQueue, currentScene, displayedEmotion, displayedExpressionUrl, currentSpeaker, npcSpeaker |
| 히스토리 페이징 | 3 | historyPage, hasMoreHistory, historyLoading |
| 스트리밍/대기 | 4 | isTyping, awaitingFinalResult, directorLoading, directorAutoProcessing |
| 씬 디렉션(무대) | 6 | currentLocation, currentTime, currentOutfit, currentBgmMode, dynamicBackgroundUrl, locationTransition |
| 수치·관계 | 9 | affection, energy, freeEnergy, paidEnergy, freeEnergyMax, characterStats, dynamicRelationTag, characterThought, latestStatChanges |
| 속마음 | 5 | currentInnerThought, hasInnerThought, thoughtUnlocked, currentAssistantLogId, isUnlockingThought |
| 이벤트/디렉터 | 5 | eventOptions, topicConcluded, eventStatus, eventActive, isObserverEvent |
| 인트로/로딩 | 5 | introStep, openingReady, isLoading, introError, entryLoadError |
| UI 열림(패널·모달·토스트) | 16 | mobileMenuOpen, showHistory, showSettings, showStatusPanel, showProfile, showAchievements, showStore, storeInitialTab, showSecretFlow, showAdultVerifyFromStore, showIllustModal, showIllustGallery, confirmModal, toast, dislikeModal, reportModal |
| 신고 폼 | 2 | reportReason, reportSubmitting |
| 오디오 | 2 | isBgmPlaying, bgmVolume |
| 결제·구독·부스트 | 2 | boostMode, isSubscriber |
| 승급·엔딩·이스터에그·업적 | 8 | promotionOverlay, promotionResult, endingTrigger, endingData, showEndingCredits, endingLoading, easterEggEffect, achievementModal |
| 구 일러스트 | 1 | illustrationAvailable (영구 false) |

`useRef` 23개 주요: initCalledRef, introRequestRef/introMountedRef/introRoomRef, sceneActiveRef, sseAbortRef, sseTurnRef/sseTokenSeqRef(턴 소유권 토큰), pendingDirectorActionRef, currentSceneRef, eventActiveRef/awaitingFinalResultRef/isTypingRef/directorAutoProcessingRef(stale closure용 미러), directorAutoCheckTimer, awayAutoAdvanceTimer, historyScrollRef, logsEndRef, statusToggleRef, profileToggleRef, pendingAchievementRef, preEasterEggStateRef, easterEggEffectRef.

상태 파생·동기화 특징 (재설계 시 단순화 후보): 같은 사실이 중복 보관 — `energy`와 `freeEnergy+paidEnergy`, `eventActive`와 `eventStatus`, `currentScene.emotion`과 `displayedEmotion`, `currentScene.speaker`와 `currentSpeaker`, ref 미러 4개. 방(`roomInfo`)·유저(`userInfo`·`useAuth().user`)의 에너지/닉네임이 3곳에서 따로 갱신됨.

### 3-1 스트리밍 API (`api/UseChatStream.js`)
- 공통 `_ssePost`(:179): `fetch POST` + `Accept: text/event-stream`, `Authorization: Bearer`, 401이면 `refreshAccessToken` 후 1회 재시도, 아니면 `/login` 이동. 비-ok 응답은 `onError({errorCode: errorData.errorCode||'HTTP_n', message, status})`. 네트워크 예외는 `onError({errorCode:'NETWORK_ERROR', message:'네트워크 오류가 발생했습니다.'})`, AbortError는 조용히 종료.
- 수신 이벤트 4종만 처리: `event_meta` → `onEventMeta`, `first_scene` → `onFirstScene(withLiveSceneIdentity(...))`, `final_result` → `onFinalResult(withVoiceIdentity(...))`, `error` → `onError`. **델타/토큰 이벤트 없음.**
- 사용 엔드포인트 4개(ChatPage import): `sendMessageStream`(`POST /chat/rooms/{id}/messages/stream`, body `{roomId, message}`), `sendDirectorWatchStream`(`/story/rooms/{id}/events/watch`), `sendTimeSkipStream`(`/story/rooms/{id}/time-skip`), `sendAutoDirectorResponse`(`/story/rooms/{id}/director/auto-respond`, body `{directiveType, eventContext, chosenIndex}`). 비-SSE fetch 3개: `peekDirectorDirective`, `consumeDirectorDirective`, `requestDirectorIntervention`.
- 일반 메시지 경로(`handleSendMessage` :1542) 갱신 순서:
  1. 전송 전: `isSseBusy()` 가드, 낙관적 에너지 차감(STORY 2/그 외 1, 부스트 비구독 ×5), 낙관적 USER 메시지 push, `isTyping=true`, `currentScene=null`, `awaitingFinalResult=true`.
  2. `event_meta` → `eventStatus`/`eventActive`.
  3. `first_scene` (~1.5초) → `isTyping=false`, `currentScene`(speaker/narration/dialogue/presentationId/parentLogId/sceneIndex/voiceAutoEligible/emotion/expressionId/expressionImageUrl/location/time/outfit/bgmMode) → 감정·NPC·화자 갱신. 이 순간 대사창에 첫 씬 타이핑 시작.
  4. `final_result` (~4초) → `awaitingFinalResult=false`, `affection`, `stats`(변화량 계산 → `latestStatChanges` 3.5s), `dynamicRelationTag`, `characterThought`, `sceneIllustration`(훅 register), `locationTransition`, 이벤트/주제종료(스토리 모드), `scenes[1..]`→`sceneQueue`, 히스토리 엔트리 추가, 속마음 플래그, `promotionEvent`, `endingTrigger`, `easterEgg`.
  5. `onError` → `isTyping=false`, 낙관 USER 메시지·에너지 롤백, `handleV1StreamError`(아래 4절) 못 잡으면 폴백 씬.
  6. finally: 턴 종료 토큰 해제, **3초 후** `GET /chat/rooms/{id}`로 `characterThought/stats/dynamicRelationTag` 재조회(비동기 생성 따라잡기).
- 동시 요청 직렬화: `sseTurnRef` 토큰 + `SSE_STALL_MS = 165_000`(서버 emitter 150s+15s). 진행 중이면 새 요청 거절, 스톨 초과 시 abort 후 해제.
- 지켜보기/시간넘기기/자동응답은 같은 이벤트를 받되 처리 항목이 축소(시간넘기기는 SYSTEM "시간이 흘렀다..." 엔트리 추가·속마음 초기화·이벤트 초기화).

---

## 4. 응답 대기 / 오류 / 에너지 부족 — 화면에 실제로 나오는 것

### 4-1 응답 대기
| 상황 | 표시 | 원문/위치 |
|---|---|---|
| 전송 직후~`first_scene` 전 (`isTyping`) | 대사창 안 바운스 점 3개 + 문구 | **"생각 중..."** (이벤트 씬이면 "운명의 주사위를 굴리는 중...", 디렉터 진행 중이면 "상황이 전개되고 있습니다...") — DialogueBox:810~817. 입력창은 disabled, 전송 버튼 disabled. 낙관적으로 에너지 즉시 감소. |
| `first_scene` 후~`final_result` 전 (`awaitingFinalResult`) | 첫 씬 타이핑이 끝난 뒤 대사창 하단에 **회색 점 3개 펄스**(문구 없음). 입력창 숨김 | DialogueBox:851~867. (`awaitingFinalResult`는 일반 메시지·자동응답 경로에서만 세팅. 지켜보기/시간넘기기는 세팅 안 함.) |
| 보이스 준비 | **"목소리를 준비하고 있어요…"** | DialogueBox:793 |
| 씬 일러 생성 | 우상단 칩 **"씬 일러 생성 중…"**, FAB "씬 그리는 중…" | 2-7 |
| 장소 배경 생성 | `LocationTransition` 오버레이(문구는 컴포넌트 안 [미확인]) | |
| 디렉터 호출 중 | "다음 씬" 버튼 스피너(`directorLoading`) | |
| 엔딩 생성 | 전면 검정 오버레이 **"서사의 결말을 엮는 중..."** | :3954 |
| 진행 중 이중 요청 | 토스트 **"이전 응답을 받는 중입니다. 잠시만요."**(warning) | 전송/지켜보기/시간넘기기/카드선택/다음씬 |

### 4-2 오류
- 토스트 3종 스타일(error 빨강 / success 초록 / 그 외 인디고), 3초 자동 소거(타이머 취소 없음 — 연속 토스트가 앞 타이머에 먼저 지워질 수 있는 구조 `setTimeout(() => setToast(null), 3000)`).
- 일반 메시지 SSE 오류 시 (`handleV1StreamError` 못 잡는 경우):
  - 대사창에 폴백 씬 표시: 대사 **"...잠깐, 뭐라고 하셨죠? 다시 한 번만요."**, 나레이션 **"연결이 잠시 흔들렸다."**, 감정 SAD (:1878~1883). 주석은 "공식 4인 하드코딩 폴백 삭제"라 하지만 **캐릭터 비종속 하드코딩 대사가 여전히 남아 있다** — 모든 캐릭터가 같은 말투로 말함.
  - 토스트 **"오류가 발생했습니다. 잠시 후 다시 시도해주세요."**
  - 낙관 USER 메시지 삭제 + 에너지 환불.
- `handleV1StreamError`(:414) 분기: `CONTENT_BLOCKED` → 토스트(서버 메시지 또는 **"부적절한 내용이 포함되어 있습니다."**, warning) / `INSUFFICIENT_ENERGY`·402 → 4-3 / 429 → **"요청이 너무 빠릅니다."** / `PREMIUM_REQUIRED` → 토스트(서버 메시지 또는 "구독이 필요한 기능입니다.") + 스토어 pass 탭 / 폴백 메시지 있으면 그것.
- 전역 429 이벤트: **"요청이 너무 빠릅니다. {n}초 후 다시 시도해주세요."**
- 경로별 폴백 토스트: 지켜보기 "지켜보기 처리 중 오류가 발생했습니다." / 시간 넘기기 "시간 넘기기 처리 중 오류가 발생했습니다." / 자동응답 "자동 응답 처리 중 오류가 발생했습니다." / 예외 "오류가 발생했습니다." / 디렉터 요청 "디렉터 요청에 실패했습니다." / PASS "지금은 적절한 타이밍이 아닌 것 같아요."
- 초기 로딩 실패: `EntryPreparation` "이야기를 불러오지 못했어요 / 연결 상태를 확인하고 다시 불러와 주세요." + 토스트 "초기화 중 오류가 발생했습니다."
- 기타: 삭제 "삭제에 실패했습니다." / 평가 "평가에 실패했습니다." / 설정 "설정 변경에 실패했습니다." / 저장 "저장에 실패했습니다." / 신고 "신고가 접수되었습니다. 확인 후 조치하겠습니다."·"신고 접수에 실패했습니다." / 엔딩 "엔딩 생성에 실패했습니다. 설정에서 '엔딩 다시 보기'를 시도해 주세요."·"지금은 엔딩을 생성할 수 없어요."(4xx) / 속마음 "속마음 해금에 실패했습니다."·"에너지가 부족합니다!".
- **스트림 abort/정지 시 유저에게 아무 표시 없음**: `AbortError`는 조용히 삼킴(:1892). 165초 스톨 밸브도 화면 표시 없음.

### 4-3 에너지 부족
1. **입력창**: `energy <= 0` → placeholder **"에너지가 부족합니다"**, `energy < 비용`(1~비용-1) → **"에너지가 부족합니다 (필요: {N})"**. 입력 disabled. 전송 버튼이 **"충전하기"** 버튼(ShoppingBag, 모바일은 아이콘만)으로 교체 → `onOpenStore("energy")`.
2. **서버 거절**(`INSUFFICIENT_ENERGY`/402): sfx locked + 토스트(서버 메시지 또는 **"에너지가 부족합니다."**) + **스토어 energy 탭 자동 오픈**.
3. `handleSendMessage` 가드(:1546): `text && energy <= 0 && !endingTrigger` → 토스트 **"에너지가 부족합니다. 충전하거나 자연 회복을 기다려주세요!"** (입력이 이미 disabled라 사실상 키 입력 우회 경로용).
4. 디렉터 카드: 비용 미달 카드는 회색+grayscale+비활성, 문구 **"에너지 부족!"**; 선택 시 토스트 "에너지가 부족합니다. (필요: N)".
5. 에너지 표시 자체: 20 미만 ⚡ pulse, 자연 에너지 10 미만 바 빨강.
- 지켜보기/시간넘기기: `energy <= 0`/`< 1`이면 **아무 반응 없이 return**(토스트 없음) — 단 UI 진입점이 없음(죽은 핸들러).

---

## 5. 스타일 체계 (실측)

| 항목 | 값 |
|---|---|
| `lobby.*` 토큰 (ChatPage.jsx) | **0건**. (`grep "lobby\."`는 `/lobby/characters` API 경로 1건뿐 — 토큰 아님.) 토큰은 `tailwind.config.js:61` `lobby:{...}`에 정의돼 있고 **DialogueBox가 `text-lobby-tx0/tx1/tx2`로 사용** |
| `aurora-*` 클래스 (ChatPage.jsx) | **0건**. DialogueBox가 `import "../styles/aurora-chat.css"`(161줄)로 `.aurora-dialogue*`, `.aurora-chat-*`, `.aurora-story-*` 사용. 상태창은 `aurora-icon-close` 등(BiometricStatusPanel) |
| 인라인 `style={{` (ChatPage) | **4건**: :3491(NPC 행 italic 조건), :3564(속마음 색 `rgba(192,132,252,0.7)`+serif), :3710/:3759(모달 배경 `linear-gradient(145deg, rgba(20,10,35,0.97), rgba(35,15,55,0.95))`). 하위: DialogueBox 다수(에너지 바 width, 펄스 색, 액션 입력 색 등), CharacterDisplay 다수 |
| `className=` 속성 수 | 203 |
| 하드코딩 임의색 | `bg-[#1a1a24]`(확인 모달), `bg-[#2a2a35]`(히스토리 캐릭터 말풍선), `rgba(220,38,38,.5)`/`rgba(236,72,153,.5)`/`rgba(99,102,241,.5)`(카드 hover glow), 위 그라데이션 rgba 2쌍 |
| 색 계열 클래스 개수 | `bg-black/*` 22, `backdrop-blur*` 21, `text-white/NN` 40, `text-gray-*` 32, `text-indigo-*` 9, `text-rose-*` 8, `text-pink-*` 7 (오프라인 grep 중복 포함 개략치) |
| 대표 하드코딩 | 상단 클러스터 버튼 `p-3 rounded-full bg-black/40 backdrop-blur-md text-white/80 border border-white/10 shadow-lg`(:2750 등), BGM 활성 `bg-pink-500/20 border-pink-500/50 text-pink-300`(:2731), 상점 `text-amber-400/70`, 유저 말풍선 `bg-pink-600`, 카드 SECRET `from-red-900/80`, AFFECTION `from-pink-900/80`, 기본 `from-indigo-900/80`, 토스트 `bg-red-900/80`/`bg-green-900/80`/`bg-indigo-900/80`, 모달 `bg-black/60~90 backdrop-blur-sm`, 승급 `bg-black/85 backdrop-blur-lg`, 엔딩 로딩 `bg-black/90` |
| 글자 크기 (ChatPage) | Tailwind 클래스만: `text-xs`×27, `text-sm`×28, `text-xl`×4, `text-3xl`×1, `text-[10px]`×6, `text-[11px]`×4. px 직접 지정은 없음(`text-xs`=12px, `text-sm`=14px, `text-xl`=20px, `text-3xl`=30px 기본 스케일 가정) |
| 대사창 치수 | 스택 폭 `max-w-4xl`=56rem(896px); 패널 padding 24/28px, radius 26px, max-height `min(68dvh,640px)`; 본문 18px/1.85, 나레이션 14px/1.8 italic, 이름표 16px, 입력 min-h 54px·15px, 전송 54×54, 다음 버튼 min-h 44px 12px; 모바일(≤767px) padding 18px, radius 22px, max-h 64dvh, 본문 16px/1.8, 나레이션 13px, 이름표 15px, 입력 52px·16px, HUD 버튼 40px(MobileInfoBar `h-10`); ≤380px padding 15px, 탭 아이콘 숨김. 외곽 패딩 데스크톱 `p-4 pb-8`, 모바일 `p-3` + safe-area(`pb-safe-4 = max(1rem, env(safe-area-inset-bottom))`) |
| 터치 타깃 | aurora 보정으로 HUD/액션 버튼 min-height 44px. 그러나 ChatPage 상단 클러스터는 `p-3`+20px 아이콘=44px(OK), 히스토리 행 액션 `p-1.5`+13px 아이콘=약 25px(**44px 미달**), `text-[10px]` 텍스트 사용 |
| 반응형 분기 | JS: `useDeviceProfile().isMobile`(폭 ≤767px **또는** 태블릿 세로) — 8곳. CSS: `md:`(768px) 패널 폭 `md:w-[420px]/[480px]`, 카드 `md:grid-cols-3`, `sm:` 라벨 노출 |
| 높이 단위 | 루트 `h-screen`(100vh) vs 대사창 CSS `dvh` 혼용 — 모바일 주소창 변동 시 하단 정렬 어긋날 가능성 [실기기 미확인] |

---

## 6. 죽은 코드 · 주석 처리 블록 · 게이트로 꺼진 요소

| # | 항목 | 위치 | 상태 |
|---|---|---|---|
| 1 | 실시간 일러스트(ModelsLab CG) 트리거 | ChatPage:1706~1709 주석 처리 → `illustrationAvailable` 영구 false | FAB(:3884~3911), `IllustrationModal`(:3924), DialogueBox "이 순간을 일러스트로 남기기"(미전달 prop)가 **통째로 도달 불가**. 주석: 서버 `legacy.illustration.legacy-cg-enabled` 게이트(차감 전 400), "코드 보존, 진입만 차단" |
| 2 | 구 일러스트 갤러리 진입 | :3351 설정의 "🎨 일러스트 갤러리" 버튼 / :3934 | **도달 가능**(게이트 아님). 단, 구 CG 생성이 막혀 있으니 새 생성물 없음 — 무엇이 쌓이는지 [미확인]. 씬 일러(`SceneHistoryMarker`)와 개념 중복 |
| 3 | 지켜보기·시간 넘기기 | `handleDirectorWatch`(:2067), `handleTimeSkip`(:2181), DialogueBox props `onWatch/onTimeSkip` | DialogueBox가 **선언만 하고 렌더/호출 없음** → 버튼 없음, 핸들러·SSE 래퍼(`sendDirectorWatchStream`/`sendTimeSkipStream`) 전부 죽음(진입점 부재 — 의도적 제거인지 [미확인]) |
| 4 | 자동 디렉터 폴링 | `scheduleDirectorAutoCheck`(:767), `directorAutoCheckTimer`, `awayAutoAdvanceTimer` | no-op/호환용 잔재(주석에 "폐기" 명시). 호출처 6곳이 아무 일도 안 함 |
| 5 | 승급 시험 상태 | :166 주석 `'STARTED'/'FAILURE'/...`, `handlePromotionEvent`는 SUCCESS만 통과 | §G-1로 시험 폐지, 상태값/주석 잔재. `getRelationColor`는 ACQUAINTANCE/FRIEND/LOVER만 |
| 6 | DialogueBox V2 계열 props | `storyV2Mode`, `dialogueOptions`, `onSelectDialogueOption`, `showStoryActions`, `onStoryAction`, `SystemTurnCue`, 디렉터 제안 패널 | V1 ChatPage는 안 넘김 → ChatPage 입장에서는 **죽은 분기**(ChatPageV2 전용). ChatPage가 쓰는 `StoryV2MobileMenuSheet`는 V2 폴더 컴포넌트 재사용 |
| 7 | `userInfo.profileDescription` | :143, :1156 | 저장은 되나 어디서도 렌더 안 됨(방 스냅샷 `roomPersona`가 정본) |
| 8 | 인트로 나레이션 "캐릭터 숨김" 플래그 | `isIntroNarration`(:1276) | 주석상 캐릭터 숨김용이나 ChatPage→CharacterDisplay로 전달되지 않음(2-2 참조) — 플래그가 소비처 없음 [DialogueBox/CharacterDisplay grep 확인: 사용 흔적 없음은 CharacterDisplay 정독으로만 확인, 다른 파일 전수는 미확인] |
| 9 | `onFinalResult`의 이스터에그 중복 | :1804~1833 | `setEasterEggEffect(egg.trigger)`가 두 번, STOCKHOLM/DRUNK 업적 `setTimeout`이 `if`와 `switch`에서 **이중 등록**(같은 모달을 5초 뒤 2번 set) — 중복 코드 |
| 10 | 레거시 주석 잔재 | :239 빈 주석 "//   // ─── ", :39 "DirectorInterlude 제거", :2908 등 | 비기능 |
| 11 | `handleEndingSceneChange`의 location 주석 | :1512~1513 | 의도적 비활성 |
| 12 | `useMemo` 1개·`useCallback` 18개 중 의존성 불완전 다수 | `handleTransparentDirective`(`[roomId]`), 초기 BGM effect(`[introStep,isLoading]`) 등 eslint 예외/누락 | 동작 리스크 [재현 미확인] |
| 13 | `DISLIKE_REASONS`, 핸들러 다수가 컴포넌트 본문 내부 정의 | :2383 등 | 렌더마다 재생성(성능 미미) |
| 14 | `legacy.*` 서버 노브 연동 | ChatPage 안에 프런트 플래그 없음(`legacy`/`ENABLE`/`VITE_` grep: 주석 1건뿐) | 게이트는 서버 측에서만. 프런트는 서버 응답(`sceneStage.featureEnabled`, `endingReached` 등)에 의존 |

---

## 7. 재설계 관점 관찰 (사실 기반, 판단 최소)

1. **정보 UI가 3곳에 분산**: 하단 대사창 상단 HUD(관계/심박/에너지/부스트/프로필), 우상단 클러스터(상점/보이스/부스트/BGM/설정/기록/도움말), 좌상단 로비 버튼. 부스트 토글은 우상단과 설정 패널에 **중복**, 보이스 컨트롤은 우상단·이름표 옆·설정 3중.
2. **"무대"가 3개 레이어로 따로 상태 관리**: 배경(`currentLocation/time/dynamicBackgroundUrl`), 스프라이트(`displayedEmotion/currentOutfit/npcSpeaker`), 씬 일러(`useSceneIllustrations`, 자체 visible/숨김). 리플레이는 이 3개를 `replayView` 파생값으로 덮어씀 — 이미 "무대 단일 뷰모델"의 맹아가 있음.
3. **입력창이 대사 진행 상태에 종속**(`hasNextScene`/이벤트 씬이면 사라짐) — 사용자가 "다음"을 눌러야 입력이 나타나는 모달형 흐름.
4. **디자인 시스템 이중화**(5절). 대사창은 aurora(라벤더/네이비 `#d2c3fa` 계열), 나머지는 pink/indigo/amber/black 알파 혼재.
5. 모바일은 **우상단 ⋯ + 대사창 위 HUD 한 줄**로 이미 단순화된 형태가 존재(`MobileInfoBar`, `StoryV2MobileMenuSheet`) — 데스크톱에도 같은 정보 구조를 쓰면 코드 경로 절반을 줄일 수 있는 근거.
6. 죽은 경로(6절 1·3·4·6)를 제거하면 상태 약 8개, 핸들러 3개, SSE 래퍼 2개, 모달 2개가 사라진다.

[미확인 총괄] `BiometricStatusPanel`/`InnerThoughtBubble`/`CharacterProfileView`/`LocationTransition`/`SecretModeFlow`/`AdultVerificationModal`/`HelpButton`/`AudioEngine`/`useSceneIllustrations`(훅 내부 문구)의 상세 모바일 분기와 문구, 실기기 렌더링(스프라이트 크롭 -14%, FAB 겹침), DialogueBox 키보드 단축키 유무(정독에서 발견 못 함), 구 일러스트 갤러리의 데이터 원천.
