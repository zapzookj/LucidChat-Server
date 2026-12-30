package com.spring.aichat.service.novel;

import com.spring.aichat.domain.novel.Novel;
import com.spring.aichat.domain.novel.NovelScene;
import com.spring.aichat.dto.novel.NovelDtos.*;
import com.spring.aichat.service.novel.NovelBook.Rec;
import com.spring.aichat.service.novel.NovelDocs.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** [docs/76] 화면에 보일 이야기. 아직 안 열린 장, 안 지난 결과는 싣지 않는다. */
final class NovelViews {

    private NovelViews() {}

    static NovelView novel(Novel n, NovelBook b, List<NovelScene> scenes, RewriteView rewrite, int making, int turnEnergy) {
        Setup s = b.setup();
        boolean ready = b.plan() != null;
        List<ChapterView> chapters = new ArrayList<>();
        if (ready) for (int c = 1; c <= Math.min(b.open(), b.written()); c++) chapters.add(chapter(b, scenes, c));
        boolean live = ready && b.open() <= b.total();
        End end = ready && n.isFinished() ? b.state().end() : null;
        return new NovelView(n.getId(), n.getTitle(), n.getStatus(), n.getError(), n.getOpenNo(), n.getMade(), n.isReady() ? n.getTotal() : making,
            n.isReady() && n.isFinished(), s.blurb(), s.world().name(), s.me(), s.cast().stream().map(c -> cast(c, s.ofHero())).toList(),
            ready ? places(b) : List.of(), chapters, people(b.startPeople(), Set.of()), s.fromOriginal(),
            live && b.open() <= b.written() ? b.absent(b.open()).stream().map(a -> new AwayView(a.who(), a.why())).toList() : List.of(),
            rewrite, turnEnergy, live && b.open() < b.written() ? big(b.chapter(b.open() + 1)).place() : null,
            ready && b.plan().outline() != null ? NovelBook.nn(b.plan().outline().parts()).stream().limit(part(b)).toList() : List.of(),
            end == null || !end.done() || NovelBook.blank(end.text()) ? null : new EndView(end.title(), end.text(), NovelBook.nn(end.people()).stream().map(p -> new PersonView(p.who(), p.text(), false)).toList()));
    }

    private static int part(NovelBook b) {
        int now = Math.min(b.open(), b.total());
        return (int) java.util.stream.IntStream.rangeClosed(1, now).filter(i -> b.plan().partStart(i) == i).count();
    }

    /** 그 장을 대표하는 장면 — 가장 큰 것. */
    private static Episode big(Chapter c) {
        return c.episodes().stream().filter(e -> !Episode.mine(e.key())).min(java.util.Comparator.comparing(Episode::weight)).orElseThrow();
    }

    /** 아직 이야기에 나오지 않은 장소는 이름도 보내지 않는다. */
    private static List<PlaceView> places(NovelBook b) {
        int now = Math.min(b.open(), b.total());
        return b.setup().places().stream().filter(p -> p.seenAt(now))
            .map(p -> new PlaceView(p.key(), p.name(), p.desc(), p.img(), p.openAt(now))).toList();
    }

    /** 원작의 '나'로 읽는 이야기에는 누구로 들어갔는지를 보이지 않는다. */
    private static RoleView role(NovelBook b, Rec r) {
        if (b.setup().fromOriginal()) return null;
        Role x = b.role(r);
        return new RoleView(x.key(), x.name(), x.role(), x.castKey() != null ? Role.MAIN : x.weight(), x.reason());
    }

    static CastView cast(Cast c, boolean hero) {
        return new CastView(c.key(), c.name(), c.seal(), c.role(), c.characterId(), c.slug(), c.img(), c.thumb(),
            hero && !NovelBook.blank(c.toMe()) && !c.toMe().startsWith("처음 만나는") ? c.toMe() : null);
    }

    private static ChapterView chapter(NovelBook b, List<NovelScene> scenes, int c) {
        boolean closed = c < b.open();
        Chapter ch = b.chapter(c), base = b.base(c);
        List<Rec> kept = b.kept(c);
        double head = b.head(c);
        List<EpisodeView> es = new ArrayList<>();
        for (Episode e : ch.episodes()) {
            Rec k = kept.stream().filter(r -> e.key().equals(r.episodeKey())).findFirst().orElse(null);
            Rec p = b.playing(c);
            if (p != null && !e.key().equals(p.episodeKey())) p = null;
            double pos = b.pos(c, e.key());
            String state = k != null ? "done" : closed || pos <= head ? "gone" : "on";
            boolean over = !"on".equals(state), dif = b.differs(c, e);
            Made m = b.made(e.key());
            Result r = k == null ? null : k.result();
            es.add(new EpisodeView(e.key(), pos, e.weight(), state, e.title(), e.place(), e.spot(), e.time(), e.lead(), e.emo(), e.who(), e.pre(),
                over ? List.of() : e.doors().stream().map(d -> new DoorView(d.who(), d.whoName(), d.title(), d.sub())).toList(),
                over && !NovelBook.blank(e.def()) ? e.def() : null, dif ? org(NovelBook.episode(base, e.key()), over) : null,
                r != null && r.moved(), k == null ? null : k.sceneId(), p == null ? null : p.sceneId(), r == null ? null : r.sum(),
                k == null ? null : role(b, k), r == null || b.setup().fromOriginal() ? null : r.left(), m != null, m == null ? null : m.say(), m == null ? null : m.name()));
        }
        // 예전 규칙으로 장과 장 사이에 넣었던 장면 — 그 장의 맨 끝에 다녀온 곳으로 보인다
        for (Rec r : b.sides(c)) if (r.kept() && r.result() != null) {
            NovelScene s = scenes.stream().filter(x -> x.getId().equals(r.sceneId())).findFirst().orElseThrow();
            es.add(new EpisodeView("s" + r.sceneId(), 1000 + es.size(), Episode.SMALL, "done", b.name(r.who()) + ", 단둘이", s.getPlaceKey(), null, s.getTimeKey(), r.who(), "neutral",
                List.of(r.who()), "", List.of(), null, null, false, r.sceneId(), null, r.result().sum(), role(b, r), r.result().left(), false, null, null));
        }
        Set<String> mine = new HashSet<>();
        List<PersonView> people = people(closed ? b.people(c, true, mine) : b.now(c, mine), mine);
        return new ChapterView(c, ch.name(), ch.date(), es, closed ? b.news(c) : List.of(), people, closed ? List.of() : NovelBook.nn(ch.ideas()));
    }

    /** 원래 결과는 지나간 장면에서만 — 들어가기 전에 보이면 이번 결과를 미리 알려 주는 셈이다. */
    private static OrgView org(Episode o, boolean over) {
        return o == null ? new OrgView(null, null, null, List.of(), null, null) : new OrgView(o.title(), o.place(), o.lead(), o.who(), o.pre(), over ? o.def() : null);
    }

    static List<PersonView> people(Map<String, String> now, Set<String> mine) {
        return now.entrySet().stream().map(e -> new PersonView(e.getKey(), e.getValue(), mine.contains(e.getKey()))).toList();
    }

    /** 지금 이 장면에서 인물들이 나를 어떻게 여기는가. 사이가 쌓이지 않는 자리면 null. */
    static List<Bond> bonds(NovelBook b, Rec rec, List<Msg> msgs) {
        Role me = b.role(rec);
        if (!NovelBook.bonded(me)) return null;
        Map<String, Bond> m = b.bonds(me, rec.chapter(), rec.side() ? Double.POSITIVE_INFINITY : b.pos(rec.chapter(), rec.episodeKey()));
        for (Msg x : msgs) NovelBook.add(m, x.bonds());
        return List.copyOf(m.values());
    }

    static SceneView scene(NovelScene s, NovelBook b, Rec rec, List<Msg> msgs, Result result, int maxTurns, boolean busy) {
        Episode e = s.isEpisode() ? NovelBook.episode(b.chapter(s.getChapterNo()), s.getEpisodeKey()) : null;
        Msg last = msgs.isEmpty() ? null : msgs.get(msgs.size() - 1);
        ResultView rv = result == null ? null : new ResultView(result.sum(), result.moved(), e == null || NovelBook.blank(e.def()) ? null : e.def(),
            NovelBook.nn(result.people()).stream().map(p -> new PersonView(p.who(), p.text(), true)).toList(), result.left());
        return new SceneView(s.getId(), s.getNovelId(), s.getKind(), s.getChapterNo(), s.getEpisodeKey(),
            e != null ? e.title() : b.name(s.getWhoKey()) + ", 단둘이", s.getWhoKey(), s.getPlaceKey(), s.getTimeKey(),
            e != null ? NovelBook.blank(e.hint()) ? null : e.hint() : s.getWish(),
            msgs.stream().map(m -> new MsgView(m.role(), m.text() != null && "me".equals(m.role()) ? m.text() : null, m.beats(), m.bonds())).toList(),
            last == null || last.choices() == null ? List.of() : last.choices(), s.getTurn(), maxTurns, s.isSettled(), s.isKept(), rv, busy, role(b, rec), e == null ? null : e.spot(), bonds(b, rec, msgs));
    }
}
