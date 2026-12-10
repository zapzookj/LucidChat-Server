# 극장 모드 플레이 화면 구성 요소 목록 (운영 FE 스냅샷, 읽기 전용 조사)

경로 기준: `scratchpad/fe/src/`. 이하 `P` = `pages/TheaterPlayPage.jsx`(1,153줄, 끝까지 읽음), `D` = `components/theater/TheaterDialogueBox.jsx`(731줄, 끝까지 읽음), `H` = `hooks/useTheaterStream.js`(271줄, 끝까지 읽음).
나머지 패널(Command/Diary/SaveLoad/History/Branch/ChapterReport)은 구조·문구 위주로 부분 독해. 부분 독해한 부분은 해당 항목에 표시한다.

핵심 선행 사실 3가지
1. `useTheaterStream`은 **SSE/토큰 스트리밍이 아니다.** 배치(씬 N개 묶음) 단위 HTTP 요청(`requestNextBatch`)이다(H:63). 응답이 오면 씬 배열을 통째로 받고, 씬 하나씩 클라이언트에서 타자기 효과로 그린다.
2. 극장 화면은 **한 번에 캐릭터 스프라이트 1명만** 그린다(P:705-721). 멀티 히로인은 상단 HUD 명단으로만 표현된다.
3. `TheaterDirectorNotePanel.jsx`(559줄)는 **어디서도 import되지 않는 죽은 파일**이다(grep: 자기 자신만 매치). 화면에 안 나온다.

---

## 1. 렌더 트리 (아래에서 위로 쌓이는 순서)

루트: `<div className="relative min-h-screen w-full bg-slate-950 overflow-hidden select-none">` (P:682). 루트에 onClick 없음(P:684, 이슈 #3 의도).

| 층 | 요소 | 컴포넌트 / 파일:줄 | 표시 조건 | 위치·z | 모바일 분기 |
|---|---|---|---|---|---|
| 1 | 배경 | `BackgroundDisplay` (공용) P:687 | 항상. `location=scene.location\|\|"ENTRANCE"`, `time=scene.time\|\|"NIGHT"`, `characterSlug=활성 히로인\|\|리드\|\|"airi"`, `dynamicBackgroundUrl={null}` | 컴포넌트 내부 absolute inset-0 z-0 | 없음(동일) |
| 2 | BGM | `AudioEngine` (공용) P:695 | 항상. `bgmMode\|\|"DAILY"`, `masterVolume={0.4}`, `isMuted={bgmMuted}` | 비시각 | 없음 |
| 3 | 캐릭터 | `CharacterDisplay` (공용) P:705-721 | `activeHeroine` 있을 때만. 래퍼 `absolute inset-0 z-0` | z-0 | `portrait={isMobile}` (상반신 크롭, 아래 요소표 참조) |
| 3.5 | 모바일 탭-진행 레이어 | `TheaterDialogueBox` 내부 `div.absolute.inset-0.z-10` D:246-256 | `mobile && !branchInlineActive` | z-10 | **모바일 전용** |
| 4 | 상단 HUD | 데스크톱: P:746-874 인라인 / 모바일: `TheaterMobileTopBar` P:734 | 항상 | `absolute top-0 inset-x-0 z-20` | **분기**(`isMobile`) |
| 5 | 대사창 | `TheaterDialogueBox` P:887 (motion.div 래퍼로 씬마다 key 교체, `AnimatePresence mode="wait"`, P:878-924) | `displayedScene` 있을 때 | `absolute bottom-0 inset-x-0 z-30` D:258 | 컨트롤 행·패딩·글자 크기 분기 |
| 6a | 전체 로더 | `TheaterCinematicLoader` P:929 | `(loadingNext\|\|chapterEnding) && !displayedScene` | `fixed inset-0 z-[60]` | 없음 |
| 6b | 미니 로더 알약 | P:939-953 | `loadingNext && displayedScene` | `absolute top-20 left-1/2 z-[55]` | 없음 |
| 7a | 분기 모달 | `TheaterBranchModal` P:959 | `branchModalData` | MINOR=인라인 `absolute inset-x-0 bottom-0 z-[80]`; 그 외 `fixed inset-0 z-[110]` | 없음 |
| 7b | 챕터 리포트 | `TheaterChapterReportModal` P:990 | `chapterReport` | `fixed inset-0 z-[120]` | 없음 [미확인: 반응형 세부] |
| 7c | 씬 기록 패널 | `TheaterSceneHistoryPanel` P:1001 | `historyOpen` | `fixed inset-0 z-[70]` 중앙 모달 max-w-3xl | 없음 |
| 7d | 감독 명령 패널 | `TheaterDirectorCommandPanel` P:1015 | `commandOpen` | `fixed inset-0 z-50`, 좌측 슬라이드 max-w-md | 없음(풀폭 max-w-md) |
| 7e | 다이어리 패널 | `TheaterDiaryPanel` P:1034 | `diaryOpen` | `fixed inset-0 z-50 justify-end`, 우측 슬라이드 max-w-md | 없음 |
| 7f | 세이브/로드 | `TheaterSaveLoadPanel` P:1048 | `saveLoadOpen` | `fixed inset-0 z-[110]` 중앙 모달 max-w-xl | 없음 |
| 8 | 모바일 시트 3종 | `TheaterMenuSheet` / `TheaterAffinitySheet` / `TheaterPlaybackSheet` P:1065-1085 (`components/mobile/BottomSheet` 사용, zIndex=70) | `isMobile`일 때만 마운트, 각 `open` 상태 | 하단 시트 | **모바일 전용** |
| 9 | 토스트 | P:1093-1108 | `toast` (4초 후 소멸, P:156) | `fixed top-10 left-1/2 z-[130]` | 없음 |

참고: 분기 MINOR 인라인 모달은 `absolute`라 루트 안 하단에 뜨고(z-80), 이때 대사창 본체는 `opacity .18 / blur(3px) / scale .97 / y 8 / pointerEvents none`으로 흐려진다(D:262-275).
라우트 `/theater/:roomId/intermission`, `/theater/:roomId/ending`은 별도 페이지(App.jsx:160,168). 이 화면에서 `navigate`로 진입(P:194, 279, 541-548).

---

## 2. 요소별 표

### 2-1. 배경
| 항목 | 위치 | 설명 |
|---|---|---|
| 정적 배경 | P:687, `components/BackgroundDisplay.jsx` | V1 규칙 경로 `/backgrounds/{slug}/bg_{location}_{time}.png` (BackgroundDisplay:27-32). 극장은 `worldId/locationKey/dayPart` 대신 V1 enum(`location`,`time`)을 넘긴다. |
| 동적 배경 | P:691 | `dynamicBackgroundUrl={null}` 고정 — 극장은 AI 생성 배경 미사용. |
| 전환 | BackgroundDisplay:131-134 | 불투명도 1.2초 크로스페이드. 켄번즈(60초 scale)는 `enableKenBurns` 옵션이며 극장은 안 넘김(기본 false). |
| 폴백 | BackgroundDisplay:139 | 이미지 없으면 `bg-gradient-to-b from-gray-800 to-gray-950`. |

### 2-2. 캐릭터 스프라이트
| 항목 | 위치 | 설명 |
|---|---|---|
| **동시 표시 방식** | P:705-721 | **`CharacterDisplay` 1개만 마운트.** `key={activeHeroine.characterSlug}`라 화자가 바뀌면 컴포넌트가 교체된다. NPC 2인 모드(`npcSpeaker`)는 `null` 고정이라 극장에서 안 쓰인다(P:716-717). |
| 활성 히로인 결정 | P:617-629 | 우선순위: ① `scene.heroineId` ② `currentBatch.speakerHeroineId` ③ `heroines[0]`. 호감도 최상위(`leadHeroine`, P:631)는 배경 슬러그 폴백과 HUD에만 쓰인다. |
| 화자 강조 | P:639-640, 708-710 | 히로인이 말할 때만 `emotion`/`expressionImageUrl` 반영. 말하지 않으면(나레이션·유저 대사) `emotion="NEUTRAL"`, 표정 URL null. 같은 스프라이트가 계속 서 있고 "화자 아닌 캐릭터를 어둡게" 같은 처리는 **없다**(2인 이상 동시 노출 자체가 없음). |
| 감정 | `CharacterDisplay.jsx:211, 232-246` | `EMOTION_ANIM[emotion]`의 punch 후 idle 애니메이션, `GlowLayer`, `EmotionParticles`. 감정 변경 시 punch. |
| 표정 이미지 | P:708, CharacterDisplay:213-215 | 서버가 준 `expressionImageUrl`이 `{assetDir}/default_` 로 시작할 때만 사용, 아니면 `resolveCharacterImage(slug,outfit,emotion)`. onError 시 폴백 체인. |
| 의상 | P:711 | `scene.outfit \|\| activeHeroine.defaultOutfit \|\| "MAID"`. |
| 전환 | CharacterDisplay:292-299 | 스프라이트 이미지 key 변경 시 `AnimatePresence mode="popLayout"` 0.5초 크로스페이드, 무대 전체는 0.45초 페이드. 상시 부유 `y 0→-8` 6초 루프. |
| 레이아웃 | CharacterDisplay:297 | `max-w-4xl`, 이미지 `h-[85%] md:h-[90%] object-contain`, 데스크톱 `pb-20 md:pb-28`. |
| 모바일 | CharacterDisplay:285-290 | `portrait`: `translateY(-14%) scale(1.5)`, `transform-origin: center 18%`, `pb-0`(상반신 크롭). 주석에 "기기에서 눈으로 미세조정 권장" 있음. |
| 이전 보기 시 | P:574-594 | `historyViewIndex`가 있으면 과거 씬 데이터로 `displayedScene`을 대체 → 배경·스프라이트도 그 씬 기준으로 바뀐다. |

### 2-3. 대사창 (`TheaterDialogueBox`)
| 항목 | 위치 | 설명 |
|---|---|---|
| 구성 순서 | D:179-214, 308-363 | 위에서 아래로 ① 나레이션(세리프, 흰색) ② 주인공 속마음(보라 좌측 선 + 「」 이탤릭, 나레이션 타이핑이 끝난 뒤에만 표시 D:325) ③ 대사 말풍선. 히로인 속내(`heroineInner`)는 UI에 노출하지 않는다(D:199 주석). |
| 화자 구분 | D:223-233, 389-441 | `speakerType` `AVATAR`/`HEROINE`(없으면 `speakerName`을 `avatarName`과 비교). 유저 대사: 우측 정렬, cyan 말풍선. 히로인 대사: 좌측 정렬, amber 말풍선 + `"` `"` 따옴표. 화자 이름은 말풍선 위 `text-xs font-bold`. |
| 나레이션 전용 씬 | D:354 | `scene.dialogue`가 없으면 대사 라인 미렌더, 나레이션/속마음만 표시. 별도 "나레이션 박스"나 화자명 라벨은 없음. |
| 타이핑 | D:60-127 | `useSequentialTypewriter`: 파트(narration→inner→dialogue)를 순서대로 `setInterval`로 1글자씩. 5글자마다 `sfx.typewriter()`. 속도 ms/글자: SLOW 55 / NORMAL 35 / FAST 20 (D:43). 커서 `TypingCursor`(2px 막대 깜빡임, D:725). |
| 스킵 | D:117-124, 369 | 타이핑 중 다음 버튼은 "건너뛰기"(`skipAll`)로 전환, 완료 후 "다음". 모바일은 무대 영역 탭이 같은 동작(D:246-256). |
| 자동 진행 | P:345-368, D:46 | 타이핑 완료(`typingDone`) 후 SLOW 6500 / NORMAL 4500 / FAST 2500 ms 뒤 `nextScene()`. **일시정지 조건**: `loadingNext`, `chapterEnding`, 챕터 리포트·분기 모달·기록 패널·명령/다이어리/세이브 패널·모바일 시트 3종이 열려 있을 때, 이전 보기 중. (주의: D:46에도 같은 상수가 중복 선언돼 있으나 D에서는 안 쓰임. 실제 사용은 P:58.) |
| 재생 설정 | P:374-383, D:469-484 | 속도 3단(느림/보통/빠름) 세그먼트 + 자동/수동 토글. 변경 시 `updatePlaySettings(roomId,{autoPlayEnabled,playSpeed})` 서버 저장(실패 무시 `catch {}`). 초기값은 `roomInfo.playSettings`(P:199-202). |
| 이전/다음 | P:389-436, D:628-708 | 이전: 배치 내 → `goToBatchScene`, 배치 첫 씬이면 `GET /theater/rooms/{id}/scene-history/recent?count=20`로 과거 씬 불러 `historyViewIndex` 이동(P:406). 다음: 이전 보기 중이면 한 칸씩 라이브 복귀. |
| 진행도 | D:458-530, 554-579 | 데스크톱: 도트 + `n/total` 알약. 모바일: 같은 도트 알약(h-9). |
| 치수 | D:258-307 | 래퍼 패딩 데스크톱 `p-4 md:p-6`, 모바일 `p-3 pb-safe-3`. 내부 `max-w-5xl mx-auto`. 박스 `rounded-2xl bg-black/75 backdrop-blur-md border border-white/10 shadow-2xl`, **minHeight 데스크톱 200px / 모바일 160px, maxHeight 데스크톱 40vh / 모바일 52vh**, 내부 스크롤 영역 `max-h-[38vh]`(데스크톱) / `max-h-[48vh]`(모바일), 패딩 `p-5 md:p-6` / `p-4`. |
| 글자 크기 | D:313, 340, 406, 428 | 나레이션: 데스크톱 `text-[15px] md:text-base`(=16px), 모바일 `text-[17px]`. 속마음: 데스크톱 `text-sm`(14px), 모바일 `text-[15px]`. 대사: 데스크톱 `text-base md:text-lg`(=18px), 모바일 `text-[17px]`. 화자명 `text-xs`. 나레이션·속마음 폰트 `'Noto Serif KR'`, 대사 `'Noto Sans KR'`(인라인 style). |
| 방어 처리 | D:174-177 | `sanitizeScene(rawScene, knownNames)`으로 `이름: ` 접두 제거. |

### 2-4. 유저 개입
| 항목 | 위치 | 설명 |
|---|---|---|
| 감독 명령 버튼 | D:642-681 | 대사창 하단 바 가운데. "감독 명령" + Megaphone 아이콘. 배치 마지막 씬 + 타이핑 완료 + 모달 전무일 때 호박색 펄스(P:599-614). |
| 감독 명령 패널 | `TheaterDirectorCommandPanel.jsx` (일부 독해) | 좌측 슬라이드. 제목 "감독 명령어", 부제 "Director Commands · 환경에 손길을 더하다"(:246-248). textarea placeholder "이 순간, 무대에 무엇을 더할까?"(:274), 최대 300자(:210), 버튼 "1 에너지로 발동"(:318), 검증 3단계 연출 "안전 검증 → 명령어 분류 → 무대에 배치"(:335-337, 350ms씩), 결과 문구 "다음 배치에 반영됩니다" / "이 명령어는 사용할 수 없습니다"(:401-402), 좋은 예시 5 · 나쁜 예시 3(:62-73), 기록 목록. 에너지 부족 시 "에너지 부족"(:283), 한 배치당 1회(:285). 에너지는 `roomInfo.energy`에서 받고 발동 시 낙관적으로 -1(P:1020-1026). |
| 난입(INTERVENTION) | `TheaterDiaryPanel.jsx:72` | 화면에서 **난입을 시작하는 UI는 찾지 못했다.** 다이어리 노트 타입 라벨 "난입"(`INTERVENTION`)이 읽기 전용으로만 존재한다. 난입 트리거 UI는 [미확인](다른 컴포넌트·전체 grep은 `난입|intrude|Intrusion` 결과 Diary·DirectorNotePanel 주석뿐). |
| 자유 텍스트 입력 | 없음 | 대사창에 일반 채팅 입력란이 없다. 유저 입력 통로는 감독 명령 패널의 textarea 하나뿐(환경 이벤트 한정, 캐릭터 직접 조작·호감도·성격 변경은 거부). 유저(아바타) 대사는 서버가 생성해 씬으로 내려오는 것을 보여줄 뿐이다(D:394-413). |

### 2-5. 선택지·분기 (`TheaterBranchModal`)
| 항목 | 위치 | 설명 |
|---|---|---|
| 4종 레벨 | BranchModal:27-48 | `LOCATION` "오늘, 어디로 향할까?" / `MINOR` "작은 선택" / `MAJOR` "큰 선택" / `CLIMAX` "결정적 순간". |
| MINOR(인라인) | BranchModal:124-205 | 대사창 위 슬라이드업, 2열 그리드(sm 이상), 상단 알약 "Choose · 작은 선택", 맥락 나레이션, 하단 "나중에 결정"(취소 가능, 취소하면 `setBranchModalData(null)`만 하고 이후 진행은 [미확인]). |
| MAJOR/CLIMAX/LOCATION(전체 화면) | BranchModal:208-310 | `fixed inset-0 z-[110]` 레벨별 그라디언트 배경, 제목 `text-3xl`, 맥락 나레이션 `text-lg`. CLIMAX는 25개 파티클. LOCATION은 2열 그리드 + 히로인 썸네일/호감도. |
| 카드 | BranchModal:312-517 (일부 독해) | 잠금(`unlocked=false`) 시 자물쇠, 스탯 게이트 진척도 바(`STAT_LABEL_KO` 매력/입담/담력/지성/감수성), 톤 색(normal/affection/bold/witty/introspective). |
| 스탯 전달 | P:969-973 | `roomInfo.avatar.stats`를 `currentStats`로 전달. |
| 흐름 | P:234-272, 300-329, 456-526 | 배치 마지막 씬에서 다음 → `onBranchReady`(prefetch된 promise 사용) → 모달. 확정은 `confirmBranchChoice`. 실패 시 토스트 + 1회 재조회 + 복구. |

### 2-6. 상태 표시(호감도·스탯)
| 항목 | 위치 | 설명 |
|---|---|---|
| 리드 히로인 호감도 | D:533-543 | 데스크톱 대사창 상단 우측 알약: ♥ 이름(최대 80px 말줄임) 숫자. `leadHeroine`=호감도 최상위(P:631). 모바일은 시트로 이동. |
| 멀티 히로인 명단 | P:813-873 | 데스크톱, 히로인이 2명 이상일 때만 우측 상단 세로 알약 목록: 썸네일 5×5(`w-5 h-5`), 이름 `text-[10px]`, ♥ + 호감도 `text-[9px]`, `confirmedMain`이면 Crown. 활성 히로인은 보라 글로우 펄스(2.4초 루프). |
| 모바일 호감도 시트 | `TheaterAffinitySheet.jsx` | 하트 버튼(히로인 2명 이상, TopBar) → 바텀시트 "히로인 · 호감도", 행: 썸네일 44px, 이름, ♥ 숫자. |
| Act/Chapter 진행 | P:79-94, 767, TopBar | 배지 "세계관 · Act N" + Chapter 도트(`ActProgressDots`, 총 `actTotalChapters`||5). 이전 보기 중엔 "이전 보기"(데스크톱)/"이전"(모바일). |
| 유저 스탯 5축 | 분기 모달 진척도 바 외 | 상시 표시되는 스탯 HUD는 **없음**. 스탯은 분기 카드 진척도로만 노출 [확인: 플레이 화면에 별도 스탯 패널 없음]. |
| 에너지 | P:1019 | 화면 상시 표시 없음. 감독 명령 패널 안에서만 판정(`energy<1` → "에너지 부족"). |

### 2-7. 씬 기록(히스토리)
| 항목 | 위치 | 설명 |
|---|---|---|
| 열기 | D:503-510 / 모바일 메뉴 시트 | 데스크톱 컨트롤 바 "기록" 버튼, 모바일은 메뉴 시트 "대화 기록". |
| 패널 | `TheaterSceneHistoryPanel.jsx` (일부 독해) | 중앙 모달 z-[70], Act/Chapter 선택 칩, `GET /theater/rooms/{id}/scene-history/chapter/{act}/{chapter}`, 씬 카드(나레이션·속마음·대사 말풍선 cyan/amber). 빈 상태 "이 Chapter에 기록된 씬이 없습니다.", 푸터 "Act N · Chapter N · N개 씬". |
| 인플레이스 되감기 | P:389-436 | 패널과 별개로 이전/다음 버튼으로 과거 씬을 화면(배경·스프라이트 포함)에 재생. |

### 2-8. 세이브·로드
| 항목 | 위치 | 설명 |
|---|---|---|
| 진입 | P:799-807 (데스크톱 HUD 알약, "저장 · 불러오기") / 모바일 메뉴 시트 | 첫 5.5초 라벨 자동 노출(P:136-140) 후 hover 시만. |
| 패널 | `TheaterSaveLoadPanel.jsx` (일부 독해) | 중앙 모달 z-[110] max-w-xl. 제목 "이야기 저장"/"이야기 불러오기", 모드 토글 "저장"/"불러오기". 슬롯 카드: "Quick"(수동 저장 불가) 또는 "Slot N", 빈 슬롯 "빈 슬롯 — 저장하려면 탭하세요" / "저장된 데이터 없음", 정보 "Act N · Chapter N" + 미리보기. 슬롯 개수 [미확인](서버 응답 목록 길이). |
| 로드 | SaveLoad:66-80, P:1052-1056 | `window.confirm("현재 진행을 덮어쓰고 이 슬롯으로 로드하시겠습니까?")` → 성공 시 **`window.location.reload()`**. 저장/로드 실패는 `console.error` + 효과음뿐 **화면 문구 없음**(SaveLoad:57-60, 74-77). |

### 2-9. 일기·노트
| 항목 | 위치 | 설명 |
|---|---|---|
| 다이어리 | `TheaterDiaryPanel.jsx`, P:790-798 | 우측 슬라이드. 제목 "이야기 다이어리", 부제 "Story Diary · N개의 순간"/"축적되는 순간들". 자동 노트 5종: 결정적 순간(AUTO_MOMENT) / 선택의 갈림길(BRANCH_TAKEN) / 막간(INTERMISSION) / 한 막의 끝(CHAPTER_END) / 난입(INTERVENTION). Act별 접기, 새로고침 버튼. 빈 상태 "아직 기록된 순간이 없습니다" / "극이 진행되면서 결정적 순간들이 자동으로 이곳에 쌓여갑니다". |
| 감독 노트 패널(구) | `TheaterDirectorNotePanel.jsx` | **미사용(import 없음).** |

### 2-10. 챕터 리포트 · 인터미션 · 엔딩 진입
| 항목 | 위치 | 설명 |
|---|---|---|
| 챕터 리포트 | `TheaterChapterReportModal.jsx`, P:233, 989-997 | `finalizeChapter` 응답을 `onChapterEnd`로 받아 전체 화면 모달 `z-[120]`. 4단계 연출 INTRO→HEROINES→BADGES→READY(타이머 1.6초 + 히로인당 1초 ...). 내용: "Act N · Chapter N", "Chapter N의 흔적", "이번 이야기", "감상한 씬 N개", "내린 선택 N회", "Act N 진행도", "Act N 종료까지 N Chapter 남음" / "이 Chapter로 Act N 마무리", 히로인 호감도 카운트업, "리드", "역전!". |
| 닫기 버튼 문구 | ChapterReport:287-291 | `endingReady` → "엔딩 보기" / `leadsToIntermission` → "인터미션으로" / 그 외 "Chapter N+1 시작". |
| 이동 | P:537-568 | 엔딩 → `/theater/{id}/ending`, 인터미션 → `/theater/{id}/intermission`. 방 로드 시 `progress.endingReady`면 바로 엔딩으로 리다이렉트(P:193-196). 그 외엔 방 재조회 후 `resumeAfterChapter`. |

### 2-11. TTS · BGM
| 항목 | 위치 | 설명 |
|---|---|---|
| TTS | 없음 | 극장 파일 전체에서 `tts|speech` grep 결과 0건. ChatPage/ChatPageV2는 `useTtsPlayback`을 쓰지만 극장은 안 쓴다. |
| BGM | P:695-702 | `AudioEngine`(공용) 씬의 `bgmMode`/`location`/`time` 반영. `bgmMuted` 상태는 있으나 **`setBgmMuted`를 호출하는 UI가 없다**(P:111, `isMuted={bgmMuted}` 고정 false) → 극장 화면에는 음소거 버튼이 없다. |
| SFX | 전역 | `sfx.click/wooshLight/wooshDeep/pageTurn/typewriter/boom/chime/thud/locked/sparkle` 호출이 곳곳에 있음. |

### 2-12. 메뉴
| 항목 | 위치 | 설명 |
|---|---|---|
| 데스크톱 | P:746-810 | 상단 좌측: 뒤로(로비로) / 세계관·Act 배지 / 다이어리 알약 / 저장·불러오기 알약 / `HelpButton`. 대사창 컨트롤 바: 속도 / 자동·수동 / 기록. 대사창 하단: 이전 / 감독 명령 / 다음. |
| 모바일 | `TheaterMobileTopBar.jsx` | [뒤로 44px] [세계관·Act·도트 알약 h-11] [♥ 호감도(히로인 2명+)] [⋮ 메뉴]. 메뉴 시트(`TheaterMenuSheet`): 이야기 다이어리 / 저장·불러오기 / 대화 기록 / 도움말·문의 (각 min-h-52px). 재생 설정 시트(`TheaterPlaybackSheet`): 진행 속도 3단 / 자동 진행 토글(min-h-48px). 대사창 상단 slim 행: 진행도 도트 + 자동/수동(h-10) + ⚙(재생 설정). |
| 도움말 | `components/HelpButton` (공용) | 데스크톱 HUD, 모바일 메뉴 시트 안. |

### 2-13. 로딩(CinematicLoader)·오류
| 항목 | 위치 | 설명 |
|---|---|---|
| 방 로드 중 | P:660-662 | `TheaterCinematicLoader visible message="극장 준비 중…" variant="reel"` |
| 로더 구현 | `TheaterCinematicLoader.jsx` | `fixed inset-0 z-[60]`, 방사 그라디언트 `rgba(15,11,36,.85)→rgba(0,0,0,.95)` + blur 6px, 영사기 릴 SVG 88px 회전(3초) 또는 ink/minimal 변형, 문구 `text-sm tracking-[0.25em] uppercase font-light` 세리프, 점 3개. 마운트 시 `sfx.wooshDeep()`. |
| 첫 씬 대기 | P:928-935 | "다음 장면을 그리는 중…" (챕터 마감 중이면 "Chapter를 마무리하는 중…") |
| 씬 표시 중 다음 배치 대기 | P:939-953 | 상단 알약 "다음 장면 준비 중…" + 스피너. 다음 버튼은 "준비 중…" + 점 3개(D:701-702), 비활성. |
| 오류 | 5절 참조 | |

---

## 3. 채팅과의 공유 / 극장 전용

### 공유 (import 기준, 확인함)
| 컴포넌트 | 극장 | ChatPage.jsx | ChatPageV2.jsx |
|---|---|---|---|
| `BackgroundDisplay` | 사용(P:7) | 사용(:12) | 사용(:13) |
| `CharacterDisplay` | 사용(P:8) | 사용(:10) | 사용(:10) |
| `AudioEngine` | 사용(P:10) | 사용(:13) | 사용(:14) |
| `HelpButton` | 사용(P:9) | 사용(:53) | 사용(:11) |
| `useDeviceProfile` | 사용(P:24) | 사용(:49) | 사용(:67) |
| `sfx`, `framer-motion`, `lucide-react` | 사용 | [미확인] | [미확인] |
| `components/mobile/BottomSheet` | 모바일 시트에서 사용 | [미확인] | [미확인] |
| `DialogueBox`(공용) | **미사용** (극장은 자체 `TheaterDialogueBox`) | 사용(:11) | 사용(:12) |
| `useTtsPlayback` | **미사용** | 사용(:1) | 사용(:1) |

BackgroundDisplay는 극장에서 V1 방식(`location`+`time`+`characterSlug`)으로 호출한다. V2(스토리)가 쓰는 `worldId/locationKey/dayPart` 정적 경로와 켄번즈는 안 쓴다.

### 극장에만 있는 것
`TheaterDialogueBox`(자체 타자기·화자 말풍선·컨트롤 바), `TheaterCinematicLoader`, `TheaterSceneHistoryPanel`, `TheaterChapterReportModal`, `TheaterBranchModal`, `TheaterDirectorCommandPanel`, `TheaterDiaryPanel`, `TheaterSaveLoadPanel`, `TheaterMobileTopBar` + 시트 3종, `ActProgressDots`, `HudPillButton`(P:1123, 페이지 내부 정의), `useTheaterStream`. 미사용 파일: `TheaterDirectorNotePanel`. 생성 화면 `TheaterCreateFlow`(1,123줄)는 플레이 화면 밖이라 이번 조사 범위 외.

---

## 4. 상태와 스트리밍 갱신

개수(grep `useState(` / `useRef(`)
- `P`: useState 21(`HudPillButton` 내부 `hovered` 1 포함이면 21, 컴포넌트 본체만이면 20), useRef 4(`autoAdvanceTimerRef`, `toastTimerRef`, `branchRecoveredRef`, `locationBranchAttemptsRef`), useEffect 6.
- `D`: useState 3, useRef 1(`skipFlagRef`), useEffect 3.
- `H`: useState 4(`currentBatch`, `currentSceneIndex`, `loadingNext`, `chapterEnding`), useRef 4(`prefetchFiredRef`, `pendingFinalizeRef`, `initializedRef`, `prefetchedBranchRef`), useEffect 2.
- 기타: Command 7/0, Branch 2/0, ChapterReport 2/0, Diary 4/0, SaveLoad 4/0, History 6/0.

P의 상태 분류
- 데이터: `roomInfo`, `loadError`, `historicalScenes`, `historyViewIndex`, `chapterReport`, `branchModalData`
- 재생: `playSpeed`, `autoPlayEnabled`, `typingDone`
- 패널 열림: `historyOpen`, `commandOpen`, `diaryOpen`, `saveLoadOpen`, `mobileMenuOpen`, `affinityOpen`, `playbackOpen`
- 기타: `bgmMuted`(setter 호출처 없음), `locationBranchRequested`, `hudHintVisible`, `toast`

`useTheaterStream`이 하는 일 (SSE 아님, REST 배치)
| 호출 | 갱신 | 위치 |
|---|---|---|
| `requestNextBatch(roomId)` | `currentBatch`, `currentSceneIndex=0`, `loadingNext` on/off | H:58-83 |
| 마운트 시 자동 1회 | `autoStart && !initializedRef` | H:86-90 |
| `fetchSceneBranch` (prefetch) | `prefetchedBranchRef`(promise 보관) | H:96-124 |
| `nextScene()` 비마지막 씬 | `currentSceneIndex+1`, 70% 지점에서 `triggerPrefetch(roomId)` 1회 | H:165-187 |
| `nextScene()` 마지막 씬 | `notifyBatchConsumed` → 분기 신호 있으면 `onBranchReady(signal, prefetchPromise)`, 챕터 종료면 `runFinalize` → `finalizeChapter` → `onChapterEnd(report)`, 아니면 `loadNextBatch` | H:189-212 |
| 실패 처리 | `UNPAID_BATCH`→ 1회 자기치유, `CHAPTER_ALREADY_FINALIZED`→ 리포트 없이 성공 처리, finalize 실패→ `pendingFinalizeRef`로 다음 클릭에서 finalize만 재시도, `LOCATION_CHOICE_REQUIRED`→ 조용히 무시 | H:73-79, 141-162, 214-233 |
| 반환 | `currentScene = currentBatch.scenes[currentSceneIndex]` 씬 1개 | H:261 |

씬(`currentScene`) 필드로 읽히는 것(P:577-590, D:23): narration, protagonistInner/innerNarration, dialogue, speakerType, speakerName, emotion, expressionId, expressionImageUrl, location, time(timeOfDay), outfit, bgmMode, heroineId. 이 필드들이 화면의 배경·BGM·스프라이트·대사창을 직접 결정한다. 씬마다 배경이 바뀌는 방식이 아니라 **씬 레코드가 location/time/bgm/outfit을 각자 갖는다.**

---

## 5. 대기·오류 때 화면에 나오는 문구 (원문)

| 상황 | 화면 | 출처 |
|---|---|---|
| 방 정보 로드 실패 | 전체 화면 `bg-slate-950` 중앙, 붉은 글 `방 정보를 불러오지 못했습니다.`(서버 `message` 있으면 그 문구) + 버튼 `로비로`. 재시도 버튼 없음 | P:204, 646-657 |
| 방 로드 중 | 풀스크린 로더 `극장 준비 중…` | P:661 |
| 첫 배치 대기(씬 없음) | 풀스크린 로더 `다음 장면을 그리는 중…` | P:931 |
| 챕터 마감 중(씬 없음) | 로더 `Chapter를 마무리하는 중…` | P:931 |
| 씬이 있고 다음 배치 대기 | 상단 알약 `다음 장면 준비 중…` / 다음 버튼 `준비 중` + 점 3개 | P:951, D:702 |
| 배치·마감 일반 오류 | 토스트(빨강, 4초) 서버 `message`, 없으면 `진행 중 문제가 생겼어요. '다음'을 다시 눌러 주세요.` | P:286 |
| 엔딩 지점 도달 신호 `ENDING_READY` | 문구 없이 `/theater/{id}/ending`으로 이동 | P:278-280 |
| 분기 조회/확정 실패 | 토스트 서버 `message`, 없으면 `분기를 불러오지 못했습니다. 잠시 후 다시 시도해주세요.` | P:69, 321, 496 |
| 분기 복구 최종 실패 | 모달 닫고 배치 재로드(토스트만) | P:265-270, 499-503 |
| 씬 기록 패널 오류 | `기록을 불러오지 못했습니다.` | History:51-53 |
| 감독 명령 실패 | 결과 박스 `이 명령어는 사용할 수 없습니다` + 서버 message 또는 `명령어 발동에 실패했습니다.` | Command:186, 402 |
| 감독 명령 기록 오류 | `기록을 불러오지 못했습니다.` | Command:124 |
| 다이어리 오류 | `error` 문자열을 붉은 글로(구체 문구 [미확인]) | Diary:269 근처 |
| 세이브/로드 오류 | **화면 문구 없음**(console.error + 효과음) | SaveLoad:57-60, 74-77 |
| 세이브 불러오기 확인 | 브라우저 기본 `window.confirm("현재 진행을 덮어쓰고 이 슬롯으로 로드하시겠습니까?")` | SaveLoad:67 |
| 재생 설정 저장 실패 | 무시(문구 없음) | P:376, 382 |
| 이전 씬 없음 | 무시(`console.debug`) | P:420 |
| 네트워크 단절 등 | 별도 오프라인/재연결 UI 없음 [미확인: axios 인터셉터 쪽은 안 읽음] |

토스트 스타일: `fixed top-10 left-1/2 z-[130] px-5 py-3 rounded-full`, 에러 `bg-red-900/85 border-red-500/50 text-red-100`, 정보 `bg-indigo-900/85`, `text-sm font-medium`, `role="status" aria-live="polite"`(P:1093-1108). 인라인 주석에 "ChatPageV2의 기존 패턴" 이라고 적혀 있어 채팅 쪽과 같은 형태.

---

## 6. 스타일 체계

토큰 사용 개수 (극장 파일 16개 전수 grep)
| 항목 | 개수 | 비고 |
|---|---|---|
| `lobby.` 토큰 | **0** | |
| `aurora-` 클래스 | **0** | `aurora-lobby.css`는 `index.css:2`에서 로드되지만 극장은 안 씀 |
| `mode-theater` | 실제 클래스 사용 **0**, **주석 3건**(D:449, 611, 694) | 주석에는 "mode-theater 토큰"이라 쓰지만 코드는 `violet-*`/`indigo-*`/`purple-*` 원시 Tailwind 팔레트를 직접 쓴다. `tailwind.config.js:14-17`에 `mode-theater-*` safelist는 있으나(로비 Doorway/Portal 등용) 극장 플레이 화면은 안 씀 |
| `var(--…)` CSS 변수 | **0** | |

색 방식: 전부 Tailwind 원시 팔레트(`slate/violet/indigo/purple/cyan/amber/emerald/rose/white/black`) + 불투명도 + 인라인 `rgba(...)`.
- 인라인 rgba 개수: P 5, D 15, CinematicLoader 12, BranchModal 1, ChapterReport 1, History 5, SaveLoad 2, Diary/Command 각 1.
- 하드코딩 hex: P `#4c1d95`(히로인 썸네일 폴백 배경, P:850), AffinitySheet 동일 `#4c1d95` 등 (파일당 1건씩).
- 대표 하드코딩: 속마음 좌측 라인 `rgba(167,139,250,…)` 그라디언트(D:336), 호박색 펄스 `rgba(251,191,36,…)`(D:651), 활성 히로인 글로우 `rgba(167,139,250,…)`(P:826), 로더 배경 `radial-gradient(… rgba(15,11,36,0.85) … rgba(0,0,0,0.95))`(Loader:38), 다음 버튼 `from-indigo-500 via-violet-500 to-purple-500`(D:695), 루트 `bg-slate-950`(P:683), 패널 배경 `bg-slate-900/95`.
- 화자 색 체계: 유저 cyan(`bg-cyan-500/15 border-cyan-400/30`), 히로인 amber(`bg-amber-500/10 border-amber-400/30`), 속마음 violet, 자동 진행 활성 emerald, 호감도 rose, 감독 명령 amber 펄스.

글자 크기(실측)
- HUD 알약: 세계관명 `text-xs`(12px), 호감도 이름 `text-[10px]`, 숫자 `text-[9px]`, 다이어리/저장 라벨 `text-[11px]`.
- 대사창 컨트롤 바: 속도·자동·기록 `text-[10px]`, 진행도 숫자 `text-[10px]`.
- 대사창 본문: 4항 참조(15~18px). 이전/감독 명령 버튼 `text-xs`(12px), 다음 버튼 데스크톱 `text-sm`(14px) / 모바일 `text-base`(16px).
- 패널류 소문자 라벨 다수가 `text-[9px]`~`text-[11px]`(예: Command 가이드 제목 `text-[11px]`, 배지 `text-[9px]/[10px]`).
- 터치 타깃: 모바일 상단 버튼 `w-11 h-11`(44px), 모바일 자동 `h-10`, ⚙ `w-10 h-10`. 데스크톱 HUD 알약 `h-9`, 컨트롤 바 알약은 `py-1`(약 24px 높이) — 데스크톱 기준이라 모바일에서는 TopRow로 대체됨.

기타 관찰
- 모바일 분기 기준: `useDeviceProfile`, 폭 767 이하(`MOBILE_MAX_WIDTH`, hooks/useDeviceProfile.js:21). 안전영역: `pt-safe-2`, `pb-safe-3`(index.css:96-105).
- 한 화면에 z-index가 `0/10/20/30/50/55/60/70/80/110/120/130`으로 12단계. 패널 z-50(명령/다이어리)이 대사창 z-30·로더 z-60보다 아래, 기록 z-70, 세이브 z-110 등 일관된 규칙 없이 파일마다 따로 정함.
- 데스크톱에서 같은 정보(리드 호감도)가 HUD 우측 명단과 대사창 상단 두 곳에 중복된다.
- 상태 `bgmMuted` 변경 UI 없음, `TheaterDirectorNotePanel` 미사용 — 정리 후보.
