package com.spring.aichat.service.illustration.scene;

import com.spring.aichat.config.SceneIllustrationProperties;
import com.spring.aichat.domain.character.Character;
import com.spring.aichat.domain.enums.Outfit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * [2026-12-10 docs/68 §6-2] 씬 i2i 참조 이미지 — (캐릭터, 방 의상) → 공개 스탠딩 URL.
 *
 * <ul>
 *   <li>공식 캐릭터: {@code {referenceBaseUrl}/characters/{slug}/{outfit}_neutral.png} — FE
 *       {@code CharacterDisplay.resolveCharacterImage}와 같은 규약(2026-12-10 CDN 200 실측).</li>
 *   <li>UGC(그림 방식 포함): 캐릭터 {@code defaultImageUrl}(= {@code .../default_neutral.png}, FE가 그대로 img src로 쓰는 공개 URL).</li>
 * </ul>
 * 의상은 방 캐릭터면 방의 현재 의상, 같은 공간의 다른 캐릭터(스토리 프레즌스)는 그 캐릭터의 기본 의상.
 * 시크릿 전용 의상(네글리제)은 이 경로(일반 방)에서 참조로 쓰지 않고 기본 의상으로 대체한다.
 */
@Component
@RequiredArgsConstructor
public class SceneReferenceResolver {

    private static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9_-]*$");

    private final SceneIllustrationProperties props;

    /** @return 공개 https URL, 만들 수 없으면 null(호출측이 참조 없는 캐릭터로 취급). */
    public String resolve(Character character, Outfit roomOutfit, Long roomCharacterId) {
        if (character == null) return null;
        if (character.isUgc()) return httpsOrNull(character.getDefaultImageUrl());

        String slug = character.getSlug();
        if (slug == null || !SLUG.matcher(slug).matches()) return null;
        String outfit = (roomCharacterId != null && roomCharacterId.equals(character.getId()) && roomOutfit != null)
            ? roomOutfit.name() : character.getEffectiveDefaultOutfit();
        if (Outfit.NEGLIGEE.name().equalsIgnoreCase(outfit)) outfit = character.getEffectiveDefaultOutfit();
        if (outfit == null || outfit.isBlank() || Outfit.NEGLIGEE.name().equalsIgnoreCase(outfit)) return null;
        return props.i2i().referenceBaseUrlOrDefault()
            + "/characters/" + slug + "/" + outfit.toLowerCase(Locale.ROOT) + "_neutral.png";
    }

    static String httpsOrNull(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            URI uri = URI.create(url);
            return ("https".equals(uri.getScheme()) && uri.getHost() != null) ? url : null;
        } catch (Exception e) {
            return null;
        }
    }
}
