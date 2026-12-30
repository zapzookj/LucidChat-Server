package com.spring.aichat.dto.novel;

import com.spring.aichat.service.novel.NovelDocs.*;

import java.util.List;

/** [docs/76] 이야기 API 계약. ⚠ 아직 안 열린 장의 내용·안 지난 결과(def)는 여기 실리지 않는다(스포일러 방지는 서버가 한다). */
public final class NovelDtos {

    private NovelDtos() {}

    // ── 요청 ──
    /** ticket: 누를 때마다 새로 만드는 번호. 끊겨서 다시 물을 때 같은 번호를 보내면 쓰던 것을 이어받는다. */
    /** hero: 주인공. 이야기는 이 사람을 중심으로 짠다. parts: 캐릭터 id → LEAD(주연) | SUPPORT(조연). 없는 인물은 AI가 정한다. */
    /**
     * tone: 유저가 적은 분위기(비울 수 있다). seen: 이미 보여 준 제안. fix가 있으면 지금 줄거리(line)를 그 부탁대로 고친다 —
     * title·blurb·question·power·meRole·wants는 그때 함께 보내는 지금 글이다.
     */
    public record DraftRequest(String worldKind, String worldRef, List<Long> characterIds, java.util.Map<Long, String> parts, String line, Hero hero, String ticket,
                               String tone, List<String> seen, String fix, String title, String blurb, String question, String power, String meRole, List<Want> wants) {}
    public record MakeRequest(String worldKind, String worldRef, List<Long> characterIds, java.util.Map<Long, String> parts, String title, String line, String blurb,
                              Hero hero, String meRole, List<Want> wants, String tone, String question, String power) {}
    /** as: 누구로("p:페르소나 id" | "s" 작품에 적힌 사람(주인공) | "c:인물 key"). 비면 주인공으로 들어간다. 주인공은 늘 주연이다. weight: MAIN|SUB|EXTRA */
    public record SceneRequest(String episodeKey, Integer door, String as, String weight, String reason) {}
    /**
     * 내가 만드는 장면.
     *
     * @param after 이 장면 바로 뒤에 넣는다. 비면 장의 첫머리. 고칠 때는 보지 않는다
     * @param say   무슨 일이 벌어지는가(비울 수 있다)
     * @param size  A 크게 갈려요 | B 조금 바뀔 수 있어요 | C 가볍게 들러요
     * @param place 가 본 곳의 key. 비면 spot(직접 적은 장소)
     * @param name  장면 이름(비면 내용에서 짓는다)
     */
    public record MadeRequest(String after, String say, String size, List<String> who, String place, String spot, String name) {}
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
    /**
     * rich: parts를 이어 붙인 전체 줄거리(유저가 고칠 수 있다). teaser: 결말을 가린 부별 한 줄.
     *
     * @param tone  유저가 적은 분위기를 이 작품에 맞게 풀어 쓴 글. 설계도와 장면이 이것을 본다
     * @param power 분위기 때문에 주인공에게 새로 준 힘. 없으면 빈칸
     * @param note  부탁대로 고친 것 한 문장(고칠 때만)
     */
    public record Enriched(String title, String blurb, String rich, String meRole, List<Want> wants, List<Part> teaser, String tone, String question, String power, String note) {}
    /** q: 작품을 끌고 가는 질문. parts의 마지막은 결말을 말하지 않는다. */
    public record Pitch(String t, String s, String q, List<Part> parts, String tag) {}
    public record Pitches(List<Pitch> pitches) {}

    // ── 들어가기 ──
    /** block: null이면 들어갈 수 있다. SAME_NAME(등장인물과 이름이 같다) */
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

    /**
     * 장면 하나.
     *
     * @param pos       장 안의 차례. 같은 값이면 겹친 장면이다
     * @param state     on 들어갈 수 있다 | done 다녀왔다 | gone 지나갔다
     * @param def       내가 없을 때의 결과. 지나갔거나 다녀온 장면에만 있다
     * @param org       앞에서 바꾼 일로 글이 달라졌으면 원래 글. 새로 생긴 장면이면 title이 null
     * @param moved     내가 이야기를 바꾼 곳인가
     * @param mine      내가 만든 장면인가. 그러면 say·name은 유저가 적은 그대로다
     */
    public record EpisodeView(String key, double pos, String size, String state, String title, String place, String spot, String time, String lead, String emo,
                              List<String> who, String pre, List<DoorView> doors, String def, OrgView org, boolean moved, Long keptId, Long playingId,
                              String sum, RoleView by, String left, boolean mine, String say, String name) {}
    public record OrgView(String title, String place, String lead, List<String> who, String pre, String def) {}

    /** people은 닫힌 장이면 그 장이 끝난 때, 열린 장이면 지금이다. ideas는 열린 장에만 있다. */
    public record ChapterView(int no, String name, String date, List<EpisodeView> episodes, List<News> news, List<PersonView> people, List<Idea> ideas) {}

    /** open=false면 그림에는 쓰지만 장면 만들기에서는 고를 수 없다. */
    public record PlaceView(String key, String name, String desc, java.util.Map<String, String> img, boolean open) {}
    public record AwayView(String who, String why) {}

    /** status: NONE(바로 열린다) | RUNNING | FAILED | READY. what: 무엇을 쓰는가 — CHAPTER(다음 장 하나) | PART(다음 부) | END(결말) */
    public record RewriteView(String status, String what) {}
    public record EndView(String title, String text, List<PersonView> people) {}

    /**
     * @param away      지금 만날 수 없는 인물
     * @param nextPlace 다음 장의 문틈으로 보일 장소. 아직 안 쓴 장이면 null
     * @param parts     열린 부의 제목. 제목이 없는 이야기면 빈 배열
     * @param end       결말. 끝까지 갔을 때만 있다
     */
    public record NovelView(Long id, String title, String status, String error, int open, int made, int total, boolean finished,
                            String blurb, String worldName, Me me, List<CastView> cast, List<PlaceView> places,
                            List<ChapterView> chapters, List<PersonView> start, boolean original, List<AwayView> away, RewriteView rewrite,
                            int turnEnergy, String nextPlace, List<String> parts, EndView end) {}

    // ── 장면 ──
    // busy: 이 장면의 턴이 지금 돌고 있다. 화면은 끝날 때까지 기다렸다 다시 읽는다.
    /** bonds: 이 턴에 움직인 사이(변화량) */
    public record MsgView(String role, String text, List<Beat> beats, List<Bond> bonds) {}
    public record ResultView(String sum, boolean moved, String without, List<PersonView> people, String left) {}
    public record SceneView(Long id, Long novelId, String kind, int chapter, String episodeKey, String title, String who, String place,
                            String time, String tag, List<MsgView> messages, List<String> choices, int turn, int maxTurns,
                            boolean settled, boolean kept, ResultView result, boolean busy, RoleView by, String spot, List<Bond> bonds) {}

    /** 턴 SSE의 마지막 이벤트. gains = 이 턴에 실제로 움직인 만큼, bonds = 그래서 지금. 사이가 쌓이지 않는 자리면 bonds가 null이다. */
    public record TurnDone(List<String> choices, int turn, int maxTurns, boolean settled, List<Bond> gains, List<Bond> bonds) {}
    public record TurnError(String code, String message) {}
    public record Created(Long id) {}

}
