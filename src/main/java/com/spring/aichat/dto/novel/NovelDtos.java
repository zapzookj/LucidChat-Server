package com.spring.aichat.dto.novel;

import com.spring.aichat.service.novel.NovelDocs.*;

import java.util.List;

/** [docs/76] 이야기 API 계약. ⚠ 아직 안 열린 장의 내용·안 지난 결과(def)는 여기 실리지 않는다(스포일러 방지는 서버가 한다). */
public final class NovelDtos {

    private NovelDtos() {}

    // ── 요청 ──
    /** ticket: 누를 때마다 새로 만드는 번호. 끊겨서 다시 물을 때 같은 번호를 보내면 쓰던 것을 이어받는다. */
    /** hero: 주인공. 이야기는 이 사람을 중심으로 짠다. parts: 캐릭터 id → LEAD(주연) | SUPPORT(조연). 없는 인물은 AI가 정한다. */
    public record DraftRequest(String worldKind, String worldRef, List<Long> characterIds, java.util.Map<Long, String> parts, String line, Hero hero, String ticket) {}
    public record MakeRequest(String worldKind, String worldRef, List<Long> characterIds, java.util.Map<Long, String> parts, String title, String line, String blurb,
                              Hero hero, String meRole, List<Want> wants) {}
    /** as: 누구로("p:페르소나 id" | "s" 작품에 적힌 사람(주인공) | "c:인물 key"). 비면 주인공으로 들어간다. 주인공은 늘 주연이다. weight: MAIN|SUB|EXTRA */
    public record SceneRequest(String episodeKey, Integer door, String who, String place, String time, String wish, String as, String weight,
                               String reason) {}
    /** seen: 이미 보여 준 까닭 */
    public record HintRequest(String episodeKey, String as, String weight, List<String> seen) {}
    /** turn: 화면이 아는 턴 수. 서버와 다르면(끊긴 턴을 다시 보냄·다른 탭) 받지 않는다. */
    public record TurnRequest(String text, Integer turn) {}
    public record RewindRequest(Integer chapter, Boolean keepCopy) {}

    // ── 고르기 ──
    public record Pick(Long id, String key, String name, String role, String want, String thumb) {}
    public record WorldPick(String kind, String ref, String name, String tagline, String img, List<Pick> cast) {}

    // ── 초안 ──
    /** 주인공. who = 어떤 사람인가, want = 무엇을 바라는가(비울 수 있다), age = 비울 수 있다. */
    public record Hero(String name, Integer age, String who, String want) {}
    public record Heroes(List<Hero> heroes) {}
    public record Want(String who, String want) {}
    /** 부(部) 하나. 제안에서는 text가 한두 문장, 살을 붙인 뒤에는 그 부의 줄거리다. */
    public record Part(String name, String text) {}
    /** rich: parts를 이어 붙인 전체 줄거리(유저가 고칠 수 있다). teaser: 결말을 가린 부별 한 줄. */
    public record Enriched(String title, String blurb, String rich, String meRole, List<Want> wants, List<Part> teaser) {}
    /** q: 작품을 끌고 가는 질문. parts의 마지막은 결말을 말하지 않는다. */
    public record Pitch(String t, String s, String q, List<Part> parts, String tag, String why) {}
    public record Pitches(List<Pitch> pitches) {}

    // ── 들어가기 ──
    /** block: null이면 들어갈 수 있다. NO_AGE(나이가 비었다) | SAME_NAME(등장인물과 이름이 같다) */
    public record RolePick(String ref, String key, String name, String line, String block, Long personaId) {}
    public record RolesView(List<RolePick> roles, int slotLimit, int slotUsed) {}
    /** 페르소나면 reasons, 등장인물이면 want·secret. */
    public record HintView(List<String> reasons, String want, String secret) {}
    public record RoleView(String key, String name, String line, String weight, String reason) {}

    // ── 이야기 ──
    public record NovelCard(Long id, String title, String status, int open, int made, int total, boolean finished, String worldName,
                            String img, String updatedAt) {}

    /** tie: 이야기가 시작될 때 주인공과의 사이. 처음 만나는 사이거나 주인공이 없는 이야기면 null */
    public record CastView(String key, String name, String seal, String role, Long characterId, String slug, String img, String thumb, String tie) {}
    public record PersonView(String who, String text, boolean changed) {}
    public record DoorView(String who, String whoName, String title, String sub) {}

    /** def·sum은 지나갔거나 내가 남긴 에피소드에만 있다. */
    public record EpisodeView(String key, String title, String place, String time, String lead, String emo, List<String> who,
                              String pre, String hint, List<DoorView> doors, String def, String was, boolean differs,
                              Long keptId, Long playingId, String sum, String question, RoleView by, RoleView playingBy, String left) {}

    public record SideView(Long sceneId, String who, String place, String time, String wish, boolean kept, String sum, RoleView by, String left) {}

    /** news·sides·peopleAfter는 닫힌 장에만 있다. peopleNow는 이 장이 열렸을 때(남긴 기록이 있으면 그 직후). */
    public record ChapterView(int no, String name, String date, List<EpisodeView> episodes, List<News> news, List<SideView> sides,
                              List<PersonView> people) {}

    /** open=false면 그림에는 쓰지만 장면 넣기에서는 고를 수 없다. */
    public record PlaceView(String key, String name, String desc, java.util.Map<String, String> img, boolean open) {}
    public record AwayView(String who, String why) {}

    /** status: NONE(그대로 열린다) | RUNNING | FAILED | READY */
    public record RewriteView(String status) {}
    // ripple: 앞에서 바꾼 일이 이어져, 이번 장의 결과와 상관없이 다음 장을 다시 써야 한다

    public record NovelView(Long id, String title, String status, String error, int open, int made, int total, boolean finished,
                            String blurb, String worldName, Me me, List<CastView> cast, List<PlaceView> places,
                            List<ChapterView> chapters, List<PersonView> start, boolean original, boolean canAdd, List<AwayView> away, RewriteView rewrite,
                            int turnEnergy, boolean ripple) {}

    // ── 장면 ──
    // busy: 이 장면의 턴이 지금 돌고 있다. 화면은 끝날 때까지 기다렸다 다시 읽는다.
    public record MsgView(String role, String text, List<Beat> beats) {}
    public record ResultView(String sum, boolean moved, String without, List<PersonView> people, String left) {}
    public record SceneView(Long id, Long novelId, String kind, int chapter, String episodeKey, String title, String who, String place,
                            String time, String tag, List<MsgView> messages, List<String> choices, int turn, int maxTurns,
                            boolean settled, boolean kept, ResultView result, boolean busy, RoleView by) {}

    /** 턴 SSE의 마지막 이벤트. */
    public record TurnDone(List<String> choices, int turn, int maxTurns, boolean settled) {}
    public record TurnError(String code, String message) {}
    public record Created(Long id) {}

}
