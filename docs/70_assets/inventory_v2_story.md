# 스토리 모드 채팅 화면(ChatPageV2) 화면 구성 요소 목록

- 대상 스냅샷: `C:/Users/zapza/AppData/Local/Temp/claude/s/102377016899/scratchpad/fe` (이하 `src/` 기준)
- 읽은 범위: `pages/ChatPageV2.jsx` 1~4991줄 전체. 그 외 직접 읽은 파일: `components/DialogueBox.jsx`(전체), `CharacterDisplay.jsx`(전체), `BackgroundDisplay.jsx`(전체), `story-v2/*`(TopIndicator·NotificationToast·HeroineSelector·LocationMoveModal·ResetModal·MobileMenuSheet 전체, ActionBar·BottomBar·DialogueOptions·Header·SceneCard·RoomCard·NotificationPanel·EndingCredits는 머리부), `api/UseStoryV2Stream.js`(전체), `SceneIllustrationStage`·`SceneRequestButton`(전체), `SceneReplayOverlay`·`EntryExperience`·`EntryPreparation`·`InnerThoughtBubble`·`BiometricStatusPanel`·`LocationTransition`·`AudioEngine`·`useSceneReplay`·`useInvisibleMan`·`useDeviceProfile`(부분), `styles/aurora-chat.css`(1~34줄 + grep).
- 표기: "[미확인]" = 코드로는 확정 못 한 것. "[추론]" = 코드 읽기로 도출했으나 실행해 보지 않은 것. 모든 줄 번호는 `ChatPageV2.jsx`이며 다른 파일은 파일명을 붙였다.

## 0. 먼저 알아야 할 핵심 사실 5개

1. **ChatPageV2는 "스토리 전용 화면"이 아니라 V1 ChatPage 복제본 위에 V2 분기를 얹은 파일이다.** V2 방이 아니면(`fetchStoryV2RoomDetail`이 400/404) 같은 파일 안의 V1 init·V1 전송 경로로 폴백한다(1516~1628줄). 그래서 4,991줄 중 상당수가 V2 방에서는 도달하지 못하는 V1 코드다(7절).
2. **대사창·입력창·선택지·액션 바는 전부 `components/DialogueBox.jsx`(V1과 공용 1,098줄) 한 컴포넌트 안에 들어 있다.** `story-v2/`의 `StoryV2ActionBar`·`StoryV2BottomBar`·`StoryV2DialogueOptions`·`StoryV2Header`·`StoryV2SceneCard`·`StoryV2RoomCard`는 **어디서도 import되지 않는다**(grep 확인). `StoryV2NotificationPanel`은 `src/dev/ChatDesignPreview.jsx`에서만 import된다. 요청서에 적힌 "StoryV2ActionBar·BottomBar·DialogueOptions·Header"는 화면에 그려지지 않는다.
3. **여러 히로인을 동시에 세워 두는 구조가 없다.** `CharacterDisplay`는 `characterSlug` 하나만 받는다. 말하는 히로인이 바뀌면 같은 자리에서 교체되고, 시스템 나레이션이면 스프라이트 전체가 사라진다(2절 스프라이트 행).
4. **상태(호감도·에너지·친밀도 등)의 상시 표시는 HUD 한 줄(심박 pill + 에너지 pill)뿐이다.** 날짜·시간대·장소는 화면 상단 중앙 `StoryV2TopIndicator`에 있고, 8축 상태는 "관계" 버튼 → 히로인 선택 패널 → 상태창 2단계를 거쳐야 보인다.
5. **ChatPageV2.jsx 자체에는 `lobby-` 토큰이 0건, `aurora-` 클래스가 0건**이다(순수 Tailwind 팔레트 색 + 일부 하드코딩 색). aurora/lobby 스타일은 공용·하위 컴포넌트(DialogueBox, story-v2/*, BiometricStatusPanel)에만 있어, 한 화면 안에서 두 스타일 체계가 섞여 있다(5절).

---

## 1. 렌더 트리 (return JSX, 위→아래 DOM 순서 = 같은 z면 뒤가 위)

진입 게이트(3519~3521): `entryLoadError || !roomInfo || (isLoading && introStep !== 'door')`이면 **화면 전체를 `EntryPreparation`으로 대체**하고 아래 트리를 렌더하지 않는다.
루트(3524): `<div className="relative w-full h-screen font-sans overflow-hidden bg-gray-900">` — 뷰포트 100vh 고정, 스크롤 없음.

| # | 요소 | 컴포넌트·파일 | 줄 | 표시 조건 | 위치 / z | 모바일 분기 |
|---|---|---|---|---|---|---|
| 1 | 배경 | `BackgroundDisplay` (components/BackgroundDisplay.jsx) | 3527 | 항상 | 전체화면 absolute inset-0, z-0 (그라데이션 안전망 div + 이미지) | 없음 |
| 2 | 오디오 엔진 | `AudioEngine` | 3540 | 항상 | DOM 없음(`return null`, AudioEngine.jsx:372) | 없음 |
| 3 | 입장 연출 | `EntryExperience` (components/experience) | 3550 | `introStep === 'door'` (빈 방 첫 진입) | `document.body`에 포털, `position:fixed; z-index:2000`(EntryExperience.css:3), 다른 형제를 `inert` 처리 | 없음 |
| 4 | 캐릭터 무대 래퍼 | `div.absolute.inset-0.z-0` | 3569 | 항상 | 전체화면 z-0 | 없음 |
| 4a | 캐릭터 스프라이트 | `CharacterDisplay` | 3570 | 항상(내부에서 화자 없으면 페이드 아웃) | 전체화면, 하단 정렬, `max-w-4xl` | `portrait={isMobile}` → `translateY(-14%) scale(1.5)` bust-up 크롭(CharacterDisplay.jsx:354) |
| 4b | 씬 일러 무대 | `SceneIllustrationStage` | 3589 | `!replay.isReplaying` 이고 방에 씬 일러가 1장이라도 있을 때(`hasAnyScene`) | 완료 일러가 있으면 `absolute inset-0 bg-gray-950`로 **스프라이트를 덮음**. 일러 없으면 null | `portrait` → object-cover 대신 object-contain(레터박스) |
| 4c | 속마음 말풍선 | `InnerThoughtBubble` | 3592 | `hasInnerThought && !thoughtUnlocked` | 무대 위 `absolute z-30` 안, `top:12% right:18%` | 없음 |
| 5 | 상태창(관계 패널) | `BiometricStatusPanel` | 3601 | `showStatusPanel` | 데스크톱: 좌측 fixed `left-3/5 top:88px bottom:28px width:min(370px,42vw) z-[65]` | 모바일: `BottomSheet` z-70, 제목 "우리 사이" |
| 6 | TTS 확인 다이얼로그 | `VoiceConfirmDialog` | 3621 | 훅이 요청 시 | 포털 fixed inset-0 z-[200] | 없음 |
| 7 | (모바일 전용) 보이스 토글 | `VoiceModeToggle` | 3622 | `isMobile` | `absolute top-6 right-[4.5rem] z-50` | 모바일 전용 |
| 8 | 우상단 버튼 클러스터 | 인라인 버튼들 | 3637~3695 | `!isMobile` | `absolute top-6 right-6 z-50 flex gap-3` — 💎상점 / 보이스 토글 / `BoostToggle`(compact) / BGM / 설정 / 지난 대화 / `HelpButton` (총 7개) | **모바일은 이 클러스터 대신 "⋯" 한 개**(3626~3635, `top-6 right-4 z-50 w-11 h-11`). 시크릿 ON이면 빨간 점 |
| 9 | 리플레이 컨트롤 | `SceneReplayOverlay` | 3699 | `replay.isReplaying` | 딤 z-10 + 컨트롤 z-30(상단 `top-16`, 좌우 셰브론). | `portrait` → `top-24`, 셰브론 `bottom-[13.5rem]` |
| 10 | **대사창(메인 UI)** | `DialogueBox` (components/DialogueBox.jsx) | 3701~3761 | `introStep === 'none'` | `aurora-dialogue absolute bottom-0 w-full z-20`, 내부 스택 `max-w-4xl`, 패널 `max-height:min(68dvh,640px)` | `mobile={isMobile}` → 패딩 축소 + HUD가 `MobileInfoBar`(44px 원형 배지 4개)로 교체 |
| 11 | 이벤트 3택 모달 | 인라인 | 3766~3837 | `eventOptions` (V2 방에서는 도달 불가 — 7절) | fixed inset-0 z-[100] | 1열/md 3열 |
| 12 | 관계 승급 오버레이 | 인라인 | 3843~3958 | `promotionOverlay==='SUCCESS'` (V2 방에서는 도달 불가) | fixed z-[200] | 없음 |
| 13 | 토스트 | 인라인 | 3962~3978 | `toast` | `fixed top-10 left-1/2 z-[100] min-w-[300px]`, 3초 후 소멸 | 없음 |
| 14 | 확인 모달 | 인라인 | 3981~4025 | `confirmModal` | fixed z-[110] | 없음 |
| 15 | 이스터에그 효과 | `EasterEggEffects` | 4028 | `easterEggEffect` | z-[200]/[300] | 없음 |
| 16 | 업적 획득 모달 | `AchievementUnlockModal` | 4035 | `achievementModal` | z-[500] | 없음 |
| 17 | 업적 갤러리 | 인라인+`AchievementGallery` | 4041 | `showAchievements` | 우측 드로어 z-[55] `md:w-[420px]` | 모바일 w-full |
| 18 | 로비 복귀 버튼 | 인라인 | 4056~4063 | 항상 | `absolute top-6 left-6 z-50` ("Lobby" 텍스트는 `hidden sm:inline`) | 아이콘만 |
| 19 | 상단 중앙 지표 | `StoryV2TopIndicator` | 4068 | `isV2 && v2Room` | `absolute top-6 inset-x-0 z-40 flex justify-center`, `max-w-[80vw]` | 별도 분기 없음 [미확인: 375px에서 좌측 Lobby 버튼·우측 ⋯와 겹치는지 실측 안 함] |
| 20 | 오프스크린 알림 토스트 | `StoryV2NotificationToast` | 4069 | `isV2 && v2Room`, 알림 1건 이상 | `absolute top-20 left-1/2 z-40 max-w-xs`, 최신 3건 | 없음 |
| 21 | 모바일 메뉴 시트 | `StoryV2MobileMenuSheet` | 4078 | `isMobile` (열림은 `mobileMenuOpen`) | `BottomSheet` z-70 | 모바일 전용 |
| 22 | 설정 드로어 | 인라인 | 4091~4348 | `showSettings` | 우측 fixed `md:w-[420px] z-50` | w-full |
| 23 | 지난 대화 드로어 | 인라인 | 4351~4694 | `showHistory` | 우측 fixed `md:w-[480px] z-50` | w-full |
| 24 | 싫어요 사유 모달 | 인라인 | 4697~4748 | `dislikeModal` | fixed z-[200], 모바일은 하단 시트형(`items-end sm:items-center`) | 있음 |
| 25 | 상점 | `LucidStore` | 4751 | `showStore` | z-[200] | [미확인] |
| 26 | 시크릿 모드 플로우 | `SecretModeFlow` | 4803 | `showSecretFlow` | z-[150] | [미확인] |
| 27 | 성인 인증 | `AdultVerificationModal` | 4826 | `showAdultVerifyFromStore` | z-50 | [미확인] |
| 28 | 일러스트 생성 FAB(구) | 인라인 | 4842~4869 | `illustrationAvailable && isStoryMode ...` (V2 방에서는 도달 불가) | `fixed bottom-32 right-4 z-50` | 없음 |
| 29 | 씬 일러 요청 FAB | `SceneRequestButton` | 4872 | `featureEnabled`(서버 플래그) && `!showEndingCredits && !isTyping && introStep==='none' && !replay.isReplaying` | `fixed bottom-[11rem] right-4 z-40` | 모바일 별도 위치 없음 |
| 30 | 장소 전환 연출 | `LocationTransition` | 4880 | `locationTransition.active` | fixed inset-0 z-[300] | 없음 |
| 31 | 일러스트 생성 모달(구) | `IllustrationModal` | 4890 | `showIllustModal` (V2 방에서는 28번 FAB로만 열려 도달 불가) | z-[200] | — |
| 32 | 일러스트 갤러리 | `IllustrationGalleryPage` | 4903 | `showIllustGallery` (설정 → "일러스트 갤러리") | z-[250]/[300] | — |
| 33 | 엔딩 생성 로딩 | 인라인 | 4910~4932 | `endingLoading && !showEndingCredits` (V1 경로에서만 세팅) | fixed z-[9998] | 없음 |
| 34 | 엔딩 크레딧(V1) | `EndingCredits` | 4935 | `!isV2 && showEndingCredits && endingData` | — | — |
| 35 | 엔딩 크레딧(V2) | `StoryV2EndingCredits` | 4947 | `isV2 && showV2EndingCredits && v2Room` | fixed z-[300] | — |
| 36 | 히로인 선택 패널 | `StoryV2HeroineSelector` | 4953 | `showHeroineSelector` | 좌측 fixed z-[60] `md:w-[400px]` | w-full |
| 37 | 장소 이동 모달 | `StoryV2LocationMoveModal` | 4965 | `showV2LocationModal` | fixed inset-0 z-50 | max-h 80dvh |
| 38 | 초기화 모달 | `StoryV2ResetModal` | 4976 | `showV2ResetModal` | fixed inset-0 z-50 | max-h 85dvh |

층 요약(낮음→높음): 배경·스프라이트·일러 무대(z-0) → 속마음 말풍선(z-30, 무대 내부) → 리플레이 딤(z-10)/대사창(z-20)/리플레이 컨트롤(z-30) → 상단 지표·알림 토스트·씬 일러 FAB(z-40) → 상단 버튼·로비 버튼·설정/히스토리 드로어·장소/초기화 모달(z-50) → 업적 갤러리(55) → 히로인 선택(60) → 상태창(65)/모바일 시트(70) → 이벤트 모달·토스트(100) → 확인 모달(110) → 시크릿 플로우(150) → 상점·싫어요·승급·TTS확인(200) → 갤러리(250) → 장소 전환·엔딩 크레딧(300) → 업적 모달(500) → 엔딩 로딩(9998) → 입장 연출(2000은 포털이라 body 레벨).
z값 충돌 주의: 설정·히스토리·장소 모달·초기화 모달·상단 버튼이 모두 z-50이라 DOM 순서로만 위아래가 갈린다. 토스트(z-100)는 상단 중앙이라 `StoryV2TopIndicator`(z-40, top-6)와 같은 자리를 덮는다(토스트 top-10).

---

## 2. 요소별 표

### 2-1. 배경(장소·시간대)
- 구현: `BackgroundDisplay.jsx:70~163`, 호출 3527~3537. V2에서는 `location=null, characterSlug=null`, `worldId=v2Room.worldId`, `locationKey=v2Room.currentUserLocationKey`, `dayPart=v2Room.currentDayPart`, `preferDynamic=bgPreferDynamic`, `enableKenBurns=true`.
- 후보 우선순위(V2): 시드 장소 → `/backgrounds/locations/{world}/{loc}_{day|sunset|night}.png` → `_day.png` → 동적 생성 URL(`dynamicBackgroundUrl`). 즉석 장소(`bgPreferDynamic=true`)는 동적 우선. 모두 404면 `from-gray-800 to-gray-950` 그라데이션. 404는 `onError`로 다음 후보로 조용히 교체.
- 시간대: 5단계 DayPart(MORNING/NOON/AFTERNOON/EVENING/NIGHT) → 배경 3종으로 축약(MORNING·NOON·AFTERNOON=day, EVENING=sunset, NIGHT=night; utils/dayPart.js:32~36, 54).
- 전환: 후보 목록이 바뀌면 `key` remount로 크로스페이드 1.2초 + 60초 Ken Burns(scale 1→1.06, opacity 0.85).
- 배경 소스는 **씬(`scene.location`/`scene.time`)이 아니라 `v2Room`** 이다. `v2Room`은 턴이 끝난 뒤 `fetchStoryV2RoomDetail`로 다시 읽어 갱신(2052~2067, 2185~2200). 따라서 배경은 턴 종료 후에야 바뀐다. (`currentLocation`/`currentTime` state는 V2에서 배경에 쓰이지 않는다 — `location={isV2 ? null : ...}`.)

### 2-2. 캐릭터 스프라이트
- 구현: `CharacterDisplay.jsx:211~389`, 호출 3570~3584.
- **동시 표시: 불가.** 히로인 슬롯은 1개. `characterSlug={v2SceneSpeakerSlug}`(493~496) = 현재 *씬 화자* 이름으로 `v2Room.heroines`에서 찾은 slug. 다른 히로인이 말하면 `AnimatePresence mode="popLayout"` + `key={slug_outfit_emotion}`로 같은 자리에서 0.5초 크로스페이드 교체. 같은 장면에 있는 다른 히로인은 그려지지 않는다.
- **시스템 나레이션(화자 null)이면 `characterSlug=null` → 무대 전체가 0.45초 페이드 아웃**(스프라이트·글로우·파티클 모두 사라짐; CharacterDisplay.jsx:228, 252~260).
- NPC(히로인 명단에 없는 화자): `npcSpeaker` 세팅 → 레이아웃이 2슬롯으로 바뀜. 메인 히로인 `left:15%` 폭 42%·높이 80%, **NPC는 180×360 검은 실루엣 SVG**(`right:15%`, 이름표 "👤 이름"). 비활성 쪽은 어둡게(opacity 0.3~0.45). 이때 히로인 슬롯은 `hasCharacter`가 참일 때만 유지된다.
- 감정: 15종(`EMOTION_LIST`: NEUTRAL, JOY, SAD, ANGRY, SHY, SURPRISE, PANIC, RELAX, DISGUST, FRIGHTENED, FLIRTATIOUS, HEATED, DUMBFOUNDED, SULKING, PLEADING). 감정마다 ①전환 시 1회 "펀치" 모션 ②상시 idle 모션 ③하단 글로우 색 ④밝기 ⑤이모지 파티클(JOY/SHY/FLIRTATIOUS/HEATED/SAD/ANGRY/SURPRISE/DUMBFOUNDED/SULKING/PLEADING 10종)이 있다. 이미지 경로: `/characters/{slug}/{outfit}_{emotion}.png`(공식) 또는 UGC는 `defaultImageUrl`에서 유도한 `assetDir/{outfit}_{emotion}.png`. 로드 실패 시 같은 복장 NEUTRAL → 기본 복장 순서로 폴백. 표정 오버라이드 `expressionImageUrl`은 `assetDir/default_` 하위일 때만 채택.
- 의상: `v2SceneSpeakerOutfit`(512~520) = `currentScene.outfit` → 화자 히로인 `defaultOutfit` → null. 3573에서 `(isV2 && 의상) || currentOutfit`. V2의 first_scene 핸들러는 `outfit` 필드를 `currentScene`에 넣지 않으므로(1984~1996, 2138~2146, 2263~2274) 실제로는 **히로인 기본 복장이 사실상 고정**이다. 큐에서 꺼낸 후속 씬만 서버가 준 `outfit`을 가질 수 있다 [추론].
- 전환 애니메이션 합계: 무대 페이드 0.45s / 이미지 교체 0.5s(scale 1.02↔1.05) / 감정 펀치 0.3~0.7s / 상시 부유 6초 루프(y 0→-8) / 글로우 4초 루프. 위치 이동(걸어 들어오기 등)은 없다.
- 모바일: 상체 크롭(`translateY(-14%) scale(1.5)`, origin `center 18%`)과 `pb-0`(데스크톱 `pb-20 md:pb-28`).
- 속마음 말풍선: `InnerThoughtBubble.jsx:145~`, 위치 `top:12% right:18%`(스프라이트 머리 오른쪽 위 가정), 등장 지연 0.8초, 클릭 시 해금 API(`handleUnlockInnerThought` 2890). 모바일 별도 위치 없음.

### 2-3. 대사창 (나레이션·대사·화자·타이핑·진행)
- 구현: `DialogueBox.jsx:295~1096`. CSS `styles/aurora-chat.css:3~46`.
- 패널(`aurora-dialogue-panel`): 패딩 24×28px, radius 26px, 반투명 남색 그라데이션 + `backdrop-blur(22px)`, `max-height:min(68dvh,640px)`, 내부 스크롤. 폭은 `max-w-4xl`(896px) 중앙. 모바일은 바깥 패딩 `p-3 pb-safe-4`.
- **화자 이름표**(731~759): `aurora-dialogue-speaker` 16px/650, 왼쪽에 4×18 색 막대. 이름은 `speaker`(씬 화자) → 없으면 `characterName`(roomInfo=첫 히로인/선택된 히로인). NPC면 "👤" 접두 + `--guest` 막대색. **시스템(이벤트) 씬이면 이름표 줄 자체가 안 그려진다**(`!isEventScene`). 히로인별 색 구분 없음(히스토리 말풍선만 `getHeroinePaletteByCharacterId` 사용).
- **나레이션/대사 분리**: 일반 씬은 나레이션 줄(`aurora-dialogue-narration` 14px 이탤릭, 앞에 "* ") + 대사(`aurora-dialogue-copy` **18px**, line-height 1.85) 두 단. 시스템 씬(`isEvent`)은 나레이션만을 본문으로(`text-xl` serif italic, 가운데 정렬, ✨ 아이콘, 패널 `--event` 색) 그린다. 즉 한 씬 안에서 나레이션은 타이핑 없이 즉시 표시되고 **타이핑되는 것은 `dialogue`(또는 이벤트 씬의 narration)뿐**이다.
- **타이핑**: `setInterval` 글자 단위, 대사 **30ms/자**, 이벤트 나레이션 **50ms/자**(DialogueBox.jsx:447). `useReducedMotion`이면 즉시 전체 표시. TTS 준비 중이면 텍스트를 비우고 "목소리를 준비하고 있어요…"(793).
- **다음 진행**: ①패널 아무 곳 클릭 → 타이핑 중이면 즉시 전체 표시, 다 나온 상태면 `onNextScene`(481~493) ②우측 하단 명시 버튼 "한 번에 읽기"/"다음 대사"(840~848) ③`sceneQueue` 자동 재생은 **현재 씬이 null일 때만** 첫 씬을 꺼낸다(3303~3310). 키보드 단축키는 이 파일에서 [미확인](DialogueBox에는 keydown 핸들러 없음). 리플레이 중에는 `replay.next`로 바뀐다.
- 속마음: 해금 후 `showThoughtTabs`일 때 이름표 옆 "대사 / 속마음" 탭(167~196), 속마음 뷰는 보라 이탤릭 + 40ms 타이핑.
- 시스템 씬 직후엔 `SystemTurnCue` "당신의 차례 · 어떻게 하시겠어요?"(211~231, 899).

### 2-4. 입력창
- 구현: `DialogueBox.jsx:896~1091`. `<input type=text maxLength=200>`, `min-height 54px`, 15px. 전송은 Enter/제출 버튼(`Send 22px`). 200자 초과 불가, 80% 넘으면 카운터 색 변화.
- 노출 조건: `activeTab==="dialogue" && !hasNextScene && !awaitingFinalResult && (!isEventScene || storyV2Mode)`. 즉 **큐에 남은 씬이 있거나 final_result 대기 중이면 입력창이 통째로 사라지고**, 타이핑 중에도 입력창은 보이지만 `isTyping`이면 disabled.
- `*`로 시작하면 "상황 설명 모드"(이탤릭·보라 테두리), `?` 호버 툴팁에 사용법. placeholder: 평상시 "어떤 이야기를 나눌까요?".
- 에너지 부족 시: placeholder가 "에너지가 부족합니다" 또는 "에너지가 부족합니다 (필요: N)"로 바뀌고 입력이 disabled, 전송 버튼이 **"충전하기" 버튼**(상점 energy 탭 열기)으로 교체된다(1075~1081). 주의: DialogueBox 내부 판정은 `energy <= 0`(noEnergy)/`energy < energyCost`(lowEnergy)이며 `energyCost`는 `chatMode==="STORY"`면 2(부스트·비구독이면 ×5)로 **자체 계산**한다(423~428) — 페이지의 `v2SendCost`(246)와 별개로 같은 식이 복제돼 있다.

### 2-5. 선택지 (dialogue_options)
- **StoryV2DialogueOptions는 쓰이지 않는다.** 실제 구현은 `DialogueBox.jsx:902~979` 내부: 버튼 "디렉터의 제안 (n)" 토글(`aurora-chat-actions`) → 펼침 패널에 번호(1,2,3…)+텍스트 버튼(`aurora-story-choice`, min-height 46px, 호박색 톤). 클릭하면 입력창에 채우는 게 아니라 **즉시 전송**(`onSelectDialogueOption` → `handleSendMessageV2(opt)`, 3749~3752).
- 기본은 접힘. 입력창 위, 액션 행과 같은 줄. 복원: 마지막 ASSISTANT 로그의 `dialogueOptionsJson`(1486~1491). 새 전송·액션 시작 시 비워짐(1970, 2124, 2243).
- 리플레이 중에는 `[]`.

### 2-6. 행동 바 (장소 이동·시간 넘기기·다음 씬)
- **StoryV2ActionBar·BottomBar는 쓰이지 않는다.** 실제: `DialogueBox.jsx:960~975`에 버튼 3개 — "다음 씬"(FastForward) / "시간 진전"(Clock) / "장소 이동"(MapPin). 노출 조건 `showStoryActions = !replayView && isV2 && topicConcluded`(3753) — **서버가 `topicConcluded=true`를 내려준 뒤에만** 나타난다.
- 핸들러 3754~3760: MOVE → `StoryV2LocationMoveModal` 열기, 그 외 → `handleSendActionV2("NEXT_SCENE"|"TIME_ADVANCE")`. MOVE 확정은 `handleV2LocationMove`(2511) → `handleSendActionV2("MOVE", {toLocationKey})`.
- 비용: 액션도 메시지와 같은 `v2SendCost`(일반 2, 부스트·비구독 10)를 낙관 차감(2120). **버튼에 비용 표기는 없다.**
- 장소 목록은 `fetchCreateContext(worldId).startLocations`를 재사용(StoryV2LocationMoveModal.jsx:28~31, 코드에 TODO 주석 있음). 현재 장소는 "(현재)" 표기 + disabled.

### 2-7. 헤더·상단 지표
- 상단 중앙 `StoryV2TopIndicator`(StoryV2TopIndicator.jsx): "월드 이름 · {n}일차 · {시간대 한글} · 📍장소 표시명". 시간대 아이콘 Sun/Sunset/Moon + 시간대별 색(아침 amber, 정오 yellow, 오후 orange, 저녁 rose, 밤 indigo). 월드명 최대 200px, 장소명 최대 150px 말줄임. `pointer-events-none` 래퍼 + 내부 pill만 `pointer-events-auto`.
- `StoryV2Header`(좌측 뒤로/월드/시간/장소 + 우측 일러·시크릿·오디오·히로인·알림·초기화 6버튼)는 **미사용**. 대신 좌상단 "Lobby" 버튼(4056)과 우상단 7버튼 클러스터가 그 역할을 나눠 갖는다.

### 2-8. 상태 표시 (호감도·에너지 등)
- 상시 HUD(대사창 위 한 줄, `aurora-chat-hud`, 우측 정렬): ①부스트 배지("Boost / Pro Model", 비구독 ×5) ②"관계" 버튼(Activity 아이콘; `hidden sm:block` 텍스트) ③"심박 · {라벨}" pill(감정에서 파생한 박동 점) ④에너지 pill(번개 + 자연/충전 분리 막대 + 숫자, 호버 툴팁에 소모량·회복 주기). 모바일은 `MobileInfoBar`(부스트·심박·에너지·상태창 배지 4개, 높이 40px).
- **호감도 숫자는 상시 표시되지 않는다.** `affection` prop은 DialogueBox 안에서 증감 효과음에만 쓰인다(468~479). V2 방에서 `affection` state는 init과 히로인 선택 시에만 갱신되므로(1395, 2408) 턴마다의 호감 변화 효과음·스탯 변화 팝업(`latestStatChanges`)은 **V2 방에서 발화하지 않는다**(`setLatestStatChanges`는 V1 전송 경로에서만 호출) [추론].
- 에너지: V2 턴은 낙관 차감 후 `refreshUser()` → `useEffect([user])`(1714)가 `setEnergy(user.energy)`로 동기화. `freeEnergy`/`paidEnergy`는 init·상점 결제·TTS 에너지 변경 시에만 갱신되어 HUD의 자연/충전 분리 막대는 턴마다 갱신되지 않을 수 있다 [추론].
- 상세 상태: "관계" 버튼 → V2는 먼저 `StoryV2HeroineSelector`(히로인 카드: 초상·이름·동적 관계 태그·호감 게이지·친밀 수치) → 선택 시 `BiometricStatusPanel`(섹션: "지금 이 관계"·"마음"·"비밀"(시크릿 3축 봉인 카드·업셀)·"속마음", 8축을 서술형+구간 마커로, 수치는 접힘).

### 2-9. 알림
- `StoryV2NotificationToast`(오프스크린 히로인 메시지, 최신 3건, 클릭 시 읽음 처리 `handleNotificationClickV2` 2380). 알림 조회는 init(1502)과 턴 final_result 직후(2070, 2201)에만 — **폴링 없음**. 3건 초과분을 볼 `StoryV2NotificationPanel`은 ChatPageV2에 연결돼 있지 않고(`showNotificationPanel` state는 선언만 있고 읽는 곳이 없음) 토스트 주석("알림 패널에서 확인")과 어긋난다.
- 시스템 토스트 `showToast`(582): 상단 중앙 3초, error=빨강/success=초록/**그 외(info·warning)=인디고** 동일 스타일, 아이콘 3종, 효과음(success chime / error·warning thud / info 작은 chime). `warning`도 인디고라서 경고와 정보가 시각적으로 구분되지 않는다.

### 2-10. 씬 카드
- `StoryV2SceneCard`는 **미사용**(타이핑 35ms/자·faded 이력 카드 설계였으나 import 없음). 현재 "씬"은 `DialogueBox` 단일 패널이 `currentScene` 1개를 교체하며 보여준다. 이전 씬은 화면에 남지 않고 지난 대화 드로어(23번)에서만 본다.

### 2-11. 씬 일러 (요청·대기·표시·리플레이)
- 요청: `SceneRequestButton`(우하단 FAB, `bottom-[11rem] right-4`). 라벨 "이 장면 그리기" + 에너지 칩(서버 `availability`가 준 비용). POST `/illustrations/scenes/request`. 상태: 생성/요청 중 "씬 그리는 중…"(스피너) / 이번 턴 이미 그림 "그려진 장면이에요"(비활성, 체크) / 서버 플래그 off면 **아예 렌더 안 함**(`featureEnabled` false → null). 실패 메시지는 `requestError`(4초 후 소거)를 버튼 위에 칩으로.
- 대기·표시: `SceneIllustrationStage` — 첫 생성 중엔 스탠딩 유지 + 우상단 "씬 일러 생성 중…" 칩, 실패 "일러 생성 실패" 칩. 완료되면 일러가 스프라이트를 덮고(0.7s 크로스페이드) 상단 "n / N" 인디케이터, 우상단 "숨기기"(EyeOff), 좌우 셰브론(2장 이상), 과거 열람 시 "최신 씬으로 →". 숨김 시 우상단 "씬 보기 n장 보관"(감정/장소 전환으로 자동 숨김되면 "장면 전환 — 씬 보기", 오래된 장면이면 "지난 장면 보기 n장").
- 자동 복귀 신호: 감정 변화·장소 변화 시 `sceneStage.notifyEmotion/notifyLocationChange`(1743, 1764, 2048, 2059, 2182, 2192, 2327). 새 턴 시작 시 `notifyNewTurn`(309~314).
- 리플레이: 지난 대화 드로어에서 행 클릭 → `useSceneReplay.enter`. 라이브 상태는 건드리지 않고 렌더 지점에서 3-way 병합(`replayView`, 525~554). 리플레이 중엔 씬 일러 무대 언마운트, 일러 FAB 숨김, 입력/선택지/액션 숨김. 마커 썸네일(`SceneHistoryMarker`)은 일러 점프 전용.
- 구(舊) 경로 `IllustrationModal`(FAB "일러스트 생성"): V2 방에서는 도달 불가(7절).

### 2-12. TTS
- 훅 `useTtsPlayback(roomId, voiceScene, {active, awaitingFinalResult, notify, onEnergyChanged})`(570~581). UI: 우상단 `VoiceModeToggle`(모바일은 별도 위치), 대사창 이름표 옆 `VoiceListenButton`, 설정 드로어 `VoiceVolumeControl`, 확인 다이얼로그 `VoiceConfirmDialog`. 재생 중 BGM `ducked`. 씬 식별은 `attachFirstVoiceIdentity`/`withVoiceIdentity`/`withLiveSceneIdentity`(ttsScene 유틸)로 SSE 데이터에 입힌다. `v2DerivedRoomInfo.ttsEnabled:false`는 쓰이지 않는 값. 세부 로직은 [미확인](hooks/useTtsPlayback 본문 미독).

### 2-13. 메뉴·설정·기록
- 설정 드로어(4091~4348): 닉네임(V2는 읽기 전용 "스토리 진행 중 · 잠김") / "이 이야기의 내 페르소나"(읽기 전용 스냅샷) / `BoostToggle` / Secret Mode(NSFW) 토글(켜기는 `SecretModeFlow` 경유) / BGM Volume 슬라이더(0~100, Mute·Reset·Max) / `VoiceVolumeControl` / 업적 갤러리 / 일러스트 갤러리 / 하단 **"이야기 다시 시작"**(→ ResetModal).
- ResetModal 3지선다: "스토리만 초기화" / "현재 프로필로 새로 시작" / "캐릭터부터 다시 고르기"(→ `/story`로 이동) / 취소.
- 지난 대화 드로어(4351~4694): 무한 스크롤(위로 50px 이내 도달 시 이전 50건), 행 종류 = SYSTEM(인디고 pill, 클릭=리플레이, 삭제 버튼) / NPC(빨강 톤) / 히로인(히로인 팔레트) / USER(핑크). 속마음 엿보기(⚡-1), 마지막 대사에만 좋아요·싫어요·삭제, 씬 썸네일 마커, "자유 모드에서 이어진 기록 · 여기부터 이 세계" 구분선, 하단 "엔딩 다시 보기"(`endingReached`일 때).

### 2-14. BGM·SFX
- `AudioEngine`(`bgmMode`, `masterVolume=bgmVolume`, `isMuted=!isBgmPlaying`, `worldId`; V2는 `location=null`이라 환경음 비활성). BGM 자동 시작: `introStep==='none' && !isLoading`에서 `bgmMode=roomInfo.currentBgmMode||"DAILY"` + `isBgmPlaying=true`(1206~1212). 턴 종료 후 `freshRoom.currentBgmMode`로 동기화(2054, 2187, 2332). 볼륨은 `localStorage.bgmVolume`.
- SFX: `utils/sfx` — `click`, `wooshLight`(모바일 메뉴), `wooshDeep`(입장), `chime`/`thud`(토스트), `locked`(에너지 부족·프리미엄 필요), `pageTurn`(대사 넘김), `affection`(호감 증가).

### 2-15. 스토어 진입
- 진입점 5곳: 우상단 💎(3639~3649, energy 탭) / `BoostToggle`의 `onOpenStore`(pass 탭) / DialogueBox 에너지 부족 "충전하기" / SSE 에러(402·INSUFFICIENT_ENERGY → energy 탭, PREMIUM_REQUIRED → pass 탭, `handleV2StreamError` 643) / 상태창 시크릿 업셀·SecretModeFlow(secret 탭). 모바일은 메뉴 시트의 "루시드 부띠끄".
- 결제 완료 콜백(4767~4799): 에너지·구독·성인인증 재조회 + `refreshUser` + V2는 방 재조회, 토스트 "결제가 완료되었습니다!". 주의: V2 방은 `characters` state를 채우지 않아 `LucidStore`·`IllustrationGalleryPage`에 `characters=[]`가 전달된다(V1 init에서만 `setCharacters`, 1538) [추론: 이 prop이 V2 상점 UI에 영향을 주는지는 LucidStore 본문 미독 → 미확인].

### 2-16. 히로인 선택
- `StoryV2HeroineSelector`: 좌측 패널(데스크톱 400px, 모바일 전체), 제목 "누구의 마음이 궁금한가요?", 카드(초상 96px 폭·이름·동적 관계 태그·호감 게이지·"호감 n / 친밀 n"). **"누구와 대화할지" 선택이 아니라 "누구의 상태를 볼지" 선택**이다(상태창 진입 전 단계). 선택하면 `statsPinnedHeroineIdRef`로 고정되어 이후 턴에도 그 히로인 기준으로 상태창이 갱신되고, 상태창을 닫으면 고정 해제(444~448). 빈 목록 문구: "아직 만난 캐릭터가 없어요. 이야기가 시작되면 이곳에서 마음을 살펴보세요."

### 2-17. 리셋·엔딩
- 리셋: 2-13 참조. `handleResetV2`(2457~2492)가 방·스탯·오프닝 가드·씬·메시지·선택지·엔딩 크레딧·topicConcluded를 되돌리고 오프닝을 다시 발사하게 한다.
- 엔딩(V2): `fetchStoryV2RoomDetail().endingReached` → 크레딧 `StoryV2EndingCredits` 노출. init 시 도달해 있으면 즉시(1507~1510), 턴 중이면 `(scenes.length*2500+1500)ms` 지연 후(2063~2066). 종료(`handleV2EndingComplete`) → 로비 `/`로 이동. V1식 엔딩 트리거(`endingTrigger`/`generateEnding`/"서사의 결말을 엮는 중..." 로딩)는 V2 방에서 도달 불가.

### 2-18. 인트로(EntryExperience)
- 조건: 서버 로그가 비었거나 이식(imported) 로그만 있고 엔딩 미도달인 방(1436~1438). `fireOpeningV2`(2223)가 오프닝 SSE(`sendV2Opening`)를 **동시에** 쏘고, 입장 연출은 연출 자체와 데이터 준비를 분리한다: 연출(영상 `getIntroVideo`, 실패/미지원 시 CSS 폴백 약 2.8초, 영상 시작 3.5초 내 미시작이면 폴백, 최대 45초) → 첫 씬 도착(`openingReady`) 시 `onComplete`로 해제.
- 문구: 상단 "LUCID CHAT · 새로운 세계", 제목=월드 표시명, 부제 "당신의 선택으로 이어질 새로운 세계", 상태 "새로운 세계로 이어지는 문" → 연출 후 첫 씬 대기 "첫 장면을 준비하고 있어요" / 14초 초과 시 "첫 장면 준비가 조금 길어지고 있어요"+"준비가 끝나면 자동으로 이어집니다." → "이야기가 시작됩니다". 버튼 "연출 건너뛰기", "로비로", 오류 시 "다시 준비하기"(=`window.location.reload()`).
- 기존 방 재진입은 입장 연출 없이 `EntryPreparation`(게이트)만 잠깐: "이야기를 불러오고 있어요 / 머물던 장면으로 이어집니다."

### 2-19. 오류·로딩
4절에 원문 전체.

---

## 3. 상태 목록

### 3-1. 개수 (ChatPageV2.jsx 컴포넌트 본문, 정규식·grep 집계)
- `useState` **87개**, `useRef` **24개**, `useCallback` 34, `useMemo` 9, `useEffect` 27.
- 커스텀/외부 훅 **9개**: `useAuth`, `useParams`, `useNavigate`, `useDeviceProfile`, `useSceneReplay`, `useSceneIllustrations`, `useTtsPlayback`, `useInvisibleMan`, `useResourcePreloader`.
- `console.*` 호출 40건.

### 3-2. useState 87개 묶음별 분류 (이름 단위로 전수 배정, 합계 87)
| 묶음 | 개수 | 이름 |
|---|---|---|
| 씬·대사 흐름 | 12 | messages, sceneQueue, currentScene, displayedEmotion, displayedExpressionUrl, currentSpeaker, npcSpeaker, isTyping, awaitingFinalResult, dialogueOptions, topicConcluded, roomInfo |
| 무대(장소·복장·배경·BGM) | 9 | currentLocation, currentTime, currentOutfit, currentBgmMode, dynamicBackgroundUrl, bgPreferDynamic, locationTransition, isBgmPlaying, bgmVolume |
| V2 방·알림·페르소나 | 6 | v2Room, isV2, notifications, showNotificationPanel(미사용), openingCandidateRoomId, roomPersona |
| 인트로·로딩·오류 | 5 | introStep, openingReady, isLoading, introError, entryLoadError |
| 호감·에너지·구독·프로필 | 9 | affection, energy, freeEnergy, paidEnergy, freeEnergyMax, boostMode, isSubscriber, userInfo, isSavingProfile |
| 상태창·스탯 | 6 | characterStats, dynamicRelationTag, characterThought, showStatusPanel, latestStatChanges, characters |
| 속마음 | 5 | currentInnerThought, hasInnerThought, thoughtUnlocked, currentAssistantLogId, isUnlockingThought |
| 디렉터·이벤트(V1 유래) | 6 | eventOptions, eventStatus, eventActive, isObserverEvent, directorLoading, directorAutoProcessing |
| 승급·엔딩 | 7 | promotionOverlay, promotionResult, endingTrigger, endingData, showEndingCredits, endingLoading, showV2EndingCredits |
| 이스터에그·업적 | 3 | easterEggEffect, achievementModal, showAchievements |
| 구 일러스트 | 3 | showIllustModal, illustrationAvailable, showIllustGallery |
| 히스토리 | 4 | showHistory, historyPage, hasMoreHistory, historyLoading |
| 모달·패널 on/off | 10 | showSettings, showStore, storeInitialTab, showSecretFlow, showAdultVerifyFromStore, showHeroineSelector, showV2LocationModal, showV2ResetModal, mobileMenuOpen, dislikeModal |
| 토스트·확인 | 2 | toast, confirmModal |

(`roomRes`는 `Promise.all` 구조분해 변수라 제외 — 정규식 집계 88에서 1 뺀 87.) 디렉터·이벤트/승급·엔딩/이스터에그·업적/구 일러스트 4묶음(합 19개)은 V1에서 물려받은 상태로, V2 방에서는 대부분 도달 불가(7절).

### 3-3. useRef 24개
- SSE·오프닝·init 가드(8): sseAbortRef, sseTurnRef, sseTokenSeqRef, openingFiredRef, introRequestRef, introMountedRef, introRoomRef, initCalledRef
- 스테일 클로저 미러(7): currentSceneRef, sceneActiveRef, eventActiveRef, awaitingFinalResultRef, isTypingRef, directorAutoProcessingRef, easterEggEffectRef
- 디렉터(V1 유래, 3): pendingDirectorActionRef, directorAutoCheckTimer, awayAutoAdvanceTimer(참조만 남김)
- 기타(6): historyScrollRef, logsEndRef, statusToggleRef, statsPinnedHeroineIdRef, pendingAchievementRef, preEasterEggStateRef

### 3-4. useMemo(V2 파생) 9개
v2SendCost(246), currentSpeakerCharacterId(436), currentSpeakerHeroine(439), v2DerivedRoomInfo(477, **미사용**), v2SceneSpeakerSlug(493), v2SceneSpeakerImageUrl(500), v2SceneSpeakerOutfit(512), replayView(525), v2IllustrationHeroines(557).

### 3-5. 스트림 `api/UseStoryV2Stream.js` — 받는 이벤트와 갱신 대상
- 엔드포인트: `sendV2Message`/`sendV2Action`은 `getStoryV2StreamUrl(roomId)`로 POST(body: `{message, actionType, actionPayload}`), `sendV2Opening`은 `getStoryV2OpeningStreamUrl`로 POST `{}`. fetch + `text/event-stream` 수동 파싱(`\n\n` 분리). 401은 `refreshAccessToken` 1회 재시도 후 `/login`.
- 이벤트 3종만 처리: `first_scene` / `final_result` / `error`. **`event_meta`는 버린다**(default 분기, 주석에 "event_status 필드 폐기").
- `first_scene`(→ `onFirstScene`): `setIsTyping(false)`, `setCurrentScene({speaker, narration, dialogue, presentationId, parentLogId, sceneIndex, voiceAutoEligible, emotion, expressionId, expressionImageUrl, location, time, bgmMode, isEvent})`, `setCurrentSpeaker`, `setDisplayedEmotion`. `isEvent`는 화자 null/마커 문자열이면 true. (액션 핸들러 2138~2146은 location/time/bgmMode 미포함.)
- `final_result`(→ `onFinalResult`, 메시지 경로 2000~2072): `attachFirstVoiceIdentity`; `setAwaitingFinalResult(false)`; `scenes` → `buildHistoryEntries`로 `messages`에 추가, 2번째 이후 씬 → `sceneQueue`(isEvent 마킹); `hasInnerThought`·`assistantLogId` → 속마음 4개 state; `dialogueOptions` → `dialogueOptions`; `topicConcluded`; `locationTransition` → `LocationTransition` 오버레이 + `notifyLocationChange`; 이후 비동기로 `fetchStoryV2RoomDetail`(→ `v2Room`·BGM·`syncCharacterStatsFromRoom`·엔딩 크레딧 예약), `fetchUnreadNotifications`, `refreshUser`. **V2 핸들러는 `currentAffection`, `stats`, `dynamicRelationTag`를 final_result에서 쓰지 않고 방 재조회로 얻는다**(V1 핸들러는 직접 사용).
- `error`(→ `onError`): 4-2 참조. 네트워크 예외는 `{errorCode:"NETWORK_ERROR", message:"네트워크 오류가 발생했습니다."}`, HTTP 비정상은 `HTTP_{status}`/서버 메시지 `서버 오류 ({status})`.
- 중복 전송 방지: 모든 전송 경로가 `isSseBusy()`(165초 안전밸브, 2026-09 적대적 검토 결과)를 먼저 확인. 거절 시 토스트 "이전 응답을 받는 중입니다. 잠시만요."(warning).
- 낙관적 UI: 전송 시 `energy -= v2SendCost`, USER 메시지 즉시 `messages`에 추가, `currentScene=null`, `dialogueOptions=[]`, `sceneQueue=[]`. 실패 시 USER 메시지 제거 + 에너지 환불(2084~2090).

---

## 4. 응답 대기 / 오류 / 에너지 부족 — 화면에 실제로 나오는 것

### 4-1. 응답 대기
| 단계 | 화면 | 원문 | 위치 |
|---|---|---|---|
| 전송 직후(`isTyping`) | 대사창 본문이 가로 이동 광선 로더로 교체 | "장면을 그리는 중…" (serif italic) | DialogueBox.jsx:795~808 (V2 비이벤트·비디렉터 한정). 스프라이트는 직전 화자 그대로 유지, `currentScene=null`이라 나레이션·이름표 영역은 비어 있음 |
| 이벤트 씬/디렉터 중 `isTyping` | 점 3개 바운스 | "생각 중..." / "운명의 주사위를 굴리는 중..." / "상황이 전개되고 있습니다..." | DialogueBox.jsx:810~817 (V2에서 이 분기는 `storyV2Mode && !isEventScene` 아닐 때만) |
| first_scene 도착 후 final_result 대기 | 마지막 씬 타이핑이 끝나면 대사창 하단에 회색 점 3개 펄스, 입력창은 숨김 | (문구 없음) | DialogueBox.jsx:851~867, 입력창은 `!awaitingFinalResult` 조건 |
| TTS 준비 | 본문 자리에 | "목소리를 준비하고 있어요…" | DialogueBox.jsx:793 |
| 장소 전환 | 전체 암전 + 타자기 문구 + 🚶 | LocationTransition.jsx:216 부근 [문구 원문 미확인] | z-[300] |
| 씬 일러 생성 | 우상단 칩 / FAB 라벨 | "씬 일러 생성 중…" / "씬 그리는 중…" | SceneIllustrationStage.jsx:34, SceneRequestButton.jsx |
| 지난 기록 로딩 | 히스토리 상단 스피너 | "이전 기록 불러오는 중..." | 4384 |
| 방 진입 로딩 | 전체화면 `EntryPreparation` | "이야기를 불러오고 있어요" / "머물던 장면으로 이어집니다." (14초 후 "조금 더 시간이 걸리고 있어요. 잠시만 기다려 주세요." + "로비로" 버튼) | EntryPreparation.jsx |
| 장소 이동 목록 로딩 | 모달 | "이동할 장소를 살펴보고 있어요…" | StoryV2LocationMoveModal.jsx |

### 4-2. 오류
`handleV2StreamError`(643~669)가 단일 분기점이다.
| 조건 | 화면 |
|---|---|
| `errorCode==="INSUFFICIENT_ENERGY"` 또는 `status===402` | 효과음 `locked` + **상점(energy 탭) 자동 오픈**, 토스트 없음 |
| `errorCode==="PREMIUM_REQUIRED"` | 효과음 `locked` + 상점(pass 탭) 자동 오픈 |
| `errorCode==="CONTENT_BLOCKED"` | 토스트(빨강) "부적절한 내용으로 차단되었습니다." |
| `status===429` | 토스트(인디고) "요청이 너무 빠릅니다." |
| 그 외 | 토스트(빨강) `err.message` 또는 폴백 문구: 메시지 경로 "오류가 발생했습니다.", 액션 경로 "액션 실행 실패", 자동응답 경로 "자동 응답 처리 중 오류가 발생했습니다." |
| 서버 레이트리밋 이벤트(`rate-limited`) | 토스트(인디고) "요청이 너무 빠릅니다. {n}초 후 다시 시도해주세요." |

**[추론, 가장 중요한 관찰]** V2 메시지/액션 경로는 전송 시 `currentScene`·`sceneQueue`·`dialogueOptions`를 비우고, `onError`는 이를 **복원하지 않는다**(2073~2092, 2204~2212). 그러면 실패 후 대사창은 `!scene.dialogue && !scene.narration && !isTyping` 조건으로 **"첫마디를 건네 보세요."**(DialogueBox.jsx:825) 빈 상태 문구와 입력창을 보여준다(직전 장면은 사라진 채). 지난 대화 드로어나 새로고침 전까지 직전 장면을 되살리는 장치가 없다. V1 경로에는 "...잠깐, 뭐라고 하셨죠? 다시 한 번만요." 폴백 씬이 있지만(2844~2849) V2 방에서는 도달하지 않는다.

초기 로딩 오류(전체화면 `EntryPreparation`, 3519): 제목 "이야기를 불러오지 못했어요", 본문 `entryLoadError` — V2 로그 조회 실패 시 "대화 기록을 확인하지 못했어요. 연결 상태를 확인하고 다시 불러와 주세요.", V1 init 실패 시 "연결 상태를 확인하고 다시 불러와 주세요." + 토스트 "초기화 중 오류가 발생했습니다." 버튼 "로비로" / "다시 불러오기"(`window.location.reload()`).
오프닝 오류(`EntryExperience` 내부): 상태 "첫 장면을 불러오지 못했어요" + small `introError`("첫 장면을 준비하지 못했어요. 다시 시도해 주세요." / "첫 장면을 받지 못했어요. 다시 준비하거나 로비로 돌아갈 수 있어요."), 버튼 "다시 준비하기"·"로비로". 첫 씬은 왔는데 스트림이 끊기면 토스트(인디고) "첫 장면은 준비됐지만 연결이 끊겼어요. 잠시 후 다시 대화해 주세요."
기타 토스트: "삭제에 실패했습니다.", "평가에 실패했습니다.", "해금에 실패했습니다.", "시크릿 모드 변경 실패"/"시크릿 모드 활성화 실패", "초기화 실패", "저장에 실패했습니다."(V1), "엔딩 생성에 실패했습니다. 설정에서 '엔딩 다시 보기'를 시도해 주세요."(V1 경로).

### 4-3. 에너지 부족 (V2 방)
1. **사전 가드**(전송 전): 메시지·액션 모두 `energy < v2SendCost`면 토스트(빨강) **"에너지가 부족합니다. (필요 2)"**(부스트·비구독이면 필요 10), 전송하지 않음(1946~1949, 2108~2111).
2. **입력창 상태**(DialogueBox 자체 판정): `energy<=0` → placeholder "에너지가 부족합니다" + 입력 disabled + 전송 버튼이 **"충전하기"**로 교체; `0<energy<필요량` → placeholder "에너지가 부족합니다 (필요: N)" 동일 처리. 충전하기 클릭 → 상점 energy 탭.
3. **서버 거부**: 402/`INSUFFICIENT_ENERGY` → 낙관 차감 환불 + USER 메시지 롤백 + 상점 자동 오픈(토스트 없음).
4. 에너지 pill: `energy<20`이면 번개 아이콘 펄스, 자연 에너지 `<10`이면 막대 빨강. 툴팁에 자유 1/스토리 2(부스트·비구독 5/10), 자연 회복 10분당 +1(구독 5분), 최대 보유량.
5. 단건 속마음 해금 부족: 토스트 "에너지가 부족합니다!". 이벤트 카드: 카드 비활성+"에너지 부족!"(V1 유래, V2 도달 불가).

---

## 5. 스타일 체계 (실측)

| 항목 | 측정 |
|---|---|
| `lobby-` 토큰 (ChatPageV2.jsx) | **0건** (`grep -c "lobby-"`) |
| `lobby-` 토큰 (DialogueBox.jsx) | 9줄 (`text-lobby-tx0/tx1/tx2` 등) |
| `lobby-` 토큰 (story-v2/*) | HeroineSelector(`text-lobby-tx0`, `bg-lobby-accent/…`, `to-lobby-teal`), LocationMoveModal·ResetModal(`bg-lobby-bg/75`, `text-lobby-tx1/tx2`), ActionBar·BottomBar·DialogueOptions(미사용 파일) 등에서 사용 |
| `aurora-` 클래스 (ChatPageV2.jsx) | **0건** |
| `aurora-` 클래스 사용처 | DialogueBox(`aurora-dialogue*`, `aurora-chat-*`, `aurora-story-choice`, `aurora-energy`), StoryV2TopIndicator(`aurora-story-indicator`), StoryV2NotificationToast(`aurora-story-toast`), HeroineSelector(`aurora-drawer`, `aurora-icon-close`), LocationMove/Reset(`aurora-story-surface`, `aurora-story-option`), BiometricStatusPanel(`aurora-status-surface`, `aurora-status-title`). 정의: `styles/aurora-chat.css` 161줄 |
| 인라인 `style={}` (ChatPageV2.jsx) | **3건**(4462 NPC 이탤릭, 4554~4558 속마음 색·serif, 4708 싫어요 모달 그라데이션). DialogueBox 8건, BiometricStatusPanel 등은 별도 |
| Tailwind 팔레트 색 클래스 (ChatPageV2.jsx) | 약 **186개 토큰** (indigo/pink/rose/red/amber/purple/violet/emerald/yellow/fuchsia/sky/cyan/gray/blue 계열, `bg|text|border|from|to|via|ring|shadow-` 접두) |
| 하드코딩 색 대표 사례 | `bg-[#1a1a24]`(확인 모달 3995), `bg-[#2a2a35]`(히스토리 히로인 말풍선 폴백 4510), `rgba(192,132,252,0.7)`(속마음 4556), `linear-gradient(145deg, rgba(20,10,35,0.97), rgba(35,15,55,0.95))`(싫어요 모달 4708), 이벤트 카드 `hover:shadow-[0_0_30px_rgba(220,38,38,0.5)]`(3786~3789), 루트 `bg-gray-900`(3524), 상점 FAB `from-violet-600/90 to-fuchsia-600/90` |
| aurora 팔레트 hex (CSS) | 본문 `#f5f3fc`, 보조 `#b9bdd0`, 액센트 `#d2c3fa`(라일락)·`#9cced4`(틸), 패널 `rgb(34 40 60 / 94%)` 계열 남색 — ChatPageV2 인라인 UI의 핑크·인디고·퍼플과는 다른 색 체계 |
| 글자 크기 (ChatPageV2.jsx, Tailwind) | `text-xs` 25, `text-sm` 24, `text-xl` 4, `text-2xl` 2, `text-3xl` 1, `text-base` 1, 임의값 `text-[10px]` 8, `text-[11px]` 4 |
| 글자 크기 (대사창, CSS) | 대사 **18px**/lh 1.85/ls -.015em · 나레이션 **14px** 이탤릭 lh 1.8 · 이름표 16px/650 · 입력창 15px(min-h 54px) · 탭 12px(min-h 38px) · 다음 버튼 12px(min-h 44px) · HUD 보조 `text-[9~11px]`는 CSS가 12px로 강제(aurora-chat.css:63~65) |
| 대사창 치수 | 패널 padding 24×28px, radius 26px, border 1px 라일락 24%, blur 22px, **max-width 896px(`max-w-4xl`)**, **max-height min(68dvh,640px)**, 바깥 패딩 데스크톱 `p-4 pb-8`, 모바일 `p-3 pb-safe-4`, 스택 gap 12px |
| 스프라이트 치수 | 이미지 높이 85%(모바일)/90%(md↑), 컨테이너 `max-w-4xl`, 데스크톱 하단 여백 `pb-20 md:pb-28`, NPC 실루엣 180×360 SVG |
| 아이콘·버튼 크기 | 우상단 원형 버튼 padding 12px + 아이콘 20px(≈44px), 모바일 "⋯" 44×44px, 모바일 HUD 배지 높이 40px |
| 폰트 | `font-sans`(루트), 속마음·장소전환은 `'Noto Serif KR', serif` 하드코딩 |

관찰: ChatPageV2 인라인 UI(설정 드로어·히스토리·확인 모달·이벤트 카드·승급 오버레이)는 핑크/인디고/로즈 계열 임의 팔레트이고, DialogueBox·story-v2 모달·상태창은 aurora(라일락/틸) 계열이다. 한 화면에 스타일 체계가 둘 공존한다.

---

## 6. V1 `pages/ChatPage.jsx`(3,980줄)와의 대조

규모: ChatPage.jsx return은 2587줄부터(본문 2,516줄 + JSX 1,393줄), ChatPageV2.jsx return은 3523줄부터(본문 3,522줄 + JSX 1,468줄). 라우트: `/chat/:roomId` → ChatPage, `/v2/chat/:roomId` → ChatPageV2(App.jsx:176~190).

### 6-1. grep 근거
- `useState` 변수명 교집합: V1 82개 중 **77개가 V2에도 같은 이름**(94%). V2에만 있는 것 11개: `bgPreferDynamic, dialogueOptions, isV2, notifications, openingCandidateRoomId, showHeroineSelector, showNotificationPanel, showV2EndingCredits, showV2LocationModal, showV2ResetModal, v2Room`. V1에만 있는 것 5개: `isRefreshingPersona, reportModal, reportReason, reportSubmitting, showProfile`.
- 함수·ref·상수 이름(2칸 들여쓰기 const/function) 교집합: V1 82 / V2 109 중 **78개 일치**. 일치 목록(발췌): `buildHistoryEntries, detectNpc, expandLogWithScenes, startIntroSequence, handleIntroVideoEnd, handleSendMessage, handleDirectorWatch, handleTimeSkip, handleRequestDirector, handleSelectEvent, handleTransparentDirective, triggerAutoDirectorResponse, handleNextScene, handleDeleteLog, handleRateLog, submitRating, handleDislikeReasonSelect, handleClearHistory, handleLogout, handleHistoryScroll, handleUnlockInnerThought, handlePromotionEvent, generateEnding, retryEnding, handleEndingSceneChange, handleEndingComplete, handleLocationTransitionComplete, handleEasterEggEnd, handleAchievementModalClose, handleUpdateProfile, toggleSecretMode, toggleBgm, isSseBusy, markSseTurnStart/End, showToast, openConfirm/closeConfirm, DISLIKE_REASONS, SSE_STALL_MS` 등 SSE 가드·씬 큐·디렉터 전부.
  - V2에만: `closeStatusPanel, currentSpeakerCharacterId, currentSpeakerHeroine, directorEligible, fireOpeningV2, handleHeroineSelectedV2, handleNotificationClickV2, handleOpenStoreV2, handlePaymentCompleteV2, handleResetV2, handleRestartV2, handleSecretGrantedV2, handleSecretToggleV2, handleSendActionV2, handleSendMessageV2, handleV2EndingComplete, handleV2LocationMove, handleV2StreamError, heroineToStats, statsPinnedHeroineIdRef, syncCharacterStatsFromRoom, v2DerivedRoomInfo, v2IllustrationHeroines, v2SceneSpeaker{ImageUrl,Outfit,Slug}, v2SendCost, openingFiredRef, pickSpeakerId(모듈 레벨)`.
  - V1에만: `handleRefreshPersona, handleV1StreamError, profileToggleRef, submitReport`.
- JSX 컴포넌트 이름 교집합: V2에만 `StoryV2EndingCredits, StoryV2HeroineSelector, StoryV2LocationMoveModal, StoryV2NotificationToast, StoryV2ResetModal, StoryV2TopIndicator`; V1에만 `CharacterProfileView, Flag`(신고). 나머지 컴포넌트는 전부 동일.
- ChatPage.jsx의 `<DialogueBox>`(2764~)와 ChatPageV2의 `<DialogueBox>`(3701~)는 **같은 컴포넌트·거의 같은 props**이며, V2가 `storyV2Mode, dialogueOptions, onSelectDialogueOption, showStoryActions, onStoryAction`을 더한다. 둘 다 `StoryV2MobileMenuSheet`를 import한다(V1도 사용).

### 6-2. 구조적으로 **같은** 블록 (V2 줄 범위 ↔ V1 줄 범위)
| 블록 | V2 | V1 | 비고 |
|---|---|---|---|
| SSE 인플라이트 가드(`sseTurnRef`·`isSseBusy`·`markSseTurn*`) | 340~400 | 325~ | 문서 주석이 "ChatPage.jsx와 같은 계약"이라고 명시 |
| 투명 디렉터 `handleTransparentDirective`·`triggerAutoDirectorResponse`·`scheduleDirectorAutoCheck` | 691~998 | 464~782 | 복제 |
| `buildHistoryEntries`·`detectNpc`·`clearNpcState`·`expandLogWithScenes` | 1015~1134 | 783~945 | V2는 `ctx.heroines` 인자·`isSystemSpeakerName` 3분류 추가 |
| BGM·인트로·이스터에그·투명인간·유저정보 effect | 1152~1349 | 946~1118 | |
| V1식 init(`api.get('/chat/rooms/..')` Promise.all) | 1529~1628 | 1119~1238 | V2 파일 안에 그대로 남은 폴백 |
| `startIntroSequence`·`handleIntroVideoEnd` | 1633~1711 | 1239~1319 | |
| 씬 전환 effect(감정·장소·복장 가드·화자 추적) | 1720~1783 | ~1330~1400 | V2가 NPC 판정을 `v2Room.heroines` 기준으로 변경 |
| 승급·장소전환·엔딩(`generateEnding`·`retryEnding`·`handleEndingComplete`) | 1796~1934 | 1416~1540 | |
| `handleSendMessage`(V1 SSE) | 2519~2879 | 1542~1900대 | V2는 맨 앞에 `if (isV2) return handleSendMessageV2()` 한 줄을 끼움 |
| 속마음 해금 `handleUnlockInnerThought` | 2890~2928 | 1924~ | |
| `handleRequestDirector`·`handleSelectEvent`·`handleDirectorWatch`·`handleTimeSkip`·`handleNextScene` | 2943~3299 | 1977~2350 | |
| 삭제·평가·싫어요 모달·초기화·로그아웃·히스토리 스크롤 | 3314~3517 | 2352~2630 | |
| JSX: 배경·오디오·입장 연출·캐릭터 무대·상태창·우상단 클러스터·리플레이 오버레이·DialogueBox·이벤트 3택·승급 오버레이·토스트·확인 모달·이스터에그·업적·설정 드로어 골격·히스토리 드로어·싫어요 모달·상점·시크릿·성인인증·일러스트 FAB·장소 전환·일러스트 모달·갤러리·엔딩 로딩·V1 크레딧 | 3524~4944 | 2587~3980 | V2가 분기·V2 컴포넌트를 끼움 |

### 6-3. **V2에만** 있는 블록
| 블록 | V2 줄 | 내용 |
|---|---|---|
| 멀티 히로인 파생 | 422~566 | `pickSpeakerId`, `currentSpeakerHeroine`, `v2SceneSpeaker{Slug,ImageUrl,Outfit}`, `replayView` V2 분기, `v2IllustrationHeroines` |
| 스탯 재파생 | 254~282, 444~473 | `heroineToStats`(평탄 필드→8축), `syncCharacterStatsFromRoom`, `statsPinnedHeroineIdRef`, `closeStatusPanel` |
| V2 init | 1368~1514 | `fetchStoryV2RoomDetail` → 방·히로인·동적 배경·유저·로그(`expandLogWithScenes` ctx)·선택지 복원·알림·엔딩 크레딧 |
| V2 전송 | 1942~2216 | `handleSendMessageV2`, `handleSendActionV2`(NEXT_SCENE/TIME_ADVANCE/MOVE), `v2SendCost` |
| 오프닝 자동 생성 | 2223~2377 | `fireOpeningV2` + 빈 방 감지 effect |
| V2 모달 핸들러 | 2380~2514 | 알림 클릭, 히로인 선택, 시크릿 토글/승인, 결제 완료, 초기화, 캐릭터 재선택, 엔딩 종료, 장소 이동 |
| V2 에러 분기 | 580~669 | `handleOpenStoreV2`, `handleV2StreamError`(V1은 `handleV1StreamError`) |
| JSX | 4066~4074, 4947~4983 및 DialogueBox V2 props 3744~3760 | `StoryV2TopIndicator`, `NotificationToast`, `EndingCredits`, `HeroineSelector`, `LocationMoveModal`, `ResetModal`; 설정 드로어의 V2 분기(4122~4126, 4172, 4327~4335); 히스토리의 V2 히로인 팔레트(4488~4494) |
| DialogueBox 안(공용 파일이지만 V2 전용) | DialogueBox.jsx:795~808, 899~979 | "장면을 그리는 중…" 로더, SystemTurnCue, 디렉터 제안 토글+패널, 액션 3버튼 |

### 6-4. **V1에만** 있는 블록
`CharacterProfileView`(프로필 패널·PROFILE 버튼), 신고 모달(`reportModal`·`Flag`·`submitReport`), `handleRefreshPersona`(페르소나 재적용), `handleV1StreamError`.

### 6-5. 의미
- 변환 비용 관점: **V2의 "새 코드" 약 1,000줄(1942~2514 + 422~566 + 1368~1514 + JSX 6개 + 분기)을 빼면 나머지 3,900줄은 V1 복제**다. 두 파일을 하나의 무대 구조로 통합하려면 DialogueBox·CharacterDisplay·BackgroundDisplay 같은 공용 컴포넌트는 그대로 재사용하되, 페이지 파일의 디렉터/승급/엔딩/이스터에그/구 일러스트 상태를 V2 관점에서 정리하는 일이 큰 비중이다.
- 버그 이중 수정 위험: 두 파일이 같은 이름의 함수(예: `isSseBusy`, `buildHistoryEntries`)를 독립 복제하고 있어, 한쪽만 고치면 갈린다. 파일 주석(`ChatPage.jsx와 같은 계약`, `복제하면 갈린다 — §2-6`)이 이미 그 문제를 인지하고 있다.

---

## 7. 죽은 코드 · 주석 처리 블록 · 꺼진 요소

판정 기준: "V2 방(`isV2===true`)에서 도달 가능한가". V2가 아닌 방이 이 라우트로 들어오면(백엔드가 400/404) V1 폴백으로 살아난다 — 따라서 엄밀한 "삭제 가능"이 아니라 "V2 방에서는 죽은 경로"다.

### 7-1. import·정의만 있고 호출 없음 (grep 개수 1 = 선언 줄뿐)
- `v2DerivedRoomInfo`(477~490) — 계산만 하고 어디서도 사용 안 함.
- `showNotificationPanel` / `setShowNotificationPanel`(425) — 읽는 곳 없음. 알림 패널 UI는 연결되지 않음.
- `handleSecretToggleV2`(2414~2431) — 정의만 있고 호출 없음(설정 드로어는 V1용 `toggleSecretMode`를 호출, 4224~4231).
- `preloadEndingAssets`(1182) — 구조분해만 하고 미사용. `useResourcePreloader`는 V2 방에서 `roomInfo.availableOutfits/Locations`가 없어 빈 배열로 돈다.
- `awayAutoAdvanceTimer`(982) — "호환성 유지(참조만 남김)" 주석, 실제 타이머 없음.
- `handleNotificationClickV2`는 토스트 클릭에는 쓰임(생존).

### 7-2. V2 방에서 도달 불가한 V1 상태·UI
- 디렉터/이벤트: `handleRequestDirector`(`onRequestDirector={isV2 ? undefined : ...}`), `handleDirectorWatch`·`handleTimeSkip`(`onWatch/onTimeSkip={isV2 ? undefined : ...}`), `handleTransparentDirective`, `triggerAutoDirectorResponse`, `handleSelectEvent`, `pendingDirectorActionRef` 흐름, **이벤트 3택 모달(3766~3837)**, `scheduleDirectorAutoCheck`(내용이 타이머 정리뿐인 no-op, 984~998 주석에 "자동 인터루드 폐기 — no-op"), `eventStatus/eventActive/isObserverEvent`(V2는 DialogueBox에 `null/false`로 전달, 3736~3737).
- 승급: `handlePromotionEvent` 호출은 V1 `handleSendMessage` 안뿐 → **승급 오버레이(3843~3958)** 도달 불가.
- 엔딩(V1): `endingTrigger`·`generateEnding`·`retryEnding`(히스토리의 "엔딩 다시 보기"는 `roomInfo.endingReached`가 V2 roomInfo에 없어 사실상 안 뜸 [추론]), 엔딩 로딩 오버레이(4910~4932), V1 `EndingCredits`(`!isV2`).
- 구 일러스트: `illustrationAvailable` 세팅은 V1 `data.generateIllustration`뿐 → **"일러스트 생성" FAB(4842~4869)과 `IllustrationModal` 도달 불가**. `v2IllustrationHeroines`도 이 모달 전용.
- 이스터에그: `setEasterEggEffect`는 V1 전송 경로에서만 호출. 단 `useInvisibleMan`(1153)은 V2에서도 활성 — 10분 무입력 시 `currentScene`을 "…주무시나..? 속눈썹 되게 기네.."로 덮어쓰고 `roomInfo.characterName`(= V2에서는 첫/선택 히로인) 이름으로 나레이션한다. 멀티 히로인 방에서도 첫 히로인으로 고정되는 점은 관찰된 불일치 [추론].
- 스탯 변화 팝업: `latestStatChanges`는 V1 경로에서만 세팅(2660~2662, 3208~) → V2에서는 `StatChangeToasts`가 발화하지 않음.
- 기타 V1 설정 UI: `handleLogout`(설정 하단 Logout은 `!isV2`), `handleClearHistory`("모든 대화 기록 삭제" 버튼은 `!isV2`), `handleUpdateProfile`의 Save 버튼(`!isV2`).
- V1 init(1525~1628)·`startIntroSequence`(1633~1705)·V1 `onError` 폴백 대사 "...잠깐, 뭐라고 하셨죠? 다시 한 번만요." / narration "연결이 잠시 흔들렸다."(2844~2849) — V2 방 밖에서만 실행.
- `characters` state: V2 init이 채우지 않아(1538은 V1 경로) V2 방의 `LucidStore`·`IllustrationGalleryPage`에는 항상 `[]`.

### 7-3. 미사용 파일 (import 0건 확인)
`story-v2/StoryV2ActionBar.jsx`(82줄), `StoryV2BottomBar.jsx`(131), `StoryV2DialogueOptions.jsx`(72), `StoryV2Header.jsx`(177), `StoryV2SceneCard.jsx`(175), `StoryV2RoomCard.jsx`(143). `StoryV2NotificationPanel.jsx`(67)는 `src/dev/ChatDesignPreview.jsx`에서만 import(실서비스 화면 미연결). DialogueBox.jsx:518 주석이 "V2는 별도 StoryV2ActionBar 사용"이라고 적고 있으나 실제로는 DialogueBox 내부에 같은 기능이 통합돼 있어 주석이 낡았다.

### 7-4. 주석 처리·제거된 블록(주석으로 남은 흔적)
- 3763: "dialogue_options + 액션바는 DialogueBox 내부로 통합됨 — 외부 중복 컴포넌트 제거"
- 3839: "[v3] DirectorInterlude 제거 — 투명 디렉터 패턴으로 대체"(71, 680~682에도 흔적)
- 4985~4986: V2 전용 `PaymentModal` 제거("두 카탈로그가 공존한다" 사유)
- 1906~1907: `// if (sceneInfo.location) setCurrentLocation(...)` 주석 처리된 코드 1줄
- 322, 2670: `//   //` 이중 주석 접두(서식 잔재)
- 3615: 주석이 "ChatPageV2:3322의 onOpenStore와 동일 계약"이라고 쓰지만 줄 번호가 현재 파일과 맞지 않음(낡은 참조)
- DialogueBox.jsx:757 "[v3] '이벤트 진행 중' 뱃지 제거"

### 7-5. "꺼져 있는/조건부로만 보이는" 요소
- `SceneRequestButton`: 서버 `availability.enabled`가 false면 아예 렌더 안 함(기본 off). 실제 운영에서의 값은 [미확인].
- `StoryV2NotificationToast`: 알림이 없으면 null. 3건 초과분은 볼 곳이 없음.
- 액션 3버튼: `topicConcluded===true`일 때만. 서버가 언제 true를 주는지는 이 FE 코드로는 [미확인].
- 디렉터 제안: `dialogueOptions.length>0`일 때만 토글 버튼이 생김.
- 속마음 말풍선: `hasInnerThought && !thoughtUnlocked`.
- `SceneIllustrationStage`: 씬 일러가 한 번도 없는 방에서는 null.
- 모바일 전용/데스크톱 전용: 7버튼 클러스터(데스크톱) vs "⋯" 메뉴(모바일), HUD 풀 바(데스크톱) vs `MobileInfoBar`(모바일), 상태창 패널(데스크톱) vs BottomSheet(모바일).

---

## 8. 통합 재설계에 직결되는 관찰 요약

1. 무대 구조는 이미 "배경 → (일러 또는 스프라이트) → 대사창" 3층이 z-0/z-20으로 정리돼 있고, 그 위에 이질적인 부유 요소들이 z-30~z-70 사이에 흩어져 있다(씬 일러 FAB, 상단 지표, 알림 토스트, 우상단 7버튼, 좌상단 Lobby, 상태창 패널). **부유 요소가 5개 모서리에 분산**돼 있어 "한 무대" 느낌을 깨는 후보다.
2. 히로인 1명만 그리는 스프라이트 구조는 멀티 히로인 스토리 모드의 구조적 한계다(화자 교체형 단일 슬롯, 시스템 씬이면 퇴장).
3. 대사창 한 컴포넌트가 HUD·이름표·본문·진행 버튼·선택지·액션·입력을 모두 담아 `DialogueBox`가 사실상 하단 UI 전체다(1,098줄, V1·V2 공용, 분기 props 40여 개). 통합 시 분해 후보.
4. 미사용 V2 컴포넌트 6개는 과거 "하단 바/상단 헤더 분리형" 설계의 흔적으로, 현재 구현과 다른 구조 아이디어(별도 액션 바, 별도 선택지 칩, 씬 카드 이력)가 이미 한 번 만들어졌다 버려졌다는 증거다.
5. 오류 시 대사창 공백, 호감·스탯 변화 피드백 부재(V2), 알림 3건 초과분 접근 불가, warning/info 토스트 동색 등은 위 [추론] 표시 항목이며 실기기 확인이 필요하다.
