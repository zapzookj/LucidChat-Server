package com.spring.aichat.service.novel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.spring.aichat.config.NovelProperties;
import com.spring.aichat.domain.novel.Novel;
import com.spring.aichat.domain.novel.NovelRepository;
import com.spring.aichat.domain.novel.NovelScene;
import com.spring.aichat.domain.novel.NovelSceneRepository;
import com.spring.aichat.domain.user.EnergySplit;
import com.spring.aichat.domain.enums.CharacterGender;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.domain.user.UserPersona;
import com.spring.aichat.domain.user.UserPersonaRepository;
import com.spring.aichat.domain.user.UserRepository;
import com.spring.aichat.dto.novel.NovelDtos.*;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.exception.NotFoundException;
import com.spring.aichat.security.PromptInjectionGuard;
import com.spring.aichat.service.cache.RedisCacheService;
import com.spring.aichat.service.novel.NovelBook.Rec;
import com.spring.aichat.service.novel.NovelDocs.*;
import com.spring.aichat.service.novel.NovelLlmClient.NovelLlmException;
import com.spring.aichat.service.novel.NovelLlmClient.Turn;
import com.spring.aichat.service.persona.UserPersonaService;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;

/**
 * [docs/76] 이야기 — 만들기, 장 열기, 장면, 남기기, 되돌리기.
 *
 * <p>규칙은 서버가 지킨다: 시간은 앞으로만 간다(함께한 장면보다 앞이나 같은 때의 장면에는 못 들어간다), 엑스트라와 가벼운 장면은 이야기를 못 바꾼다,
 * 장면 만들기는 열린 장의 아직 지나지 않은 자리에만, 뒤 장은 앞 장의 결과가 정해진 뒤에만 열린다. 장은 부(部)에 도착할 때마다 그때까지의 일을 보고 쓴다. LLM을 기다리는 동안 DB 트랜잭션을 쥐지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NovelService {

    private final NovelRepository novels;
    private final NovelSceneRepository scenes;
    private final UserRepository users;
    private final NovelDbWorker db;
    private final NovelLlmClient llm;
    private final NovelProperties props;
    private final NovelCastingService casting;
    private final UserPersonaService personas;
    private final UserPersonaRepository personaRows;
    private final PromptInjectionGuard guard;
    private final RedisCacheService cache;
    private final ObjectMapper om;
    private final jakarta.persistence.EntityManager em;

    /** 스토리 라인의 최대 길이 — 4부 줄거리 전체가 들어간다. 화면(NovelCreate)과 같은 값. */
    static final int MAX_LINE = 6000;
    static final int MAX_TONE = 600;
    static final int MAX_POWER = 400;

    private final ExecutorService jobs = pool("novel-job", 6);
    private final ExecutorService flows = pool("novel-flow", 6);     // 새로 짜는 10분짜리 일에 남의 '다음 장'이 밀리지 않게 한다
    private final ExecutorService drafts = pool("novel-draft", 12);
    private final ExecutorService turns = pool("novel-turn", 24);
    /** 이 서버에서 실제로 돌고 있는 작업. 여기 없는데 '작업 중'이면 서버가 도중에 꺼진 것이다. */
    private final Set<String> live = ConcurrentHashMap.newKeySet();
    private final Set<Long> busyScenes = ConcurrentHashMap.newKeySet();

    private static ExecutorService pool(String name, int n) {
        return Executors.newFixedThreadPool(n, r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdown() {
        jobs.shutdownNow();
        flows.shutdownNow();
        drafts.shutdownNow();
        turns.shutdownNow();
    }

    // ━━━━━━━━━━ 고르기·초안 ━━━━━━━━━━

    public List<WorldPick> worlds(String username) {
        requireOn();
        return db.call(() -> casting.worlds(user(username).getId()));
    }

    /** 주인공 후보 3명. 유저가 골라 고쳐 쓴다. */
    public Heroes heroes(String username, DraftRequest q) {
        Setup s = draft(username, new DraftRequest(q.worldKind(), q.worldRef(), q.characterIds(), null, "", new Hero("주인공", null, "", ""), q.ticket(),
            null, null, null, null, null, null, null, null, null));
        return resume(username, q.ticket(), () -> twice("주인공 후보", () -> {
            List<Hero> l = NovelBook.nn(llm.json("주인공 후보", props.judgeModel(), "medium", 8000, NovelPrompts.heroSystem(), NovelPrompts.heroUser(s),
                NovelSchemas.heroes(), Heroes.class, null).heroes()).stream().filter(h -> !NovelBook.blank(h.name()) && !NovelBook.blank(h.who()))
                .filter(h -> s.cast().stream().noneMatch(c -> NovelScript.names(c.name(), null).contains(h.name().trim()))).limit(3).toList();
            if (l.isEmpty()) throw new NovelLlmException("CUT", "쓸 수 있는 주인공 후보가 없습니다", null);
            return new Heroes(l);
        }));
    }

    public Enriched enrich(String username, DraftRequest q) {
        Setup s = draft(username, q);
        if (NovelBook.blank(q.line())) throw bad("스토리 라인을 적어 주세요.");
        record P(String name, String text, String teaser) {}
        record Out(String title, String blurb, List<P> parts, String meRole, List<Want> wants, String tone, String question, String power, String note) {}
        String fix = free(q.fix(), 1000);
        boolean fixing = !fix.isEmpty();
        var now = new NovelPrompts.Now(plain(q.title(), 60), free(q.blurb(), 1000), plain(q.question(), 300), plain(q.meRole(), 60), free(q.power(), MAX_POWER));
        String what = fixing ? "줄거리 고치기" : "살 붙이기";
        Out o = resume(username, q.ticket(), () -> twice(what, () -> {
            Out x = llm.json(what, props.planModel(), props.planEffort(), 32000, NovelPrompts.ideaSystem(), fixing ? NovelPrompts.fixUser(s, now, fix) : NovelPrompts.enrichUser(s),
                NovelSchemas.enrich(keys(s), fixing), Out.class, null);
            if (NovelBook.nn(x.parts()).size() != NovelProperties.PARTS) throw new NovelLlmException("CUT", "줄거리가 " + NovelBook.nn(x.parts()).size() + "부입니다", null);
            return x;
        }));
        StringBuilder rich = new StringBuilder();
        for (int i = 0; i < o.parts().size(); i++) {
            rich.append(i == 0 ? "" : "\n\n").append(i + 1).append("부 ").append(o.parts().get(i).name()).append('\n').append(o.parts().get(i).text());
        }
        return new Enriched(o.title(), o.blurb(), cut(rich.toString(), MAX_LINE), o.meRole(), o.wants(),
            o.parts().stream().map(p -> new Part(p.name(), p.teaser())).toList(), cut(o.tone(), MAX_TONE), o.question(), cut(o.power(), MAX_POWER), o.note());
    }

    public Pitches pitches(String username, DraftRequest q) {
        Setup s = draft(username, q);
        List<String> old = NovelBook.nn(q.seen()), seen = old.stream().skip(Math.max(0, old.size() - 12)).map(t -> plain(t, 400)).filter(t -> !t.isBlank()).toList();
        return resume(username, q.ticket(), () -> twice("이야기 제안", () -> {
            List<Pitch> l = NovelBook.nn(llm.json("이야기 제안", props.planModel(), props.planEffort(), 32000, NovelPrompts.ideaSystem(), NovelPrompts.pitchUser(s, seen),
                NovelSchemas.pitches(), Pitches.class, null).pitches()).stream().filter(p -> NovelBook.nn(p.parts()).size() == NovelProperties.PARTS).toList();
            if (l.size() < 2) throw new NovelLlmException("CUT", "쓸 수 있는 제안이 " + l.size() + "개입니다", null);
            return new Pitches(l);
        }));
    }

    private record Draft(String username, long at, CompletableFuture<Object> out) {}

    /** 1분 넘게 걸리는 초안. 휴대폰에서 화면을 옮기면 연결이 끊긴다 → 같은 번호로 다시 물으면 처음부터 다시 쓰지 않고 이어받는다. */
    private final Map<String, Draft> asked = new ConcurrentHashMap<>();
    private static final long DRAFT_KEEP_MS = 10 * 60_000;

    @SuppressWarnings("unchecked")
    private <T> T resume(String username, String ticket, java.util.function.Supplier<T> call) {
        requireLlm();
        long now = System.currentTimeMillis();
        asked.values().removeIf(d -> d.out().isDone() && now - d.at() > DRAFT_KEEP_MS);
        String key = username + "|" + (NovelBook.blank(ticket) ? UUID.randomUUID().toString() : cut(ticket, 64));
        Draft d;
        synchronized (asked) {
            d = asked.get(key);
            if (d == null) {
                if (asked.values().stream().filter(x -> x.username().equals(username) && !x.out().isDone()).count() >= 2) throw conflict("앞에서 부탁한 이야기를 아직 쓰고 있어요. 조금 뒤에 다시 눌러 주세요.");
                d = new Draft(username, now, CompletableFuture.supplyAsync(call::get, drafts));
                asked.put(key, d);
            }
        }
        try {
            return (T) d.out().join();
        } catch (CompletionException e) {
            asked.remove(key, d);   // 실패는 남기지 않는다
            if (e.getCause() instanceof NovelLlmException x) throw new BusinessException(ErrorCode.EXTERNAL_API_ERROR, message(x));
            throw e.getCause() instanceof RuntimeException r ? r : e;
        }
    }

    private Setup draft(String username, DraftRequest q) {
        requireOn();
        return db.call(() -> casting.setup(user(username), q.worldKind(), q.worldRef(), q.characterIds(), q.parts(), cut(q.line(), MAX_LINE), "", free(q.tone(), MAX_TONE),
            me(q.hero(), ""), NovelBook.nn(q.wants())));
    }

    /** 유저가 적은 여러 줄 글 — 지시문의 제목이나 꼬리표로 읽힐 것을 뺀다. */
    private String free(String t, int n) {
        return cut(guard.sanitizePersona(nz(t)).replaceAll("[<>]", "").replaceAll("(?m)^\\s*#+\\s*", "").trim(), n);
    }

    /** 살을 붙이지 않고 쓰는 글(power가 오지 않는다)은 AI가 힘을 정해 줄 자리가 없었다. 확인 단계에서 힘을 지운 것(빈칸)과는 다르다. */
    private String tone(MakeRequest q) {
        String t = free(q.tone(), MAX_TONE);
        return t.isEmpty() || q.power() != null ? t : t + "\n이 분위기가 주인공의 남다른 힘이나 재주를 바라면, 이 세계에 어울리는 것이 소개에 적혀 있는 것으로 본다.";
    }

    private static String nz(String t) { return t == null ? "" : t; }

    /** 유저가 적은 주인공. 적은 것이 없으면 이름은 닉네임, 처지는 AI가 붙인 것이 된다. */
    private Me me(Hero h, String role) {
        if (h == null) return new Me("", role, "", "", true);
        String who = free(h.who(), Integer.MAX_VALUE);
        Integer age = h.age() == null || h.age() < 1 || h.age() > 9999 ? null : h.age();
        return new Me(plain(h.name(), 30), NovelBook.blank(role) ? plain(firstLine(who), 61) : role, (age == null ? "" : age + "세. ") + who, plain(h.want(), 300), true);
    }

    private static List<String> keys(Setup s) { return s.cast().stream().map(Cast::key).toList(); }

    // ━━━━━━━━━━ 만들기 ━━━━━━━━━━

    public Created make(String username, MakeRequest q) {
        requireOn();
        if (NovelBook.blank(q.line())) throw bad("스토리 라인을 적어 주세요.");
        requireLlm();
        String jobId = UUID.randomUUID().toString();
        live.add(jobId);
        Long id;
        try {
            id = db.call(() -> {
                User u = locked(user(username).getId());
                if (novels.countByUserId(u.getId()) >= props.maxNovels()) throw conflict("이야기는 " + props.maxNovels() + "편까지 둘 수 있어요.");
                if (novels.findByUserIdOrderByUpdatedAtDesc(u.getId()).stream().filter(x -> Novel.MAKING.equals(x.getStatus()) && live.contains(String.valueOf(x.getJobId()))).count() >= 2)
                    throw conflict("지금 쓰고 있는 이야기가 끝난 뒤에 새로 만들 수 있어요.");
                String ask = plain(q.question(), 300), power = free(q.power(), MAX_POWER);
                Me me = me(q.hero(), plain(q.meRole(), 60));
                if (!power.isEmpty()) me = new Me(me.name(), me.role(), (me.brief() + "\n" + power).trim(), me.want(), me.hero());   // 소개에 적힌 힘만 장면에서 통한다
                Setup s = casting.setup(u, q.worldKind(), q.worldRef(), q.characterIds(), q.parts(), (ask.isEmpty() ? "" : "작품을 끌고 가는 질문: " + ask + "\n\n") + cut(q.line(), MAX_LINE),
                    cut(q.blurb(), 1000), tone(q), me, q.wants());
                EnergySplit charge = u.consumeEnergy(props.makeEnergy());
                Novel n = Novel.create(u.getId(), NovelBook.blank(q.title()) ? "새 이야기" : cut(q.title().trim(), 60), props.chapters(), write(s));
                n.startMaking(jobId, charge);
                return novels.save(n).getId();
            });
        } catch (RuntimeException e) {
            live.remove(jobId);
            throw e;
        }
        cache.evictUserProfile(username);
        submit(jobId, () -> runMake(id, jobId, username));
        return new Created(id);
    }

    public NovelView retryMake(String username, Long id) {
        requireOn();
        requireLlm();
        String jobId = UUID.randomUUID().toString();
        live.add(jobId);
        try {
            db.run(() -> {
                Novel n = lock(username, id);
                if (!Novel.FAILED.equals(n.getStatus())) throw conflict("다시 쓸 수 있는 상태가 아니에요.");
                User u = locked(n.getUserId());
                n.setTotal(props.chapters());
                n.startMaking(jobId, u.consumeEnergy(props.makeEnergy()));
            });
        } catch (RuntimeException e) {
            live.remove(jobId);
            throw e;
        }
        cache.evictUserProfile(username);
        submit(jobId, () -> runMake(id, jobId, username));
        return view(username, id);
    }

    /** 설계도를 짜고 첫 부를 쓴다. 1장이 다 써지면 바로 읽을 수 있고, 나머지는 읽는 동안 이어 쓴다. */
    private void runMake(Long id, String jobId, String username) {
        try {
            record In(Setup s, int total, String title, Plan plan) {}
            In in = db.call(() -> {
                Novel n = novels.findById(id).orElseThrow();
                Setup x = setup(n);   // 주인공을 정하기 전에 만들다 멈춘 이야기도 다시 쓰면 주인공 중심이 된다
                Me h = x.me();
                return new In(x.ofHero() ? x : new Setup(x.line(), x.blurb(), x.tone(), x.world(), new Me(h.name(), h.role(), h.brief(), h.want(), true), x.cast(), x.places(), x.bans(), x.original(), x.folks()),
                    n.getTotal(), n.getTitle(), n.getPlanJson() == null ? null : read(n.getPlanJson(), Plan.class));
            });
            Setup s = in.s();
            Plan plan = in.plan();
            if (plan == null || plan.outline() == null) {   // 설계도까지 짜고 멈춘 이야기는 거기서 이어 쓴다
                int[] tries = {0};
                Outline o = twice("이야기 설계", () -> outline(in.s(), in.total(), tries[0]++ > 0));
                s = in.s().with(NovelBook.nn(o.folks())).tied(o.arcs());
                plan = new Plan(o.title(), NovelPrompts.spine(o), List.of(), o.truth(), o);
                String setup = write(s), json = write(plan);
                db.run(() -> novels.lockById(id).filter(n -> jobId.equals(n.getJobId())).ifPresent(n -> {
                    n.setSetupJson(setup);
                    n.setPlan(json);
                    n.progress(1);
                }));
            }
            Plan p = plan;
            writePart(id, jobId, s, p, 1, p.partEnd(1), c -> db.run(() -> novels.lockById(id).filter(n -> jobId.equals(n.getJobId())).ifPresent(n -> {
                n.made("새 이야기".equals(in.title()) ? cut(p.title(), 60) : in.title(), write(p.with(List.of(c))), p.total());
                n.setState(write(State.NONE.job(new Job(Flow.RUNNING, jobId, System.currentTimeMillis(), 1))));
            })));
        } catch (RuntimeException e) {
            log.warn("📖 [NOVEL] 이야기 짜기 실패 | id={} | {}", id, e.toString());
            failMake(id, jobId, username);   // 1장이 이미 나갔으면 아무것도 안 한다 — 남은 장은 차례가 오면 다시 쓴다
            endJob(id, jobId, Flow.FAILED);
        } finally {
            live.remove(jobId);
        }
    }

    private void endJob(Long id, String jobId, String status) {
        db.run(() -> novels.lockById(id).ifPresent(n -> {
            State s = state(n);
            if (s.job() != null && jobId.equals(s.job().jobId())) n.setState(write(s.job(new Job(status, jobId, s.job().at(), s.job().from()))));
        }));
    }

    /** @param last 마지막 시도인가. 유저가 정한 조연이 끝내 빠졌다고 이야기 전체를 버리지는 않는다 */
    private Outline outline(Setup s, int total, boolean last) {
        Outline o = llm.json("이야기 설계", props.planModel(), props.planEffort(), 96000, NovelPrompts.outlineSystem(),
            NovelPrompts.outlineUser(s, total), NovelSchemas.outline(total, s.cast().stream().map(Cast::name).distinct().toList()), Outline.class, null);
        if (NovelBook.nn(o.chapters()).size() != total) throw new IllegalArgumentException("설계도의 장이 " + NovelBook.nn(o.chapters()).size() + "개입니다");
        for (Step c : o.chapters()) if (NovelBook.nn(c.episodes()).isEmpty()) throw new IllegalArgumentException("설계도 " + c.no() + "장에 장면이 없습니다");
        List<String> absent = s.cast().stream().map(Cast::name).filter(n -> o.chapters().stream().noneMatch(c -> c.episodes().stream().anyMatch(e -> NovelBook.nn(e.who()).stream().anyMatch(w -> w.contains(n) || n.contains(w))))).toList();
        if (!absent.isEmpty()) log.warn("📖 [NOVEL] 설계도에 나오지 않는 인물 | {}", absent);
        List<String> lost = s.cast().stream().filter(c -> (Cast.LEAD.equals(c.part()) || c.part() != null && !last) && absent.contains(c.name())).map(Cast::name).toList();
        if (!lost.isEmpty()) throw new IllegalArgumentException("독자가 정한 인물이 설계도에 없습니다 " + lost);
        return o.keep(s);
    }

    /**
     * from장부터 to장까지 차례로 쓴다. 한 장이 다 써질 때마다 바로 저장한다 — 읽는 사람은 첫 장만 기다린다.
     * 도중에 끊기면 못 쓴 장부터 한 번 더 쓴다.
     *
     * @param open 1장을 저장하는 법(이야기가 이때 열린다). 1장부터 쓸 때만 있다
     */
    private void writePart(Long id, String jobId, Setup s, Plan plan, int from, int to, java.util.function.Consumer<Chapter> open) {
        int[] next = {from};
        twice(from + "~" + to + "장 쓰기", () -> {
            int at = next[0];
            if (at > to) return null;
            NovelBook b = at == 1 ? null : db.call(() -> book(novels.findById(id).orElseThrow(() -> stopped()), scenes.findByNovelIdOrderByIdAsc(id)).atPart(at));
            int[] scanned = {0};
            CharSequence[] seen = {""};
            java.util.function.Consumer<String> take = text -> {
                List<String> l = objects(text, "chapters");
                while (next[0] <= to && next[0] - at < l.size()) {
                    int no = next[0];
                    Chapter c = read(l.get(no - at), Chapter.class);
                    if (c.no() != no) throw new IllegalArgumentException(no + "장 자리에 " + c.no() + "장을 썼습니다");
                    c = NovelBook.normalize(c, no, s);
                    Step p = plan.outline().chapters().get(no - 1);
                    boolean changed = b != null && java.util.stream.IntStream.range(1, at).anyMatch(b::moved);   // 달라진 이야기면 장 이름도 달라질 수 있다
                    c = new Chapter(no, changed || NovelBook.blank(p.name()) ? c.name() : p.name().trim(), changed || NovelBook.blank(p.date()) ? c.date() : p.date().trim(),
                        c.episodes(), c.news(), c.people(), c.away(), c.ideas());
                    if (no == 1) open.accept(c);
                    else append(id, jobId, c, to, no == at ? objects(text, "news") : null, no == at ? objects(text, "away") : null);
                    next[0]++;
                }
            };
            llm.json(at + "~" + to + "장 쓰기", props.planModel(), props.draftEffort(), 48000, NovelPrompts.partSystem(), NovelPrompts.partUser(s, plan.outline(), at, to, b),
                NovelSchemas.part(keys(s), s.places().stream().map(Place::key).toList(), to - at + 1, at > 1), Map.class, text -> {
                    seen[0] = text;
                    if (text.length() - scanned[0] < 400) return;
                    scanned[0] = text.length();
                    take.accept(text.toString());
                });
            take.accept(seen[0].toString());
            if (next[0] <= to) throw new IllegalArgumentException(at + "~" + to + "장을 써야 하는데 " + (next[0] - 1) + "장까지만 썼습니다");
            return null;
        });
    }

    /** 다 쓴 장을 덧붙인다. 그사이 되돌렸거나 지웠으면 쓰던 일을 멈춘다. */
    private void append(Long id, String jobId, Chapter c, int to, List<String> news, List<String> away) {
        db.run(() -> {
            Novel n = novels.lockById(id).orElseThrow(NovelService::stopped);
            State st = state(n);
            Plan p = n.getPlanJson() == null ? null : read(n.getPlanJson(), Plan.class);
            if (st.job() == null || !jobId.equals(st.job().jobId()) || p == null || p.chapters().size() != c.no() - 1) throw stopped();
            List<Chapter> l = new ArrayList<>(p.chapters());
            l.add(c);
            n.setPlan(write(p.with(l)));
            if (news != null && p.partStart(c.no()) == c.no() && n.getOpenNo() == c.no() - 1) {   // 방금 끝난 부 뒤의 소식도 실제로 벌어진 일에 맞춘다
                Map<String, Flow> m = new LinkedHashMap<>(NovelBook.flowsBefore(st, c.no() - 1));
                m.put(String.valueOf(c.no() - 1), new Flow(Flow.DONE, jobId, System.currentTimeMillis(), news.stream().map(x -> read(x, News.class)).toList(),
                    away == null ? List.of() : away.stream().map(x -> read(x, Away.class)).filter(a -> keys(setup(n)).contains(a.who())).toList(), null, List.of()));
                st = st.flows(m);
            }
            if (c.no() == to) st = st.job(new Job(Flow.DONE, jobId, st.job().at(), st.job().from()));
            n.setState(write(st));
        });
    }

    private static NovelLlmException stopped() { return new NovelLlmException("STOPPED", "이야기가 바뀌어 쓰던 것을 멈춥니다", null); }

    /** 아직 다 오지 않은 JSON에서, 이 이름의 배열에 이미 다 써진 객체들을 꺼낸다. */
    static List<String> objects(String text, String key) {
        List<String> out = new ArrayList<>();
        int i = text.indexOf("\"" + key + "\"");
        if (i < 0) return out;
        i += key.length() + 2;
        while (i < text.length() && text.charAt(i) != '[') i++;
        int depth = 0, start = -1;
        boolean str = false;
        for (i++; i < text.length(); i++) {
            char c = text.charAt(i);
            if (str) {
                if (c == '\\') i++;
                else if (c == '"') str = false;
            } else if (c == '"') str = true;
            else if (c == '{' || c == '[') {
                if (depth++ == 0) start = i;
            } else if (c == '}' || c == ']') {
                if (depth == 0) return out;   // 배열이 끝났다
                if (--depth == 0) out.add(text.substring(start, i + 1));
            }
        }
        return out;
    }

    /** 긴 작업이라 한 번은 다시 해 본다. 거절은 다시 해도 같다. */
    private static <T> T twice(String what, java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            if (e instanceof NovelLlmException x && ("REFUSED".equals(x.code()) || "STOPPED".equals(x.code())) || Thread.currentThread().isInterrupted()) throw e;
            log.warn("📖 [NOVEL] {} 다시 시도 | {}", what, e.toString());
            return call.get();
        }
    }

    private void failMake(Long id, String jobId, String username) {
        db.run(() -> novels.lockById(id).filter(n -> Novel.MAKING.equals(n.getStatus()) && jobId.equals(n.getJobId())).ifPresent(n -> {
            EnergySplit back = n.fail("이야기를 쓰다가 멈췄어요.");
            if (!back.isZero()) locked(n.getUserId()).refundEnergy(back);
        }));
        cache.evictUserProfile(username);
    }

    // ━━━━━━━━━━ 목록·보기 ━━━━━━━━━━

    /** 만드는 중의 걸음 수 — 설계도, 1장. */
    private static final int MAKING_STEPS = 2;

    public List<NovelCard> list(String username) {
        requireOn();
        return db.call(() -> novels.findByUserIdOrderByUpdatedAtDesc(user(username).getId()).stream().map(n -> {
            Setup s = setup(n);
            String img = s.places().stream().filter(p -> p.img() != null && !p.img().isEmpty()).map(p -> p.img().values().iterator().next())
                .findFirst().orElse(null);
            return new NovelCard(n.getId(), n.getTitle(), n.getStatus(), n.getOpenNo(), n.getMade(), n.isReady() ? n.getTotal() : MAKING_STEPS,
                n.isReady() && n.isFinished(), s.world().name(), img, String.valueOf(n.getUpdatedAt()));
        }).toList());
    }

    public NovelView view(String username, Long id) {
        requireOn();
        String dead = db.call(() -> {
            Novel n = mine(username, id);
            return Novel.MAKING.equals(n.getStatus()) && (n.getJobId() == null || !live.contains(n.getJobId())) ? String.valueOf(n.getJobId()) : null;
        });
        if (dead != null) failMake(id, dead, username);
        Set<String> before = Set.copyOf(live);   // 읽는 사이에 막 끝난 작업을 '멈췄다'로 읽지 않게, 읽기 전에 돌던 것을 적어 둔다
        return db.call(() -> viewOf(mine(username, id), before));
    }

    private NovelView viewOf(Novel n, Set<String> before) {
        if (!n.isReady()) return NovelViews.novel(n, new NovelBook(setup(n), null, null, List.of(), 1), List.of(), new RewriteView("NONE", null), MAKING_STEPS, props.turnEnergy());
        List<NovelScene> list = scenes.findByNovelIdOrderByIdAsc(n.getId());
        NovelBook b = book(n, list);
        return NovelViews.novel(n, b, list, rewrite(b, before), MAKING_STEPS, props.turnEnergy());
    }

    /** 다음 장으로 가려면 무엇을 더 써야 하고, 지금 어디까지 왔는가. */
    private RewriteView rewrite(NovelBook b, Set<String> before) {
        int c = b.open();
        if (c > b.total()) return new RewriteView("NONE", null);
        if (c == b.total()) return b.needsEnd() ? rewrite("END", b.state().end() == null ? null : b.state().end().status(), b.state().end() == null ? null : b.state().end().jobId(), before) : new RewriteView("NONE", null);
        if (b.needsWrite(c)) return rewrite("PART", b.state().job() == null ? null : b.state().job().status(), b.state().job() == null ? null : b.state().job().jobId(), before);
        if (b.needsFlow(c)) return rewrite("CHAPTER", b.flow(c) == null ? null : b.flow(c).status(), b.flow(c) == null ? null : b.flow(c).jobId(), before);
        return new RewriteView("READY", null);
    }

    private RewriteView rewrite(String what, String status, String jobId, Set<String> before) {
        if (status == null) return new RewriteView("NONE", what);
        if (Flow.DONE.equals(status)) return new RewriteView("PART".equals(what) ? "NONE" : "READY", what);   // 다 쓴 것은 앞 부다
        return new RewriteView(running(status, jobId) || Flow.RUNNING.equals(status) && before.contains(String.valueOf(jobId)) ? "RUNNING" : "FAILED", what);
    }

    private boolean running(String status, String jobId) { return Flow.RUNNING.equals(status) && live.contains(String.valueOf(jobId)); }

    public void delete(String username, Long id) {
        requireOn();
        db.run(() -> {
            Novel n = lock(username, id);
            if (Novel.MAKING.equals(n.getStatus()) && live.contains(String.valueOf(n.getJobId()))) throw conflict("이야기를 쓰는 중에는 지울 수 없어요.");
            scenes.deleteAll(scenes.findByNovelIdOrderByIdAsc(id));
            novels.delete(n);
        });
    }

    // ━━━━━━━━━━ 장 넘기기 ━━━━━━━━━━

    /**
     * 다음 장을 연다. 먼저 써야 할 글(바뀐 다음 장, 다음 부, 결말)이 아직 없으면 장을 열지 않고 rewrite=RUNNING을 돌려준다 —
     * 화면은 READY가 될 때까지 기다렸다 다시 부른다.
     */
    public NovelView next(String username, Long id, int from) {
        requireOn();
        boolean wait = db.call(() -> {
            Novel n = lock(username, id);
            requireReady(n);
            if (n.getOpenNo() != from) return false;   // 두 번 눌렀거나 다른 탭에서 이미 넘겼다
            List<NovelScene> list = scenes.findByNovelIdOrderByIdAsc(id);
            NovelBook b = book(n, list);
            if (b.open() > b.total()) return false;
            if (pending(b)) return true;
            for (NovelScene s : list) if (!s.isKept()) scenes.delete(s);
            n.moveTo(from + 1);
            return false;
        });
        if (wait) prepare(id, from);
        return view(username, id);
    }

    /** 다음으로 가기 전에 아직 써야 할 글이 있는가. */
    private static boolean pending(NovelBook b) {
        int c = b.open();
        if (c == b.total()) return b.needsEnd() && (b.state().end() == null || !b.state().end().done());
        return b.needsWrite(c) || b.needsFlow(c) && (b.flow(c) == null || !b.flow(c).done());
    }

    /** c장 다음의 글을 쓰기 시작한다. 이미 돌고 있거나 다 썼으면 아무것도 안 한다. */
    private void prepare(Long id, int c) {
        requireLlm();
        String jobId = UUID.randomUUID().toString();
        live.add(jobId);
        Runnable work;
        try {
            work = db.call(() -> {
                Novel n = novels.lockById(id).orElseThrow();
                NovelBook b = book(n, scenes.findByNovelIdOrderByIdAsc(id));
                State st = b.state();
                long now = System.currentTimeMillis();
                if (c != b.open() || !pending(b)) return null;
                if (c == b.total()) {
                    if (st.end() != null && running(st.end().status(), st.end().jobId())) return null;
                    n.setState(write(st.end(new End(Flow.RUNNING, jobId, now, null, null, null))));
                    return () -> runEnd(id, jobId);
                }
                if (b.needsWrite(c)) {
                    if (st.job() != null && running(st.job().status(), st.job().jobId())) return null;
                    int from = b.written() + 1;
                    n.setState(write(st.job(new Job(Flow.RUNNING, jobId, now, from))));
                    return () -> runPart(id, jobId, b.setup(), b.plan(), from);
                }
                if (b.flow(c) != null && running(b.flow(c).status(), b.flow(c).jobId())) return null;
                putFlow(n, c, new Flow(Flow.RUNNING, jobId, now, null, null, null, null));
                return () -> runFlow(id, c, jobId);
            });
        } catch (RuntimeException e) {
            live.remove(jobId);
            throw e;
        }
        if (work == null) live.remove(jobId);
        else submit(flows, jobId, work);
    }

    private void runPart(Long id, String jobId, Setup s, Plan plan, int from) {
        try {
            writePart(id, jobId, s, plan, from, plan.partEnd(from), null);
        } catch (RuntimeException e) {
            log.warn("📖 [NOVEL] 다음 부 쓰기 실패 | id={} from={} | {}", id, from, e.toString());
            endJob(id, jobId, Flow.FAILED);
        } finally {
            live.remove(jobId);
        }
    }

    private void runEnd(Long id, String jobId) {
        record Out(String title, String text, List<Status> people) {}
        End done;
        try {
            NovelBook b = db.call(() -> book(novels.findById(id).orElseThrow(), scenes.findByNovelIdOrderByIdAsc(id)));
            Out o = twice("결말 쓰기", () -> {
                Out x = llm.json("결말 쓰기", props.planModel(), props.planEffort(), 32000, NovelPrompts.endSystem(b.setup()), NovelPrompts.endUser(b), NovelSchemas.end(keys(b.setup())), Out.class, null);
                if (NovelBook.blank(x.text())) throw new IllegalArgumentException("결말이 비었습니다");
                return x;
            });
            done = new End(Flow.DONE, jobId, System.currentTimeMillis(), cut(o.title(), 60), o.text().trim(),
                NovelBook.nn(o.people()).stream().filter(p -> keys(b.setup()).contains(p.who()) && !NovelBook.blank(p.text())).toList());
        } catch (RuntimeException e) {
            log.warn("📖 [NOVEL] 결말 쓰기 실패 | id={} | {}", id, e.toString());
            // 거절은 다시 해도 같다 — 결말 글 없이 마지막 장에서 끝난 이야기로 둔다
            done = new End(e instanceof NovelLlmException x && "REFUSED".equals(x.code()) ? Flow.DONE : Flow.FAILED, jobId, System.currentTimeMillis(), null, null, null);
        }
        End result = done;
        try {
            db.run(() -> novels.lockById(id).ifPresent(n -> {
                State st = state(n);
                if (st.end() != null && jobId.equals(st.end().jobId())) n.setState(write(st.end(result)));   // 그사이 기록을 바꿨으면 버린다
            }));
        } finally {
            live.remove(jobId);
        }
    }

    /** 열린 장의 기록이 바뀌었다 — 그 장의 결과를 보고 미리 써 둔 것을 버린다. */
    private void stale(Novel n) {
        State s = state(n);
        Plan p = read(n.getPlanJson(), Plan.class);
        int c = n.getOpenNo();
        Job j = s.job();
        if (p.outline() != null && p.partEnd(c) == c) {
            if (p.chapters().size() > c) n.setPlan(write(p.cut(c)));
            if (j != null && j.from() > c) j = null;
        }
        n.setState(write(new State(NovelBook.flowsBefore(s, c), s.made(), j, null)));
    }

    private void runFlow(Long id, int c, String jobId) {
        record Out(List<News> news, List<Away> away, Chapter next, List<Course> course) {}
        Flow done;
        try {
            NovelBook b = db.call(() -> book(novels.findById(id).orElseThrow(), scenes.findByNovelIdOrderByIdAsc(id)));
            Setup s = b.setup();
            Out o = llm.json("다음 장 다시 쓰기", props.planModel(), props.reviseEffort(), 24000, NovelPrompts.flowSystem(b.setup()),
                NovelPrompts.flowUser(b, c), NovelSchemas.flow(keys(s), s.places().stream().map(Place::key).toList(), s.ofHero()), Out.class, null);
            Chapter next = NovelBook.normalize(o.next(), c + 1, s);
            done = new Flow(Flow.DONE, jobId, System.currentTimeMillis(), o.news(),
                NovelBook.nn(o.away()).stream().filter(a -> keys(s).contains(a.who())).toList(), next, o.course());
        } catch (RuntimeException e) {
            log.warn("📖 [NOVEL] 다시 쓰기 실패 | id={} c={} | {}", id, c, e.toString());
            done = new Flow(Flow.FAILED, jobId, System.currentTimeMillis(), null, null, null, null);
        }
        Flow result = done;
        try {
            db.run(() -> novels.lockById(id).ifPresent(n -> {
                Flow cur = flowsOf(n).get(String.valueOf(c));
                if (cur != null && jobId.equals(cur.jobId())) putFlow(n, c, result);   // 그사이 기록을 바꿨으면 버린다
            }));
        } finally {
            live.remove(jobId);
        }
    }

    private Map<String, Flow> flowsOf(Novel n) {
        State s = state(n);
        return s.flows() == null ? Map.of() : s.flows();
    }

    private void putFlow(Novel n, int c, Flow f) {
        Map<String, Flow> m = new LinkedHashMap<>(flowsOf(n));
        if (f == null) m.remove(String.valueOf(c));
        else m.put(String.valueOf(c), f);
        n.setState(write(state(n).flows(m)));
    }

    public NovelView rewind(String username, Long id, RewindRequest q) {
        requireOn();
        int c = q.chapter() == null ? 0 : q.chapter();
        db.run(() -> {
            Novel n = lock(username, id);
            requireReady(n);
            if (c < 1 || c > Math.min(n.getOpenNo(), n.getTotal())) throw bad("다시 쓸 수 없는 장이에요.");
            List<NovelScene> list = scenes.findByNovelIdOrderByIdAsc(id);
            if (Boolean.TRUE.equals(q.keepCopy())) {
                if (novels.countByUserId(n.getUserId()) >= props.maxNovels()) throw conflict("이야기는 " + props.maxNovels() + "편까지 둘 수 있어요. 남기지 않고 다시 쓰거나, 다른 이야기를 지워 주세요.");
                LocalDate d = LocalDate.now();
                Novel copy = novels.save(n.copy(cut(n.getTitle(), 80) + " · " + d.getMonthValue() + "월 " + d.getDayOfMonth() + "일 보관본"));
                Map<String, Flow> done = new LinkedHashMap<>(flowsOf(n));
                done.values().removeIf(f -> !f.done());   // 쓰는 중이던 글은 원본에만 도착한다
                State st = state(n);
                copy.setState(write(new State(done, st.made(), null, st.end() != null && st.end().done() ? st.end() : null)));
                for (NovelScene s : list) if (s.isKept()) scenes.save(s.copyTo(copy.getId()));
            }
            for (NovelScene s : list) if (s.getChapterNo() >= c || !s.isKept()) scenes.delete(s);
            Plan p = read(n.getPlanJson(), Plan.class);
            n.setState(write(NovelBook.rewound(state(n), p, c)));
            if (p.outline() != null && p.chapters().size() > p.partEnd(c)) n.setPlan(write(p.cut(p.partEnd(c))));   // 뒤의 부는 거기 도착하면 새로 쓴다
            n.moveTo(c);
        });
        return view(username, id);
    }

    // ━━━━━━━━━━ 누구로 들어갈까 ━━━━━━━━━━

    /** 이 이야기에 데려갈 수 있는 사람 — 지금 프로필, 저장해 둔 페르소나, 작품에 적힌 사람. 등장인물은 장면마다 달라 화면이 직접 고른다. */
    public RolesView roles(String username, Long id) {
        requireOn();
        return db.call(() -> {
            Setup s = setup(mine(username, id));
            UserPersonaService.CardList cards = personas.listCards(username);
            List<UserPersona> all = new ArrayList<>();
            personaRows.findByUserIdAndProfileTrue(user(username).getId()).ifPresent(all::add);
            all.addAll(cards.cards());
            List<RolePick> out = new ArrayList<>();
            Set<String> seen = new java.util.HashSet<>();
            for (UserPersona p : all) {
                if (s.ofHero() && p.getName().trim().equals(s.me().name())) continue;   // 주인공 자신이다
                // 프로필은 카드의 사본일 때가 많다 — 이름과 소개가 같으면 하나만
                if (seen.add(p.getName().trim() + "|" + NovelPrompts.nz(p.getPersonaText()).trim())) {
                    out.add(new RolePick("p:" + p.getId(), Role.key(p.getName().trim()), p.getName().trim(), firstLine(p.getPersonaText()), block(s, p), p.getId()));
                }
            }
            if (!s.fromOriginal()) out.add(s.ofHero() ? 0 : out.size(), new RolePick("s", Role.of(s.me()).key(), s.me().name(), s.me().role(), null, null));
            return new RolesView(out, cards.slotLimit(), cards.slotUsed());
        });
    }

    private static String block(Setup s, UserPersona p) {
        return s.cast().stream().anyMatch(c -> NovelScript.names(c.name(), null).contains(p.getName().trim())) ? "SAME_NAME" : null;
    }

    /** 지시문 안에 한 줄로 넣는 유저의 글 — 줄바꿈과 꺾쇠를 없애 자기 칸 밖으로 나오지 못하게 한다. */
    private String plain(String t, int n) { return cut(clean(guard.sanitizePersona(t)).replaceAll("[<>]", ""), n); }

    /** 장면에 들어갈 사람을 정한다. 페르소나의 지금 모습을 베껴 장면에 적는다. */
    private Role role(String username, Setup s, String ref, String weight, String reason) {
        String w = weight != null && List.of(Role.MAIN, Role.SUB, Role.EXTRA).contains(weight) ? weight : Role.MAIN;   // List.of는 null을 물으면 터진다
        String why = plain(reason, 300);
        if (ref.startsWith("c:")) {
            Cast c = s.cast().stream().filter(x -> ref.equals("c:" + x.key())).findFirst().orElseThrow(() -> bad("누구로 들어갈지 골라 주세요."));
            return new Role(ref, c.name(), c.role(), "", Role.MAIN, why);
        }
        if ("s".equals(ref)) {
            Role me = Role.of(s.me());
            return new Role(me.key(), me.name(), me.role(), NovelPrompts.nz(me.brief()).trim(), s.ofHero() ? Role.MAIN : w, cut(why, 120));
        }
        Long uid = user(username).getId();
        UserPersona p = (ref.matches("p:\\d{1,18}") ? personaRows.findById(Long.valueOf(ref.substring(2))) : java.util.Optional.<UserPersona>empty())
            .filter(x -> x.isOwnedBy(uid)).orElseThrow(() -> conflict("페르소나를 찾을 수 없어요. 다시 골라 주세요."));
        if (s.ofHero() && p.getName().trim().equals(s.me().name())) throw conflict("주인공과 이름이 같은 페르소나예요. 다른 사람을 골라 주세요.");
        if (block(s, p) != null) throw conflict("등장인물과 이름이 겹치는 페르소나예요. 다른 사람을 골라 주세요.");
        String name = p.getName().trim();
        String brief = (p.getAge() == null ? "" : p.getAge() + "세. ") + (p.getGender() == null ? "" : p.getGender() == CharacterGender.FEMALE ? "여성. " : "남성. ")
            + guard.sanitizePersona(p.getPersonaText()).replaceAll("[<>]", "").replaceAll("(?m)^\\s*#+\\s*", "");
        return new Role(Role.key(name), plain(name, 30), plain(firstLine(p.getPersonaText()), 61), brief, w, cut(why, 120));
    }

    private static String firstLine(String t) {
        String s = NovelPrompts.nz(t).strip().lines().findFirst().orElse("").trim();
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }

    /** 들어가기 전에 보여 줄 것 — 페르소나면 거기 있는 까닭 3개, 등장인물이면 지금 그 사람이 바라는 것과 숨기는 것. */
    public HintView hint(String username, Long id, HintRequest q) {
        requireOn();
        record In(NovelBook b, Episode e, Role me) {}
        In in = db.call(() -> {
            Novel n = mine(username, id);
            requireReady(n);
            NovelBook b = book(n, scenes.findByNovelIdOrderByIdAsc(id));
            if (b.open() > b.total() || b.setup().fromOriginal()) throw conflict("지금은 들어갈 수 없어요.");
            Episode e = NovelBook.episode(b.chapter(b.open()), q.episodeKey());
            if (e == null || !b.canEnter(e.key())) throw conflict("이미 지나간 장면이에요.");
            return new In(b, e, role(username, b.setup(), NovelPrompts.nz(q.as()), q.weight(), ""));
        });
        NovelBook b = in.b();
        if (in.me().castKey() != null) {
            Cast c = b.setup().cast().stream().filter(x -> x.key().equals(in.me().castKey())).findFirst().orElseThrow();
            return ask(() -> llm.json("인물 속사정", props.judgeModel(), "low", 3000, NovelPrompts.hintSystem(), NovelPrompts.insideUser(b, in.e(), c),
                NovelSchemas.inside(), HintView.class, null));
        }
        List<String> seen = NovelBook.nn(q.seen()).stream().limit(12).map(x -> cut(clean(x), 120)).toList();
        HintView v = ask(() -> llm.json("들어가는 까닭", props.judgeModel(), "low", 3000, NovelPrompts.hintSystem(),
            NovelPrompts.reasonsUser(b, in.e(), place(b.setup(), in.e().place()), in.me(), seen), NovelSchemas.reasons(), HintView.class, null));
        return new HintView(NovelBook.nn(v.reasons()).stream().filter(x -> !NovelBook.blank(x)).map(x -> cut(clean(x), 120)).toList(), null, null);
    }

    // ━━━━━━━━━━ 내가 만드는 장면 ━━━━━━━━━━

    /** 열린 장의 아직 지나지 않은 자리에 장면을 만들어 넣는다. 개수 제한은 없다. */
    public NovelView make(String username, Long id, MadeRequest q) {
        requireOn();
        db.run(() -> {
            Novel n = lock(username, id);
            NovelBook b = writable(n);
            int no = b.open();
            List<NovelBook.Slot> l = b.slots(no);
            int at = 0;
            if (!NovelBook.blank(q.after())) {
                while (at < l.size() && l.get(at).episodes().stream().noneMatch(e -> e.key().equals(q.after()))) at++;
                if (at++ == l.size()) throw conflict("그사이 이야기가 달라졌어요. 다시 놓아 주세요.");
            }
            if (at < l.size() && l.get(at).pos() <= b.head(no)) throw conflict("이미 지나간 자리예요.");
            double before = at == 0 ? l.get(0).pos() - 1 : l.get(at - 1).pos(), after = at == l.size() ? before + 2 : l.get(at).pos();
            Episode near = l.get(at == 0 ? 0 : at - 1).episodes().get(0);
            List<Made> all = new ArrayList<>(NovelBook.nn(b.state().made()));
            int k = 1 + all.stream().mapToInt(m -> Integer.parseInt(m.e().key().substring(1))).max().orElse(0);
            all.add(made(b, q, "u" + k, (before + after) / 2, near));
            n.setState(write(b.state().made(all)));
        });
        return view(username, id);
    }

    /** 들어가기 전까지 고칠 수 있다. 하던 대화가 있으면 없던 일이 된다. */
    public NovelView remake(String username, Long id, String key, MadeRequest q) {
        requireOn();
        db.run(() -> {
            Novel n = lock(username, id);
            NovelBook b = writable(n);
            Made old = untouched(b, key);
            n.setState(write(b.state().made(b.state().made().stream().map(m -> m == old ? made(b, q, key, old.pos(), old.e()) : m).toList())));
            leave(id, key);
        });
        return view(username, id);
    }

    public NovelView unmake(String username, Long id, String key) {
        requireOn();
        db.run(() -> {
            Novel n = lock(username, id);
            NovelBook b = writable(n);
            Made old = untouched(b, key);
            n.setState(write(b.state().made(b.state().made().stream().filter(m -> m != old).toList())));
            leave(id, key);
        });
        return view(username, id);
    }

    private NovelBook writable(Novel n) {
        requireReady(n);
        NovelBook b = book(n, scenes.findByNovelIdOrderByIdAsc(n.getId()));
        if (b.open() > b.total()) throw conflict("이미 끝난 이야기예요.");
        return b;
    }

    private static Made untouched(NovelBook b, String key) {
        Made m = b.made(key);
        if (m == null) throw conflict("이미 지운 장면이에요.");
        if (m.no() != b.open() || !b.canEnter(key)) throw conflict("이미 지나간 장면이에요.");
        return m;
    }

    private void leave(Long id, String key) {
        for (NovelScene s : scenes.findByNovelIdOrderByIdAsc(id)) {
            if (s.isKept() || !key.equals(s.getEpisodeKey())) continue;
            if (busyScenes.contains(s.getId())) throw conflict("앞 대사가 아직 끝나지 않았어요.");
            scenes.delete(s);
        }
    }

    private Made made(NovelBook b, MadeRequest q, String key, double pos, Episode near) {
        Setup s = b.setup();
        int no = b.open();
        List<String> who = NovelBook.nn(q.who()).stream().filter(keys(s)::contains).distinct().toList();
        if (who.isEmpty()) throw bad("함께할 사람을 골라 주세요.");
        if (b.absent(no).stream().anyMatch(a -> who.contains(a.who()))) throw conflict("지금은 만날 수 없는 사람이 있어요.");
        String say = plain(q.say(), 300), spot = plain(q.spot(), 30), name = plain(q.name(), 24);
        Place p = s.places().stream().filter(x -> x.key().equals(q.place())).findFirst().orElse(null);
        if (p == null && spot.isEmpty()) throw bad("어디인지 골라 주세요.");
        if (p != null && !p.openAt(no)) throw conflict("지금은 갈 수 없는 곳이에요.");
        String size = q.size() != null && List.of(Episode.BIG, Episode.MID, Episode.SMALL).contains(q.size()) ? q.size() : Episode.SMALL;
        List<String> names = who.stream().map(b::name).toList();
        String place = p != null ? p.key() : near.place();   // 직접 적은 곳에는 그림이 없다. 앞 장면의 배경을 빌린다
        Episode e = new Episode(key, name.isEmpty() ? NovelBook.autoTitle(say, names) : name, place, near.time(), who.get(0), "neutral", who,
            say.isEmpty() ? String.join(", ", names) + ". 큰일 없는 시간이다." : say, "", "",
            Episode.SMALL.equals(size) ? "이 자리의 사람들 사이에 무엇이 남는가?" : "이 일은 어떻게 끝나는가?",
            List.of(new Door("", "누군가", "그 자리에 간다", "", "")), size, null, null, p != null ? null : spot);
        return new Made(no, pos, say, name, e);
    }

    // ━━━━━━━━━━ 장면 ━━━━━━━━━━

    public SceneView start(String username, Long id, SceneRequest q) {
        requireOn();
        requireLlm();
        return db.call(() -> {
            Novel n = lock(username, id);
            requireReady(n);
            List<NovelScene> list = scenes.findByNovelIdOrderByIdAsc(id);
            NovelBook b = book(n, list);
            if (b.open() > b.total()) throw conflict("이미 끝난 이야기예요.");
            boolean as = !b.setup().fromOriginal();
            String who = NovelBook.blank(q.as()) && b.setup().ofHero() ? "s" : q.as();
            if (as && NovelBook.blank(who)) throw bad("누구로 들어갈지 골라 주세요.");
            Role me = as ? role(username, b.setup(), who, q.weight(), q.reason()) : null;
            Episode e = NovelBook.blank(q.episodeKey()) ? null : NovelBook.episode(b.chapter(b.open()), q.episodeKey());
            if (e == null) throw conflict("지금 열린 장의 장면이 아니에요.");
            if (!b.canEnter(e.key())) throw conflict("이미 지나간 장면이에요.");
            if (me != null && me.castKey() != null && !e.who().contains(me.castKey())) throw bad("이 장면에 없는 인물이에요.");
            String lead = me != null && e.lead().equals(me.castKey()) ? e.who().stream().filter(k -> !k.equals(me.castKey())).findFirst().orElse("") : e.lead();
            Integer door = as ? null : q.door() == null || q.door() < 0 || q.door() >= e.doors().size() ? 0 : q.door();
            for (NovelScene x : list) if (!x.isKept()) {
                if (busyScenes.contains(x.getId())) throw conflict("앞 장면의 대사가 아직 끝나지 않았어요.");
                scenes.delete(x);
            }
            NovelScene s = NovelScene.episode(n, b.open(), e.key(), door, lead, e.place(), e.time(), me == null ? null : write(me));
            scenes.save(s);
            return sceneView(s, b);
        });
    }

    public SceneView scene(String username, Long sceneId) {
        requireOn();
        return db.call(() -> {
            NovelScene s = mineScene(username, sceneId);
            return sceneView(s, book(novels.findById(s.getNovelId()).orElseThrow(), scenes.findByNovelIdOrderByIdAsc(s.getNovelId())));
        });
    }

    private SceneView sceneView(NovelScene s, NovelBook b) {
        Rec r = rec(b.setup(), s);
        return NovelViews.scene(s, b, r, tidy(b, r, msgs(s)), r.result(), props.maxTurns(),
            busyScenes.contains(s.getId()));
    }

    private record TurnIn(List<Cast> cast, Set<String> me, List<String> system, List<Turn> turns, List<Msg> before, boolean opening, int turn, EnergySplit charge, List<Bond> bonds) {}

    /** 한 턴. text가 비어 있고 대화가 아직 없으면 첫 장면을 연다(무과금). 이벤트: beat* → done | error */
    public void turn(String username, Long sceneId, String text, Integer known, SseEmitter out) {
        requireOn();
        requireLlm();
        String said = clean(text);
        if (!busyScenes.add(sceneId)) throw conflict("앞 대사가 아직 끝나지 않았어요.");
        TurnIn in;
        try {
            in = db.call(() -> prepare(username, sceneId, said, known));
        } catch (RuntimeException e) {
            busyScenes.remove(sceneId);
            throw e;
        }
        try {
            turns.submit(() -> runTurn(username, sceneId, said, in, out));
        } catch (RejectedExecutionException e) {
            busyScenes.remove(sceneId);
            refund(username, in.charge());
            throw e;
        }
    }

    private TurnIn prepare(String username, Long sceneId, String said, Integer known) {
        NovelScene s = mineScene(username, sceneId);
        if (s.isKept()) throw conflict("이미 남긴 장면이에요.");
        if (known != null && known != s.getTurn()) throw conflict("그사이 이야기가 더 이어졌어요. 이어진 곳부터 보여 드릴게요.");
        Novel n = novels.findById(s.getNovelId()).orElseThrow();
        List<NovelScene> list = scenes.findByNovelIdOrderByIdAsc(n.getId());
        NovelBook b = book(n, list);
        List<Msg> before = msgs(s);
        boolean opening = before.isEmpty();
        if (!opening && said.isEmpty()) throw bad("할 말이나 행동을 적어 주세요.");
        if (!opening && s.getTurn() >= props.maxTurns()) throw conflict("이 장면은 여기까지예요. 장면을 끝내 주세요.");
        EnergySplit charge = EnergySplit.ZERO;
        if (!opening) charge = locked(n.getUserId()).consumeEnergy(props.turnEnergy());

        Episode e = s.isEpisode() ? NovelBook.episode(b.chapter(s.getChapterNo()), s.getEpisodeKey()) : null;
        Role me = b.role(rec(b.setup(), s));
        Door d = e == null || s.getDoor() == null ? null : e.doors().get(Math.min(s.getDoor(), e.doors().size() - 1));
        List<String> system = List.of(NovelPrompts.sceneSystem(b.setup(), me),
            NovelPrompts.sceneContext(b, rec(b.setup(), s), e, d, place(b.setup(), s.getPlaceKey()), s.getTimeKey(), s.getWish(), talks(b, list, s, e, me)));
        List<Turn> ts = new ArrayList<>();
        Set<String> near = near(b, list, s, e, me);
        ts.add(new Turn(true, NovelPrompts.openingCue() + NovelPrompts.voices(b.setup(), near, me)));
        for (Msg m : tidy(b, rec(b.setup(), s), before)) ts.add("me".equals(m.role()) ? new Turn(true, player(m.text())) : new Turn(false, m.text()));
        int turn = s.getTurn() + (opening ? 0 : 1);
        if (!opening) {
            boolean small = s.isSide() || e != null && e.small();
            int soft = props.softTurns() + (e != null && Episode.BIG.equals(e.size()) ? 2 : 0);   // 큰 장면은 조금 더 길게 끈다
            String cue = NovelPrompts.turnCue(me, small, turn, soft, props.maxTurns(), s.isSettled());
            Set<String> here = new java.util.LinkedHashSet<>(e == null ? List.of() : e.who());
            here.addAll(speakers(before));
            ts.add(new Turn(true, player(said) + (cue.isEmpty() ? "" : "\n\n" + cue) + (me.extra() ? "" : "\n\n" + NovelPrompts.RECALL) + NovelPrompts.voices(b.setup(), here, me)));
        }
        // 플레이어가 맡은 인물은 대본에서 말하지 않는다
        List<Cast> cast = b.setup().cast().stream().filter(c -> !c.key().equals(me.castKey())).toList();
        return new TurnIn(cast, b.setup().fromOriginal() ? Set.of() : NovelScript.names(me.name(), me.castKey()), system, ts, before, opening, turn, charge, NovelViews.bonds(b, rec(b.setup(), s), before));
    }

    /** 같은 사람으로 함께한 앞 장면 가운데, 이 자리의 인물이 말했던 장면의 대화. */
    private String talks(NovelBook b, List<NovelScene> list, NovelScene now, Episode e, Role me) {
        Set<String> here = near(b, list, now, e, me);
        NovelScene last = null;
        List<NovelPrompts.Talk> past = new ArrayList<>();
        for (NovelScene x : list) {
            if (!before(b, x, now, me)) continue;
            last = x;
            List<Msg> log = tidy(b, rec(b.setup(), x), msgs(x));
            Set<String> who = speakers(log);
            Episode was = x.isEpisode() ? NovelBook.episode(b.chapter(x.getChapterNo()), x.getEpisodeKey()) : null;
            past.add(new NovelPrompts.Talk(x.getChapterNo(), was == null ? "막간" : was.title(), who, log));
        }
        String road = "";
        if (last != null && e != null) {
            Episode was = last.isEpisode() ? NovelBook.episode(b.chapter(last.getChapterNo()), last.getEpisodeKey()) : null;
            road = NovelPrompts.road(b, me, last.getChapterNo(), was == null ? "막간" : was.title(), spot(b, was, last), now.getChapterNo(), spot(b, e, now));
        }
        return NovelPrompts.talks(b, past, here, call(b.setup(), me)) + road;
    }

    private static String spot(NovelBook b, Episode e, NovelScene s) { return e != null && !NovelBook.blank(e.spot()) ? e.spot() : place(b.setup(), s.getPlaceKey()).name(); }

    /** 같은 사람으로 함께하고 남긴, 지금보다 앞의 장면인가. */
    private boolean before(NovelBook b, NovelScene x, NovelScene now, Role me) {
        Role by = b.role(rec(b.setup(), x));
        return x.isKept() && !x.getId().equals(now.getId()) && !by.extra() && by.same(me);
    }

    /** 이 자리의 인물과, 바로 앞 장면에서 말한 인물(함께 다니는 사람은 '그 자리에 있는 사람'에 안 적혀 있다). */
    private Set<String> near(NovelBook b, List<NovelScene> list, NovelScene now, Episode e, Role me) {
        Set<String> s = new java.util.LinkedHashSet<>(e != null ? e.who() : now.getWhoKey() == null ? List.of() : List.of(now.getWhoKey()));
        list.stream().filter(x -> before(b, x, now, me)).reduce((x, y) -> y).ifPresent(x -> s.addAll(speakers(msgs(x))));
        return s;
    }

    private static Set<String> speakers(List<Msg> log) {
        Set<String> s = new java.util.LinkedHashSet<>();
        for (Msg m : log) for (Beat t : NovelBook.nn(m.beats())) if (!NovelBook.blank(t.who())) s.add(t.who());
        return s;
    }

    /** 글에서 플레이어를 부르는 말. */
    private static String call(Setup s, Role me) { return s.fromOriginal() ? "나" : NovelBook.called(me.name()); }

    /** 저장된 대화를 지금 규칙대로 읽는다 — 새어 나온 혼잣말을 걷어 내고, '나'를 이름으로 바꾼다. 저장된 것은 고치지 않는다. */
    private static List<Msg> tidy(NovelBook b, Rec r, List<Msg> msgs) {
        String me = b.setup().fromOriginal() ? null : b.role(r).name();
        return msgs.stream().map(m -> {
            if ("me".equals(m.role())) return m;
            List<Beat> beats = NovelScript.tidy(m.beats()).stream().map(x -> "n".equals(x.k()) ? new Beat(x.k(), x.who(), x.name(), x.emo(), NovelBook.named(x.t(), me)) : x).toList();
            Set<String> seen = new java.util.HashSet<>();
            String text = String.join("\n", NovelBook.nz(m.text()).lines().map(String::trim).map(NovelScript::story).filter(x -> !x.isEmpty() && (x.length() < 12 || seen.add(x)))
                .map(x -> x.startsWith("[지문]") || !x.startsWith("[") ? NovelBook.named(x, me) : x).toList());
            return new Msg(m.role(), text, beats, m.choices(), m.bonds());
        }).toList();
    }

    private static String player(String said) { return "<player>" + said + "</player>"; }

    private void runTurn(String username, Long sceneId, String said, TurnIn in, SseEmitter out) {
        try {
            NovelScript script = new NovelScript(in.cast(), in.me(), b -> send(out, "beat", b));
            llm.scene(props.sceneModel(), props.sceneEffort(), 6000, in.system(), in.turns(), script::feed);
            script.end();
            if (script.beats().isEmpty()) throw new NovelLlmException("CUT", "빈 장면", null);
            List<Msg> all = new ArrayList<>(in.before());
            if (!in.opening()) all.add(new Msg("me", said, null, null, null));
            // 첫 장면에서는 플레이어가 아직 아무것도 하지 않았다
            List<Bond> change = in.bonds() == null || in.opening() ? List.of() : script.bonds();
            Map<String, Bond> was = new LinkedHashMap<>(), now = new LinkedHashMap<>();
            NovelBook.add(was, in.bonds());
            NovelBook.add(now, in.bonds());
            NovelBook.add(now, change);
            List<Bond> gains = change.stream().map(d -> now.get(d.who()).minus(was.getOrDefault(d.who(), Bond.ZERO))).toList();
            // 끝(±100)에 닿아 덜 움직였으면 덜 움직인 만큼을 남긴다 — 나중에 장면끼리 더해도 화면에서 본 값과 같다
            all.add(new Msg("ai", script.raw(), script.beats(), script.choices(), gains));
            TurnDone done = db.call(() -> {
                NovelScene s = scenes.findById(sceneId).orElseThrow(() -> new NotFoundException("지워진 장면이에요."));
                boolean settled = s.isSettled() || script.settled() || in.turn() >= props.maxTurns();
                s.append(write(all), !in.opening(), settled);
                return new TurnDone(script.choices(), s.getTurn(), props.maxTurns(), settled, gains, in.bonds() == null ? null : List.copyOf(now.values()));
            });
            busyScenes.remove(sceneId);   // 화면이 done을 받자마자 다음 말을 보낼 수 있게 먼저 푼다
            send(out, "done", done);
        } catch (Throwable e) {
            log.warn("📖 [NOVEL] 턴 실패 | scene={} | {}", sceneId, e.toString());
            busyScenes.remove(sceneId);
            refund(username, in.charge());
            send(out, "error", new TurnError(e instanceof NovelLlmException x ? x.code() : "DOWN", message(e)));
        } finally {
            if (!in.charge().isZero()) cache.evictUserProfile(username);
            try { out.complete(); } catch (Exception ignored) { /* 화면이 이미 떠났다 */ }
        }
    }

    /** 이야기를 잠그고 기다리는 동안 다른 요청이 바꿨을 수 있으니 장면을 다시 읽는다. */
    private void fresh(NovelScene s) {
        try {
            em.refresh(s);
        } catch (jakarta.persistence.EntityNotFoundException e) {
            throw new NotFoundException("지워진 장면이에요.");
        }
    }

    /** 에너지를 만지기 전에 유저 행을 잠그고 새로 읽는다. findByIdForUpdate는 이 트랜잭션이 이미 읽은 낡은 객체를 그대로 돌려줄 수 있다. */
    private User locked(Long userId) {
        User u = users.findById(userId).orElseThrow();
        // refresh(…, PESSIMISTIC_WRITE)는 조인 때문에 읽은 다음에야 잠가서, 그 틈에 바뀌면 버전 충돌이 난다. 행부터 잠그고 읽는다.
        em.createNativeQuery("SELECT id FROM users WHERE id = :id FOR UPDATE").setParameter("id", userId).getSingleResult();
        em.refresh(u);
        return u;
    }

    private void refund(String username, EnergySplit charge) {
        if (charge == null || charge.isZero()) return;
        db.run(() -> locked(user(username).getId()).refundEnergy(charge));
    }

    /** 화면이 떠났어도 장면은 끝까지 저장한다 — 전송 실패는 무시한다. */
    private static void send(SseEmitter out, String name, Object data) {
        try {
            out.send(SseEmitter.event().name(name).data(data));
        } catch (Exception ignored) { /* 연결 끊김 */ }
    }

    // ━━━━━━━━━━ 장면 끝 ━━━━━━━━━━

    public SceneView finish(String username, Long sceneId) {
        requireOn();
        if (!busyScenes.add(sceneId)) throw conflict("앞 대사가 아직 끝나지 않았어요.");
        try {
            judge(username, sceneId);
        } finally {
            busyScenes.remove(sceneId);
        }
        return scene(username, sceneId);
    }

    private void judge(String username, Long sceneId) {
        record In(NovelBook b, Rec r, Episode e, List<Msg> log, boolean ready) {}
        In in = db.call(() -> {
            NovelScene s = mineScene(username, sceneId);
            if (s.isKept()) throw conflict("이미 남긴 장면이에요.");
            if (s.getTurn() < 1) throw bad("아직 아무 일도 없었어요.");
            NovelBook b = book(novels.findById(s.getNovelId()).orElseThrow(), scenes.findByNovelIdOrderByIdAsc(s.getNovelId()));
            Episode e = s.isEpisode() ? NovelBook.episode(b.chapter(s.getChapterNo()), s.getEpisodeKey()) : null;
            Rec r = rec(b.setup(), s);
            return new In(b, r, e, tidy(b, r, msgs(s)), s.getResultJson() != null);
        });
        if (!in.ready()) {
            Role me = in.b().role(in.r());
            List<String> rest = NovelPrompts.rest(in.b(), in.r()).stream().map(Episode::key).toList();
            Result r = ask(() -> llm.json("장면 끝", props.judgeModel(), "low", 8000, NovelPrompts.judgeSystem(me, in.b().setup()),
                NovelPrompts.judgeUser(in.b(), in.r(), in.e(), NovelPrompts.log(call(in.b().setup(), me), in.log())), NovelSchemas.judge(in.b().castKeys(), rest, call(in.b().setup(), me)), Result.class, null));
            if (NovelBook.blank(r.sum())) throw external();
            List<String> facts = NovelBook.nn(r.facts());
            Map<String, Bond> bonds = new LinkedHashMap<>();
            for (Msg m : in.log()) NovelBook.add(bonds, m.bonds());
            // 엑스트라는 결과를 못 바꾸고 기억되지 않는다. 가벼운 장면은 다음 장을 바꾸지 않는다 — 모델이 뭐라고 판정하든 여기서 정한다
            Result fixed = new Result(r.sum().trim(), r.answer(), r.moved() && !in.r().side() && !me.extra() && !(in.e() != null && in.e().small()), me.extra() ? List.of() : NovelBook.nn(r.people()),
                me.extra() ? facts.stream().limit(1).toList() : facts, cut(r.left(), 120),
                NovelBook.nn(r.later()).stream().filter(x -> rest.contains(x.key())).toList(), List.copyOf(bonds.values()));
            db.run(() -> scenes.findById(sceneId).orElseThrow(() -> new NotFoundException("지워진 장면이에요.")).result(write(fixed)));
        }
    }

    public NovelView keep(String username, Long sceneId) {
        requireOn();
        record Kept(Long novelId, int chapter, boolean ahead) {}
        if (busyScenes.contains(sceneId)) throw conflict("앞 대사가 아직 끝나지 않았어요.");
        Kept k = db.call(() -> {
            NovelScene s = mineScene(username, sceneId);
            Novel n = lock(username, s.getNovelId());
            fresh(s);
            if (s.isKept()) return new Kept(n.getId(), s.getChapterNo(), false);
            if (s.getResultJson() == null) throw conflict("장면을 먼저 끝내 주세요.");
            List<NovelScene> list = scenes.findByNovelIdOrderByIdAsc(n.getId());
            NovelBook b = book(n, list);
            if (s.isSide() || s.getChapterNo() != b.open()) throw conflict("지금 열린 장의 장면이 아니에요.");
            if (!b.canEnter(s.getEpisodeKey())) throw conflict("이미 지나간 장면이에요.");
            for (NovelScene x : list) if (!x.isKept() && !x.getId().equals(s.getId())) scenes.delete(x);
            stale(n);
            s.keep();
            scenes.flush();
            NovelBook now = book(n, scenes.findByNovelIdOrderByIdAsc(n.getId()));
            return new Kept(n.getId(), s.getChapterNo(), now.spent() && pending(now));
        });
        if (k.ahead() && llm.available()) prepare(k.novelId(), k.chapter());   // 더 갈 곳이 없으면, 다음 장을 누르기 전에 미리 쓴다
        return view(username, k.novelId());
    }

    /** 하던 장면을 없던 일로 하거나, 열린 장에서 마지막으로 함께한 장면의 기록을 지운다. 그 앞의 기록은 되돌리기로만 지운다. */
    public NovelView drop(String username, Long sceneId) {
        requireOn();
        Long id = db.call(() -> {
            NovelScene s = mineScene(username, sceneId);
            Novel n = lock(username, s.getNovelId());
            fresh(s);
            NovelBook b = book(n, scenes.findByNovelIdOrderByIdAsc(n.getId()));
            if (s.isKept()) {
                Rec last = b.open() > b.total() ? null : b.last(b.open());
                if (last == null || !last.sceneId().equals(s.getId())) throw conflict("이미 정해진 장면이에요. 그 장부터 다시 쓰면 지울 수 있어요.");
                stale(n);
            }
            scenes.delete(s);
            return n.getId();
        });
        return view(username, id);
    }

    // ━━━━━━━━━━ 공통 ━━━━━━━━━━

    private void submit(String jobId, Runnable r) { submit(jobs, jobId, r); }

    private void submit(ExecutorService pool, String jobId, Runnable r) {
        try {
            pool.submit(r);
        } catch (RejectedExecutionException e) {
            live.remove(jobId);
            throw e;
        }
    }

    private void requireOn() {
        if (!props.enabled()) throw new NotFoundException("페이지를 찾을 수 없습니다.");
    }

    private void requireLlm() {
        if (!llm.available()) throw external();
    }

    private static void requireReady(Novel n) {
        if (!n.isReady()) throw conflict("아직 다 쓰지 않은 이야기예요.");
    }

    private User user(String username) {
        return users.findByUsername(username).orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));
    }

    /** 남의 이야기는 없는 것과 똑같이 404. */
    private Novel mine(String username, Long id) {
        Long uid = user(username).getId();
        return novels.findById(id).filter(n -> n.getUserId().equals(uid)).orElseThrow(() -> new NotFoundException("이야기를 찾을 수 없습니다."));
    }

    private Novel lock(String username, Long id) {
        Long uid = user(username).getId();
        return novels.lockById(id).filter(n -> n.getUserId().equals(uid)).orElseThrow(() -> new NotFoundException("이야기를 찾을 수 없습니다."));
    }

    private NovelScene mineScene(String username, Long sceneId) {
        Long uid = user(username).getId();
        return scenes.findById(sceneId).filter(s -> s.getUserId().equals(uid)).orElseThrow(() -> new NotFoundException("장면을 찾을 수 없습니다."));
    }

    private static Place place(Setup s, String key) {
        return s.places().stream().filter(p -> p.key().equals(key)).findFirst().orElse(s.places().get(0));
    }

    private Setup setup(Novel n) { return read(n.getSetupJson(), Setup.class); }
    private State state(Novel n) { return n.getStateJson() == null ? State.NONE : read(n.getStateJson(), State.class); }

    private NovelBook book(Novel n, List<NovelScene> list) {
        Setup st = setup(n);
        return new NovelBook(st, read(n.getPlanJson(), Plan.class), state(n), list.stream().map(s -> rec(st, s)).toList(), n.getOpenNo());
    }

    private Rec rec(Setup st, NovelScene s) {
        Role by = s.getRoleJson() == null ? null : read(s.getRoleJson(), Role.class);
        Result r = s.getResultJson() == null ? null : read(s.getResultJson(), Result.class);
        if (r != null && !st.fromOriginal()) {
            String me = by != null ? by.name() : st.me().name();
            r = new Result(NovelBook.named(r.sum(), me), r.answer(), r.moved(), r.people(), r.facts(), r.left(), r.later(), r.bonds());
        }
        return new Rec(s.getId(), s.isSide(), s.getChapterNo(), s.getEpisodeKey(), s.getWhoKey(), s.isKept(), r, by);
    }

    private List<Msg> msgs(NovelScene s) {
        try {
            return om.readValue(s.getMessagesJson(), new TypeReference<List<Msg>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("장면 기록이 깨졌습니다: " + s.getId(), e);
        }
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return om.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(type.getSimpleName() + " JSON이 깨졌습니다", e);
        }
    }

    private String write(Object o) {
        try {
            return om.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T ask(java.util.function.Supplier<T> call) {
        requireLlm();
        try {
            return call.get();
        } catch (NovelLlmException e) {
            throw new BusinessException(ErrorCode.EXTERNAL_API_ERROR, message(e));
        }
    }

    private static String message(Throwable e) {
        if (e instanceof NovelLlmException x && "REFUSED".equals(x.code())) return "이 내용으로는 이어 쓸 수 없어요. 다르게 적어 주세요.";
        return "이야기를 잇지 못했어요. 잠시 뒤에 다시 해 주세요.";
    }

    private static BusinessException external() { return new BusinessException(ErrorCode.EXTERNAL_API_ERROR, "이야기를 쓸 수 없는 상태예요. 잠시 뒤에 다시 해 주세요."); }
    private static BusinessException conflict(String m) { return new BusinessException(ErrorCode.CONFLICT, m); }
    private static BusinessException bad(String m) { return new BusinessException(ErrorCode.BAD_REQUEST, m); }

    static String clean(String t) {
        if (t == null) return "";
        String s = t.replaceAll("(?i)</?player>", "").replaceAll("\\s*[\\r\\n]+\\s*", " ").trim();
        // 줄 머리의 대괄호는 대본 꼬리표·연출 지시와 헷갈린다
        while (s.startsWith("[")) s = s.substring(1).trim();
        return cut(s, 500);
    }

    static String cut(String s, int n) { return s == null ? "" : s.length() > n ? s.substring(0, n) : s; }

}
