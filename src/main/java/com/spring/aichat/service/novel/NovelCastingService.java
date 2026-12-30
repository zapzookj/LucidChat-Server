package com.spring.aichat.service.novel;

import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.character.CharacterRepository;
import com.spring.aichat.domain.enums.WorldId;
import com.spring.aichat.domain.ugc.UgcWorld;
import com.spring.aichat.domain.ugc.UgcWorldLocationRepository;
import com.spring.aichat.domain.ugc.UgcWorldRepository;
import com.spring.aichat.domain.user.User;
import com.spring.aichat.domain.world.World;
import com.spring.aichat.domain.world.WorldLocationRepository;
import com.spring.aichat.domain.world.WorldRepository;
import com.spring.aichat.dto.novel.NovelDtos.Pick;
import com.spring.aichat.dto.novel.NovelDtos.Want;
import com.spring.aichat.dto.novel.NovelDtos.WorldPick;
import com.spring.aichat.exception.BusinessException;
import com.spring.aichat.exception.ErrorCode;
import com.spring.aichat.exception.NotFoundException;
import com.spring.aichat.service.novel.NovelDocs.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * [docs/76] 이미 있는 세계관·캐릭터를 이야기의 재료(Setup)로 옮긴다. 이야기를 만든 뒤에는 원본이 바뀌어도 이야기 속 설정은 그대로다.
 * ⚠ 트랜잭션 안에서만 부른다({@code NovelDbWorker}).
 */
@Service
@RequiredArgsConstructor
public class NovelCastingService {

    static final int MAX_CAST = 15;
    /** 이야기에는 성인 인물만 나온다(프롬프트의 전제와 같게). 나이가 비어 있으면 원래 서비스 기준을 따른다. */
    static final int ADULT = 19;

    private final WorldRepository worlds;
    private final WorldLocationRepository locations;
    private final UgcWorldRepository ugcWorlds;
    private final UgcWorldLocationRepository ugcLocations;
    private final CharacterRepository characters;

    List<WorldPick> worlds(Long userId) {
        List<WorldPick> out = new ArrayList<>();
        for (UgcWorld w : ugcWorlds.findByOwnerUserIdOrderByIdDesc(userId)) {
            List<Pick> cast = cast(ugcCast(w.getId(), userId));
            if (!cast.isEmpty() && !ugcLocations.findByUgcWorldIdAndActiveTrueOrderByDisplayOrderAsc(w.getId()).isEmpty()) {
                out.add(new WorldPick("UGC", String.valueOf(w.getId()), w.getName(), w.getIntro(), w.getThumbnailUrl(), cast));
            }
        }
        for (WorldId id : WorldId.values()) {
            World w = worlds.findById(id).filter(World::isActive).orElse(null);
            if (w == null) continue;
            List<Pick> cast = cast(officialCast(id, userId));
            if (!cast.isEmpty()) out.add(new WorldPick("OFFICIAL", id.name(), w.getDisplayName(), w.getTagline(),
                w.getThumbnailUrl() != null ? w.getThumbnailUrl() : w.getHeroImageUrl(), cast));
        }
        return out;
    }

    private List<Character> ugcCast(Long worldId, Long userId) {
        return playable(characters.findByUgcWorldIdAndStoryAvailableTrueAndHiddenFalseOrderByIdAsc(worldId), userId);
    }

    private List<Character> officialCast(WorldId id, Long userId) {
        return playable(characters.findByWorldIdAndStoryAvailableTrueAndHiddenFalseOrderByIdAsc(id), userId);
    }

    private static List<Character> playable(List<Character> l, Long userId) {
        return l.stream().filter(c -> c.isAccessibleBy(userId) && (c.getAge() == null || c.getAge() >= ADULT)).toList();
    }

    private static List<Pick> cast(List<Character> l) {
        return l.stream().map(c -> new Pick(c.getId(), "c" + c.getId(), c.getName(), first(c.getRole(), c.getTagline()), c.getTagline(),
            first(c.getThumbnailUrl(), c.getDefaultImageUrl()))).toList();
    }

    Setup setup(User u, String kind, String ref, List<Long> ids, Map<Long, String> parts, String line, String blurb, Me me, List<Want> wants) {
        NovelDocs.World world;
        List<Character> pool;
        List<Place> places = new ArrayList<>();
        if ("UGC".equals(kind)) {
            UgcWorld w = ugcWorlds.findByIdAndOwnerUserId(parse(ref), u.getId()).orElseThrow(() -> new NotFoundException("세계관을 찾을 수 없습니다."));
            world = new NovelDocs.World(kind, ref, w.getName(), join(w.getIntro(), cut(w.getLore(), 4000)), List.of());
            pool = ugcCast(w.getId(), u.getId());
            ugcLocations.findByUgcWorldIdAndActiveTrueOrderByDisplayOrderAsc(w.getId()).forEach(l -> places.add(new Place(l.getLocationKey(),
                l.getDisplayName(), cut(l.getDescription(), 200), l.getBackgroundUrl() == null ? Map.of() : Map.of("day", l.getBackgroundUrl()), null, null)));
        } else {
            WorldId id = WorldId.fromStringOrNull(ref);
            if (id == null) throw new NotFoundException("세계관을 찾을 수 없습니다.");
            World w = worlds.findById(id).filter(World::isActive).orElseThrow(() -> new NotFoundException("세계관을 찾을 수 없습니다."));
            world = new NovelDocs.World("OFFICIAL", ref, w.getDisplayName(), join(w.getDescription(), cut(w.getLore(), 4000)), List.of());
            pool = officialCast(id, u.getId());
            String base = "/backgrounds/locations/" + id.name().toLowerCase() + "/";
            locations.findByWorldIdAndActiveTrueOrderByDisplayOrderAsc(id).forEach(l -> {
                Map<String, String> img = new LinkedHashMap<>();
                for (String t : List.of("day", "sunset", "night")) img.put(t, base + l.getLocationKey().toLowerCase() + "_" + t + ".png");
                places.add(new Place(l.getLocationKey(), l.getDisplayName(), cut(l.getDescription(), 200), img, null, null));
            });
        }
        if (places.isEmpty()) throw new BusinessException(ErrorCode.BAD_REQUEST, "이 세계관에는 아직 장소가 없어요.");
        List<Character> picked = ids == null || ids.isEmpty() ? pool : pool.stream().filter(c -> ids.contains(c.getId())).toList();
        if (picked.isEmpty()) throw new BusinessException(ErrorCode.BAD_REQUEST, "함께할 인물을 골라 주세요.");
        List<Cast> cast = picked.stream().limit(MAX_CAST).map(c -> cast(c, wants, parts == null ? null : parts.get(c.getId()))).toList();
        String name = first(me.name(), u.getNickname());
        if (cast.stream().anyMatch(c -> NovelScript.names(c.name(), null).contains(name))) throw new BusinessException(ErrorCode.BAD_REQUEST, "주인공과 이름이 같은 인물이 있어요. 주인공의 이름을 바꾸거나 그 인물을 빼 주세요.");
        return new Setup(line, blurb, "", world, new Me(name, first(me.role(), "이 세계에 막 발을 들인 사람"), me.brief(), me.want(), true, me.minor()), cast, places, List.of(), null, null);
    }

    private static Cast cast(Character c, List<Want> wants, String part) {
        String key = "c" + c.getId();
        String want = wants == null ? null : wants.stream().filter(w -> key.equals(w.who())).map(Want::want).findFirst().orElse(null);
        return new Cast(key, c.getName(), c.getName().substring(0, 1), cut(first(c.getRole(), c.getTagline()), 60),
            c.getAge() == null ? "성인" : c.getAge() + "세", cut(join(c.getAppearance(), c.getClothing()), 500),
            cut(join(c.getPersonality(), c.getCoreValues(), c.getFlaws()), 1200), cut(join(c.getTone(), c.getSpeechQuirks()), 700),
            c.getOocExample() == null ? List.of() : List.of(cut(c.getOocExample(), 400)), cut(first(want, c.getTagline()), 200),
            cut(c.getBackstory(), 1000), "", cut(first(c.getTagline(), c.getRole()), 40), c.getId(), c.getSlug(),
            standing(c), c.getThumbnailUrl(), Cast.LEAD.equals(part) || Cast.SUPPORT.equals(part) ? part : null);
    }

    /** 공식 캐릭터의 전신 그림은 열에 없고 복장 이름으로 된 파일이다(SceneReferenceResolver와 같은 규칙). */
    private static String standing(Character c) {
        if (c.getDefaultImageUrl() != null && !c.getDefaultImageUrl().isBlank()) return c.getDefaultImageUrl();
        return c.isUgc() || c.getSlug() == null ? null : "/characters/" + c.getSlug() + "/" + c.getEffectiveDefaultOutfit().toLowerCase() + "_neutral.png";
    }

    private static Long parse(String ref) {
        try {
            return Long.parseLong(ref);
        } catch (RuntimeException e) {
            throw new NotFoundException("세계관을 찾을 수 없습니다.");
        }
    }

    private static String first(String... v) { return Stream.of(v).filter(s -> s != null && !s.isBlank()).findFirst().map(String::trim).orElse(""); }
    private static String join(String... v) { return String.join("\n", Stream.of(v).filter(s -> s != null && !s.isBlank()).map(String::trim).toList()); }
    private static String cut(String s, int n) { return NovelService.cut(s, n); }
}
