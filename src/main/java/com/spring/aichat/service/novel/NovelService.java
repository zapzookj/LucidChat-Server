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
import java.util.regex.Pattern;

/**
 * [docs/76] 이야기 — 만들기, 장 열기, 장면, 남기기, 되돌리기.
 *
 * <p>규칙은 서버가 지킨다: 한 장에 남긴 장면은 하나, 엑스트라는 결과를 못 바꾼다, 장면 넣기는 열린 장 바로 앞 틈에만, 열린 장에 기록이 있으면 장면을 더 못 넣는다,
 * 뒤 장은 앞 장의 결과가 정해진 뒤에만 열린다. LLM을 기다리는 동안 DB 트랜잭션을 쥐지 않는다.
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

    private final ExecutorService jobs = pool("novel-job", 6);
    private final ExecutorService flows = pool("novel-flow", 6);     // 새로 짜는 10분짜리 일에 남의 '다음 장'이 밀리지 않게 한다
    private final ExecutorService drafts = pool("novel-draft", 12);
    private final ExecutorService writers = pool("novel-part", 12);   // jobs와 섞으면 짜는 작업이 자기 부를 기다리다 서로 막힌다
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
        writers.shutdownNow();
        turns.shutdownNow();
    }

    // ━━━━━━━━━━ 고르기·초안 ━━━━━━━━━━

    public List<WorldPick> worlds(String username) {
        requireOn();
        return db.call(() -> casting.worlds(user(username).getId()));
    }

    /** 주인공 후보 3명. 유저가 골라 고쳐 쓴다. */
    public Heroes heroes(String username, DraftRequest q) {
        Setup s = draft(username, new DraftRequest(q.worldKind(), q.worldRef(), q.characterIds(), null, "", new Hero("주인공", null, "", ""), q.ticket()));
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
        record Out(String title, String blurb, List<P> parts, String meRole, List<Want> wants) {}
        Out o = resume(username, q.ticket(), () -> twice("살 붙이기", () -> {
            Out x = llm.json("살 붙이기", props.planModel(), props.planEffort(), 32000, NovelPrompts.ideaSystem(), NovelPrompts.enrichUser(s),
                NovelSchemas.enrich(keys(s)), Out.class, null);
            if (NovelBook.nn(x.parts()).size() != NovelProperties.PARTS) throw new NovelLlmException("CUT", "줄거리가 " + NovelBook.nn(x.parts()).size() + "부입니다", null);
            return x;
        }));
        StringBuilder rich = new StringBuilder();
        for (int i = 0; i < o.parts().size(); i++) {
            rich.append(i == 0 ? "" : "\n\n").append(i + 1).append("부 ").append(o.parts().get(i).name()).append('\n').append(o.parts().get(i).text());
        }
        return new Enriched(o.title(), o.blurb(), cut(rich.toString(), MAX_LINE), o.meRole(), o.wants(),
            o.parts().stream().map(p -> new Part(p.name(), p.teaser())).toList());
    }

    public Pitches pitches(String username, DraftRequest q) {
        Setup s = draft(username, q);
        return resume(username, q.ticket(), () -> twice("이야기 제안", () -> {
            List<Pitch> l = NovelBook.nn(llm.json("이야기 제안", props.planModel(), props.planEffort(), 32000, NovelPrompts.ideaSystem(), NovelPrompts.pitchUser(s),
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
        return db.call(() -> casting.setup(user(username), q.worldKind(), q.worldRef(), q.characterIds(), q.parts(), cut(q.line(), MAX_LINE), "",
            me(q.hero(), ""), List.of()));
    }

    /** 유저가 적은 주인공. 적은 것이 없으면 이름은 닉네임, 처지는 AI가 붙인 것이 된다. */
    private Me me(Hero h, String role) {
        if (h == null) return new Me("", role, "", "", true, null);
        String who = guard.sanitizePersona(h.who()).replaceAll("[<>]", "").replaceAll("(?m)^\\s*#+\\s*", "").trim();
        Integer age = h.age() == null || h.age() < 1 || h.age() > 9999 ? null : h.age();
        return new Me(plain(h.name(), 30), NovelBook.blank(role) ? plain(firstLine(who), 61) : role, (age == null ? "" : age + "세. ") + who, plain(h.want(), 300), true,
            youngHero(age, who, role));
    }

    /** 주인공이 19세 미만인가. 화면이 페르소나를 불러올 때 소개 앞에 성별을 붙인다 — 떼고 봐야 그 페르소나로 들어갈 때와 판정이 같다. */
    static boolean youngHero(Integer age, String who, String role) {
        return age == null ? young(who) || young(role) : age < 19 || saysYoung(NovelPrompts.nz(who).replaceFirst("^\\s*(?:여성|남성)\\.\\s*", ""));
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
                Setup s = casting.setup(u, q.worldKind(), q.worldRef(), q.characterIds(), q.parts(), cut(q.line(), MAX_LINE), cut(q.blurb(), 1000),
                    me(q.hero(), plain(q.meRole(), 60)), q.wants());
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

    private void runMake(Long id, String jobId, String username) {
        try {
            record In(Setup s, int total, String title) {}
            In in = db.call(() -> {
                Novel n = novels.findById(id).orElseThrow();
                Setup x = setup(n);   // 주인공을 정하기 전에 만들다 멈춘 이야기도 다시 쓰면 주인공 중심이 된다
                Me h = x.me();
                return new In(x.ofHero() ? x : new Setup(x.line(), x.blurb(), x.tone(), x.world(), new Me(h.name(), h.role(), h.brief(), h.want(), true, h.minor()), x.cast(), x.places(), x.bans(), x.original(), x.folks()),
                    n.getTotal(), n.getTitle());
            });
            int[] tries = {0};
            Outline o = twice("이야기 설계", () -> outline(in.s(), in.total(), tries[0]++ > 0));
            Setup s = in.s().with(NovelBook.nn(o.folks())).tied(o.arcs());
            Plan plan = normalize(new Plan(o.title(), NovelPrompts.spine(o), chapters(id, jobId, s, o), o.truth()), s);
            db.run(() -> novels.lockById(id).filter(n -> jobId.equals(n.getJobId())).ifPresent(n -> {
                n.setSetupJson(write(s));
                n.made("새 이야기".equals(in.title()) ? cut(plan.title(), 60) : in.title(), write(plan), plan.chapters().size());
            }));
        } catch (RuntimeException e) {
            log.warn("📖 [NOVEL] 이야기 짜기 실패 | id={} | {}", id, e.toString());
            failMake(id, jobId, username);
        } finally {
            live.remove(jobId);
        }
    }

    /** @param last 마지막 시도인가. 유저가 정한 조연이 끝내 빠졌다고 이야기 전체를 버리지는 않는다 */
    private Outline outline(Setup s, int total, boolean last) {
        Outline o = llm.json("이야기 설계", props.planModel(), props.planEffort(), 96000, NovelPrompts.outlineSystem(),
            NovelPrompts.outlineUser(s, total), NovelSchemas.outline(total, s.cast().stream().map(Cast::name).distinct().toList()), Outline.class, null);
        if (NovelBook.nn(o.chapters()).size() != total) throw new IllegalArgumentException("설계도의 장이 " + NovelBook.nn(o.chapters()).size() + "개입니다");
        for (Step c : o.chapters()) if (NovelBook.nn(c.episodes()).size() < 2) throw new IllegalArgumentException("설계도 " + c.no() + "장에 고를 장면이 모자랍니다");
        List<String> absent = s.cast().stream().map(Cast::name).filter(n -> o.chapters().stream().noneMatch(c -> c.episodes().stream().anyMatch(e -> NovelBook.nn(e.who()).stream().anyMatch(w -> w.contains(n) || n.contains(w))))).toList();
        if (!absent.isEmpty()) log.warn("📖 [NOVEL] 설계도에 나오지 않는 인물 | {}", absent);
        List<String> lost = s.cast().stream().filter(c -> (Cast.LEAD.equals(c.part()) || c.part() != null && !last) && absent.contains(c.name())).map(Cast::name).toList();
        if (!lost.isEmpty()) throw new IllegalArgumentException("독자가 정한 인물이 설계도에 없습니다 " + lost);
        return o.keep(s);
    }

    /** 설계도 하나로 부마다 나란히 쓴다. 한 부가 끝내 안 되면 이야기 전체를 실패로 돌린다. */
    private List<Chapter> chapters(Long id, String jobId, Setup s, Outline o) {
        int total = o.chapters().size(), size = (total + NovelProperties.PARTS - 1) / NovelProperties.PARTS;
        int[] done = new int[NovelProperties.PARTS];
        List<Future<List<Chapter>>> parts = new ArrayList<>();
        for (int i = 0; i * size < total; i++) {
            int k = i, from = i * size + 1, to = Math.min(total, from + size - 1);
            parts.add(writers.submit(() -> twice(from + "~" + to + "장 쓰기", () -> part(id, jobId, s, o, from, to, k, done))));
        }
        List<Chapter> out = new ArrayList<>();
        try {
            for (Future<List<Chapter>> f : parts) out.addAll(f.get());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("쓰는 도중 멈췄습니다", e);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof RuntimeException r ? r : new IllegalStateException(e.getCause());
        } finally {
            parts.forEach(f -> f.cancel(true));
        }
        return out;
    }

    private List<Chapter> part(Long id, String jobId, Setup s, Outline o, int from, int to, int k, int[] done) {
        record Out(List<Chapter> chapters) {}
        int size = to - from + 1;
        int[] scanned = {0};
        List<Chapter> l = NovelBook.nn(llm.json(from + "~" + to + "장 쓰기", props.planModel(), props.draftEffort(), 48000, NovelPrompts.partSystem(),
            NovelPrompts.partUser(s, o, from, to), NovelSchemas.part(keys(s), s.places().stream().map(Place::key).toList(), size), Out.class, text -> {
                if (text.length() - scanned[0] < 400) return;
                scanned[0] = text.length();
                progress(id, jobId, done, k, Math.min(size, Math.max(0, count(text, "\"chapterNo\"") - 1)));
            }).chapters());
        if (l.size() != size) throw new IllegalArgumentException(from + "~" + to + "장을 써야 하는데 " + l.size() + "개입니다");
        List<Chapter> out = new ArrayList<>();
        for (int i = 0; i < size; i++) {   // 못 쓰는 장이면 여기서 걸려 다시 쓴다
            int no = from + i;
            if (l.get(i).no() != no) throw new IllegalArgumentException(no + "장 자리에 " + l.get(i).no() + "장을 썼습니다");
            Chapter c = NovelBook.normalize(l.get(i), no, s);
            if (c.episodes().size() < 2) throw new IllegalArgumentException(no + "장에 고를 장면이 모자랍니다");
            Step plan = o.chapters().get(no - 1);
            out.add(new Chapter(no, NovelBook.blank(plan.name()) ? c.name() : plan.name().trim(), NovelBook.blank(plan.date()) ? c.date() : plan.date().trim(),
                c.episodes(), c.news(), c.people(), c.away()));
        }
        progress(id, jobId, done, k, size);
        return out;
    }

    /** 다 쓴 장 수의 합. 다시 쓰는 부가 있어도 화면의 숫자는 줄지 않는다. */
    private void progress(Long id, String jobId, int[] done, int k, int n) {
        int sum;
        synchronized (done) {
            if (n <= done[k]) return;
            done[k] = n;
            sum = java.util.Arrays.stream(done).sum();
        }
        db.run(() -> novels.lockById(id).filter(x -> jobId.equals(x.getJobId()) && x.getMade() < sum).ifPresent(x -> x.progress(sum)));
    }

    /** 긴 작업이라 한 번은 다시 해 본다. 거절은 다시 해도 같다. */
    private static <T> T twice(String what, java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            if (e instanceof NovelLlmException x && "REFUSED".equals(x.code()) || Thread.currentThread().isInterrupted()) throw e;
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

    static Plan normalize(Plan p, Setup s) {
        if (p == null || NovelBook.nn(p.chapters()).size() < 2) throw new IllegalArgumentException("장이 부족합니다");
        List<Chapter> out = new ArrayList<>();
        for (int i = 0; i < p.chapters().size(); i++) out.add(NovelBook.normalize(p.chapters().get(i), i + 1, s));
        return new Plan(p.title(), p.spine(), out, p.truth());
    }

    // ━━━━━━━━━━ 목록·보기 ━━━━━━━━━━

    public List<NovelCard> list(String username) {
        requireOn();
        return db.call(() -> novels.findByUserIdOrderByUpdatedAtDesc(user(username).getId()).stream().map(n -> {
            Setup s = setup(n);
            String img = s.places().stream().filter(p -> p.img() != null && !p.img().isEmpty()).map(p -> p.img().values().iterator().next())
                .findFirst().orElse(null);
            return new NovelCard(n.getId(), n.getTitle(), n.getStatus(), n.getOpenNo(), n.getMade(), n.getTotal(),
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
        return db.call(() -> viewOf(mine(username, id)));
    }

    private NovelView viewOf(Novel n) {
        if (!n.isReady()) return NovelViews.novel(n, new NovelBook(setup(n), null, null, List.of(), 1), List.of(), "NONE", props.turnEnergy());
        List<NovelScene> list = scenes.findByNovelIdOrderByIdAsc(n.getId());
        NovelBook b = book(n, list);
        return NovelViews.novel(n, b, list, rewriteStatus(b), props.turnEnergy());
    }

    private String rewriteStatus(NovelBook b) {
        if (b.open() >= b.total() || !b.needsFlow(b.open())) return "NONE";
        Flow f = b.flow(b.open());
        if (f == null) return "NONE";
        if (f.done()) return "READY";
        return Flow.RUNNING.equals(f.status()) && live.contains(f.jobId()) ? "RUNNING" : "FAILED";
    }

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
     * 다음 장을 연다. 내가 바꾼 일로 다음 장을 다시 써야 하는데 아직 안 끝났으면 장을 열지 않고 rewrite=RUNNING을 돌려준다 —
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
            if (b.needsFlow(from)) {
                Flow f = b.flow(from);
                if (f == null || !f.done()) return true;
            }
            for (NovelScene s : list) if (!s.isKept()) scenes.delete(s);
            n.moveTo(from + 1);
            return false;
        });
        if (wait) startFlow(id, from);
        return view(username, id);
    }

    /** c장이 끝난 뒤의 이야기를 다시 쓴다(이미 돌고 있거나 끝났으면 아무것도 안 한다). */
    private void startFlow(Long id, int c) {
        requireLlm();
        String jobId = UUID.randomUUID().toString();
        live.add(jobId);
        boolean mine = db.call(() -> {
            Novel n = novels.lockById(id).orElseThrow();
            NovelBook b = book(n, scenes.findByNovelIdOrderByIdAsc(id));
            Flow f = b.flow(c);
            if (c != b.open() || !b.needsFlow(c) || (f != null && (f.done() || (Flow.RUNNING.equals(f.status()) && live.contains(f.jobId()))))) return false;
            putFlow(n, c, new Flow(Flow.RUNNING, jobId, System.currentTimeMillis(), null, null, null, null));
            return true;
        });
        if (!mine) {
            live.remove(jobId);
            return;
        }
        submit(flows, jobId, () -> runFlow(id, c, jobId));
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
        return s == null || s.flows() == null ? Map.of() : s.flows();
    }

    private void putFlow(Novel n, int c, Flow f) {
        Map<String, Flow> m = new LinkedHashMap<>(flowsOf(n));
        if (f == null) m.remove(String.valueOf(c));
        else m.put(String.valueOf(c), f);
        n.setState(write(new State(m)));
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
                done.values().removeIf(f -> !f.done());   // 쓰는 중이던 장은 원본에만 도착한다
                copy.setState(write(new State(done)));
                for (NovelScene s : list) if (s.isKept()) scenes.save(s.copyTo(copy.getId()));
            }
            for (NovelScene s : list) if (s.getChapterNo() >= c || !s.isKept()) scenes.delete(s);
            n.setState(write(new State(NovelBook.flowsBefore(state(n), c))));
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
                    out.add(new RolePick("p:" + p.getId(), Role.key(p.getName().trim(), minor(p)), p.getName().trim(), firstLine(p.getPersonaText()), block(s, p), p.getId()));
                }
            }
            if (!s.fromOriginal()) out.add(s.ofHero() ? 0 : out.size(), new RolePick("s", Role.of(s.me()).key(), s.me().name(), s.me().role(), null, null));
            return new RolesView(out, cards.slotLimit(), cards.slotUsed());
        });
    }

    private static String block(Setup s, UserPersona p) {
        if (p.getAge() == null) return "NO_AGE";
        return s.cast().stream().anyMatch(c -> NovelScript.names(c.name(), null).contains(p.getName().trim())) ? "SAME_NAME" : null;
    }

    private static boolean minor(UserPersona p) { return !p.isAdultPersona() || saysYoung(p.getPersonaText()); }

    /** 나이 칸은 성인인데 소개를 "17세 여고생이다"처럼 시작했는가. 재벌 3세, 고등학생 딸을 둔 아버지처럼 낱말만 스친 어른은 걸리면 안 된다 — 첫머리에서 잘라 말한 것만 본다. */
    static boolean saysYoung(String t) { return t != null && SELF.matcher(t.strip()).find(); }
    private static final String STUDENT = "(?:여고생|남고생|여중생|남중생|고등학생|중학생|초등학생)", END = "\\s*(?:$|[.!?\\n]|이다|입니다|이에요|이야)";
    private static final Pattern SELF = Pattern.compile("^(?:(?:나는|저는|난|전)\\s*)?(?:평범한\\s*)?(?:(?:만\\s*)?(?:(?:\\d|1[0-8])\\s*[세살]|열(?:한|두|세|네|다섯|여섯|일곱|여덟)?\\s*살)(?:의|,)?\\s*(?:"
        + STUDENT + "|소년|소녀|학생)|" + STUDENT + ")" + END);

    private static final String KIN = "(?!\\s*(?:딸|아들|자녀|아이|동생|여동생|남동생|조카|손녀|손자|제자|학생들)(?:을|를|의|이|과|와|에게|들))";
    private static final Pattern YOUNG = Pattern.compile("미성년|(?:유치원|초등학|중학|고등학|여고|남고|여중|남중)생(?!들|을|를|에게|의|\\s*(?:때|시절))" + KIN + "|어린아이|어린이(?!집|날)"
        + "|(?<![가-힣])(?:열(?:한|두|세|네|다섯|여섯|일곱|여덟)?|다섯|여섯|일곱|여덟|아홉)\\s*살(?!\\s*(?:때|에(?![가-힣])|부터|시절|차이|위|아래))" + KIN);
    private static final Pattern AGE = Pattern.compile("(?<!\\d)(?<!재벌 )(\\d{1,2})\\s*[세살](?!대|기|\\s*(?:때|에(?![가-힣])|부터|시절|차이|위|아래|연상|연하))" + KIN);

    /** 나이 칸이 없는 소개글에 어린 사람이라고 적혀 있는가. */
    static boolean young(String t) {
        if (t == null) return false;
        return YOUNG.matcher(t).find() || AGE.matcher(t).results().anyMatch(m -> Integer.parseInt(m.group(1)) < 19);
    }

    /** 지시문 안에 한 줄로 넣는 유저의 글 — 줄바꿈과 꺾쇠를 없애 자기 칸 밖으로 나오지 못하게 한다. */
    private String plain(String t, int n) { return cut(clean(guard.sanitizePersona(t)).replaceAll("[<>]", ""), n); }

    /** 장면에 들어갈 사람을 정한다. 페르소나의 지금 모습을 베껴 장면에 적는다. */
    private Role role(String username, Setup s, String ref, String weight, String reason) {
        String w = weight != null && List.of(Role.MAIN, Role.SUB, Role.EXTRA).contains(weight) ? weight : Role.MAIN;   // List.of는 null을 물으면 터진다
        String why = plain(reason, 300);
        if (ref.startsWith("c:")) {
            Cast c = s.cast().stream().filter(x -> ref.equals("c:" + x.key())).findFirst().orElseThrow(() -> bad("누구로 들어갈지 골라 주세요."));
            return new Role(ref, c.name(), c.role(), "", Role.MAIN, why, false);
        }
        if ("s".equals(ref)) {
            Role me = Role.of(s.me());
            return new Role(me.key(), me.name(), me.role(), ((me.underage() ? "미성년자. " : "성인. ") + NovelPrompts.nz(me.brief())).trim(), s.ofHero() ? Role.MAIN : w, cut(why, 120), me.minor());
        }
        Long uid = user(username).getId();
        UserPersona p = (ref.matches("p:\\d{1,18}") ? personaRows.findById(Long.valueOf(ref.substring(2))) : java.util.Optional.<UserPersona>empty())
            .filter(x -> x.isOwnedBy(uid)).orElseThrow(() -> conflict("페르소나를 찾을 수 없어요. 다시 골라 주세요."));
        String no = block(s, p);
        if (s.ofHero() && p.getName().trim().equals(s.me().name())) throw conflict("주인공과 이름이 같은 페르소나예요. 다른 사람을 골라 주세요.");
        if ("SAME_NAME".equals(no)) throw conflict("등장인물과 이름이 겹치는 페르소나예요. 다른 사람을 골라 주세요.");
        if (no != null) throw conflict("페르소나의 나이를 먼저 적어 주세요.");
        String name = p.getName().trim();
        String brief = p.getAge() + "세" + (p.getGender() == null ? "" : p.getGender() == CharacterGender.FEMALE ? ", 여성" : ", 남성") + ". "
            + guard.sanitizePersona(p.getPersonaText()).replaceAll("[<>]", "").replaceAll("(?m)^\\s*#+\\s*", "");
        return new Role(Role.key(name, minor(p)), plain(name, 30), plain(firstLine(p.getPersonaText()), 61), brief, w, cut(why, 120), minor(p));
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
            if (e == null) throw conflict("지금 열린 장의 장면이 아니에요.");
            return new In(b, e, role(username, b.setup(), NovelPrompts.nz(q.as()), q.weight(), ""));
        });
        NovelBook b = in.b();
        if (in.me().castKey() != null) {
            Cast c = b.setup().cast().stream().filter(x -> x.key().equals(in.me().castKey())).findFirst().orElseThrow();
            return ask(() -> llm.json("인물 속사정", props.judgeModel(), "low", 3000, NovelPrompts.hintSystem(in.me()), NovelPrompts.insideUser(b, in.e(), c),
                NovelSchemas.inside(), HintView.class, null));
        }
        List<String> seen = NovelBook.nn(q.seen()).stream().limit(12).map(x -> cut(clean(x), 120)).toList();
        HintView v = ask(() -> llm.json("들어가는 까닭", props.judgeModel(), "low", 3000, NovelPrompts.hintSystem(in.me()),
            NovelPrompts.reasonsUser(b, in.e(), place(b.setup(), in.e().place()), in.me(), seen), NovelSchemas.reasons(), HintView.class, null));
        return new HintView(NovelBook.nn(v.reasons()).stream().filter(x -> !NovelBook.blank(x)).map(x -> cut(clean(x), 120)).toList(), null, null);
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
            NovelScene s;
            if (!NovelBook.blank(q.episodeKey())) {
                Episode e = NovelBook.episode(b.chapter(b.open()), q.episodeKey());
                if (e == null) throw conflict("지금 열린 장의 장면이 아니에요.");
                if (me != null && me.castKey() != null && !e.who().contains(me.castKey())) throw bad("이 장면에 없는 인물이에요.");
                String lead = me != null && e.lead().equals(me.castKey()) ? e.who().stream().filter(k -> !k.equals(me.castKey())).findFirst().orElse("") : e.lead();
                Integer door = as ? null : q.door() == null || q.door() < 0 || q.door() >= e.doors().size() ? 0 : q.door();
                for (NovelScene x : list) if (x.isEpisode() && !x.isKept()) scenes.delete(x);
                s = NovelScene.episode(n, b.open(), e.key(), door, lead, e.place(), e.time(), me == null ? null : write(me));
            } else {
                if (!b.canAdd()) throw conflict("지금은 장면을 넣을 수 없어요.");
                if (!b.castKeys().contains(q.who())) throw bad("만날 사람을 골라 주세요.");
                if (me != null && q.who().equals(me.castKey())) throw bad("자기 자신을 만날 수는 없어요.");
                Role two = me == null ? null : new Role(me.key(), me.name(), me.role(), me.brief(), Role.MAIN, "", me.minor());   // 단둘이 있는 장면에는 비중이 없다
                if (b.away(b.open() - 1).stream().anyMatch(a -> a.who().equals(q.who()))) throw conflict("지금은 만날 수 없는 사람이에요.");
                Place p = place(b.setup(), q.place());
                if (!p.openAt(b.open() - 1)) throw conflict("지금은 갈 수 없는 곳이에요.");
                for (NovelScene x : list) if (x.isSide() && !x.isKept()) scenes.delete(x);
                s = NovelScene.side(n, b.open() - 1, q.who(), p.key(), q.time() != null && List.of("day", "sunset", "night").contains(q.time()) ? q.time() : "day",
                    plain(q.wish(), 300), two == null ? null : write(two));
            }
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
        return NovelViews.scene(s, b, rec(s), msgs(s), s.getResultJson() == null ? null : read(s.getResultJson(), Result.class), props.maxTurns(),
            busyScenes.contains(s.getId()));
    }

    private record TurnIn(List<Cast> cast, Set<String> me, List<String> system, List<Turn> turns, List<Msg> before, boolean opening, int turn, EnergySplit charge) {}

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
        NovelBook b = book(n, scenes.findByNovelIdOrderByIdAsc(n.getId()));
        List<Msg> before = msgs(s);
        boolean opening = before.isEmpty();
        if (!opening && said.isEmpty()) throw bad("할 말이나 행동을 적어 주세요.");
        if (!opening && s.getTurn() >= props.maxTurns()) throw conflict("이 장면은 여기까지예요. 장면을 끝내 주세요.");
        EnergySplit charge = EnergySplit.ZERO;
        if (!opening) charge = locked(n.getUserId()).consumeEnergy(props.turnEnergy());

        Episode e = s.isEpisode() ? NovelBook.episode(b.chapter(s.getChapterNo()), s.getEpisodeKey()) : null;
        Role me = b.role(rec(s));
        Door d = e == null || s.getDoor() == null ? null : e.doors().get(Math.min(s.getDoor(), e.doors().size() - 1));
        List<String> system = List.of(NovelPrompts.sceneSystem(b.setup(), me),
            NovelPrompts.sceneContext(b, rec(s), e, d, place(b.setup(), s.getPlaceKey()), s.getTimeKey(), s.getWish()));
        List<Turn> ts = new ArrayList<>();
        ts.add(new Turn(true, NovelPrompts.openingCue()));
        for (Msg m : before) ts.add("me".equals(m.role()) ? new Turn(true, player(m.text())) : new Turn(false, m.text()));
        int turn = s.getTurn() + (opening ? 0 : 1);
        if (!opening) {
            String cue = NovelPrompts.turnCue(me, s.isSide(), turn, props.softTurns(), props.maxTurns(), s.isSettled());
            ts.add(new Turn(true, player(said) + (cue.isEmpty() ? "" : "\n\n" + cue)));
        }
        // 플레이어가 맡은 인물은 대본에서 말하지 않는다
        List<Cast> cast = b.setup().cast().stream().filter(c -> !c.key().equals(me.castKey())).toList();
        return new TurnIn(cast, b.setup().fromOriginal() ? Set.of() : NovelScript.names(me.name(), me.castKey()), system, ts, before, opening, turn, charge);
    }

    private static String player(String said) { return "<player>" + said + "</player>"; }

    private void runTurn(String username, Long sceneId, String said, TurnIn in, SseEmitter out) {
        try {
            NovelScript script = new NovelScript(in.cast(), in.me(), b -> send(out, "beat", b));
            llm.scene(props.sceneModel(), props.sceneEffort(), 6000, in.system(), in.turns(), script::feed);
            script.end();
            if (script.beats().isEmpty()) throw new NovelLlmException("CUT", "빈 장면", null);
            List<Msg> all = new ArrayList<>(in.before());
            if (!in.opening()) all.add(new Msg("me", said, null, null));
            all.add(new Msg("ai", script.raw(), script.beats(), script.choices()));
            TurnDone done = db.call(() -> {
                NovelScene s = scenes.findById(sceneId).orElseThrow(() -> new NotFoundException("지워진 장면이에요."));
                boolean settled = s.isSettled() || script.settled() || in.turn() >= props.maxTurns();
                s.append(write(all), !in.opening(), settled);
                return new TurnDone(script.choices(), s.getTurn(), props.maxTurns(), settled);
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
        record In(NovelBook b, Rec r, Episode e, String log, boolean ready) {}
        In in = db.call(() -> {
            NovelScene s = mineScene(username, sceneId);
            if (s.isKept()) throw conflict("이미 남긴 장면이에요.");
            if (s.getTurn() < 1) throw bad("아직 아무 일도 없었어요.");
            NovelBook b = book(novels.findById(s.getNovelId()).orElseThrow(), scenes.findByNovelIdOrderByIdAsc(s.getNovelId()));
            Episode e = s.isEpisode() ? NovelBook.episode(b.chapter(s.getChapterNo()), s.getEpisodeKey()) : null;
            return new In(b, rec(s), e, NovelPrompts.log(b.setup(), msgs(s)), s.getResultJson() != null);
        });
        if (!in.ready()) {
            Role me = in.b().role(in.r());
            Result r = ask(() -> llm.json("장면 끝", props.judgeModel(), "low", 6000, NovelPrompts.judgeSystem(me, in.b().setup()),
                NovelPrompts.judgeUser(in.b(), in.r(), in.e(), in.log()), NovelSchemas.judge(in.b().castKeys()), Result.class, null));
            if (NovelBook.blank(r.sum())) throw external();
            List<String> facts = NovelBook.nn(r.facts());
            // 엑스트라는 결과를 못 바꾸고 기억되지 않는다 — 모델이 뭐라고 판정하든 여기서 정한다
            Result fixed = new Result(r.sum().trim(), r.answer(), r.moved() && !in.r().side() && !me.extra(), me.extra() ? List.of() : NovelBook.nn(r.people()),
                me.extra() ? facts.stream().limit(1).toList() : facts, cut(r.left(), 120));
            db.run(() -> scenes.findById(sceneId).orElseThrow(() -> new NotFoundException("지워진 장면이에요.")).result(write(fixed)));
        }
    }

    public NovelView keep(String username, Long sceneId) {
        requireOn();
        record Kept(Long novelId, int chapter, boolean flow) {}
        if (busyScenes.contains(sceneId)) throw conflict("앞 대사가 아직 끝나지 않았어요.");
        Kept k = db.call(() -> {
            NovelScene s = mineScene(username, sceneId);
            Novel n = lock(username, s.getNovelId());
            fresh(s);
            if (s.isKept()) return new Kept(n.getId(), s.getChapterNo(), false);
            if (s.getResultJson() == null) throw conflict("장면을 먼저 끝내 주세요.");
            List<NovelScene> list = scenes.findByNovelIdOrderByIdAsc(n.getId());
            NovelBook b = book(n, list);
            if (s.isSide()) {
                if (!b.canAdd() || s.getChapterNo() != b.open() - 1) throw conflict("이제는 이 사이에 장면을 넣을 수 없어요.");
                s.keep();
                putFlow(n, b.open(), null);   // 이미 다시 쓴 다음 장은 이 장면을 모른다
                return new Kept(n.getId(), s.getChapterNo(), false);
            }
            if (s.getChapterNo() != b.open()) throw conflict("지금 열린 장의 장면이 아니에요.");
            for (NovelScene x : list) {
                if (x == s || x.getId().equals(s.getId())) continue;
                if (x.isEpisode() && x.getChapterNo() == s.getChapterNo()) scenes.delete(x);
                if (x.isSide() && !x.isKept()) scenes.delete(x);
            }
            putFlow(n, s.getChapterNo(), null);
            s.keep();
            scenes.flush();
            boolean flow = book(n, scenes.findByNovelIdOrderByIdAsc(n.getId())).needsFlow(s.getChapterNo());
            return new Kept(n.getId(), s.getChapterNo(), flow);
        });
        if (k.flow() && llm.available()) startFlow(k.novelId(), k.chapter());   // 다음 장을 누르기 전에 미리 쓴다
        return view(username, k.novelId());
    }

    /** 하던 장면을 없던 일로 하거나, 열린 장의 기록·넣은 장면을 지운다. 지나간 장의 기록은 되돌리기로만 지운다. */
    public NovelView drop(String username, Long sceneId) {
        requireOn();
        Long id = db.call(() -> {
            NovelScene s = mineScene(username, sceneId);
            Novel n = lock(username, s.getNovelId());
            fresh(s);
            NovelBook b = book(n, scenes.findByNovelIdOrderByIdAsc(n.getId()));
            if (s.isKept()) {
                boolean ok = s.isEpisode() ? s.getChapterNo() == b.open() : b.canAdd() && s.getChapterNo() == b.open() - 1;
                if (!ok) throw conflict("이미 정해진 장면이에요. 그 장부터 다시 쓰면 지울 수 있어요.");
                putFlow(n, b.open(), null);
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
    private State state(Novel n) { return n.getStateJson() == null ? null : read(n.getStateJson(), State.class); }

    private NovelBook book(Novel n, List<NovelScene> list) {
        return new NovelBook(setup(n), read(n.getPlanJson(), Plan.class), state(n), list.stream().map(this::rec).toList(), n.getOpenNo());
    }

    private Rec rec(NovelScene s) {
        return new Rec(s.getId(), s.isSide(), s.getChapterNo(), s.getEpisodeKey(), s.getWhoKey(), s.isKept(),
            s.getResultJson() == null ? null : read(s.getResultJson(), Result.class),
            s.getRoleJson() == null ? null : read(s.getRoleJson(), Role.class));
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

    static int count(CharSequence text, String key) {
        String t = text.toString();
        int k = 0;
        for (int i = t.indexOf(key); i >= 0; i = t.indexOf(key, i + key.length())) k++;
        return k;
    }
}
