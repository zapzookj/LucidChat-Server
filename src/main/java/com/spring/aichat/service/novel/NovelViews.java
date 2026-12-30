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

    static NovelView novel(Novel n, NovelBook b, List<NovelScene> scenes, String rewrite, int turnEnergy) {
        Setup s = b == null ? null : b.setup();
        List<ChapterView> chapters = new ArrayList<>();
        if (b != null && b.plan() != null) {
            for (int c = 1; c <= Math.min(b.open(), b.total()); c++) chapters.add(chapter(b, scenes, c));
        }
        boolean canAdd = b != null && b.plan() != null && b.canAdd();
        return new NovelView(n.getId(), n.getTitle(), n.getStatus(), n.getError(), n.getOpenNo(), n.getMade(), n.getTotal(),
            n.isReady() && n.isFinished(), s == null ? "" : s.blurb(), s == null ? "" : s.world().name(), s == null ? null : s.me(),
            s == null ? List.of() : s.cast().stream().map(c -> cast(c, s.ofHero())).toList(), s == null || b.plan() == null ? List.of() : places(b),
            chapters, b == null ? List.of() : people(b.startPeople(), Set.of()), s != null && s.fromOriginal(), canAdd,
            canAdd ? b.away(b.open() - 1).stream().map(a -> new AwayView(a.who(), a.why())).toList() : List.of(),
            new RewriteView(rewrite), turnEnergy, b != null && b.plan() != null && b.ripples(b.open()));
    }

    /** 아직 이야기에 나오지 않은 장소는 이름도 보내지 않는다. */
    private static List<PlaceView> places(NovelBook b) {
        int now = Math.min(b.open(), b.total());
        return b.setup().places().stream().filter(p -> p.seenAt(now))
            .map(p -> new PlaceView(p.key(), p.name(), p.desc(), p.img(), p.openAt(now - 1))).toList();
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
        Rec kept = b.kept(c), playing = b.playing(c);
        List<EpisodeView> es = new ArrayList<>();
        for (int i = 0; i < ch.episodes().size(); i++) {
            Episode e = ch.episodes().get(i);
            boolean k = kept != null && e.key().equals(kept.episodeKey());
            boolean dif = b.differs(c, e);
            es.add(new EpisodeView(e.key(), e.title(), e.place(), e.time(), e.lead(), e.emo(), e.who(), e.pre(), e.hint(),
                closed ? List.of() : e.doors().stream().map(d -> new DoorView(d.who(), d.whoName(), d.title(), d.sub())).toList(),
                closed || k ? e.def() : null, dif ? was(base, e, closed) : null, dif,
                k ? kept.sceneId() : null, playing != null && e.key().equals(playing.episodeKey()) ? playing.sceneId() : null,
                k && kept.result() != null ? kept.result().sum() : null, b.setup().fromOriginal() ? null : e.question(),
                k ? role(b, kept) : null, playing != null && e.key().equals(playing.episodeKey()) ? role(b, playing) : null,
                k && kept.result() != null && !b.setup().fromOriginal() ? kept.result().left() : null));
        }
        List<SideView> sides = !closed ? List.of() : b.sides(c).stream().map(r -> {
            NovelScene s = scenes.stream().filter(x -> x.getId().equals(r.sceneId())).findFirst().orElseThrow();
            return new SideView(s.getId(), s.getWhoKey(), s.getPlaceKey(), s.getTimeKey(), s.getWish(), s.isKept(),
                r.result() == null ? null : r.result().sum(), role(b, r), r.result() == null ? null : r.result().left());
        }).toList();
        Set<String> mine = new HashSet<>();
        List<PersonView> people = people(closed ? b.people(c, true, mine) : now(b, c, kept, mine), mine);
        return new ChapterView(c, ch.name(), ch.date(), es, closed ? b.news(c) : List.of(), sides, people);
    }

    /** 열린 장의 근황 — 시작할 때 그대로, 남긴 기록이 있으면 그 결과만 덮는다(지나가지 않은 다른 에피소드는 알리지 않는다). */
    private static Map<String, String> now(NovelBook b, int c, Rec kept, Set<String> mine) {
        Map<String, String> m = b.people(c - 1, true, mine);
        if (kept != null && kept.result() != null) {
            for (Status s : NovelBook.nn(kept.result().people())) if (m.containsKey(s.who())) {
                m.put(s.who(), s.text());
                mine.add(s.who());
            }
        }
        return m;
    }

    /** 원래 결과는 지나간 장에서만 — 다시 쓴 장도 결말이 비슷해서, 열린 장에서 보이면 이번 결과를 미리 알려 주는 셈이다. */
    private static String was(Chapter base, Episode e, boolean closed) {
        Episode o = NovelBook.episode(base, e.key());
        if (o == null) return "내가 한 일로 새로 생긴 장면이에요.";
        if (!Objects.equals(o.title(), e.title())) return "원래 이 자리에는 ‘" + o.title() + "’ 장면이 있었어요." + (closed ? " " + o.def() : "");
        return closed && !Objects.equals(o.def(), e.def()) ? "원래 이야기에서는: " + o.def() : "내가 한 일로 달라진 장면이에요.";
    }

    static List<PersonView> people(Map<String, String> now, Set<String> mine) {
        return now.entrySet().stream().map(e -> new PersonView(e.getKey(), e.getValue(), mine.contains(e.getKey()))).toList();
    }

    static SceneView scene(NovelScene s, NovelBook b, Rec rec, List<Msg> msgs, Result result, int maxTurns, boolean busy) {
        Episode e = s.isEpisode() ? NovelBook.episode(b.chapter(s.getChapterNo()), s.getEpisodeKey()) : null;
        Msg last = msgs.isEmpty() ? null : msgs.get(msgs.size() - 1);
        ResultView rv = result == null ? null : new ResultView(result.sum(), result.moved(), e == null ? null : e.def(),
            NovelBook.nn(result.people()).stream().map(p -> new PersonView(p.who(), p.text(), true)).toList(), result.left());
        return new SceneView(s.getId(), s.getNovelId(), s.getKind(), s.getChapterNo(), s.getEpisodeKey(),
            e != null ? e.title() : b.name(s.getWhoKey()) + ", 단둘이", s.getWhoKey(), s.getPlaceKey(), s.getTimeKey(),
            e != null ? e.hint() : s.getWish(),
            msgs.stream().map(m -> new MsgView(m.role(), m.text() != null && "me".equals(m.role()) ? m.text() : null, m.beats())).toList(),
            last == null || last.choices() == null ? List.of() : last.choices(), s.getTurn(), maxTurns, s.isSettled(), s.isKept(), rv, busy, role(b, rec));
    }
}
