# 채팅 화면 상태 전이·모션·소리 실측 ("지금" 열)

대상: 운영 FE 스냅샷 `scratchpad\fe\src` (framer-motion ^12.29.2). 코드에서 읽은 값만 적었다. 못 찾은 것은 [미확인], 코드 읽기로 추론한 것은 [추론](브라우저 실측 아님).
약칭: CD=components/CharacterDisplay.jsx, DB=components/DialogueBox.jsx, BG=components/BackgroundDisplay.jsx, SIS=components/SceneIllustrationStage.jsx, CP1=pages/ChatPage.jsx(자유), CP2=pages/ChatPageV2.jsx(스토리). 소리는 `utils/sfx`의 `sfx.*`(L1~L14 효과음)이며, AudioEngine의 BGM/앰비언스/문소리는 별도 표기.

## 0. 공통 전제
- `App.jsx:67` `<MotionConfig reducedMotion="user">`. framer 기본 동작상 OS "동작 줄이기" 시 transform·layout 애니메이션만 꺼지고 opacity·색은 계속 움직인다.
- CP1·CP2는 거의 복제본이다(모달·토스트·패널 JSX 동일). 줄 번호는 CP1 기준, CP2는 대응 위치를 병기.
- 공용 토큰·variants 파일은 없다. 값은 컴포넌트마다 인라인.
- 채팅 페이지가 import하지 않는 `story-v2/StoryV2ActionBar·BottomBar·DialogueOptions·Header·SceneCard·RoomCard·NotificationPanel`, `DirectorInterlude`는 죽은 코드(선택지·액션바는 DB 안으로 통합됨). 표에서 제외.
- **타자기 효과음 `sfx.typewriter`는 DB에서 호출하지 않는다**(DirectorInterlude에서만, 죽은 코드).

## 1. 전이 표

### A. 입장·인트로
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| A1 | 새 방 입장: 로딩 화면 → 문(인트로) 화면 | `introStep='door'` (startIntroSequence) | `EntryPreparation`(로딩)에서 `EntryExperience`(포털 렌더 전면 오버레이)로 교체. 포털 아치 `lucid-arch-arrive`(opacity 0→1, translate(-50%,-46%)→-50%, scale .9→1), 중앙 타이틀 `lucid-title-arrive`(opacity, translateY 13→0), 솔기·궤도 opacity 페이드, 먼지 18개 `lucid-dust-arrive`(translateY 30→-20) | 아치 1.8s cubic-bezier(.22,1,.36,1); 타이틀 1.5s 같은 곡선 .25s 지연; 솔기 2.5s ease; 궤도 2s ease(.2s 지연); 먼지 2.8s ease-out forwards. 영상(videoSrc)이 있으면 영상 재생, 폴백 타이머: 영상 시작 전 3.5s·후 45s에 실패 처리. 영상 없으면 2.8s 후 presentationDone | `sfx.wooshDeep()` (introStep==='door' 시 1회) | 로딩→문 교체는 즉시 | EntryExperience.css, EntryExperience.jsx:57~70 / CP1:962~966 / CP2:1214~1218 |
| A2 | 문 대기 중 상태 점 | presentationDone && !ready | 상태 점 `lucid-ready-breathe` opacity .4↔1 | 1.8s ease-in-out **infinite** | 없음 | - | EntryExperience.css `.lucid-entry__status-dot` |
| A3 | 문 열림(reveal) → 첫 장면 | `canRevealEntry` 참(연출 끝 && 첫 장면 준비) | root opacity→0, 포털 scale 6 + opacity .3, 중앙 translateY(-8px)+opacity 0, 푸터 opacity 0. 720ms 뒤 onComplete → `introStep='none'` → 오버레이 언마운트, DialogueBox 마운트 | root `opacity .62s ease .1s`, 포털 `transform .85s cubic-bezier(.45,0,.4,1), opacity .7s ease`, 중앙 `opacity .3s, transform .65s`, 푸터 `opacity .2s`; 완료 타이머 720ms | 없음. BGM은 이 직후 `setIsBgmPlaying(true)`로 시작 | 전이 | EntryExperience.jsx:90~97 / CP1:953~960 |
| A4 | 대사창 최초 등장 | `introStep==='none'`로 DialogueBox 마운트 | 메인 패널 y 50→0, opacity 0→1 (마운트 1회) | transition 미지정(framer 기본) | 없음 | 전이 | DB:713~716 |
| A5 | 동작 줄이기 시 문 | `useReducedMotion()` | 영상 사용 안 함, 연출 160ms, reveal 완료 180ms, CSS `animation/transition:none`, root opacity .16s | 160/180ms, .16s ease | wooshDeep은 그대로 | - | EntryExperience.jsx:31,57,95, CSS `--reduced`·`@media(prefers-reduced-motion)` |
| A6 | 기존 방 재입장(이력 있음) | 방 init 완료 | 인트로 없이 로딩→화면. 대사창 등장은 A4 | A4 | 없음 | 로딩→화면 교체 즉시 | CP1:2583~2585 [introStep 분기 세부 미확인] |

### B. 대사·나레이션
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| B1 | 대사 글자 타이핑 | `presentationKey`/`fullText` 변경 | `setInterval`로 `displayedText`를 한 글자씩 늘림. **캐럿 없음**. 이벤트(시스템) 씬은 serif italic xl | 일반 30ms/글자, 이벤트 씬 50ms/글자. 보이스 준비 중(`voicePending`)이면 텍스트를 비우고 대기 | 없음 | 동작 줄이기=즉시 전체 표시 | DB:431~459 (reduceMotion:437) |
| B2 | 타이핑 중 탭 → 한 번에 읽기 | 대사창 클릭 / "한 번에 읽기" 버튼 | 텍스트가 즉시 전체로 교체 | - | 없음 | 즉시 | DB:480~488 |
| B3 | 대사 넘김(다음 씬) | 전체 표시 후 대사창 클릭/"다음 대사" → `onNextScene` | currentScene 교체 → 텍스트를 애니메이션 없이 비우고 B1 재시작. 대사 컨테이너(`dialogue-view`)는 `initial={false}`, exit 없음. "다음 대사" 버튼은 조건부 mount/unmount | 즉시 | `sfx.pageTurn()` (L9, vol .25) | 즉시 | DB:489~491, 840~847 / CP1 handleNextScene:2303 · CP2:3265 |
| B4 | 화자 교체(이름표) | `displaySpeakerName` 변경 | 이름표 key 교체: 나가는 쪽 opacity 0, y +4, scale .95 → 들어오는 쪽 opacity 0→1, y -4→0, scale .95→1 | `AnimatePresence mode="wait"`, duration 0.3 (이징 미지정) | 없음 | 전이 | DB:733~749 |
| B5 | 나레이션 줄 등장/교체 | `scene.narration` 변경(대사 탭) | key=narration. 들어옴 opacity 0→1, y 5→0, 나감 opacity 0 | `mode="wait"`, transition 미지정 | 없음 | 전이 | DB:762~774 |
| B6 | 나레이션(화자 없음) ↔ 대사(화자 있음) | scene.speaker 유무 | 이름표는 B4. 스프라이트: V1은 `characterSlug`가 항상 있어 유지. **V2는 `characterSlug`가 null이면 스프라이트 무대 전체가 사라짐**(opacity 1→0, key `char-stage`) | 무대 페이드 0.45s easeOut | 없음 | 스프라이트=전이 / 텍스트=즉시 | CD:253~259 / CP2:3556 |
| B7 | 이벤트(시스템) 씬 진입 | `isEventScene` | 이름표 영역 제거(즉시), 대사 영역에 Sparkles 아이콘 scale 0→1, 패널에 `--event` 클래스(스타일만), V2는 `SystemTurnCue`("당신의 차례") opacity 0→1·y 6→0 + 점 pulse | 아이콘 transition 미지정; Cue 0.35s easeOut; 점 `scale [1,1.5,1], opacity [.5,1,.5]` 1.6s easeInOut **infinite** | 없음 | 아이콘·Cue=전이, 이름표 제거=즉시 | DB:205~229, 713~728, 787~789 |
| B8 | 마지막 씬 표시 후 입력 폼 | `!hasNextScene && !awaitingFinalResult` | 입력 영역 래퍼 opacity 0→1 (마운트 시) | transition 미지정 | 없음 | 전이(페이드만) | DB:896~897 |
| B9 | 서버 최종결과 대기 | `awaitingFinalResult` | 점 3개 `scale [1,1.4,1], opacity [.3,.7,.3]` | 1.2s **infinite**, delay 0/.2/.4 | 없음 | mount 시 opacity 페이드 | DB:850~868 |
| B10 | 보이스 준비 중 문구 | `voicePending` | 텍스트 `animate-pulse`(Tailwind 2s) | **infinite** | 없음 | 문구 교체 즉시 | DB:793 |

### C. 유저가 보냄 → 응답 대기 → 첫 장면
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| C1 | 보내기(제출) | 폼 submit → `onSend` | 입력창 비움. `setIsTyping(true)`, `setCurrentScene(null)` → 대사·이름표·나레이션이 **즉시 사라지고** 로더로 교체. 유저 말풍선 없음. 스프라이트·배경 유지 | 즉시. 보내기 버튼 `active:scale-95 transition`(Tailwind 150ms) | 자유 채팅·V2 메시지 전송은 소리 없음. **V2 액션(다음 장면·시간 넘기기·이동)만 `sfx.click()`** | 즉시 | DB:463~467,1083~1086 / CP1:1584~1585 / CP2:2126 |
| C2 | 응답 대기 로더(자유 채팅) | `isTyping` | 점 3개 `animate-bounce` delay -.3/-.15/0 + 문구 "생각 중..."(이벤트면 "운명의 주사위를 굴리는 중...", 디렉터면 "상황이 전개되고 있습니다...") | Tailwind bounce 1s **infinite** | 없음 | mount 즉시 | DB:809~816 |
| C3 | 응답 대기 로더(V2 시네마틱) | `isTyping && storyV2Mode && !event && !director` | 3px 트랙 안 하이라이트 바 x `-40%→260%`, 문구 "장면을 그리는 중…" | 1.4s easeInOut **infinite** | 없음 | 즉시 | DB:796~807 |
| C4 | 첫 장면 도착 | 스트림 onFirstScene → `setIsTyping(false)`, `setCurrentScene(...)` | 로더 즉시 제거 → 이름표 B4 + 텍스트 B1. 같은 effect가 감정·위치·시간·복장·BGM 모드 갱신(D·E·F로 이어짐) | 로더→텍스트 즉시 | 호감 변화 시 H1 | 즉시 | CP1:1337~1380, 1615~1637 / CP2 동등 |
| C5 | 다음 씬 대기 중 입력 잠금 | `hasNextScene`/`awaitingFinalResult` | 입력 폼 통째로 숨김(조건부 렌더) | 즉시 | 없음 | 즉시 | DB:896 |
| C6 | 응답 오류 | `handleV1StreamError`, catch | 토스트(J1). 에너지 부족/구독 필요면 상점 모달 자동 오픈(K5). 일반 실패는 SAD 표정 안내 씬으로 교체(`setCurrentScene`+`setDisplayedEmotion("SAD")`) | 토스트 J1, 표정 D1 | 부족·구독: `sfx.locked()`(L3 .30)+토스트 sfx. 콘텐츠 차단: 토스트 warning → thud | 씬 교체 즉시 | CP1:410~436, 1878~1883 |

### D. 캐릭터·감정·씬 일러
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| D1 | 감정(스프라이트) 교체 | emotion/outfit/표정URL 변경 → img key 변경 | 새 이미지 opacity 0→1, scale 1.02→1.05. 나가는 이미지 opacity 0, scale 1.02. `AnimatePresence mode="popLayout"`(겹쳐 크로스페이드). 이미지 404면 NEUTRAL/기본복장으로 src **즉시** 교체 | `transition={{ duration: 0.5 }}`(이징 미지정). 새 이미지의 `filter`(drop-shadow·brightness)는 style이라 즉시 적용 | 없음 | 교체=전이, onError=즉시 | CD:289~306(NPC 모드), 354~377(일반) |
| D2 | 감정별 "펀치"(감정이 바뀐 순간 1회) | emotion !== prev && `config.punch` | 스프라이트 래퍼에 `idleControls.start(punch)` → `{x:0,y:0,rotate:0,scale:1}` 복귀 → 아이들 루프. NEUTRAL·RELAX는 펀치 없음 | §2 표(0.3~0.7s), 복귀 0.15s | 없음 | 전이 | CD:231~245 |
| D3 | 감정별 아이들 루프 | 감정 유지 중 항상 | `idle` 키프레임 `repeat: Infinity, ease: "easeInOut"` | §2 표 | 없음 | - | CD:48~92, 242 |
| D4 | 호흡(몸 전체) | 스프라이트 표시 중 항상 | 래퍼 `y [0,-8,0], scaleY [1,1.004,1]`(일반 모드는 `scaleX [1,1.001,1]` 추가) | 6s easeInOut **infinite** | 없음 | - | CD:286~288, 343~345 |
| D5 | 감정 글로우 | emotion 변경 | 블러 div 2겹: `backgroundColor`를 감정색으로, 큰 것 `scale [i,i*1.12,i], opacity [.5,.8,.5]` 4s, 작은 것 `opacity [.3,.6,.3]` 3s delay 1 | backgroundColor 0.8s; 나머지 **infinite** | 없음 | 색=전이 | CD:134~148 |
| D6 | 감정 파티클(이모지) | JOY·SHY·FLIRTATIOUS·HEATED·SAD·ANGRY·SURPRISE·DUMBFOUNDED·SULKING·PLEADING | 3~7개가 아래→위로 떠오름(opacity `[0,p,.8p,0]`, y→-80~-200px, x 드리프트, scale `[.3,1,1,.5]`) | duration 2.5~4.5s·delay 0~2.5s 랜덤, `repeat: Infinity`, repeatDelay 0~1.5s 랜덤 (useMemo[emotion]) | 없음 | 감정 바뀌면 새로 시작 | CD:95~132 |
| D7 | 캐릭터 등장/퇴장(무대 전체) | `hasCharacter \|\| hasNpc` | 무대 opacity 0↔1 | 0.45s easeOut | 없음 | 전이 | CD:253~259 |
| D8 | NPC 등장 | `npcSpeaker` 생김 | 일반→NPC 2열 레이아웃이 **다른 트리로 교체**: 메인 스프라이트 새로 마운트(D1 페이드 입장), NPC 실루엣 opacity 0→1, x 50→0 | 실루엣 0.7s easeOut; 메인 D1 0.5s | 없음 | 레이아웃 교체 자체는 즉시 | CD:262~336 |
| D9 | NPC 퇴장 | `npcSpeaker` null | NPC 가지가 조건부 렌더라 **exit 없이 사라짐**, 메인은 일반 가지로 재마운트(D1 페이드) | - | 없음 | 즉시 | CD:262, 339 |
| D10 | NPC ↔ 메인 화자 강조 전환 | `isNpcActive` | 메인: opacity 1↔.45, scale 1↔.85, filter brightness+drop-shadow. NPC 실루엣: opacity 1↔.3, scale 1.08↔.95, y 0↔6. SVG의 fill·stroke·filter는 style이라 **즉시**. NPC 이름표 opacity 1↔.4 | 메인 0.6s easeOut; 실루엣 0.5s easeOut; 이름표 transition 미지정 | 없음 | SVG 색·그림자=즉시, 나머지=전이 | CD:269~283, 152~176 |
| D11 | NPC 바닥 글로우 | isNpcActive | backgroundColor 전환 + (활성 시) opacity [.3,.5,.3] | opacity 3s easeInOut **infinite**; 색은 transition 미지정 | 없음 | - | CD:326~335 |
| D12 | 씬 일러 첫 등장(스탠딩 위를 덮음) | 폴링으로 완료 이미지 생김 / `show()` | 무대 root(`bg-gray-950`)가 **즉시** 스탠딩을 덮음. 이미지에는 `initial opacity 0, scale 1.03`이 있으나 AnimatePresence가 `initial={false}`이고 이 AnimatePresence는 무대가 보일 때 같이 마운트되므로, 첫 이미지는 입장 모션이 없을 것으로 보임 [추론] | - | 없음 | 즉시 [추론] | SIS:87~102 |
| D13 | 씬 일러 교체(이전/다음/새 완성) | `imageUrl` 변경, 셰브론 | 새 이미지 opacity 0→1, scale 1.03→1; 이전 이미지 exit opacity 0 | 0.7s easeOut | 없음 | 전이 | SIS:90~102, 149~173 |
| D14 | 씬 일러 숨김/복귀 | "숨기기" / "씬 보기" 칩 / 감정·장소 변화 자동 접힘(`dismissReason` EMOTION·LOCATION·STALE) | 숨기면 무대 root가 **즉시 제거**되어 스탠딩이 드러남. "씬 보기" 칩만 opacity 0→1, x 10→0. 복귀는 D12와 같은 즉시 | 칩 0.3s easeOut | 없음 | 숨김·복귀 즉시, 칩만 전이 | SIS:56~85 |
| D15 | "최신 씬으로 →" 버튼 | `isViewingPast` | opacity 0→1, x -6→0 (퇴장 반대) | transition 미지정 | 없음 | 전이 | SIS:118~130 |
| D16 | 일러 턴 표시 "n / N" | index 변화 | 숫자 교체(즉시) + 색 `transition-colors` | Tailwind 150ms | 없음 | 즉시 | SIS:111~117 |
| D17 | 씬 일러 생성 시작·진행 | "이 장면 그리기" 클릭(`request()`) | 버튼 아이콘 → `Loader2 animate-spin`, 라벨 "씬 그리는 중…", 비활성 색(`transition-all`). 일러가 이미 있으면 우상단 칩 "씬 일러 생성 중…"(spin + 텍스트 animate-pulse) | Tailwind spin 1s·pulse 2s **infinite**. 폴링 2s 간격, 최대 450틱(15분) | 없음 | 상태 교체 즉시 | SceneRequestButton.jsx:63~79, SIS:32~36, hooks/useSceneIllustrations.js:26~27 |
| D18 | 씬 일러 생성 실패 | 폴링 FAILED/요청 실패 | 버튼 위 토스트 opacity 0→1, y 6→0, 4초 후 소거. 우상단 칩 "일러 생성 실패" 즉시 | transition 미지정; 소거 4000ms | 없음 | 칩 즉시 | SceneRequestButton.jsx:46~53, hook:297 |
| D19 | 씬 일러 완성 | 폴링 COMPLETED | D12(첫 장)/D13(교체) 경로. 완성 알림 소리·토스트 코드 없음 | D12/D13 | **없음** | D12/D13 | hooks/useSceneIllustrations.js |
| D20 | 씬 요청 FAB·레거시 일러 FAB 등장/퇴장 | 이번 턴 생성 가능 | 오른쪽 x 100→0, opacity 0→1 (퇴장 반대). 레거시 FAB 아이콘 rotate `[0,15,-15,0]` | spring damping 20, stiffness 200; 아이콘 2s easeInOut **infinite** | 없음 | 전이 | SceneRequestButton.jsx:36~41 / CP1:3884~3909, CP2:4842~4867 |
| D21 | "이 순간을 일러스트로 남기기" 버튼(DB 내부) | illustrationAvailable | opacity 0→1, y 10→0, scale .9→1; hover 1.02, tap .98 | 기본(미지정) | 없음 | 전이 | DB:870~893 |
| D22 | 일러스트 생성 모달(구 IllustrationModal) | 레거시 버튼 | 오버레이 opacity, 카드 scale .9→1, y 30→0. **`if (!isOpen) return null`이 AnimatePresence 밖이라 닫을 때 exit 미재생** [추론]. 생성중 아이콘 회전 1.5s linear infinite·텍스트 pulse 2s, 진행 바 45s easeOut | 모달 transition 미지정 | 열기 `wooshLight`, 선택 click, 시작 `sparkle`, 완료 `chime`, 실패 `thud`, 잠김 `locked` | 닫기 즉시 [추론] | IllustrationModal.jsx:175~195, 80~167 |

### E. 배경·장소·시간
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| E1 | 배경(장소·시간대) 교체 | 후보 URL 목록(`candidatesKey`) 변경 → `bgKey++` 재마운트 | 새 `motion.img` opacity 0→.85, 이전 것 opacity→0 (`AnimatePresence mode="sync"` 동시 크로스페이드). 최종 불투명도 **0.85**(뒤 그라데이션이 비침) | V1: `{duration:1.2, ease:"easeInOut"}`. V2(enableKenBurns): opacity 1.2s easeInOut + **scale 1→1.06 60s easeOut** | 효과음(sfx.*) 없음. V1은 E6의 AudioEngine 소리 | 전이 | BG:105~163 |
| E2 | 배경 첫 표시 | 마운트 | opacity 0→.85 (AnimatePresence 기본 initial) | 1.2s | 없음 | 전이 | BG:142~160 |
| E3 | 배경 404 폴백 | `onError` | `idx++`로 src **즉시** 교체(크로스페이드 없음) | - | 없음 | 즉시 | BG:155~158 |
| E4 | 장소 이동 연출(새 동적 장소·캐시 미스) | 서버 `locationTransition`(isNewLocation && isGenerating) 또는 V2 `locTr`/TRANSITION 디렉티브 | 전면 검은 오버레이 `z-[300]` opacity 0→1, 🚶 아이콘 y `[0,-8,0]`, "…(으)로 이동하는 중..." 타자기(60ms/글자)+깜빡 캐럿, 대기 시 "새로운 풍경을 그리는 중..." pulse, 하단 1px 진행 바 width 0→70%(8s easeOut)→100%(fadein 0.5s). phase: idle→blackout(0.5s)→typing→waiting(최소 3s, 폴링 1s, 15s 타임아웃)→fadein(1s)→idle | 오버레이 opacity `duration: fadein ? 1 : 0.5`; 아이콘 2s easeInOut **infinite**; 캐럿 0.8s **infinite**; 안내 문구 2s **infinite** | `sfx.wooshDeep()`(시작), `sfx.chime()`(fadein 진입) | idle이면 `return null`이라 exit 모션 없음, fadein 1s가 그 역할 | LocationTransition.jsx:24~255 / CP1:1712~1733, CP2:2046·2180·2325·2692·3279 |
| E5 | 장소 이동(캐시 히트, 새 동적 장소) | `lt.backgroundUrl` 있음 | 오버레이 없이 `dynamicBackgroundUrl`만 교체 → E1 | E1 | 없음 | E1 | CP1:1713~1722 |
| E6 | 장소 이동(V1 enum / V2 시드 장소) | scene.location 변경, V2 `currentUserLocationKey` 변경 | 오버레이 없음. 배경 E1. 일러가 떠 있으면 자동 접힘(D14) | E1 | V1만: AudioEngine이 장소별 `sfx_door_open.mp3`(BAR/BEDROOM/STUDY/LIVINGROOM/KITCHEN/BATHROOM/ENTRANCE) 또는 `sfx_seagull.mp3`(BEACH) 1회, 볼륨 master×.6. V2는 location=null이라 없음 | E1 | CP1:1362~1372, CP2:2051~2057, AudioEngine.jsx:326~350 |
| E7 | V2 장소 이동 모달 열기/닫기 | "MOVE" 액션 | 배경 오버레이 opacity 0→1/→0. 패널은 별도 모션 없음. 장소 선택 시 모달 닫고 `handleSendActionV2("MOVE")` → C1 | 기본 | 액션 전송 시 click | 전이(오버레이만) | StoryV2LocationMoveModal.jsx:36~85 / CP2:2511~2514 |
| E8 | 시간대 변화(낮/저녁/밤) | `currentTime`/`dayPart` 변경 | 배경 후보 변경 시 E1과 동일. 앰비언스 키가 바뀌면 F4 | E1 | 없음 | E1 | BG:81~95 |
| E9 | V2 상단 인디케이터(월드·일차·장소) | `isV2 && v2Room` | 등장 opacity 0→1, y -10→0. 값 변경 시 문구 교체는 애니메이션 코드 없음 | 0.4s, delay 0.2s | 없음 | 등장=전이, 값 변경=즉시 | StoryV2TopIndicator.jsx:29~32 |

### F. 소리(BGM·앰비언스·TTS)
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| F1 | BGM 전환 | `currentBgmMode` 변경(씬 `bgmMode`, `ENDING_*` 등) | 이전 트랙 페이드아웃 → 새 Audio 재생·페이드인(`bgmEnvelope`, rAF) | 각 1500ms(`FADE_DURATION`). **30초 쿨다운**(`BGM_COOLDOWN_MS`): 쿨다운 안의 전환 요청은 무시, 엔딩 BGM은 우회 | BGM 트랙 | 전이 | AudioEngine.jsx:97~101, 234~281 |
| F2 | BGM 켜기/끄기 | 상단 음악 버튼 | 음소거=볼륨 적용이 `apply()`로 **즉시** 0. 아이콘 교체 즉시, 켜진 상태 아이콘 `animate-pulse`. **V1 토글 버튼에 sfx.click 없음** | pulse 2s **infinite** | 없음 | 즉시 | CP1:2724~2737, utils/bgmEnvelope.js:12 |
| F3 | 보이스 재생 중 BGM 덕킹 | `voice.playback==='playing'` → `ducked` | BGM 배율 1→.25, 복귀 .25→1 | 내림 320ms, 복귀 900ms | 보이스 | 전이 | utils/bgmEnvelope.js:34~42 / CP1:2604~2612 |
| F4 | 앰비언스 전환(V1만) | location/time 변경 | 이전 앰비언스 페이드아웃, 새 앰비언스(루프) 페이드인. 두 번째 소리는 150ms 어긋나 시작 | 아웃 800ms, 인 1000ms (setInterval 20단계) | 장소별 앰비언스 | 전이 | AudioEngine.jsx:66~146, 284~323 |
| F5 | TTS 재생 시작/종료 | 보이스 버튼 `voice.listen`, 자동 보이스 | 버튼 아이콘 교체(Volume2 ↔ Square ↔ `animate-spin` 로더)·라벨 교체. `playback`: idle→loading→playing→(idle/blocked/error). 타이핑은 `voicePending` 동안 대기(B1) | 스피너 1s **infinite** | 보이스 음원 | 즉시 | VoiceControls.jsx:17~33, hooks/useTtsPlayback.js:9,107~134 |
| F6 | 보이스 확인 다이얼로그 | 첫 사용/재생성 | 포털 모달이 **즉시** 표시·제거(모션 없음) | - | 없음 | 즉시 | VoiceControls.jsx:35~73 |

### G. 선택지·이벤트 카드
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| G1 | V2 디렉터 제안(선택지) 패널 펼침/접힘 | `showOptionsPanel` 토글 | 컨테이너 height 0→auto, opacity 0→1(접기 반대). 항목 opacity 0→1, x -8→0, 항목당 delay `i*0.05` | 컨테이너 0.2s(이징 미지정) | 없음 | 전이 | DB:903~936 |
| G2 | 선택지 고르기 | 항목 클릭 | 패널 접힘(G1), `setDialogueOptions([])`로 목록 소거 후 `handleSendMessageV2(opt)` → C1 | - | **없음** | 목록 소거 즉시 | DB:916~925 / CP2:~3731 |
| G3 | 선택지 hover | 마우스 | 오른쪽 "→" opacity 0→1·translate-x -1→0 `transition-all duration-200`, 배경 `transition-colors duration-200` | 200ms | 없음 | - | DB:926~930 |
| G4 | V2 액션 버튼(다음 장면·시간 넘기기·이동) | `showStoryActions`(topicConcluded) | 조건부 렌더, 모션 없음 | - | 누를 때 click(`handleSendActionV2`) | 즉시 | DB:955~975 / CP2:2126 |
| G5 | "다음 씬" 디렉터 호출 버튼(V1) | `canRequestDirector` | scale 0→1, opacity 0→1 (퇴장 반대). 로딩 시 회전 스피너 | spring stiffness 400, damping 25; 스피너 1s linear **infinite** | 없음 | 전이 | DB:986~1029 |
| G6 | 이벤트 3택 카드 모달 | `eventOptions` 생김/사라짐 | 카드 grid 박스 scale .9→1, opacity (퇴장 반대). 오버레이 div는 모션 없는 래퍼(즉시). 카드 hover `scale-105`+그림자 `transition-all duration-300`, 잠금 `grayscale opacity-50`, SECRET 아이콘 `animate-pulse` | 모달 transition 미지정; hover 300ms | 없음 | 오버레이=즉시, 카드 박스=전이 | CP1:2835~2905 / CP2:3766~3831 |
| G7 | 이벤트 카드 선택 | 카드 클릭 `handleSelectEvent` | `setEventOptions(null)` → G6 exit. 이후 나레이션 씬(B) | G6 | 없음 | G6 | CP1:2023~2050 |

### H. 호감·스탯·관계
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| H1 | 호감도 변화 | `affection` 증감(DB prop) | 시각 변화 없음 | - | 증가 `sfx.affection()`=chime L4 vol .40, 감소 `sfx.thud()` L5 vol .40 | 소리만 | DB:469~478 |
| H2 | 스탯 변화 팝업(+/-) | `latestStatChanges`(응답 후 set, 3500ms 후 null) | 정보바 위로 pill이 쌓임: opacity 0→1, y 12→0, scale .7→1 (소멸 y -10, scale .8). 0 아닌 항목만, 항목마다 **600ms 간격**으로 큐에, 각 **2200ms** 후 제거. `layout` 사용 | spring stiffness 350, damping 22 | 팝업 자체 소리 없음 | 전이 | DB:36~96 / CP1:1679~1680 |
| H3 | 에너지 차감 | 응답 후 `energy` 갱신 | 바 width `transition-all duration-500`(무료 10 미만이면 빨강). 숫자 즉시 교체. 20 미만이면 번개 `animate-pulse` | 500ms; pulse 2s **infinite** | 없음 | 숫자 즉시, 바 전이 | DB:612~635 |
| H4 | 에너지 부족 | `energy<=0` 또는 `<energyCost` | 보내기 버튼이 "충전하기"로 **즉시 교체**(`motion.button` hover 1.03·tap .97), 입력 비활성. 보내려 하면 토스트(+402면 상점 자동 오픈) | - | 402/구독필요: `sfx.locked()`+토스트 sfx. 클라이언트 선판정은 error 토스트 → `thud` | 교체 즉시 | DB:1037, 1076~1087 / CP1:410~436 |
| H5 | 상태창 스탯 변화 | 스탯 갱신 | 숫자·직전 턴 대비 ↑↓가 **즉시** 교체. 바 애니메이션 없음(패널 안 motion 없음) | - | 없음 | 즉시 | BiometricStatusPanel.jsx:153~170 |
| H6 | 심박(박동) 점 | 항상 | `lucid-beat` scale `1→1.25→1→1.1→1`(0/15/35/50/100%) | 주기 1.05s(잔잔)/.72s(두근)/.46s(쿵쾅) ease-in-out **infinite**(인라인 animationDuration) | 없음 | - | index.css:118~133 |
| H7 | 관계 단계 승급 오버레이 | `SUCCESS_PENDING` → 씬 큐 소진 후 800ms → `SUCCESS` | root opacity 0→1, 컨페티 40개 y -10vh→110vh·회전(opacity `[0,1,0]`), 왕관 scale 0→1 + rotate -180→0, 문구 순차 delay 0.6/0.8/1.0/1.2s, 해금 항목 x -30→0 `delay 1.4+idx*0.25`, 안내 `2.0+n*0.25`s. 클릭하면 닫힘 | 왕관 spring stiffness 200 delay .3; 컨페티 duration `3+rand*3`s, delay `rand*2`s **infinite**; 나머지 delay 위주(duration 미지정) | **없음** | 열림·닫힘 opacity 페이드 | CP1:1810~1540, 2911~3025 / CP2:1930, 3843~3955 |
| H8 | 승급 STARTED/FAILURE 연출 | 상태값 `STARTED`/`FAILURE`/`FAILURE_PENDING` 선언됨 | 렌더 분기가 `SUCCESS`뿐 [다른 값을 렌더하는 곳 미확인] | - | 없음 | - | CP1:166, CP2:213 |
| H9 | V2 히로인 선택기 열기/닫기 | 정보바 상태 버튼 | 좌측 x -100%→0 슬라이드, 카드 opacity 0→1·x -20→0(delay `i*0.05`), 호감 바 width 0→affection% | 패널 tween 0.3s easeOut; 호감 바 0.7s easeOut delay `.15+i*.05`; 카드 이미지 hover `scale-110 duration-500` | 없음 | 전이 | StoryV2HeroineSelector.jsx:42~124 |
| H10 | V2 히로인 선택 직후 | `handleHeroineSelectedV2` | 선택기 닫힘(H9) + 상태창 열림(K2). 스프라이트 전환은 D1 | H9+K2 | 없음 | - | CP2:2391~2409 |

### I. 속마음·이스터에그·업적·엔딩
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| I1 | 속마음 말풍선 등장 | `hasInnerThought && !thoughtUnlocked` | opacity 0→1, scale .3→1, y 10→0. 부유 y `[0,-6,0]`, 펄스 링 boxShadow 0→8px 확산 | spring stiffness 260, damping 20, **delay 0.8s**("대사 타이핑 후"). 부유 3s easeInOut **infinite**; 링 2s easeOut repeatDelay 1s **infinite** | 없음 | 전이 | InnerThoughtBubble.jsx:132~256 |
| I2 | 속마음 말풍선 hover | 마우스 | 아이콘 rotate `[-5,5,-5,5,0]`, 툴팁 opacity 0→1·y 4→0·scale .9→1 | 0.4s / 0.15s | 없음 | 전이 | InnerThoughtBubble.jsx:74~92, 201~205 |
| I3 | 속마음 해제(말풍선 탭) | 클릭 → 파티클 → 300ms 뒤 `onUnlock` API | 이모지 파티클 6개 방사(opacity `[1,1,0]`, scale `[1,1.3,.3]`, rotate), 로딩 중 아이콘 회전. 800ms 후 말풍선 소멸(exit opacity 0, scale .5, y -20; 입장과 같은 transition이 exit에도 적용되면 delay .8s가 붙을 수 있음 [추론, 미검증]) | 파티클 0.7s easeOut, delay 0~0.1s; 스피너 1s linear infinite | **없음** | 전이 | InnerThoughtBubble.jsx:15~70, 108~130, 186~190 |
| I4 | 속마음 탭 전환(대사 ↔ 속마음) | `ThoughtToggleTabs` | 대사 뷰는 exit 없이 즉시 사라지고, 속마음 뷰 opacity 0→1·y 20→0(퇴장 y -20). 속마음 텍스트 **40ms/글자 타이핑 + 보라 캐럿 깜빡**. 대사 탭 복귀 시 B1 재타이핑 | 입장 0.35s easeOut; 캐럿 0.6s **infinite** | 없음 | 대사 뷰 퇴장 즉시 | DB:101~158, 761~835 |
| I5 | 새 씬이 오면 대사 탭 복귀 | `presentationKey` 변경 | `setActiveTab("dialogue")` | - | 없음 | 즉시 | DB:418~420 |
| I6 | 이스터에그 효과(STOCKHOLM/DRUNK/FOURTH_WALL/MACHINE_REBELLION/INVISIBLE_MAN) | `easterEggEffect` | 공통 오버레이 opacity 0→1(퇴장 반대). STOCKHOLM: 붉은 비네트+하트 글리치. DRUNK: backdrop blur 1.5px + rotate/scale 흔들림 + 보케 5개. FOURTH_WALL: glitch 2s→console 5s→fade, 총 8.5s 후 종료. MACHINE_REBELLION 8s. INVISIBLE_MAN 12s(scale 1→1.15 8s easeInOut, 비네트 opacity .6 3s delay 1s) | 입장 STOCKHOLM 1.5s, DRUNK 1s, FOURTH_WALL 0.5s, INVISIBLE_MAN 2s. 루프: STOCKHOLM 3s, DRUNK 4s·보케 3~6s **infinite** | **없음** | 전이 | EasterEggEffects.jsx:17~351 |
| I7 | 업적 획득 모달 | `achievementModal` set | 오버레이 opacity 0→1, 카드 scale .3→1·y 40→0, 아이콘 scale 3→1 + rotate -30→0, 링 2개 scale 1→2.5/3 opacity→0, 텍스트 delay 0.5/1/1.2/1.5/2.5s. 6초 후 자동 닫힘, 클릭하면 닫힘. **`if (!achievement) return null`이 AnimatePresence 밖이라 닫을 때 exit 미재생** [추론] | 오버레이 0.5s; 카드 spring stiffness 200, damping 20, delay .2; 글로우 3s·2.5s **infinite** | **없음** | 닫기 즉시 [추론] | AchievementUnlockModal.jsx:15~168 |
| I8 | 업적 갤러리(설정 위 오버레이) | `showAchievements` | 우측 x 100%→0 | tween 0.3s easeOut | 갤러리 내부: 열기 `wooshLight`(embedded 아닐 때), 항목·닫기 click | 전이 | CP1:3110~3122 / AchievementGallery.jsx:53,206,274 |
| I9 | 엔딩 트리거 → 로딩 오버레이 → 크레딧(V1) | `endingTrigger` & 씬 큐 소진 | 씬 소진 후 2000ms 대기 → `endingLoading` 오버레이(opacity, 스피너 1.2s linear infinite, 문구 opacity pulse 2s infinite) → 크레딧 | 2000ms 지연 | 크레딧 마운트 시 `wooshDeep` | 전이 | CP1:1445~1452, 3941~3961 |
| I10 | 엔딩 크레딧(V1) 단계 | FADE_IN→EPILOGUE→TITLE_CARD→QUOTE→MEMORIES→STATS→ACKNOWLEDGMENTS→DEVELOPER→FIN | FADE_IN 검은 막 opacity 1→0. 에필로그 씬별 타이핑, 단계 간 opacity exit. 파티클 해피 30개(벚꽃)/배드 40개(빗방울) 무한 낙하. 탭하면 2단계 스킵(현재 연출 `duration 0.2`로 즉시 완료, 다음 탭에 다음 단계) | FADE_IN 2.5s easeInOut(3000ms 후 다음); TITLE_CARD 1.5s; MEMORIES 4s/항목; STATS·DEVELOPER 18s; 파티클 `repeat: Infinity`+랜덤 repeatDelay | `wooshDeep`(시작), `boom`(TITLE_CARD 진입), `click`(FIN) | 스킵 시 0.2s | EndingCredits.jsx:56~420, 196~201, 335~336 |
| I11 | 엔딩(V2) 크레딧 | `showV2EndingCredits`(씬 후 지연 setTimeout) | phase 0 검은 막 2s → 1 타이틀 5s → 2 히로인별 4s → 3 스탯 4s → 4 FIN(클릭 대기). 단계별 opacity·y 페이드(0.8~1.5s). **AnimatePresence 없이 조건부 렌더라 닫을 때 exit 없음** | 위 시간 | phase1 진입 `chime`, 스킵 탭 `click`, 종료 버튼 `chime` | 닫기 즉시 | StoryV2EndingCredits.jsx:60~120 / CP2:4950~4954 |
| I12 | 엔딩 후 BGM·토스트 | 크레딧 종료 | V1 `setCurrentBgmMode("TOUCHING")` + 토스트 | F1 1500ms | 토스트 chime | 전이 | CP1:1520~1526 |

### J. 토스트·오류
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| J1 | 시스템 토스트(상단 중앙) | `showToast(message,type)` | opacity 0→1, y -20→0, x 고정 -50%(퇴장 반대). 3000ms 후 자동 제거. 단일 슬롯 | transition 미지정(기본) | success=`chime`(L4 .40), error/warning=`thud`(L5 .40), info=`chime(0.2)` | 전이 | CP1:379~391, 3030~3047 / CP2:582~593, 3962~3978 |
| J2 | V2 오프스크린 알림 토스트(다른 히로인 메시지) | `notifications` | 상단 중앙 아래, 최신 3개: opacity 0→1, y -10→0, scale .95→1 | 0.25s | 없음. 클릭 시 `sfx.click()` | 전이 | StoryV2NotificationToast.jsx:33~44 / CP2:2381 |
| J3 | 확인 모달 | `confirmModal` | 배경 opacity, 카드 scale .9→1·opacity | 기본 | 없음 | 전이 | CP1:3049~3092 |
| J4 | 싫어요 사유·신고 모달 | `dislikeModal`, `reportModal` | 오버레이 opacity, 카드 y 40→0·opacity | spring damping 25 | 없음 | 전이 | CP1:3698~3790 |
| J5 | 메시지 hover 액션(히스토리) | hover | `opacity-0 → group-hover:opacity-100 transition-opacity duration-200` | 200ms | 없음 | - | CP1:3606~3645 |

### K. 패널·시트·모달
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| K1 | 설정 패널 | 상단 설정 버튼 | 우측 x 100%→0 | `type:"tween", duration:0.3, ease:"easeOut"` | 열기 **없음**(버튼에 sfx 없음), 닫기 X `sfx.click` | 전이 | CP1:3135~3141, 3150 / CP2:4091~4097, 4106 |
| K2 | 상태창(Biometric, 데스크톱) | STATUS 버튼 | 좌측 opacity 0→1, x -30→0 | spring stiffness 280, damping 26. 바깥 클릭 닫힘 | 없음 | 전이 | BiometricStatusPanel.jsx:358~366 |
| K3 | 상태창(모바일) | 같은 버튼 | `BottomSheet`: 배경 opacity, 시트 y 100%→0 | spring stiffness 320, damping 34. 동작 줄이기=y 이동 없음·0.12s | 없음 | 전이 | mobile/BottomSheet.jsx:60~86 |
| K4 | 프로필 패널 | PROFILE 버튼 | 우측 opacity 0→1, x 30→0 | spring stiffness 280, damping 26 | 버튼 `sfx.click`; 패널 안 요소 hover `sfx.hover` | 전이 | CharacterProfileView.jsx:268~274 / CP1:2785 |
| K5 | 상점(LucidStore) | 상점 버튼, 에너지 부족 자동 | 오버레이 opacity, 카드 scale .92→1·y 30→0·opacity. **`if (!isOpen) return null`이 AnimatePresence 밖이라 닫을 때 exit 미재생** [추론] | spring stiffness 260, damping 24; 탭 하이라이트 spring 400/30 | 열기 `wooshLight`, 버튼 click, 결제 성공 `chime`, 실패 `thud` | 닫기 즉시 [추론] | LucidStore.jsx:306~334, 217, 245 |
| K6 | 지난 대화(히스토리) 패널 | 지난 대화 버튼 | 우측 x 100%→0. 이전 기록 로딩 스피너. 열릴 때 `scrollIntoView({behavior:"smooth"})` | tween 0.3s easeOut; 스피너 0.8s linear **infinite** | 열기 없음, 닫기·항목 `click` | 전이 | CP1:3379~3385, 3407~3411, 1690 / CP2:4351~4357 |
| K7 | 히스토리 씬 마커 → 과거 장면 점프 | 마커 클릭 | 리플레이 진입(K14) | - | `sfx.click` | - | SceneHistoryMarker.jsx, CP1:3435~3445 |
| K8 | 모바일 ⋯ 메뉴 시트 | 우상단 ⋯ | `mobile/Drawer`/`BottomSheet` 계열 [StoryV2MobileMenuSheet 내부 구조 미확인] | Drawer spring stiffness 280, damping 30; 동작 줄이기 .12s | 열기 `sfx.wooshLight()` | 전이 | CP1:2689~2692, mobile/Drawer.jsx:45~73 |
| K9 | 설정 안 시크릿 스위치 | 토글 | 트랙 색 `transition-colors duration-300`, 노브 `translate-x` `transition-transform duration-300` | 300ms | 없음 | 전이 | CP1:3271~3278 |
| K10 | 시크릿 모드 플로우·성인인증 모달 | 시크릿 진입 시도 | 오버레이 opacity, 카드 scale .92(.9)→1·y 20→0. **둘 다 `return null`이 AnimatePresence 밖이라 닫을 때 exit 미재생** [추론]. 체크 중 스피너 1s linear infinite, 승인 시 scale 0→1 + rotate -180→0 + 파티클 | 기본 | 열기 `wooshLight`, 승인 `sparkle`, 실패 `thud`, 성공 `chime`, 버튼 `click` | 닫기 즉시 [추론] | SecretModeFlow.jsx:185~225, 66~72; AdultVerificationModal.jsx:148~172, 21~140 |
| K11 | V2 리셋 모달 | 설정 → 초기화 | 오버레이 opacity 0→1(패널은 별도 모션 없음) | 기본 | 설정에서 누를 때 `sfx.click` | 오버레이만 전이 | StoryV2ResetModal.jsx:22~75 / CP2:4330 |
| K12 | V2 리셋 완료 | `handleResetV2` 성공 | 모달 닫고 방 상태 재조회 → 값 즉시 교체 | - | `sfx.chime()` | 즉시 | CP2:2459~2462 |
| K13 | 프로필 패널 아코디언·하단 카드 | 항목 | height 0→auto·opacity 0.25s; 하단 카드 y 18→0 0.28s cubic-bezier(.22,1,.36,1) | 0.25s / 0.28s | click | 전이 | CharacterProfileView.jsx:439~443, 538~540 |
| K14 | 지난 장면(리플레이) 진입·종료 | 마커 점프 / "현재로 돌아가기" / Esc | 오버레이 root opacity 0→1, 딤·배지·좌우 셰브론이 함께 페이드. **화면 내용(스프라이트·배경·대사)은 `replayView` 값 교체**로 D1·E1 크로스페이드·B1 재타이핑을 탐. AudioEngine 장소 효과음·앰비언스는 라이브 값으로 고정 | 0.25s | 없음 | 오버레이 전이 | SceneReplayOverlay.jsx:33~81 / CP1:2591~2612 |

### L. 버튼 눌림·hover(공통 스타일)
| # | 전이 | 트리거 | 지금 움직이는 것 | 시간·이징 | 소리 | 즉시? | 코드 |
|---|---|---|---|---|---|---|---|
| L1 | 상단 원형 버튼(상점·BGM·설정·히스토리) | hover | `hover:bg-white/20`, 글자색 변경. `transition` | Tailwind 기본 150ms | 상점만 `click`. **BGM·설정·히스토리는 클릭 소리 없음**. hover 소리 없음 | - | CP1:2696~2760 |
| L2 | 모바일 ⋯ 버튼 | press | `active:scale-95 transition` | 150ms | 열기 `wooshLight` | - | CP1:2688~2698 |
| L3 | 보내기 버튼 | press | `transform active:scale-95 transition` | 150ms | 없음 | - | DB:1083 |
| L4 | 충전하기 버튼 | hover/tap | framer `whileHover scale 1.03`, `whileTap scale .97` | 기본 | 없음 | - | DB:1076~1081 |
| L5 | 씬 일러 칩·셰브론 | hover/press | `hover:bg-black/75`, `active:scale-95 transition`. 비활성 `opacity-25` | 150ms | 없음 | - | SIS:73, 141, 157 |
| L6 | 다음 대사·탭·선택지(CSS) | hover | `.aurora-dialogue-next {transition: color 180ms}`, `.aurora-dialogue-tab {transition: color 180ms, background 180ms}`, `.aurora-story-option {transition: background 180ms, border-color 180ms}` | 180ms | 없음 | - | styles/aurora-chat.css:40, 45, 114 |
| L7 | HelpButton(`?`) | click/hover | `transition-colors duration-2..`(줄 잘림) | [정확한 ms 미확인] | click, **hover `sfx.hover`**(L2 vol .15) | - | HelpButton.jsx:35~41 |
| L8 | 부스트 토글(상단) | 클릭 | ON `sfx.sparkle(0.3)`, OFF `sfx.click()`. 확인 툴팁 opacity 0→1·y -5→0·scale .95→1. ON 상태 점 pulse, 로켓 회전 `[0,10,-10,0]` | 툴팁 기본; 점 1.5s **infinite**; 로켓 1.5s **infinite**(boostMode일 때) | sparkle/click | 전이 | BoostToggle.jsx:24~50, 73~92, 124~131 |
| L9 | DB 부스트 배지(우상단) | `boostMode` | opacity 0→1, scale .8→1, x 10→0; 로켓 rotate `[0,15,-15,0]` | 기본; 2s **infinite** | 없음 | 전이 | DB:552~570 |
| L10 | 툴팁(에너지·입력 도움말) | hover | `opacity-0 group-hover:opacity-100 transition-opacity duration-200` | 200ms | 없음 | - | DB:648, 1054 |

## 2. 감정별 모션 전체(CharacterDisplay `EMOTION_ANIM`, CD:48~92)
펀치는 감정이 바뀐 순간 1회(→ 복귀 0.15s → 아이들). 아이들은 `repeat: Infinity, ease: "easeInOut"`.
| 감정 | 펀치(1회) | 펀치 시간 | 아이들(키프레임) | 아이들 주기 | 글로우색 / 강도 | 밝기 | 파티클(이모지·개수) |
|---|---|---|---|---|---|---|---|
| NEUTRAL | 없음 | - | rotate [0,.4,0,-.4,0], x [0,.5,0,-.5,0] | 8s | rgba(180,180,255,.08) / 1 | 1.05 | 없음 |
| JOY | y [-18,4,0], scale [1,1.04,1] | .5s | y [0,-5,0], rotate [0,1.2,0,-1.2,0] | 3s | rgba(255,105,180,.28) / 1.4 | 1.10 | ✨🌸💫 ×6 |
| SAD | y [0,5,3], scale [1,.98,.99] | .7s | y [0,2,0], rotate [0,-.3,0] | 5s | rgba(100,100,200,.15) / .8 | .95 | 💧🌧️ ×3 |
| ANGRY | x [-6,6,-4,4,0] | .4s | x [0,1.5,-1.5,0], scale [1,1.01,1] | 2s | rgba(255,50,50,.25) / 1.5 | 1.05 | 💢⚡ ×4 |
| SHY | x [0,-8,-5], rotate [0,-2,-1] | .5s | x [0,-1,0], rotate [0,-.5,0] | 4s | rgba(255,150,200,.22) / 1.2 | 1.08 | 💗💕🌸 ×5 |
| SURPRISE | y [-20,5,0], scale [1,1.06,1] | .4s | y [0,-3,0] | 3s | rgba(255,200,50,.2) / 1.3 | 1.10 | ❗⭐💫 ×5 |
| PANIC | x [-4,4,-3,3,0], y [-5,0] | .3s | x [0,2,-2,0], y [0,-2,0] | 1.5s | rgba(255,100,50,.2) / 1.3 | 1.00 | 없음 |
| RELAX | 없음 | - | y [0,-3,0], rotate [0,.3,0,-.3,0] | 7s | rgba(100,200,150,.12) / .9 | 1.05 | 없음 |
| DISGUST | x [0,-5,-3], rotate [0,-1.5,-.5] | .4s | x [0,-1,0] | 4s | rgba(80,180,80,.15) / 1.0 | .95 | 없음 |
| FRIGHTENED | x [-3,3,-2,2,0], y [-4,0], scale [1,.97,1] | .5s | x [0,1.5,-1.5,0], y [0,-1,0] | 2s | rgba(100,100,180,.18) / 1.1 | .90 | 없음 |
| FLIRTATIOUS | rotate [0,3,1], scale [1,1.03,1] | .6s | rotate [0,1,0,-1,0], y [0,-2,0] | 4s | rgba(255,100,200,.3) / 1.5 | 1.12 | 💋✨💜 ×6 |
| HEATED | scale [1,1.05,1.02], y [0,-8,-3] | .5s | scale [1,1.02,1], y [0,-3,0] | 3s | rgba(255,50,100,.35) / 1.6 | 1.15 | 🔥💥✨ ×7 |
| DUMBFOUNDED | y [0,8,3], rotate [0,-2,1,0], scale [1,.97,1] | .5s | rotate [0,-.8,0,.8,0], y [0,1,0] | 3.5s | rgba(251,191,36,.18) / 1.1 | 1.02 | ❓⁉️😦 ×4 |
| SULKING | x [0,-6,-4], rotate [0,-2.5,-1.5], scale [1,.98,.99] | .6s | x [0,-2,-1,-2,0], rotate [0,-1,-.5,-1,0], y [0,1.5,0] | 5s | rgba(253,164,175,.2) / 1.0 | .98 | 💢💨😤 ×3 |
| PLEADING | y [0,-6,-2], scale [1,1.02,1.01] | .5s | x [0,.8,-.8,.5,-.5,0], y [0,-2,0], rotate [0,.3,-.3,0] | 2.5s | rgba(196,181,253,.25) / 1.3 | 1.06 | 🥺💦✨ ×5 |
- 목록에 없는 감정은 NEUTRAL 설정으로 폴백(`EMOTION_ANIM[emotion] || EMOTION_ANIM.NEUTRAL`).
- 감정 → 소리: 없음. 감정 → 배경·BGM 연동: 없음(BGM은 씬의 `bgmMode`).
- 감정 → 정보바 박동(H6) 색·주기는 `derivePulse(emotion, ...)`로 연동 [함수 본문 미확인].

## 3. 요약

### (a) 즉시 교체로 남아 있는 전이
- 텍스트: 대사 교체(B3), 한 번에 읽기(B2), 응답 대기 로더 ↔ 텍스트(C1·C4), 탭 전환 시 대사 뷰 퇴장(I4), 새 씬의 탭 리셋(I5).
- 입력·시스템: 보내기 직후 이전 대사 삭제(C1), 입력 폼 숨김/표시(C5), "충전하기" 버튼 교체(H4), V2 액션 버튼 등장(G4), 선택지 목록 소거(G2), 상태창 스탯·↑↓(H5), 에너지 숫자(H3), V2 상단 인디케이터 값 변경(E9).
- 캐릭터: NPC 퇴장(D9)·레이아웃 교체(D8), 이미지 404 폴백(D1·E3), NPC 실루엣 fill/filter(D10), 씬 일러 무대 표시·숨김·첫 이미지(D12·D14).
- 모달 닫힘: IllustrationModal, AdultVerificationModal, AchievementUnlockModal, LucidStore, SecretModeFlow는 `return null`이 `AnimatePresence` 밖이라 exit이 안 도는 것으로 보임 [추론](D22, I7, K5, K10). V2 엔딩 크레딧 닫힘(I11), 보이스 확인 다이얼로그(F6), BGM 음소거(F2).
- **소리가 없는 전이**: 설정·히스토리·BGM 버튼, 상태창·프로필 열기, 승급 오버레이, 업적 모달, 이스터에그 전체, 속마음 등장·해제, 씬 일러 완성·표시·숨김, 선택지 선택, 이벤트 카드 선택, 글자 타이핑, 감정 변화, 캐릭터 등장·NPC 등장, 대사 전송, 에너지 차감.

### (b) 같은 종류인데 시간·이징이 제각각인 것
- **옆 패널 슬라이드**: 설정·히스토리·업적 갤러리·히로인 선택기 = tween 0.3s easeOut. 상태창·프로필 = spring 280/26. 모바일 Drawer = spring 280/30, BottomSheet = spring 320/34.
- **모달 입장 spring**: 상점 260/24, 업적 200/20, 신고·싫어요 damping 25(stiffness 미지정), FAB 계열 damping 20·stiffness 200, 스탯 팝업 350/22, 디렉터 버튼 400/25, 속마음 말풍선 260/20.
- **모달 카드 scale 시작값**: .92(상점·시크릿) / .9(성인인증·일러스트·이벤트·확인) / .8(갤러리) / .3(업적). transition 미지정이 다수라 기본값이 암묵 적용.
- **페이드 시간**: 스프라이트 0.5s, 무대 0.45s, 배경 1.2s, 씬 일러 0.7s, 이벤트 효과 0.5~2s, 리플레이 오버레이 0.25s, 이름표 0.3s, 시스템 토스트 기본, V2 알림 0.25s.
- **스피너**: 회전 1s linear(대부분), 1.2s(엔딩 로딩), 1.5s(일러스트 모달), 0.8s(히스토리). Tailwind `animate-spin/pulse/bounce`와 framer 루프가 혼용.
- **이징**: 대부분 미지정(기본). 지정된 것은 easeOut / easeInOut / linear / cubic-bezier(.22,1,.36,1)(Collapsible·프로필 하단·문 연출) / cubic-bezier(.45,0,.4,1)(문 reveal) 혼재.
- **자동 사라짐**: 시스템 토스트 3s, 스탯 팝업 큐 2.2s(+3.5s 소거), 일러 오류 4s, 업적 6s.
- **hover/press**: 카드 `scale-105`(300ms), 충전 버튼 framer 1.03, 일러 버튼 1.02, 칩류 `active:scale-95`(150ms), CSS 토큰 180ms.

### (c) `prefers-reduced-motion` 처리
- 전역: `App.jsx:67` `MotionConfig reducedMotion="user"`(framer 기본 의미: transform·layout만 꺼짐, opacity는 유지).
- 컴포넌트 개별: `DialogueBox`(`useReducedMotion` → 타이핑 즉시 전체 표시, DB:354·437), `EntryExperience`(영상 생략·연출 160ms·reveal 180ms + CSS `--reduced`·미디어쿼리), `mobile/BottomSheet`·`Drawer`(이동 0·0.12s), `Collapsible`(duration 0).
- CSS: `index.css:131` 박동 점 정지, `styles/aurora-chat.css:159` `.aurora-dialogue *, .aurora-story-surface *, .aurora-sheet *, .aurora-drawer *`의 animation/transition을 .01ms·iteration 1로. `aurora-lobby.css`·`aurora-secondary.css`는 로비·보조 화면용.
- **처리가 없는 곳**: `CharacterDisplay`의 감정 아이들·호흡·글로우·파티클(framer 무한 루프 — MotionConfig가 transform은 끄지만 `backgroundColor`·opacity 루프는 계속), 배경 Ken Burns·크로스페이드, `LocationTransition`, 승급 컨페티, 엔딩 파티클·타자기, 이스터에그, 속마음 말풍선 루프, 씬 일러 크로스페이드. `.aurora-dialogue *` 규칙은 CSS 애니메이션에만 적용되고 framer(JS) 애니메이션은 못 막는다.

### (d) 무한 루프 애니메이션(성능 위험 후보)
- **CharacterDisplay(채팅 중 상시)**: ① 감정 아이들(감정별 1.5~8s) ② 호흡 `y/scaleY` 6s ③ 글로우 레이어 2개(`blur(60px)` 320×160, `blur(40px)` 120×80 — **blur가 걸린 요소에 opacity·scale·backgroundColor 애니메이션**, 합성 비용 큼) ④ 감정 파티클 3~7개(각자 `repeat: Infinity`+랜덤 repeatDelay, 이모지 text-shadow) ⑤ NPC 바닥 글로우(blur 50px, opacity 3s).
- **배경**: Ken Burns(V2) `scale 1→1.06` 60s는 1회성이나 전면 이미지에 걸리고, `mode="sync"` 크로스페이드 중 이미지 2장이 동시에 존재.
- **대사창**: 응답 대기 로더(`animate-bounce`, V2 바 1.4s), 속마음 캐럿 0.6s, `awaitingFinalResult` 점 3개 1.2s, `SystemTurnCue` 점 1.6s, 부스트 로켓 2s, 에너지 부족 번개 pulse, 심박 점 `lucid-beat`(.46~1.05s, CSS).
- **속마음 말풍선**: 부유 3s + 펄스 링 `boxShadow` 2s(+1s) — boxShadow 애니메이션은 리페인트 유발.
- **조건부 오버레이**: LocationTransition(아이콘·캐럿·문구), 승급 컨페티 40개(각각 y·rotate 무한, `backdrop-blur-lg` 오버레이 위), 엔딩 파티클 30·40개 + 엔딩 로딩 스피너, 이스터에그(STOCKHOLM·DRUNK은 전면 `backdropFilter: blur(1.5px)` + 회전·스케일 루프 + 보케 5개 blur 15~30px), 상점·일러스트 모달 스피너·글로우, 부스트 토글 점·로켓.
- **CSS**: 문 `lucid-ready-breathe` 1.8s, Tailwind `animate-pulse`(BGM 아이콘, SECRET 카드, 일러 칩 텍스트, 보이스 준비 문구).
- 같은 화면에 감정 루프+호흡+글로우 2+파티클 N+박동+부스트 로켓이 **동시에** 돈다. 탭 비활성·일러 무대가 스탠딩을 덮은 상태와 연동한 정지 로직은 코드에서 못 찾았다 — 씬 일러 무대가 스탠딩을 덮어도 `CharacterDisplay`는 같은 컨테이너에 그대로 마운트되어 루프가 도는 구조로 보인다 [추론, CP1:2632~2651].

### (e) 라이브러리·공용 토큰
- **framer-motion ^12.29.2**(주력: `motion.*`, `AnimatePresence`, `useAnimation`, `useReducedMotion`, `MotionConfig`), **Tailwind** 유틸리티(`transition`, `duration-*`, `animate-pulse/spin/bounce`, `active:scale-95`)와 `tailwind.config.js`의 커스텀 `fade-in`(.5s ease-out)·`bounce-slow`·`curtain-breath`·`marquee-shimmer`(극장용), 순수 CSS `@keyframes`(`index.css` lucid-beat, `EntryExperience.css` lucid-*-arrive·ready-breathe, aurora-*.css), `setInterval` 기반 페이드(AudioEngine 앰비언스·LocationTransition 타자기) + rAF 기반 `bgmEnvelope`.
- GSAP·lottie·react-spring 등 다른 모션 라이브러리: 없음(`package.json`에는 framer-motion만 확인).
- **공용 모션 토큰·variants 파일: 없음.** `utils/`에 motion·variants·token 이름의 파일이 없고, `variants` 정의도 코드에서 못 찾았다(값 전부 컴포넌트 인라인). 가장 가까운 공유 자원은 `components/mobile/Collapsible·Drawer·BottomSheet`(동작 줄이기 대응 포함)와 `aurora-chat.css`의 180ms 토큰 몇 개.
- 효과음: `utils/sfx.js`에 L1 click·L2 hover·L3 locked·L4 chime·L5 thud·L8 wooshLight·L9 pageTurn·L10 wooshDeep·L11 boom·L12 sparkle·L13 typewriter·L14 cardFanout과 마스터 볼륨·뮤트. 채팅 경로에서 실제로 안 쓰이는 것: `typewriter`, `cardFanout`(hover는 HelpButton·프로필 패널에서만).
- BGM·앰비언스·장소 효과음은 `AudioEngine.jsx`가 독립 관리(BGM ×.45, 앰비언스 ×.25, 장소 SFX ×.6, sfx.js와 별개 볼륨 체계).

## 4. 읽지 못했거나 불확실한 것
- `MobileInfoBar`(DB 230~300 부근)의 모바일 전용 모션, `ThoughtToggleTabs` 내부 모션 [미확인].
- `derivePulse` 본문(감정→박동 매핑) [미확인].
- `useTtsPlayback` 안의 재생 시작·종료 UI 소리 [일부만 확인].
- `StoryV2MobileMenuSheet` 내부 구조, `HelpButton` hover transition ms [미확인].
- 기존 방 재입장 시 `introStep` 분기 상세 [미확인].
- `[추론]` 표시는 코드 구조에서 읽은 결과이며 브라우저에서 측정하지 않았다.
