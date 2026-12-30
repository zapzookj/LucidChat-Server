package com.spring.aichat.service.novel;

import com.spring.aichat.service.novel.NovelDocs.Beat;
import com.spring.aichat.service.novel.NovelDocs.Bond;
import com.spring.aichat.service.novel.NovelDocs.Cast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [docs/76] 장면 대본 한 줄 형식 읽기 — 스트리밍 도중 줄이 끝날 때마다 비트로 바꾼다.
 * <pre>
 * [지문] …
 * [이름|표정] …
 * [마음|이름] 친밀도 +1, 신뢰도 -1 | 지금 사이를 부르는 말
 * [선택] …
 * [상태] open | settled
 * </pre>
 * 형식을 벗어난 줄은 버리지 않고 지문으로 읽는다(글이 사라지는 것보다 낫다).
 */
public class NovelScript {

    public static final Set<String> EMOTIONS = Set.of("neutral", "joy", "sad", "angry", "shy", "surprise", "relax", "panic", "disgust", "flirtatious");
    private static final Pattern STAT = Pattern.compile("(친밀도|호감도|의존도|장난기|신뢰도)\\s*[:：(]?\\s*([+\\-−–]?)\\s*(\\d{1,3})");
    /** 한 턴에 한 수치가 움직이는 폭. 스토리 모드와 같다. */
    private static final int STEP = 3;
    /** 마음 줄. 모델이 모양을 조금 틀려도(글머리표, 굵은 글씨, 전각 막대, 앞뒤가 바뀐 이름) 알아본다 */
    private static final Pattern HEART = Pattern.compile("[-*\\s]*\\[\\s*(?:마음\\s*(?:[|｜:：]\\s*([^\\]]*))?|([^\\]|｜]+)[|｜]\\s*마음\\s*)][*\\s]*(.*)$");
    private static final Pattern TAG = Pattern.compile("^\\[([^\\]|]{1,40})(?:\\|([^\\]]{0,30}))?]\\s*(.*)$");

    private final List<Cast> cast;
    private final Consumer<Beat> onBeat;
    private final Set<String> mute;
    private final StringBuilder line = new StringBuilder();
    private final StringBuilder raw = new StringBuilder();
    private final List<Beat> beats = new ArrayList<>();
    private final List<String> choices = new ArrayList<>();
    private final java.util.Map<String, Bond> bonds = new java.util.LinkedHashMap<>();
    private boolean settled;

    /** @param mute 플레이어가 맡은 사람을 부르는 이름들({@link #names}). 모델이 그 사람의 대사를 대신 쓰면 버린다 */
    public NovelScript(List<Cast> cast, Set<String> mute, Consumer<Beat> onBeat) {
        this.mute = mute;
        this.cast = cast;
        this.onBeat = onBeat;
    }

    public void feed(String delta) {
        for (int i = 0; i < delta.length(); i++) {
            char c = delta.charAt(i);
            if (c == '\n') flush();
            else if (c != '\r') line.append(c);
        }
    }

    public void end() { flush(); }

    private void flush() {
        String src = line.toString();
        line.setLength(0);
        // 대사 뒤에 이어 쓴 마음 줄은 떼어 읽는다
        Matcher h = HEART.matcher(src);
        boolean heart = h.find();
        String said = heart ? src.substring(0, h.start()) : src;
        if (!(heart && said.isBlank()) && read(said.trim())) raw.append(said).append('\n');
        if (heart && bond(h.group(1) == null ? h.group(2) : h.group(1), h.group(3))) raw.append(h.group().trim()).append('\n');
    }

    /** 버린 줄이면 false — 다음 턴에 모델에게도 보여 주지 않는다. 보여 주면 대신 말하는 버릇이 이어진다. */
    private boolean read(String s) {
        if (s.isEmpty() || s.matches("[-*=~`#\\s]+")) return true;
        Matcher m = TAG.matcher(s);
        if (!m.matches()) {
            add(new Beat("n", "", "", "", s));
            return true;
        }
        String tag = m.group(1).trim(), body = m.group(3).trim();
        switch (tag) {
            case "지문" -> { if (!body.isEmpty()) add(new Beat("n", "", "", "", body)); }
            case "선택" -> { if (!body.isEmpty() && choices.size() < 4) choices.add(cut(unquoteWhole(body), 80)); }
            case "상태" -> settled = body.toLowerCase().contains("settled");
            default -> {
                Cast c = find(tag);   // 이름이 겹치면 인물이 먼저다
                if (body.isEmpty() || c == null && (mute.contains(tag) || tag.equals("나"))) return false;
                String emo = m.group(2) == null ? "" : m.group(2).trim().toLowerCase();
                add(new Beat("s", c == null ? "" : c.key(), c == null ? tag : c.name(), EMOTIONS.contains(emo) ? emo : "neutral", unquoteWhole(body)));
            }
        }
        return true;
    }

    /** 읽을 수 없는 줄은 버린다 — 지문으로 새면 수치가 이야기에 보인다. */
    private boolean bond(String name, String body) {
        Cast c = name == null ? null : find(name.trim());
        if (c == null) return false;
        Bond was = bonds.getOrDefault(c.key(), Bond.ZERO);   // 한 사람의 마음을 두 줄로 나눠 쓰기도 한다
        int[] v = {was.intimacy(), was.affection(), was.dependency(), was.playfulness(), was.trust()};
        String[] half = body.split("\\|", 2);
        Matcher m = STAT.matcher(half[0]);
        while (m.find()) {
            int n = Math.min(STEP, Integer.parseInt(m.group(3)));
            int i = List.of("친밀도", "호감도", "의존도", "장난기", "신뢰도").indexOf(m.group(1));
            v[i] = Math.max(-STEP, Math.min(STEP, v[i] + (m.group(2).isEmpty() || m.group(2).equals("+") ? n : -n)));
        }
        bonds.put(c.key(), new Bond(c.key(), v[0], v[1], v[2], v[3], v[4], half.length < 2 || half[1].isBlank() ? was.tag() : unquoteWhole(half[1].trim())).of(c.key()));
        return true;
    }

    private void add(Beat b) {
        beats.add(b);
        if (onBeat != null) onBeat.accept(b);
    }

    private Cast find(String name) {
        for (Cast c : cast) if (c.name().equals(name) || c.key().equals(name)) return c;
        for (Cast c : cast) if (names(c.name(), null).contains(name)) return c;
        return null;
    }

    /** 한 사람을 부르는 이름들 — 온 이름, key, 띄어 쓴 조각, 성을 뺀 이름(김하늘 → 하늘). */
    static Set<String> names(String name, String key) {
        Set<String> s = new HashSet<>();
        s.add(name);
        if (key != null) s.add(key);
        for (String part : name.split("\\s+")) if (part.length() > 1) s.add(part);
        if (name.matches("[가-힣]{3}")) s.add(name.substring(1));
        return s;
    }

    /** 줄 전체를 감싼 따옴표만 벗긴다. 안쪽 따옴표는 둔다. */
    static String unquoteWhole(String s) {
        if (s.length() < 2) return s;
        String pair = "" + s.charAt(0) + s.charAt(s.length() - 1);
        if (!Set.of("\"\"", "“”", "''", "‘’").contains(pair)) return s;
        String in = s.substring(1, s.length() - 1);
        return in.indexOf(s.charAt(0)) >= 0 || in.indexOf(s.charAt(s.length() - 1)) >= 0 ? s : in.trim();
    }

    static String cut(String s, int n) { return s.length() > n ? s.substring(0, n) : s; }

    public List<Beat> beats() { return beats; }
    public List<String> choices() { return choices; }
    /** 이 턴에 움직인 사이(변화량). */
    public List<Bond> bonds() { return List.copyOf(bonds.values()); }
    public boolean settled() { return settled; }
    public String raw() { return raw.toString().trim(); }
}
