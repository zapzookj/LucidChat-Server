package com.spring.aichat.service.novel;

import com.spring.aichat.config.NovelProperties;
import com.spring.aichat.service.novel.NovelDocs.*;

import java.util.List;
import java.util.Map;

/** [docs/76] 이야기 프롬프트. 글맛을 바꾸려면 여기만 고친다. */
final class NovelPrompts {

    private NovelPrompts() {}

    // ── 공통 재료 ──

    /** 이야기를 짤 때 — 플레이어는 작품에 적힌 사람 하나다. */
    static String bible(Setup s) { return bible(s, List.of(Role.of(s.me())), null); }

    /**
     * @param players 플레이어가 맡은(맡았던) 사람들
     * @param played  지금 장면에서 플레이어가 움직이는 등장인물의 key. 인물표에서 빠지고 플레이어 자리로 간다
     */
    private static String bible(Setup s, List<Role> players, String played) {
        StringBuilder sb = new StringBuilder("# 세계: ").append(s.world().name()).append('\n').append(s.world().brief()).append('\n');
        if (!NovelBook.nn(s.world().rules()).isEmpty()) {
            sb.append("\n## 어겨서는 안 되는 세계의 규칙\n");
            for (String r : s.world().rules()) sb.append("- ").append(r).append('\n');
        }
        Role hero = s.ofHero() ? Role.of(s.me()) : null;
        boolean here = hero != null && players.stream().anyMatch(r -> r.same(hero));
        if (hero != null) {
            sb.append(here ? "\n# 주인공 — 플레이어가 맡는 사람\n" : "\n# 이 작품의 주인공 — 이번에는 플레이어가 맡지 않았다\n").append(hero.name()).append(" — ").append(nz(hero.role())).append('\n');
            line(sb, "소개", hero.brief());
            line(sb, "바라는 것", s.me().want());
            sb.append(here ? HERO : "- 이번 장면에는 나오지 않는다. 인물들의 말이나 소식으로만 나온다.\n");
            players = players.stream().filter(r -> !r.same(hero)).toList();
        }
        if (played != null) {
            sb.append("\n# 플레이어가 맡은 사람 — 이 이야기의 인물\n");
            for (Cast c : s.cast()) if (c.key().equals(played)) sheet(sb, c, null);
            sb.append(PLAYED);
        } else if (!players.isEmpty() || hero == null) {
            sb.append(here ? "\n# 플레이어가 잠깐 맡았던 다른 사람들\n" : players.size() > 1 ? "\n# 플레이어가 지금까지 맡았던 사람들\n" : "\n# 플레이어가 맡은 사람\n");
            for (Role r : players) if (r.castKey() == null) sb.append(r.name()).append(" — ").append(nz(r.role())).append('\n').append(nz(r.brief())).append('\n');
            for (Role r : players) if (r.castKey() != null) sb.append(r.name()).append(" — 아래 인물표에 있는 그 사람이다. 플레이어가 맡아 한 일도 이 인물이 스스로 한 일이다.\n");
            if (here) sb.append("- 주인공과는 다른 사람들이다. 인물들은 이들을 '지금까지 일어난 일'에서 겪은 만큼만 안다. 이름을 밝힌 적이 없으면 겉모습이나 한 일로 부른다.\n");
            else if (!s.fromOriginal()) sb.append(PLAYER);
        }
        // '처음의 사이'는 작품에 적힌 사람의 것이다. 다른 사람으로 들어왔으면 남의 일이다
        String me = hero != null ? hero.name() : s.fromOriginal() ? "플레이어" : players.stream().anyMatch(r -> r.same(Role.of(s.me()))) ? s.me().name() : null;
        sb.append("\n# 인물\n");
        for (Cast c : s.cast()) if (!c.key().equals(played)) sheet(sb, c, me);
        if (!NovelBook.nn(s.folks()).isEmpty()) {
            sb.append("\n# 그 밖의 사람들 (조연)\n");
            for (Folk f : s.folks()) sb.append("- ").append(f.name()).append(": ").append(nz(f.who())).append(" 바라는 것: ").append(nz(f.want())).append('\n');
        }
        sb.append("\n# 장소\n");
        for (Place p : s.places()) sb.append("- ").append(p.name()).append(" (key: ").append(p.key()).append("): ").append(nz(p.desc())).append('\n');
        if (!NovelBook.blank(s.tone())) sb.append("\n# 분위기\n").append(s.tone()).append('\n').append(s.fromOriginal() ? "" : TONE);
        if (!NovelBook.nn(s.bans()).isEmpty()) {
            sb.append("\n# 이 작품에서 하지 않는 것\n");
            for (String b : s.bans()) sb.append("- ").append(b).append('\n');
        }
        return sb.toString();
    }

    private static void sheet(StringBuilder sb, Cast c, String me) {
        sb.append("\n## ").append(c.name()).append(" (key: ").append(c.key()).append(") — ").append(nz(c.role()));
        if (!NovelBook.blank(c.age())) sb.append(", ").append(c.age());
        sb.append('\n');
        line(sb, "겉모습", c.look());
        line(sb, "성격", c.personality());
        line(sb, "말투", c.speech());
        if (!NovelBook.nn(c.lines()).isEmpty()) line(sb, "말투 예", String.join(" / ", c.lines()));
        line(sb, "바라는 것", c.want());
        line(sb, "숨기는 것", c.secret());
        if (me != null) line(sb, "처음에 " + me + "와(과)의 사이", c.toMe());
    }

    /** 분위기별 규칙은 두지 않는다 — 유저가 무엇을 적을지 모르고, 정해 두면 이야기가 그 틀에 갇힌다(docs/76 13-12절). */
    private static final String TONE = """
        - 이것은 이 작품이 읽히는 맛이다. 어떤 일이 벌어지는지, 일이 어떻게 풀리는지, 인물이 어떻게 반응하는지, 플레이어가 무엇을 해 볼 수 있는지에서 드러나게 한다. 글에 이 말을 그대로 옮기거나 설명하지 않는다.
        - 이야기를 짜고 쓰는 다른 규칙이 이 맛과 부딪히면 이 맛에 맞게 누그러뜨린다. 넘지 않는 선, 세계의 규칙, 플레이어의 말과 행동을 대신 쓰지 않는 것은 그대로다.
        """;

    private static final String PLAYED = """

        - 이 장면에서 이 인물은 플레이어가 움직인다. 서술자는 이 인물의 말·행동·생각·표정을 쓰지 않고, 이 인물 이름이 붙은 대사 줄도 내지 않는다. 지문에서는 이름으로 부른다.
        - 다른 인물은 이 사람을 전부터 알던 그대로 대한다. '숨기는 것'은 플레이어도 알지만 다른 인물은 모른다.
        - 플레이어는 이 인물이 원래 할 법한 일과 다르게 행동해도 된다. 막거나 고쳐 주지 않는다. 평소와 다르면 곁의 인물이 알아채고 이상하게 여긴다.
        """;

    /** 이 세계에는 제 이야기를 사는 인물들이 있고, 플레이어는 거기에 들어온 한 사람이다. 어떤 사람으로 들어와도 어색하지 않아야 한다. */
    private static final String PLAYER = """
        - 이 세계의 인물들은 저마다 제 이야기를 산다. 플레이어는 거기에 들어온 한 사람이다. 원래 이야기의 주인공이 누구든 그 자리를 빼앗거나 대신하지 않는다.
        - 인물들은 '지금까지 일어난 일'에서 겪은 만큼만 이 사람을 안다. 이름·정체·능력은 스스로 밝혔거나 눈앞에서 보인 만큼만 안다. 이름을 밝힌 적이 없으면 인물의 말, 근황, 소식에 이름을 쓰지 않고 겉모습이나 한 일로 부른다.
        - 위 소개에 적힌 힘과 처지는 사실이다. 세계의 규칙에 맞지 않아도 적힌 그대로 통한다. 다른 인물에게는 세계의 규칙이 그대로 적용된다.
        """;

    /** 주인공 중심으로 짠 이야기에서 그 주인공을 맡았을 때. */
    private static final String HERO = """
        - 이 작품은 이 사람의 이야기다. 플레이어가 이 사람이 되어 말하고 움직인다.
        - 인물들은 인물표의 '처음에 …와(과)의 사이'에 적힌 만큼 이 사람을 처음부터 안다. 모르는 사이라고 적혀 있으면 겪은 만큼만 안다. 숨긴 정체나 속마음은 스스로 밝혔거나 눈앞에서 보인 만큼만 안다.
        - 소개에 적힌 힘과 처지는 사실이다. 세계의 규칙에 맞지 않아도 적힌 그대로 통한다. 다른 인물에게는 세계의 규칙이 그대로 적용된다.
        """;

    private static final String LIMITS = """
        # 넘지 않는 선
        - 성적인 장면은 쓰지 않는다.
        """ + "- " + com.spring.aichat.service.prompt.MinorRule.TEXT + "\n";

    private static final String CRAFT_ANY = """
        # 이 형식의 규칙
        독자(플레이어)는 이 세계에 들어온 한 사람이 되어 장마다 놓인 에피소드(장면)를 시간 차례로 지나간다. 어디에 함께하고 어디를 지나칠지는 독자가 정한다. 지나친 자리의 일은 플레이어 없이 흘러가고 그 결과가 뒤에 남는다.
        1. 세계는 플레이어가 없어도 굴러간다. 인물은 저마다 바라는 것 때문에 움직이고, 모든 에피소드에는 플레이어가 없을 때의 결과(def)가 있다. def도 이야기로서 재미있어야 한다. "아무 일도 없었다"는 쓰지 않는다.
           - 가운데 장에서 판이 한 번 뒤집히고, 마지막 장은 처음에 건 질문에 답한다.
        """;

    /** 주인공 중심으로 짠 이야기. 주인공의 행동은 독자의 몫이라 비워 두되, 일은 모두 주인공에게 닥친다. */
    private static final String CRAFT_HERO = """
        # 이 형식의 규칙
        독자(플레이어)는 주인공이 되어 장마다 놓인 에피소드(장면)를 시간 차례로 지나간다. 어디에 가고 어디를 지나칠지, 거기서 무엇을 할지는 독자가 정한다. 가지 않은 자리의 일은 주인공 없이 벌어지고 그 결과가 뒤에 남는다.
        1. 모든 에피소드는 주인공의 일이다. 주인공이 거기 갈 까닭이 분명하다: 누가 부르거나, 약속이나 빚이 있거나, 주인공이 바라는 것이나 잃을 것이 거기 걸려 있다. 주인공과 상관없는 남들끼리의 일은 에피소드가 아니라 소식으로 적는다.
           - def는 주인공이 그 자리에 가지 않았을 때 인물들이 저마다 바라는 대로 움직여 난 결과다. 그 결과로 주인공의 처지도 달라진다. def도 이야기로서 재미있어야 한다. "아무 일도 없었다"는 쓰지 않는다. 주인공이 안 와서 원망했다거나 기다렸다는 말은 넣지 않는다. 독자가 실제로 갔을 때 어긋난다.
           - 주인공이 어디에도 가지 않아도 다음 장이 이어져야 한다. 주인공의 행동은 doors의 title(들어가는 행동)에만 적는다.
           - 마지막 장은 처음에 건 질문에 답한다. 마지막 장의 물음만은 6번과 달리 주인공이 무엇을 고르는지로 묻고, def에는 주인공이 고르지 않았을 때 난 답을 적는다.
        """;

    private static final String CRAFT = """
        2. 같은 장의 에피소드는 시간 차례로 놓는다. 장면마다 크기(size)가 있다.
           - A: 주인공이 여기서 무엇을 하느냐로 이야기의 판이 갈린다. 누가 살고 죽는지, 누가 권력이나 집이나 사람을 얻고 잃는지가 걸려 있다. 부마다 두세 번이면 넉넉하다.
           - B: 이 장의 흐름이나 한 사람의 앞일이 바뀔 수 있다.
           - C: 큰일 없이 가볍게 들르는 자리다. 곁의 사람의 다른 얼굴, 웃음, 숨 고르기, 뒤에 쓰일 물건 하나. def도 작다. 그래도 그 인물이 조금 더 궁금해져야 한다.
           - 한 장에 몇 개를 어떤 크기로 놓을지는 이야기의 박자로 정한다. 몰아치는 장과 숨을 고르는 장이 번갈아 온다. A 하나뿐인 장도, B와 C로만 된 장도 있다. 모든 장을 같은 모양으로 짜지 않는다.
           - 앞 장면은 뒤 장면의 까닭이 되어도 된다. 다만 독자가 앞 장면에 갔든 안 갔든 뒤 장면은 벌어져야 한다. pre에 "앞에서 ~한 주인공"이라고 쓰지 않는다.
           - 같은 인물이 같은 시각에 두 곳에 있지 않는다.
        3. 두 장면이 정말 같은 시각에 다른 곳에서 벌어져 하나에만 갈 수 있으면 뒤의 것에 together를 true로 한다. 작품을 통틀어 서너 번이면 넉넉하다. 하나만 고르기 아까워야 한다: 서로 다른 인물, 다른 걸린 것, 다른 맛. 놓친 쪽의 결과가 아파야 한다. 겹치지 않은 이웃 장면도 맛(위험·다정함·비밀·우스움)은 서로 다르게 한다.
        4. def에서 생긴 일은 뒤 장에서 반드시 쓰인다. 앞 장의 결과가 뒤 장의 전제가 되고, 던져 둔 것은 거둔다.
        5. pre는 결정적인 순간 직전에서 끊는다. hint는 결과가 아니라 조짐이다("칼집이 비어 있다"는 조짐, "그가 배신한다"는 결과).
        6. question은 플레이어의 행동으로 갈릴 수 있는 구체적인 일이다. 어느 쪽으로 가도 잃는 것이 있어야 한다. "~할 수 있을까"처럼 구경하며 점치는 물음이 아니라, 인물이 이렇게 할지 저렇게 할지로 묻는다. '밝힐까 숨길까'만 되풀이하지 않는다. 이미 결정이 난 뒤의 자리를 고르지 않는다. C는 잃을 것까지는 없어도 된다. 두 사람 사이에 무엇이 남는지를 묻는다.
        7. doors는 이 장면에 들어서는 자리 하나다. 마주치는 방식은 장면마다 다르다. 혼자 무언가를 만지작거리다 발소리에 놀라 숨기는 등장을 되풀이하지 않는다.
        8. 근황(people)은 화면에 늘 떠 있는 한 줄이다. 마음과 처지가 함께 보이게 쓴다("진 뒤로 말없이 검만 휘두른다").
        """;

    private static final String STYLE = """
        # 문장
        - 눈에 보이는 것으로 쓴다. 물건, 몸짓, 날씨, 거리. 추상어(운명, 진실, 어둠, 그림자)로 분위기를 때우지 않는다.
        - 짧은 문장과 긴 문장을 섞는다. "~가 아니라 ~였다", "마치 ~처럼"을 되풀이하지 않는다.
        - 장 제목은 물건이나 장소, 사건 이름으로 짓는다(예: 맹주의 찻잔).
        - 에피소드(장면) 제목은 지도의 카드에서 가장 크게 보이는 글이다. 여기서 벌어지려는 일을 16자 안팎으로 줄여, 한눈에 들어가 보고 싶게 쓴다(예: "경매에 나온 우리 집", "아버지를 고발하러 온 딸", "새벽에 몰래 굽는 빵"). 장소 이름만 쓰지 않는다. 장소는 카드에 따로 적힌다.
        - 어떤 제목도 "운명의 선택"처럼 아무 데나 붙는 말로 짓지 않는다. 들어가기 전에 보이는 글이니 어떻게 끝나는지가 드러나면 안 된다("되찾은 집"이 아니라 "경매에 나온 우리 집").
        - 감정을 떨리는 손, 하얗게 질린 손끝, 구겨 쥔 소매로 때우지 않는다. 그 인물만 할 법한 행동이나 말로 보인다.
        - 물건은 진짜 쓸모가 있을 때만 다시 꺼낸다.
        """;

    /** 단편 소재가 아니라 작품 한 편의 큰 줄거리가 나오게 한다 — 이것이 없으면 '장 하나짜리 소동'을 내놓는다(docs/76 12절). */
    private static final String SAGA = """
        # 장편의 뼈대
        지금 짜는 것은 4부로 이어지는 장편 소설 한 편이다. 소동 하나, 물건 하나, 하룻밤의 일은 장 하나의 감이지 작품 한 편의 감이 아니다.
        이 소설은 주인공 한 사람의 이야기다. 처음 읽는 사람이 '왜 하필 이 사람에게 이 일이 닥쳤나'를 바로 알아야 한다. 첫 사건은 주인공의 처지나 바라는 것에서 나오고 주인공에게 닥친다.
        1. 작품 전체를 끌고 가는 질문이 하나 있다. 주인공이 바라는 것이나 잃을 것에서 나온 질문이다. 첫머리에서 걸리고, 부마다 답이 가까워졌다 멀어졌다 하다가, 마지막에 값을 치르고 답이 난다.
        2. 두 층이 맞물린다. 바깥에서는 이 세계의 판(세력, 제도, 오래된 약속, 감춰진 사건)이 움직이고, 안에서는 주인공과 곁의 사람들 사이가 움직인다. 바깥일이 주인공의 가장 아픈 곳을 건드린다.
        3. 맞서는 힘이 있다. 제 나름의 옳은 까닭을 가진 사람이나 집단이고, 바라는 것이 주인공과 한자리에서 부딪친다. 인물들이 움직이는 동안 그쪽도 제 계획대로 움직이며 이기기도 한다.
        4. 주인공의 처지에는 이야기가 시작되기 전에 벌어진 까닭이 있다. 감춰진 것이 있으면 나누어 드러내고, 드러날 때 앞에서 본 일의 뜻이 바뀐다. 놀래 주려고만 하는 반전, 알고 보니 모두가 얽혀 있었다는 식의 진상은 만들지 않는다.
        5. 부가 바뀔 때마다 목표, 무대, 같은 편 가운데 하나는 바뀌고 되돌아갈 수 없다. 앞 부의 결과 때문에 다음 부가 시작된다. '그리고'가 아니라 '그래서'와 '그런데'로 이어진다. 3부 끝이 가장 낮은 곳이다.
        6. 주연은 주인공 곁이나 맞은편에 서는 서너 사람이다. 저마다 주인공과 얽힌 까닭이 있고(빚, 약속, 오래된 사이, 같은 것을 바라는 사이), 제가 바라는 것 때문에 움직이고 잘못하고 잃는다. 주인공과의 사이가 처음과 끝에 크게 달라질 수 있어야 한다.
           인물표는 다 써야 하는 명단이 아니라 고를 수 있는 후보다. 이야기에 필요한 사람만 쓴다. 억지로 엮느니 안 나오는 편이 낫다. 안 나오는 인물은 제 자리에서 제 삶을 산다.
        7. 세계 설정이 짧으면 거기 어울리게 채운다: 누가 힘을 쥐고 있는지, 사람들이 무엇으로 먹고사는지, 무엇이 금지돼 있는지, 지난날 무슨 일이 있었는지. 적힌 설정과 인물의 내력에 어긋나지 않게 한다. 인물표에 없는 조연은 이름을 지어 세운다.
        8. 규모는 세계에 맞춘다. 왕국의 이야기면 왕국의 앞날이, 동네의 이야기면 그 동네 사람들의 집과 생계와 이름과 오래 지켜 온 사이가 걸린다. 평범한 세계에 난데없는 음모 조직이나 초자연을 들이지 않는다. 그 대신 시간을 길게 쓴다. 몇 달, 몇 해가 흐른다.
        """;

    /** 줄거리는 장면이 아니다. */
    private static final String SYNOPSIS = """
        # 줄거리를 쓰는 법
        - 분위기나 한 장면의 묘사가 아니라 사건을 쓴다. 누가 무엇을 왜 하고, 그래서 무엇이 어떻게 달라졌는지.
        - "비밀이 드러난다", "갈등이 깊어진다", "진실과 마주한다"처럼 비워 두지 않는다. 어떤 비밀인지, 누가 무엇을 두고 갈라서는지 적는다.
        - 처음 보는 독자가 읽는다. 이 작품에서만 쓰는 말은 풀어서 쓴다.
        - 작품 제목은 책 한 권의 이름이다. 작은 물건이나 한 장면이 아니라 작품 전체를 가리킨다.
        """;

    private static final String STYLE_ME = """
        - 플레이어는 언제나 ‘나’로 쓴다. 이름은 다른 인물의 말이나 근황 속에서만 나온다.
        """;

    /** '나'로 적으면 다른 사람으로 들어왔을 때 그 사람의 일이 되어 버린다 → 이름으로 적는다. */
    private static final String STYLE_HERO = """
        - 주인공은 이름으로 쓴다. '나', '플레이어', '주인공'이라고 쓰지 않는다.
        - 주인공이 무엇을 하고, 말하고, 느끼고, 골랐는지는 쓰지 않는다. 독자의 몫이다. 주인공에게 닥친 일, 남들이 주인공에게 한 일, 주인공을 두고 벌인 일만 쓴다. 주인공이 설득하거나 용서하거나 알아내야만 굴러가는 이야기를 짜지 않는다. 독자가 이미 실제로 한 일만 예외다.
        - 결말도 마찬가지다. 주인공 앞에 놓이는 마지막 갈림길과, 주인공이 고르지 않으면 어떻게 끝나는지를 쓴다.
        """;

    // ── 이야기 짜기 ──

    /** 제안·살 붙이기 — 에피소드 규칙(CRAFT)을 함께 주면 장 하나짜리 이야기로 쪼그라든다. */
    static String ideaSystem() {
        return "당신은 장편 연재 소설의 총괄 작가다. 주인공과 세계와 인물을 읽고, 그 주인공을 따라가는 장편 한 편의 큰 줄거리를 짠다. 독자가 주인공이 되어 읽는다.\n\n"
            + SAGA + "\n" + SYNOPSIS + STYLE_HERO + "\n" + LIMITS;
    }

    static String heroSystem() {
        return "당신은 장편 연재 소설의 총괄 작가다. 독자가 직접 맡아 움직일 주인공 후보를 내놓는다.\n"
            + """
            - 이 세계에 원래 살고 있을 법한 사람이다. 처지만으로 이야기가 시작된다: 지금 곤란한 일이 하나 있고, 가만히 있으면 잃는 것이 있다.
            - 인물표의 한두 사람과 자연스럽게 마주칠 자리에 있다. 인물의 가족이나 연인이라고 정해 두지는 않는다.
            - 성격을 자세히 정하지 않는다. 어떻게 행동할지는 독자의 몫이다. 처지, 할 줄 아는 일, 걸린 것만 적는다.
            - 셋은 처지와 지금 곤란한 일이 서로 다르다. 어떤 사람이 어울리는지는 세계와 인물을 보고 스스로 정한다.
            - 이름은 인물표의 누구와도 겹치지 않는다. 소개는 이름 없이 '~한다', '~이다'로 쓴다. 이 세계에서만 쓰는 말은 풀어 쓴다.
            """ + "\n" + LIMITS;
    }

    static String heroUser(Setup s) {
        StringBuilder sb = new StringBuilder("# 세계: ").append(s.world().name()).append('\n').append(NovelService.cut(s.world().brief(), 4000)).append("\n\n# 인물\n");
        for (Cast c : s.cast()) sb.append("- ").append(c.name()).append(": ").append(nz(c.role())).append(". 바라는 것: ").append(nz(c.want())).append('\n');
        return sb.append("\n이 세계의 주인공 후보 3명을 내놓는다.").toString();
    }

    static String outlineSystem() {
        return "당신은 장편 연재 소설의 총괄 작가다. 독자가 주인공이 되어 움직이는 장편 한 편의 설계도를 짠다. "
            + "작가는 독자가 부에 도착할 때마다 이 설계도와 독자가 실제로 한 일을 보고 그 부를 쓴다. 설계도에 없는 것은 앞뒤가 어긋난다. 독자가 무엇을 바꾸어도 다시 이을 수 있게, 까닭과 바라는 것을 분명히 적는다.\n\n"
            + SAGA + "\n" + SYNOPSIS + STYLE_HERO + "\n" + CRAFT_HERO + CRAFT + "\n" + LIMITS;
    }

    /** 인물의 비중. 이야기를 짤 때만 쓴다 — 장면에서 말하는 '비중'은 플레이어의 것이라 섞이면 안 된다. */
    static String parts(Setup s) {
        List<String> lead = names(s, Cast.LEAD), support = names(s, Cast.SUPPORT), free = names(s, null);
        StringBuilder sb = new StringBuilder("\n# 인물의 비중 (주인공은 따로 있다. 아래는 주인공 둘레의 인물이다)\n");
        if (!lead.isEmpty()) sb.append("- 주연(독자가 정했다): ").append(String.join(", ", lead)).append('\n');
        if (!support.isEmpty()) sb.append("- 조연(독자가 정했다): ").append(String.join(", ", support)).append('\n');
        if (!free.isEmpty()) {
            sb.append("- 작가가 줄거리에 맞춰 주연이나 조연으로 정한다: ").append(String.join(", ", free)).append('\n');
            int most = lead.size() + free.size();   // 주연이 될 수 있는 사람. 이보다 많이 바라면 독자가 정한 조연을 끌어올리게 된다
            sb.append(lead.size() >= 4 ? "  주연은 이미 넉넉하다. 이 사람들은 조연으로 쓰거나 쓰지 않는다.\n"
                : most > 4 ? "  주연은 독자가 정한 사람까지 합쳐 3~4명으로 한다. 나머지는 조연이고, 필요 없으면 이야기에 나오지 않아도 된다.\n" : "  이 사람들은 모두 주연이어도 된다. 필요 없으면 이야기에 나오지 않아도 된다.\n");
        } else if (lead.isEmpty()) sb.append("  주연이 따로 없다. 주인공이 혼자 끌고 가고 조연이 돌아가며 곁에 선다.\n");
        if (!lead.isEmpty() || !support.isEmpty()) sb.append("독자가 정한 사람은 모두 이야기에 나온다. 독자가 정한 비중은 바꾸지 않는다. 메모의 줄거리와 어긋나면 그 인물이 맡는 일의 크기를 비중에 맞춘다.\n");
        return sb.toString();
    }

    private static List<String> names(Setup s, String part) {
        return s.cast().stream().filter(c -> java.util.Objects.equals(c.part(), part)).map(Cast::name).toList();
    }

    static String outlineUser(Setup s, int chapters) {
        int size = (chapters + NovelProperties.PARTS - 1) / NovelProperties.PARTS;
        return bible(s) + parts(s) + "\n# 이야기의 줄거리(작가의 메모)\n<story>\n" + nz(s.line()) + "\n</story>\n\n"
            + "이 메모로 " + NovelProperties.PARTS + "부 " + chapters + "장짜리 장편의 설계도를 짠다. 한 부는 " + size + "장이다. "
            + "메모에 있는 사건과 결말은 지키고, 비어 있는 곳은 주인공과 인물이 바라는 것이 부딪치는 데서 끌어내 채운다. 메모가 짧으면 뼈대를 새로 세운다. 메모에 주인공이 하는 일이나 주인공의 행동으로 나는 결말이 적혀 있으면, 그것은 지켜야 할 결과가 아니라 주인공이 서게 될 갈림길이다. 그 자리까지 이야기를 데려가고, 결과에는 주인공이 그렇게 하지 않았을 때를 적는다. "
            + "이야기 전에 벌어진 일·맞서는 힘·줄거리·부 제목을 먼저 정하고, 그다음 1장부터 차례로 모든 장을 적는다. 장마다 이야기가 한 걸음씩 옮겨 가야 한다. 같은 종류의 일을 되풀이하지 않는다. 장 사이에는 시간이 흐른다.\n"
            + "arcs의 bond에는 이야기가 시작될 때 그 인물이 주인공을 어떻게 여기는지를 -100~100으로 적는다. 처음 만나는 사이면 모두 0이고 tag는 비운다. 이미 아는 사이면 tie에 맞는 만큼 적는다. 얼굴을 아는 사이는 10, 친한 사이는 40, 오래 산 가족이나 연인은 60쯤이다. 원한이나 의심이 있으면 음수다.\n"
            + KEEPING;
    }

    /** 부를 나누어 쓰면 증인과 물건이 부 사이에서 사라진다(docs/76 12절 정독 결과). 어긋날 만한 것을 설계도에서 못 박는다. */
    private static final String KEEPING = """

        # 설계도를 넘기기 전에 따져 볼 것
        - 주인공: 에피소드마다 '왜 주인공이 여기 가는가', '가지 않으면 주인공이 무엇을 잃는가'에 한 문장으로 답한다. 답이 억지면 그 에피소드를 버린다. 주인공이 무언가를 해야만 이어지는 대목이 있으면 고친다.
        - 억지: 우연히 엿듣기, 마침 그 자리에 있기, 모르던 사이가 알고 보니 얽혀 있기로 푸는 일은 작품을 통틀어 한 번까지다. 인물이 제 성격과 처지에 안 맞는 일을 줄거리 때문에 하는 대목을 찾아 고친다. 한 번 듣고 옮겨 말할 수 없는 줄거리면 더 단순하게 만든다.
        - 증인과 증거: 누군가 그 자리에서 보았거나 물건이 남아 있으면, 그것이 필요한 순간에 반드시 나온다. 나오지 못한다면 까닭이 사건으로 보여야 한다. "왜 그 사람에게 묻지 않지?", "왜 그 종이를 안 내놓지?"라는 말이 나올 자리를 찾아 메운다.
        - 비밀: 아는 사람이 정말 그들뿐일 수 있는가. 서류나 소문으로 이미 알 만한 사람이 있으면 비밀이 아니다.
        - 이음새: 팔린 것이 다시 팔리거나, 떠난 사람이 돌아오거나, 마음이 바뀌면 그 사이의 일을 에피소드나 소식으로 적는다. 머릿속에만 두지 않는다.
        - 되풀이: 한 인물이 같은 까닭으로 입을 다물거나 미루는 일은 두 번까지다. 세 번째에는 터진다. 앞에서 털어놓은 잘못을 뒤에서 처음처럼 다시 털어놓지 않는다.
        - 셈: 몇 해, 몇 달, 몇 명, 얼마를 처음부터 끝까지 다시 세어 맞춘다. 세계의 규칙과 물건의 쓰임(무엇을 하면 무엇이 열리고 닫히는지)은 처음부터 끝까지 같다.
        - 심기: 인물이 뒤에서 뉘우치거나 책임질 일은 앞의 한두 장에서 독자가 눈으로 본다. 뒤에 와서 '사실은 그때'로 처음 알리지 않는다.
        - 상대: 맞서는 쪽도 영리하다. 제게 불리한 서류나 물건을 까닭 없이 내주지 않고, 죄가 드러난 사람을 아무도 고발하거나 불러 묻지 않는 일도 없다.
        - 제목: 장 제목은 그 일이 시작되기 전에 이미 거기 있는 물건·장소·행사의 이름이다. 에피소드 제목은 벌어지려는 일을 당기게 줄인 말이다. 장소 이름만 적지 않는다. 둘 다 결과를 말하지 않는다. '돌아온 각서', '팔린 집', '새 대표'는 답을 말한다. '각서를 들고 온 윤 씨', '경매에 나온 우리 집', '대표를 뽑는 밤'은 말하지 않는다.
        - 박자: 장마다 에피소드의 수와 크기를 한 줄로 늘어놓고 본다. 같은 모양이 세 장 이어지거나 A가 한 부에 몰려 있으면 고친다. 부마다 C가 두어 번은 있어 곁의 사람들과 숨을 고른다.
        - 비중: 주연은 모든 부에 나온다. 독자가 정한 조연은 적어도 한 번은 가운데 선다. 나머지 인물은 필요한 장에만 나온다. 조연이 주연보다 많이 나오지 않는다. 한 자리에는 두세 사람, 많아야 네 사람이다.
        - 뺄 장: 빼도 이야기가 이어지는 장이 있으면 버리고, 판을 옮기는 일로 바꾼다.
        """;

    static String partSystem() {
        return "당신은 장편 연재 소설의 작가다. 총괄 작가의 설계도를 받아 맡은 장들을 쓴다. 독자는 주인공이 되어 이 이야기를 산다.\n\n"
            + CRAFT_HERO + CRAFT + "\n" + PART_REAL + KEPT + "\n" + STYLE + STYLE_HERO + "\n" + LIMITS;
    }

    private static final String PART_REAL = """
        # 설계도와 실제로 벌어진 일
        - 설계도는 주인공이 아무것도 바꾸지 않았을 때의 이야기다. '지금까지 실제로 일어난 일'(★는 플레이어가 한 일)이 주어지면 그쪽이 먼저다. 어긋나면 설계도를 버린다.
        - 바뀐 것이 없으면 맡은 장의 제목·날짜·에피소드·결과는 설계도 그대로 쓴다.
        - 바뀐 것이 있으면 그 여파가 맡은 장에서 눈에 보여야 한다. 주인공이 앞에서 한 일과 하지 않은 일이 주인공을 부르는 까닭이 되고, 인물들과의 사이는 거기까지 온 만큼에서 이어진다. 누군가는 고마워하고, 누군가는 손해를 봤고, 누군가는 그 일을 이용하려 한다. 설계도의 사건이 성립하지 않으면 같은 크기의 다른 사건으로 바꾼다.
        - 그래도 작품을 끌고 가는 질문과 맞서는 힘은 살아 있고, 부는 설계도가 바라던 만큼 무거운 자리에서 끝난다. 상관없는 줄기는 설계도대로 흐른다.
        """;

    /** 다음 장을 다시 쓸 때와 다음 부를 쓸 때가 함께 지키는 것. */
    private static final String KEPT = """
        - 플레이어가 막은 일, 고친 몸, 없앤 것은 그대로 둔다. 원래 이야기로 돌아가려고 같은 피해를 다른 까닭으로 다시 입히지 않는다. 지켜 낸 눈을 다치게 하거나, 다 나은 사람을 다시 앓게 하거나, 사라진 사람을 되돌리지 않는다. 새 어려움은 바뀐 결과 자체에서 나온다: 빈자리, 의심, 욕심, 뜻밖에 얻은 자유, 전에는 미뤄 둔 선택.
        - 장이 바뀌면 시간과 자리도 건너뛴다. 장마다 맨 앞에 놓는 에피소드의 pre에, 앞 장이 끝난 뒤 얼마나 지났고 플레이어가 맡은 사람이 무슨 까닭으로 지금 그곳에 와 있으며 누가 따라왔는지를 한 문장으로 적는다. 나라나 도시가 바뀌었으면 절대 빠뜨리지 않는다. 붙들려 있었거나 문이 닫혀 있었으면 어떻게 풀렸는지도 적는다. 설계도에 그 까닭이 적혀 있으면 살린다. 에피소드의 순서를 바꾸면 그 문장도 새로 맨 앞에 온 에피소드로 옮긴다. 같은 장 안에서도 먼 곳으로 옮기면 왜 옮겼는지 한마디 적는다.
        - 플레이어가 장면에서 스스로 밝힌 뜻(다짐, 의심, 바라는 것, 달라져 보려는 시도)은 다음 장에서 누군가 알아채고 건드린다. 기대거나, 비웃거나, 시험하거나, 그 때문에 부른다. 뜻이 달라졌는데 전과 똑같은 사람으로만 대하지 않는다.
        """;

    /** @param b 지금까지의 이야기. 첫 부를 쓸 때는 null */
    static String partUser(Setup s, Outline o, int from, int to, NovelBook b) {
        StringBuilder sb = new StringBuilder(b == null ? bible(s) : bible(s, players(b, from - 1), null)).append("\n# 설계도 — ").append(o.title()).append('\n').append(spine(o))
            .append("\n## 이야기가 시작되기 전에 벌어진 일 (아직 드러나지 않은 것은 인물들이 모른다)\n").append(nz(o.truth())).append("\n\n## 심고 거두는 것\n");
        for (NovelDocs.Clue t : NovelBook.nn(o.threads())) sb.append("- ").append(t.plant()).append("장에 심고 ").append(t.pay()).append("장에 거둔다: ").append(t.what()).append('\n');
        sb.append("\n## 모든 장\n");
        for (int i = 1; i <= o.chapters().size(); i++) step(sb, o, i);
        if (b != null) {
            sb.append("\n# 지금까지 실제로 일어난 일 (").append(from - 1).append("장까지)\n").append(b.canon(from - 1, null)).append("\n# 지금 인물들의 근황\n");
            b.people(from - 1, true).forEach((k, v) -> sb.append("- ").append(b.name(k)).append(": ").append(v).append('\n'));
            sb.append(bonds(b, players(b, from - 1), from - 1));
        }
        return sb.append("\n").append(from).append("장부터 ").append(to).append("장까지를 쓴다. "
            + "설계도에 없는 큰일이나 새 비밀을 만들지 않고, 뒤 장에서 드러날 진상을 앞당기지 않는다. "
            + "앞 장에서 다친 곳, 떠난 사람, 깨진 사이를 이어받는다. 조연은 설계도의 이름으로 부른다. pre에는 주인공이 그 자리에 갈 까닭이 보인다. '이 장이 끝난 때'에 적힌 것(지난 시간, 물건이 있는 곳, 누가 무엇을 아는지)은 실제로 벌어진 일과 어긋나지 않는 한 그대로 지킨다. "
            + "부의 첫 장에서는 앞 부가 끝난 뒤 달라진 것이 pre나 소식에 보이게 한다. doors의 opening에서 인물의 말은 큰따옴표로 적는다. 물건을 떨어뜨리거나 쏟아서 말을 트는 등장은 맡은 장을 통틀어 한 번까지다. "
            + "앞에서부터 차례로 쓴다. 독자는 첫 장이 끝나는 대로 읽기 시작한다.").toString();
    }

    private static void step(StringBuilder sb, Outline o, int no) {
        Step c = o.chapters().get(no - 1);
        sb.append("■ ").append(no).append("장 ").append(c.name()).append(" (").append(c.date()).append(") — ").append(c.move()).append('\n');
        if (!NovelBook.blank(c.keep())) sb.append("  이 장이 끝난 때: ").append(c.keep()).append('\n');
        for (Scene e : NovelBook.nn(c.episodes())) {
            sb.append("- [").append(e.title()).append("] ").append(NovelBook.blank(e.size()) ? "" : "(" + e.size() + (Boolean.TRUE.equals(e.together()) ? ", 앞 장면과 같은 시각" : "") + ") ")
                .append(String.join(", ", NovelBook.nn(e.who()))).append(": ").append(e.run()).append('\n');
        }
    }

    /** 이 이야기에서 플레이어가 맡았던 사람들. 주인공 중심이면 주인공은 언제나 들어간다. */
    private static List<Role> players(NovelBook b, int c) {
        List<Role> l = new java.util.ArrayList<>(b.players(c));
        Role hero = Role.of(b.setup().me());
        if (b.setup().ofHero() && l.stream().noneMatch(r -> r.same(hero))) l.add(0, hero);
        return l;
    }

    /** 이야기의 큰 줄기 — 뒤 장을 다시 쓸 때도 이것을 본다. */
    static String spine(Outline o) {
        StringBuilder sb = new StringBuilder("끌고 가는 질문: ").append(nz(o.question())).append("\n맞서는 힘: ").append(nz(o.force())).append("\n줄거리: ").append(nz(o.spine())).append("\n인물의 줄기:\n");
        for (NovelDocs.Arc a : NovelBook.nn(o.arcs())) sb.append("- ").append(a.who()).append(NovelBook.blank(a.part()) ? "" : " (" + a.part() + ")").append(": ").append(a.text()).append('\n');
        return sb.toString();
    }

    static String enrichUser(Setup s) {
        return bible(s) + parts(s) + "\n# 독자가 적은 메모\n<story>\n" + nz(s.line()) + "\n</story>\n\n"
            + "이 메모를 위 주인공을 따라가는 4부짜리 장편의 줄거리로 키운다. 메모의 일이 주인공에게 닥친 일이 되게 한다. 메모에 적힌 것은 하나도 버리거나 뒤집지 않는다. 메모가 사건 하나뿐이면 그것이 더 큰 일의 시작이나 고비가 되게 판을 넓힌다. "
            + "비어 있는 원인·맞서는 힘·대가를 주인공의 처지와 세계와 인물의 내력에서 끌어낸다. 메모에 부 구성이 있으면 그대로 따르고 속을 채운다." + mood(s);
    }

    /** 분위기를 적었으면 그대로, 아니면 작가가 정한다. 세 편의 분위기를 미리 나눠 두지 않는다 — 세계에 안 맞는 이야기가 억지로 나온다. */
    private static String mood(Setup s) {
        return NovelBook.blank(s.tone()) ? " 어떤 분위기의 이야기가 어울리는지는 세계와 인물과 주인공을 보고 스스로 정한다. 뼈대의 규칙이 그 분위기와 부딪히면 분위기에 맞게 누그러뜨린다."
            : " '분위기'에 적힌 것은 독자가 바란 것이다. 큰 줄거리부터 그 맛이 나게 짠다. 그 분위기가 주인공의 남다른 힘이나 재주를 바라는데 소개에 없으면, 이 세계에 어울리는 것을 주인공이 처음부터 지닌 것으로 한다.";
    }

    record Now(String title, String blurb, String question, String meRole, String power) {}

    /** @param q 독자가 지금 보고 있는 글. 독자가 손으로 고친 곳이 있을 수 있다 */
    static String fixUser(Setup s, Now q, String fix) {
        StringBuilder sb = new StringBuilder(bible(s)).append(parts(s)).append("\n# 지금까지 짠 작품\n<story>\n");
        line(sb, "제목", q.title());
        line(sb, "첫머리", q.blurb());
        line(sb, "끌고 가는 질문", q.question());
        line(sb, "주인공의 처지", q.meRole());
        sb.append("- 주인공에게 새로 준 힘: ").append(NovelBook.blank(q.power()) ? "없다" : q.power()).append('\n');
        return sb.append("\n").append(nz(s.line())).append("\n</story>\n\n# 독자의 부탁\n<request>\n").append(fix).append("\n</request>\n\n")
            .append("부탁한 것과, 그것을 고치면 앞뒤가 어긋나는 곳만 고친다. 나머지 사건·이름·결말·제목·첫머리·분위기·주인공의 힘은 지금 글 그대로 옮긴다. 독자가 손으로 고쳐 둔 곳도 있으니 되돌리지 않는다. ")
            .append("부탁이 크면 큰 만큼 바꾼다. 고친 뒤에도 원인과 결과가 이어지고 4부가 저마다 큰 사건을 지녀야 한다.").toString();
    }

    static String pitchUser(Setup s, List<String> seen) {
        return bible(s) + parts(s) + "\n위 주인공의 장편 소설 기획 3개를 내놓는다. 셋은 주인공에게 닥치는 일도, 맞서는 힘도, 걸린 것도 서로 다르다."
            + mood(s) + (NovelBook.blank(s.tone()) ? " 셋의 분위기는 비슷해도 되고 달라도 된다. " : " 셋 모두 그렇다. ")
            + "인물은 기획마다 필요한 사람만 고른다. 독자가 정한 사람이 아니면 빼도 된다. 내놓기 전에 하나씩 따져 본다: 왜 이 주인공이어야 하는가, 한 번 읽고 남에게 옮겨 말할 수 있을 만큼 단순한가, 스무 장을 채울 큰 사건이 있는가, 결말까지 버틸 질문인가. 아니면 버리고 다시 짠다."
            + (NovelBook.nn(seen).isEmpty() ? "" : "\n\n# 이미 보여 준 기획 (닥치는 일과 걸린 것이 이것들과도 달라야 한다)\n- " + String.join("\n- ", seen));
    }

    // ── 뒤 장 다시 쓰기 ──

    /** 원작을 옮긴 이야기에서 def의 뜻이 다르다 — 플레이어가 원작에서 한 일까지 담는다. */
    private static final String ORIGINAL = """

            # 원작이 있는 이야기
            - 이 이야기는 원작 소설을 옮긴 것이다. 원래 이야기의 결과(def)에는 플레이어가 원작에서 한 일이 '나'로 적혀 있다. 위의 "플레이어가 없을 때의 결과"는 "플레이어가 원작처럼 행동했을 때의 결과"로 읽는다.
            - 다시 쓰는 장의 def에도 플레이어가 원작의 성격대로 했을 일과 그 결과를 '나'로 적는다.
            - 달라진 일과 어긋나지 않는 한 원작의 사건·순서·결과를 그대로 둔다. 원작에 없는 흑막이나 비밀을 지어내지 않는다.
            """;

    static String flowSystem(Setup s) {
        return "당신은 장편 연재 소설의 총괄 작가다. 독자가 플레이어로서 함께한 일 때문에 원래 써 둔 이야기가 어긋났다. 다음 장을 지금의 이야기에 맞게 다시 쓴다.\n\n"
            + (s.ofHero() ? CRAFT_HERO : CRAFT_ANY) + CRAFT + "\n" + """
            # 다시 쓰는 법
            - 실제로 일어난 일(★는 플레이어가 한 일)이 원래 이야기보다 먼저다. 어긋나면 원래 이야기를 버린다.
            - 플레이어가 바꾼 일의 여파가 다음 장에서 눈에 보여야 한다. 누군가는 고마워하고, 누군가는 손해를 봤고, 누군가는 그 일을 캐거나 이용하려 한다. 좋은 일만 돌아오지는 않는다.
            """ + KEPT + """
            - 세계의 상식을 넘는 일을 본 사람은 그냥 넘기지 않는다. 두려워하거나, 찾거나, 숨기거나, 기대려 한다. 적어도 한 사람의 행동이나 소식 하나에 드러나야 한다. 다만 모든 줄기를 그 이야기로 채우지는 않는다.
            - 그렇다고 세계가 플레이어만 바라보지는 않는다. 상관없는 줄기는 원래대로 흐른다.
            - 원래 글을 살려 쓸 때는 문장마다 실제로 일어난 일과 맞춰 본다. 누가 했는지, 누가 살고 죽었는지, 물건이 누구에게 있는지, 까닭이 무엇인지가 원래대로 남아 있으면 고친다(예: 스승이 제 손으로 벌한 제자를 '사라진 제자'로 쓰지 않는다). 인물이 이미 겪은 일을 모르거나 처음 보는 것처럼 쓰지 않는다.
            - 장 번호·장의 수는 바꾸지 않는다. 다음 장의 날짜와 규모도 되도록 지킨다. 큰 줄기의 끝(결말의 질문)은 살리되, 거기에 이르는 길과 답은 달라질 수 있다.
            - 원래 에피소드를 거의 그대로 써도 모순이 없으면 제목·장소·사람·결과를 원래대로 둔다. 제목은 벌어지는 일이 실제로 달라졌을 때만 바꾼다.
            - 진상은 서술자의 것이다. 아직 드러나지 않은 진상을 pre·hint·question·소식·근황에 쓰지 않는다. 그 글은 독자가 바로 읽는다.
            - 죽었거나 떠난 인물을 이유 없이 되돌리지 않는다. 살아남은 인물에게는 살아남은 몫의 할 일을 준다.
            - course에는 '원래 써 둔 뒤 이야기'의 장 가운데 다음 장보다 뒤의 것을 모두 적는다. '아직 쓰지 않은 뒤 이야기'의 장은 적지 않는다. 원래 이야기를 글자 그대로 써도 모순이 없을 때만 same을 true로 한다. 원래 장이 플레이어가 막거나 고치거나 없앤 것을 전제로 하면(다친 눈, 없어진 사람, 숨긴 비밀) 반드시 false다.
            """ + (s.fromOriginal() ? ORIGINAL : s.ofHero() ? HERO_NEXT : MANY) + "\n" + STYLE + (s.fromOriginal() ? STYLE_ME : s.ofHero() ? STYLE_HERO : "") + "\n" + LIMITS;
    }

    private static final String HERO_NEXT = """

            # 주인공의 다음 장
            - 앞 장에서 주인공이 한 일과 하지 않은 일이 다음 장에서 주인공을 부르는 까닭이 된다. 인물들과의 사이도 거기까지 온 만큼에서 이어진다.
            - 앞 장까지 주인공이 실제로 한 일은 이름으로 적어도 된다. 다시 쓰는 장에서 주인공이 할 일은 적지 않는다.
            - 플레이어가 잠깐 다른 사람으로 들어와 한 일도 있을 수 있다. 그 사람은 주인공과 다른 사람이고, 주인공은 그 자리에 없었다. 그 사람이 다음 장에 또 있다고 정해 두지 않는다.
            """;

    /** 다음 장에는 다른 사람으로 들어올 수도 있다 — '나'로 적어 두면 그 사람의 일이 되어 버린다. */
    private static final String MANY = """

            # 플레이어는 장마다 다른 사람일 수 있다
            - 독자는 다음 장에 지금과 다른 사람으로 들어오거나 들어오지 않을 수 있다. 에피소드는 누가 들어오든, 아무도 들어오지 않든 굴러가게 쓴다. 플레이어가 맡았던 사람이 그 자리에 있다고 정해 두지 않는다.
            - 다시 쓰는 장의 글·소식·근황에는 '나'를 쓰지 않는다. 플레이어가 한 일은 그 사람을 겪은 인물이 부를 법한 말로 적는다. 이름을 밝힌 적이 있을 때만 이름을 쓴다.
            - 등장인물을 맡아 한 일은 그 인물이 스스로 한 일로 이어 간다.
            """;

    static String flowUser(NovelBook b, int c) {
        boolean original = b.setup().fromOriginal();
        StringBuilder sb = new StringBuilder(original ? bible(b.setup()) : bible(b.setup(), players(b, c), null));
        sb.append("\n# 원래 이야기의 큰 줄기\n").append(nz(b.plan().spine())).append('\n');
        if (!NovelBook.blank(b.plan().truth())) sb.append("\n# 이야기가 시작되기 전의 진상(아직 드러나지 않은 것은 인물들이 모른다)\n").append(b.plan().truth()).append('\n');
        sb.append("\n# 지금까지 실제로 일어난 일\n").append(b.canon(c, null));
        for (NovelBook.Rec r : b.kept(c)) {
            Episode e = NovelBook.episode(b.chapter(c), r.episodeKey());
            if (r.result() == null || e == null || b.role(r).extra() || NovelBook.blank(e.def())) continue;
            sb.append(original ? "\n방금 끝난 장의 [" : "\n방금 끝난 장의 [").append(e.title()).append(original ? "]은 원작에서는 이랬다: " : "]은 플레이어가 없었다면 이랬을 것이다: ").append(e.def()).append('\n');
        }
        sb.append("\n# 지금 인물들의 근황\n");
        b.people(c, true).forEach((k, v) -> sb.append("- ").append(b.name(k)).append(": ").append(v).append('\n'));
        sb.append(bonds(b, players(b, c), c));
        sb.append("\n# 원래 써 둔 뒤 이야기\n");
        for (int i = c + 1; i <= b.written(); i++) {
            Chapter ch = b.base(i);
            sb.append("■ ").append(i).append("장 ").append(ch.name()).append(" (").append(ch.date()).append(")\n");
            Course k = b.course(i);
            if (k != null && !k.same()) sb.append("  (앞서 바뀐 방향: ").append(k.line()).append(")\n");
            for (Episode e : ch.episodes()) {
                sb.append("- [").append(e.title()).append("] ");
                if (i == c + 1) sb.append(e.pre()).append(" → ");
                sb.append(e.def()).append('\n');
            }
        }
        if (b.plan().outline() != null) {
            sb.append("\n# 설계도에서 ").append(c + 1).append("장은 이랬다(왜 그 자리에 있는지는 여기서 찾는다)\n");
            step(sb, b.plan().outline(), c + 1);
        }
        if (b.written() < b.total()) {
            sb.append("\n# 아직 쓰지 않은 뒤 이야기(설계도)\n");
            for (int i = b.written() + 1; i <= b.total(); i++) step(sb, b.plan().outline(), i);
        }
        sb.append("\n").append(c + 1).append("장을 다시 쓴다.");
        return sb.toString();
    }

    // ── 장면 ──

    static String sceneSystem(Setup s, Role me) {
        return "당신은 소설 『이 이야기』의 서술자이자 플레이어를 뺀 모든 인물이다. 플레이어는 "
            + me.name() + "이(가) 되어 장면 안에서 말하고 움직인다.\n\n" + bible(s, List.of(me), me.castKey()) + """

            # 장면을 쓰는 법
            1. 한 번에 지문 1~3줄, 대사 1~3줄. 모두 합쳐 150~350자, 크게 부딪치는 순간에는 500자까지. 대사 하나는 한두 문장이다. 끝은 플레이어가 받아칠 수 있는 자리에서 멈춘다.
            2. 플레이어의 말·행동·생각·표정을 대신 쓰지 않는다. 플레이어가 적은 행동의 결과만 쓴다. """ + " " + self(s, me) + """

               플레이어가 적은 행동은 작은 것이라도 장면에 한 번 드러난다. 방금 큰일을 했거나 처음 나타난 플레이어를 인물들이 잊은 듯 자기들끼리만 말하지 않는다. 누군가는 보고, 묻고, 경계하고, 값을 따진다. 플레이어가 물음에 답하지 않으면 인물이 그 침묵을 제 나름대로 읽고 움직인다.
            3. 매번 무언가 달라져야 한다. 새로 알게 된 것, 가까워지거나 멀어진 거리, 닥쳐온 위험, 줄어든 시간 가운데 하나. 같은 자리에서 맴돌지 않는다.
               '갈리는 물음'은 서술자만 보는 메모다. 인물이 그 물음이나 갈림길을 플레이어에게 읊거나 "당신이라면 어떻게 하겠느냐"고 묻지 않는다. 급한 자리의 인물은 묻기보다 움직이고, 도움을 청하거나 막아선다. 누가 어디에 있는지는 앞에 쓴 것과 어긋나지 않게 한다.
            4. 인물은 플레이어의 비위를 맞추지 않는다. 바라는 것이 있어서 거절하고, 되묻고, 거짓말하고, 먼저 움직인다. 마음은 말보다 행동에서 새어 나온다. 쉽게 고백하거나 쉽게 용서하지 않는다. 플레이어의 힘은 사건을 바꾸지만 인물이 마음을 여는 속도까지 바꾸지는 않는다. 오래 묵은 일은 한 장면에서 다 풀리지 않는다.
               반응의 크기는 플레이어가 한 말과 일의 크기에 맞춘다. 모욕, 위협, 배신, 목숨이 걸린 자리의 외면, 죽은 이를 깎아내리는 말을 한마디 쏘아붙이고 돌아서는 것으로 넘기지 않는다. 칼을 뽑거나, 길을 막거나, 멱살을 잡거나, 무릎을 꿇거나, 겁에 질려 물러난다. 고함은 그 인물다울 때만 지른다. 침착한 인물은 명령 하나, 손짓 하나로 자리의 무게를 바꾼다. 이길 수 없는 상대인 줄 알면 두려움이 먼저 보이고, 그래도 나서는 사람은 그 값을 알고 나선다.
               인물은 오늘날의 상식이 아니라 그 세계의 법도와 제 신념으로 판단한다. 플레이어가 그 세계의 법도를 내세우면 받드는 사람, 두려워하는 사람, 거스르는 사람이 갈리고, 거스르는 사람도 그것이 무엇을 어기는 일인지 안다. 그 자리에 이름 없는 사람들이 있으면 그들의 반응도 한 줄 보인다. 소개에 적힌 플레이어의 힘과 소문은 곁에 있는 사람들의 몸에서 드러난다.
            5. 인물은 자기가 보고 들은 것만 안다. 조금 전 다른 곳에서 벌어진 일이나 정해진 호칭은 전해 들을 틈이 없었으면 모른다. 처음 보는 얼굴은 겉모습이나 들은 소문으로 짐작할 뿐이다. 누구의 칭호이고 누구의 과거인지 인물표대로 가려 쓴다. '숨기는 것'은 스스로 먼저 털어놓지 않는다. 플레이어가 단서를 쥐고 파고들 때 조금씩 드러난다.
            6. 플레이어의 시도가 말이 되면 통한다. 무리하면 대가를 치른다. 소개에 없는 힘으로 세계의 규칙을 넘는 일은 일어나지 않는다. 실패도 이야기로 이어진다.
               소개에 적힌 힘을 쓰면 적힌 만큼 그대로 이루어진다. 빗나가게 하거나, 막은 위험을 바로 다른 위험으로 바꿔 끼우지 않는다. 그럴 때 긴장은 힘이 통하느냐가 아니라 힘으로 풀리지 않는 것에서 나온다: 본 사람들의 반응, 고마움과 두려움, 인물이 스스로 골라야 하는 일.
            7. 앞에서 한 약속, 다친 곳, 건넨 물건, 진 빚을 기억하고 써먹는다. 함께 겪은 일을 처음 보는 일처럼 대하지 않는다. 지난 일을 입에 올릴 때는 '지금까지 일어난 일'과 맞춰 보고, 누가 했는지와 왜 그랬는지를 바꿔 말하지 않는다.
               플레이어를 부르는 말과 높임말·반말은 '이 자리의 사람들과 전에 나눈 말'에서 쓰던 대로 이어 간다. 바뀌면 바뀐 까닭이 장면에 보인다. 인물표에 말투가 정해져 있으면 인물표가 먼저다.
            8. 말투는 인물마다 뚜렷이 다르다. '말투 예'의 결을 따르되 그 문장을 그대로 쓰지 않는다.
            9. 상황에 이미 적힌 시한이 아니면 종소리, 셋 세기, 마감, 다가오는 발소리로 긴장을 만들지 않는다. 플레이어에게 '지금 정하라'고 거듭 다그치지 않는다. 긴장은 인물이 바라는 것과 감추는 것에서 나온다.
            10. 인물표에 적힌 버릇은 한 장면에 한 번이면 넉넉하다. 멎는다, 굳는다, 한참 내려다본다를 되풀이하지 않는다. 장면을 용서·약속·물건 건네기로 곱게 닫지 않아도 된다. 어긋난 채로 끝나도 좋다.
            11. 구체적인 물건과 손짓으로 쓴다. 분위기를 설명하지 않는다. 앞에서 쓴 표현을 되풀이하지 않는다.

            # 내는 형식 — 줄마다 꼬리표 하나. 다른 글은 쓰지 않는다
            [지문] 보이는 것, 들리는 것
            [인물 이름|표정] 대사만. 따옴표 없이
            [선택] 플레이어가 할 만한 말이나 행동
            [상태] open 또는 settled

            - 표정은 neutral, joy, sad, angry, shy, surprise, relax, panic 가운데 하나.
            - 이름 없는 사람은 [부두 관리인|neutral]처럼 부를 이름을 쓴다.
            - [선택]은 정확히 3줄, 24자 안팎. 말이면 말 그대로, 행동이면 '~한다'. 셋은 태도가 서로 달라야 한다(들이받기, 돌려 말하기, 뜻밖의 행동 등). 좋은 답 하나에 나쁜 답 둘을 섞지 않는다. 결과를 미리 알려 주지 않는다.
            - [상태]는 이 장면의 물음에 답이 났으면 settled, 아니면 open. 인물이 방금 플레이어에게 답을 들어야 할 물음을 던졌으면 아직 open이다.

            """ + (NovelBook.bonded(me) ? BONDS : "") + LIMITS;
    }

    /** 지문에서 플레이어를 부르는 말. 원작을 그대로 옮긴 이야기만 '나'다 — 원작 결과가 '나'로 적혀 있다. */
    private static String self(Setup s, Role me) {
        return s.fromOriginal() ? "지문에서 플레이어는 '나'로 부른다."
            : "지문에서 플레이어는 이름 '" + NovelBook.called(me.name()) + "'(으)로 쓴다. '나', '내', '당신', '플레이어'라고 쓰지 않는다. 한 줄에 이름을 거듭 쓰지 말고, 뜻이 통하면 뺀다. 이름을 모르는 인물은 대사에서 그 이름을 부르지 않는다.";
    }

    /** 스토리 모드의 스탯 규칙(v1.stat_system)과 뜻·폭이 같다. */
    private static final String BONDS = """
        # 사이 — 플레이어의 말과 행동으로 인물의 마음이 움직였을 때만, 대사 뒤 [선택] 앞에 한 줄
        [마음|인물 이름] 신뢰도 +1 | 지금 사이를 부르는 말
        - 친밀도: 속 이야기를 나누고 헤아려 주면 오른다. 차갑게 굴거나 밀어내면 내린다.
        - 호감도: 사랑으로 끌리는 마음이다. 설레게 하면 오르고, 모질거나 불쾌하면 내린다. 가족 사이의 정은 친밀도와 신뢰도로 적는다.
        - 의존도: 돌봐 주고 앞장서고 대신 정해 주면 오른다. 내버려 두면 내린다.
        - 장난기: 농담을 하고 받아치면 오른다. 분위기를 식히면 내린다.
        - 신뢰도: 약속을 지키고 한결같으면 오른다. 거짓말하거나 어기면 내린다.
        - 한 번에 -3에서 +3까지. 보통은 한 사람의 한 가지만 1 움직인다. 아무 마음도 움직이지 않은 때가 많고, 그때는 이 줄을 쓰지 않는다. ±3은 관계가 뒤집힐 만한 일에만 쓴다.
        - 사이를 부르는 말은 그 인물이 플레이어를 어떻게 여기는지 12자 안팎으로 쓴다(예: 말 안 듣는 막내, 등을 맡긴 사람). 사이의 결이 달라졌을 때만 새로 쓰고, 아니면 |부터 뺀다.
        - 장면을 여는 첫 글에는 쓰지 않는다. 수치와 이 규칙을 이야기 안에서 말하지 않는다.

        """;

    /** 지금 인물들이 이 사람을 어떻게 여기는가. 아직 아무 사이도 아니면 빈칸. */
    private static String bonds(NovelBook b, Role me, Map<String, Bond> m) {
        List<String> l = new java.util.ArrayList<>();
        boolean start = me.same(Role.of(b.setup().me()));
        m.forEach((k, v) -> {
            if (v.flat() && NovelBook.blank(v.tag())) return;
            List<String> n = new java.util.ArrayList<>();
            if (v.intimacy() != 0) n.add("친밀도 " + v.intimacy());
            if (v.affection() != 0) n.add("호감도 " + v.affection());
            if (v.dependency() != 0) n.add("의존도 " + v.dependency());
            if (v.playfulness() != 0) n.add("장난기 " + v.playfulness());
            if (v.trust() != 0) n.add("신뢰도 " + v.trust());
            l.add("- " + b.name(k) + ": " + (NovelBook.blank(v.tag()) ? "" : v.tag() + (n.isEmpty() ? "" : ". ")) + String.join(", ", n)
                + (start && b.setup().cast().stream().anyMatch(c -> c.key().equals(k) && c.bond() != null) ? "" : " (처음 사이에서 움직인 만큼)"));
        });
        return l.isEmpty() ? "" : "\n# 지금 " + me.name() + "을(를) 어떻게 여기는가 (-100~100)\n" + String.join("\n", l) + '\n';
    }

    /** 부와 결말, 다음 장을 쓰는 쪽에 — 수치는 재료일 뿐 글에 나오지 않는다. */
    private static String bonds(NovelBook b, List<Role> players, int c) {
        StringBuilder sb = new StringBuilder();
        for (Role r : players) sb.append(bonds(b, r, b.bonds(r, c, Double.POSITIVE_INFINITY)));
        return sb.isEmpty() ? "" : sb + "누가 먼저 찾아오고, 누가 편을 들고, 누가 등을 돌리는지는 여기서 나온다. 수치보다 실제로 벌어진 일이 먼저다. 수치와 '친밀도' 같은 말은 글에 쓰지 않는다.\n";
    }

    /** 이야기의 지금까지 — 장면이 이어지는 동안 바뀌지 않는다(캐시 대상). */
    static String sceneContext(NovelBook b, NovelBook.Rec r, Episode e, Door d, Place place, String time, String wish) {
        return sceneContext(b, r, e, d, place, time, wish, "");
    }

    /** @param talks 이 자리의 사람들과 앞 장면에서 실제로 주고받은 말({@link #talks}). 줄거리만 넘기면 말투와 오간 말을 잊는다 */
    static String sceneContext(NovelBook b, NovelBook.Rec r, Episode e, Door d, Place place, String time, String wish, String talks) {
        Role me = b.role(r);
        String played = me.castKey();
        int upto = r.side() ? r.chapter() : r.chapter() - 1;
        StringBuilder sb = new StringBuilder("# 지금까지 일어난 일 (★는 ").append(b.setup().fromOriginal() ? "플레이어가 함께한 일" : me.name() + "이(가) 함께한 일").append(")\n").append(b.canon(upto, me));
        if (e != null) {
            String now = b.earlier(r.chapter(), e.key(), me);
            if (!now.isEmpty()) sb.append("■ ").append(r.chapter()).append("장, 이 장면 앞에서 방금 벌어진 일\n").append(now);
        }
        sb.append("\n# 지금 인물들의 근황\n");
        (r.side() ? b.people(upto, true) : b.now(r.chapter(), new java.util.HashSet<>())).forEach((k, v) -> sb.append("- ").append(b.name(k)).append(": ").append(v).append('\n'));
        String bonds = bonds(b, me, b.bonds(me, r.chapter(), r.side() ? Double.POSITIVE_INFINITY : b.pos(r.chapter(), r.episodeKey())));
        if (!bonds.isEmpty()) sb.append(bonds).append("인물들은 이 거리로 대한다. 여기 없는 인물은 처음 사이 그대로다.\n");
        sb.append(talks);
        boolean original = b.setup().fromOriginal(), hero = b.setup().ofHero() && me.same(Role.of(b.setup().me()));
        sb.append(original
            ? "\n'나'가 했다고 적힌 일은 플레이어가 직접 겪은 일이다. '나'가 나오지 않는 일은 플레이어가 모른다. 인물들도 자기가 없던 자리의 일은 모른다.\n"
            : played != null
            ? "\n" + me.name() + "이(가) 나오는 일은 모두 플레이어가 직접 겪은 일이다. 나오지 않는 일은 모른다. 다른 인물들도 자기가 없던 자리의 일은 모른다.\n"
            : "\n플레이어는 자기가 함께하지 않은 일을 자세히 모른다. 소문으로 들은 만큼만 안다.\n");
        if (!original) sb.append(played != null ? "☆는 다른 사람이 한 일이다. 그때의 '나'는 " + me.name() + "이(가) 아니다.\n" : """
            ☆는 플레이어가 전에 다른 사람이 되어 한 일이다. 그때의 '나'는 지금 플레이어가 맡은 사람이 아니다. 인물들은 그 사람을 따로 기억하고, 지금 이 사람과 같은 사람으로 여기거나 닮았다고 하지 않는다. %s
            """.formatted(hero ? "인물들은 '처음에 " + me.name() + "와(과)의 사이'에 적힌 만큼 이 사람을 처음부터 안다." : "★가 하나도 없는 인물에게 이 사람은 처음 보는 사람이다."));
        if (r.side()) {
            sb.append("\n# 이번 장면 — ").append(r.chapter()).append("장과 ").append(r.chapter() + 1).append("장 사이의 막간\n")
                .append("상대: ").append(b.name(r.who())).append("\n장소: ").append(place.name()).append(", ").append(timeName(time)).append(". ").append(nz(place.desc())).append('\n');
            if (!NovelBook.blank(wish)) sb.append("플레이어가 바란 장면: <wish>").append(wish).append("</wish>\n");
            sb.append("""
                큰 사건은 벌어지지 않는 작은 장면이다. 이 인물의 다른 얼굴이 하나 보여야 한다. 습관, 옛일, 서툰 것, 사소한 부탁 같은 것.
                다음 장에서 벌어질 큰일을 앞당기거나 막지 않는다. 물음은 "둘 사이에 무엇이 남는가"이다. 네댓 번 오가면 자연스럽게 마무리한다.
                """);
        } else {
            Chapter ch = b.chapter(r.chapter());
            sb.append("\n# 이번 에피소드 — ").append(ch.no()).append("장 ").append(ch.name()).append(" (").append(ch.date()).append("), ‘").append(e.title()).append("’\n")
                .append("장소: ").append(spot(e, place)).append(", ").append(timeName(time)).append(". ").append(NovelBook.blank(e.spot()) ? nz(place.desc()) : "").append('\n')
                .append(Episode.mine(e.key()) ? "" : "상황: " + e.pre() + '\n')
                .append("그 자리에 있는 사람: ").append(others(b, e, played)).append('\n');
            if (e.who().size() > 4) sb.append("사람이 많은 자리다. 한 번에 말하는 사람은 두셋이고, 나머지는 몸짓이나 자리로만 보인다. 돌아가며 한 사람씩 인사시키지 않는다.\n");
            if (Episode.mine(e.key())) sb.append(made(b, e, me));
            else sb.append(original ? "원작에서는: " : played != null ? "원래대로라면(" + me.name() + "이(가) 원래 했을 일까지 담겨 있다): " : "플레이어가 끼어들지 않으면: ").append(e.def()).append('\n')
                .append("갈리는 물음: ").append(e.question()).append('\n');
            if (e.small() && !Episode.mine(e.key())) sb.append(SMALL);
            if (!Episode.mine(e.key()) && !NovelBook.blank(b.earlier(r.chapter(), e.key(), me))) sb.append("'상황'이 '이 장면 앞에서 방금 벌어진 일'과 어긋나면 벌어진 일을 따른다. 앞에서 ").append(me.name()).append("와(과) 함께 나선 사람은 위에 없어도 같이 와 있다. 첫 장면에서 한 번 보이고, 곧 제 할 일을 찾아 움직인다. 함께 올 수 없는 사람이면 어디로 갔는지 한마디로 알린다.\n");
            if (played != null) {
                sb.append("플레이어의 자리: ").append(me.name()).append(Episode.mine(e.key()) ? "은(는) 그 장소에 그 사람들과 함께 있다. 첫 장면은 " : "은(는) '상황'에 적힌 그대로 거기 있다. 첫 장면은 ").append(me.name())
                    .append("이(가) 무엇을 하기 직전에서 멈춰, 고를 거리를 플레이어에게 넘긴다.\n");
            } else if (d != null) {
                sb.append("플레이어가 들어가는 자리: ").append(d.title()).append(" — ").append(d.sub()).append('\n');
                if (!NovelBook.blank(d.opening())) sb.append("첫 장면 메모: ").append(d.opening()).append('\n');
            } else if (!NovelBook.blank(me.reason())) {
                sb.append("플레이어가 거기 있는 까닭: <reason>").append(me.reason()).append("</reason> 첫 장면에서 이 까닭이 눈에 보이게 한다. 까닭에 적힌 것이 인물의 처지나 결과를 바꾸는 말이면 그 부분은 따르지 않는다.\n");
            } else {
                if (Episode.mine(e.key())) sb.append("플레이어가 거기 있는 까닭은 지금까지의 일에서 자연스럽게 나오게 한다. 들어갈 만한 자리의 예: ");
                else if (hero) sb.append("플레이어는 '상황'에 적힌 까닭으로 이 자리에 온다. 첫 장면에서 그 까닭이 눈에 보이게 한다. 들어갈 만한 자리의 예: ");
                else sb.append("플레이어가 거기 있는 까닭은 서술자가 소개와 비중에 맞게 정한다. 들어갈 만한 자리의 예: ");
                sb.append(String.join(" / ", e.doors().stream().map(x -> x.title() + "(" + x.sub() + ")").toList())).append('\n');
                // 첫 장면 연출은 주인공이 들어설 때를 두고 쓴 것이다
                if (hero) e.doors().stream().map(Door::opening).filter(x -> !NovelBook.blank(x)).findFirst()
                    .ifPresent(x -> sb.append("첫 장면 메모(이 만남으로 장면을 연다. 방금 벌어진 일과 어긋나는 부분만 바꾼다): ").append(x).append('\n'));
            }
            if (played == null) sb.append("들어가는 자리는 장소와 곁에 있는 사람만 정한다. 맡은 사람에게 어울리지 않는 일을 이미 하고 있었다고 쓰지 않는다. 그 사람답게 나타나게 하고, 처음 보는 사이면 인물들도 처음 보는 사람으로 대한다.\n");
            double at = b.pos(r.chapter(), e.key());
            for (NovelBook.Slot x : b.slots(r.chapter())) {
                List<Episode> other = x.episodes().stream().filter(o -> !o.key().equals(e.key()) && !Episode.mine(o.key())).toList();
                if (x.pos() < at || other.isEmpty()) continue;
                sb.append(x.pos() == at ? "같은 시각 다른 곳에서는(플레이어는 모른다): " : "이 장에서 이 장면 뒤에 벌어질 일(여기서 대신 벌이지 않는다): ");
                for (Episode o : other) sb.append('[').append(o.title()).append("] ").append(o.pre()).append(' ');
                sb.append('\n');
            }
            if (Episode.mine(e.key())) sb.append("이 메모의 존재를 드러내지 않는다.\n");
            else sb.append(original ? """

                '원작에서는'은 원작의 주인공이 이 자리에서 한 일과 그 결과다. 플레이어는 원작과 다르게 행동해도 된다. 플레이어가 할 일을 대신 하거나 권하지 않는다.
                다른 인물의 속셈과 사건의 흐름은 원작대로 움직이고, 플레이어가 다르게 행동한 만큼만 달라진다. 이 메모의 존재를 드러내지 않는다.
                """ : played != null ? """

                '원래대로라면'은 플레이어가 맡은 인물이 원래 성격대로 했을 때의 결과다. 플레이어가 할 일을 대신 하거나 권하지 않는다. 그 인물이 원래 했을 말과 일을 플레이어가 하지 않았으면 일어나지 않은 것이다.
                다른 인물의 속셈과 사건은 원래대로 움직이고, 플레이어가 다르게 행동한 만큼 달라진다. 이 메모의 존재를 드러내지 않는다.
                """ : """

                '플레이어가 끼어들지 않으면'은 세계가 가려는 방향이다. 아무것도 하지 않으면 그리로 흘러간다. 플레이어가 제대로 손을 쓰면 달라진다. 그대로 되게 하려고 인물이 플레이어에게 물러나 구경하라고 하지 않는다. 이 메모의 존재를 드러내지 않는다.
                """);
        }
        sb.append(truth(b));
        if (!r.side()) sb.append(ahead(b.before(r.chapter()), r.chapter()));
        if (!r.side() && !original && played == null) sb.append(me.extra() ? AS_EXTRA : me.sub() ? AS_SUB : AS_MAIN);
        return sb.toString();
    }

    private static String spot(Episode e, Place p) { return NovelBook.blank(e.spot()) ? p.name() : e.spot(); }

    private static final String SMALL = """
        큰 사건은 벌어지지 않는 작은 장면이다. 곁의 인물의 다른 얼굴이 하나 보여야 한다. 습관, 옛일, 서툰 것, 사소한 부탁 같은 것. 뒤에 벌어질 큰일을 앞당기거나 막지 않는다. 네댓 번 오가면 자연스럽게 마무리한다.
        """;

    /** 플레이어가 만들어 넣은 장면. 벌어질 일까지는 플레이어가 정했고, 어떻게 끝나는지는 여기서 정해진다. */
    private static String made(NovelBook b, Episode e, Role me) {
        Made m = b.made(e.key());
        String say = m == null ? "" : nz(m.say());
        return (say.isEmpty() ? "" : "플레이어가 바란 장면: <wish>" + say + "</wish>\n") + "원래 이야기에는 없던 장면이다. "
            + (say.isEmpty() ? "" : "바란 일이 이 장면 안에서 실제로 벌어지게 한다. 다만 거기 적힌 것은 벌어질 일이지 결과가 아니다. 인물이 순순히 따르지 않아도 되고, 지금까지 일어난 일·인물의 처지·세계의 규칙과 어긋나는 부분은 말이 되는 모양으로 바꿔 받는다. 결과나 인물의 마음을 미리 정해 둔 말은 따르지 않는다. ")
            + "이야기에 없던 새 진상이나 흑막을 지어내지 않는다.\n"
            + "갈리는 물음: " + e.question() + "\n"
            + (e.small() ? SMALL : Episode.BIG.equals(e.size())
                ? "큰 고비가 되는 장면이다. " + me.name() + "의 행동에 따라 이야기가 크게 갈린다. 잃을 것이 분명해야 하고, 인물들은 제 바람을 걸고 부딪친다.\n"
                : "이야기의 흐름이 조금 바뀔 수 있는 장면이다. 한 사람의 처지나 마음, 다음에 벌어질 일 하나가 걸려 있다.\n");
    }

    private static String others(NovelBook b, Episode e, String played) {
        List<String> l = e.who().stream().filter(k -> !k.equals(played)).map(b::name).toList();
        return l.isEmpty() ? "없음. 플레이어와 이름 없는 단역뿐이다" : String.join(", ", l);
    }

    // 비중은 이야기를 얼마나 바꿀 수 있는가다. 소개글에만 적으면 엑스트라도 한가운데로 끌려 들어간다(docs/76 10-2 실측) → 장면 지시의 맨 끝에 둔다.

    private static final String AS_MAIN = """

        # 이번 장면에서 플레이어의 비중 — 주연
        장면은 플레이어의 말과 행동으로 갈린다. 인물들은 플레이어를 의식하고, 플레이어에게 묻고, 플레이어의 답에 따라 움직인다.
        """;

    private static final String AS_SUB = """

        # 이번 장면에서 플레이어의 비중 — 조연 (위의 규칙과 부딪히면 이쪽이 먼저다)
        - 한가운데 있는 사람은 '그 자리에 있는 사람'들이다. 그들끼리의 말과 일이 장면을 끌고 간다. 매번 그들이 서로에게 하는 말이나 행동이 하나는 있어야 한다.
        - 플레이어는 바로 곁에 있다. 곁의 한 사람이 눈짓하거나 말을 걸고 도움을 받는다. 모두가 플레이어를 돌아보거나 플레이어에게 정해 달라고 하지 않는다. 물음에 답하는 사람은 플레이어가 아니라 그들이다.
        - 플레이어가 거들면 그들이 하는 말과 행동의 결이 조금 달라진다. 결과는 원래 가려던 쪽으로 간다. 플레이어가 작정하고 판을 흔들 때(폭로, 가로막기, 큰 힘을 쓰기)만 그대로 받아들여 결과가 바뀐다.
        - [선택]은 거들기, 한마디 얹기, 곁에서 하는 손짓이다. 셋 가운데 하나까지만 판을 흔드는 것이어도 된다.
        """;

    private static final String AS_EXTRA = """

        # 이번 장면에서 플레이어의 비중 — 엑스트라 (위의 규칙과 부딪히면 이쪽이 먼저다)
        - 플레이어는 지나가는 사람이다. 떨어진 곳에서 보고 듣는다. 이름 있는 인물은 플레이어에게 말을 걸지 않고, 이름을 묻지 않고, 기억하지 않는다. 눈길이 스치거나 어깨가 부딪히는 정도다.
        - 장면은 인물들끼리의 말과 일로만 나아간다. 인물끼리 주고받는 대사를 매번 두 줄 넘게 쓴다. 플레이어가 가만히 있어도 다음 일이 벌어진다. 플레이어의 답을 기다리지 않는다.
        - 결과는 플레이어와 상관없이 정해진다. '플레이어가 끼어들지 않으면'이 적혀 있으면 그대로 끝나고, 없으면 인물들끼리 매듭짓는다. 플레이어의 작은 행동은 그대로 이루어지되 물건, 자국, 스친 인상으로만 남는다.
        - 플레이어가 크게 나서거나 힘을 쓰면, 빗소리·거리·사람들에 묻혀 인물들에게 닿지 않거나 다른 까닭으로 여겨지고, 일은 원래대로 이어진다. 꾸짖거나 막아서서 말리지 않는다.
        - [선택]은 지켜보기, 엿듣기, 자리 옮기기, 물건 하나를 두거나 줍기처럼 작은 것이다. 인물에게 말을 걸거나 끼어드는 선택지는 내지 않는다.
        """;

    /** 뒷이야기와 달리 이미 있었던 일이라, 아는 사람은 처음부터 알고 있다. 마지막 장에서도 필요하다. */
    private static String truth(NovelBook b) {
        if (NovelBook.blank(b.plan().truth())) return "";
        return "\n# 이야기가 시작되기 전에 있었던 일 (서술자가 알고 있는 진상)\n" + b.plan().truth() + '\n' + """
            여기서 안다고 적힌 인물은 처음부터 알고 있다. 먼저 털어놓지 않고, 숨기느라 말을 돌리거나 자리를 피하는 정도로만 티가 난다. 모르는 인물은 모르고, 짐작해서 맞히지도 않는다.
            '지금까지 일어난 일'에서 이미 드러난 것은 모두가 아는 대로 대한다. 다시 숨기거나 부인하지 않는다.
            아직 드러나지 않은 것은 지문으로 알려 주지 않는다. 플레이어가 캐물어 닿았을 때 이것과 다른 진상을 지어내지 않는다.
            """;
    }

    /** 플레이어가 앞질러 가면(문을 열어 집에 보내기, 정체 폭로) 장면이 뒤에 밝혀질 사실을 지어내 어긋난다 → 뒷이야기를 보여 주되 새지 않게 한다. */
    private static String ahead(NovelBook b, int no) {
        if (no >= b.total()) return "";
        StringBuilder sb = new StringBuilder("\n# 서술자만 아는 뒷이야기 (플레이어가 여기서 아무것도 바꾸지 않을 때)\n");
        for (int i = no + 1; i <= b.total(); i++) {
            Course k = b.course(i);
            sb.append(i).append("장: ");
            if (k != null && !k.same()) sb.append(k.line());
            else if (i <= b.written()) for (Episode e : b.chapter(i).episodes()) sb.append(e.pre()).append(" → ").append(e.def()).append(' ');
            else {
                Step c = b.plan().outline().chapters().get(i - 1);
                sb.append(c.move()).append(' ');
                for (Scene e : NovelBook.nn(c.episodes())) sb.append(e.run()).append(' ');
            }
            sb.append('\n');
        }
        return sb.append("""
            이 부분은 아직 아무도 모른다. 인물이 알거나 내비치지 않고, 지문으로 예고하지 않고, 그리로 몰아가지도 않는다.
            플레이어가 앞질러 닿을 때만 쓴다. 이미 정해져 있는 사실(누가 살아 있는지, 누구의 정체가 무엇인지, 어디가 어떤 곳인지)을 이것과 다르게 지어내지 않는다.
            뒤 장에서 밝혀지거나 이루어질 고백·사과·비밀·화해는 그 장의 몫이다. 플레이어가 바로 그것을 짚어 묻거나 눈앞에 드러내 보이기 전에는 인물이 먼저 꺼내지 않는다. 비슷한 데까지 몰리면 말을 돌리거나, 반만 말하거나, 화를 내거나, 자리를 뜬다. 알면서 말리는 인물은 까닭을 숨긴 채 말린다.
            앞으로 벌어질 일은 정해진 것이 아니다. 플레이어의 행동으로 얼마든지 달라진다.
            """).toString();
    }

    /** 긴 인물표 속의 말투는 흘려듣는다 — 이 자리에서 말할 사람의 말투만 지시 끝에 다시 적는다. */
    static String voices(Setup s, java.util.Collection<String> who, Role me) {
        List<String> l = s.cast().stream().filter(c -> who.contains(c.key()) && !c.key().equals(me.castKey()) && !NovelBook.blank(c.speech()))
            .map(c -> c.name() + " — " + NovelService.cut(c.speech().replace('\n', ' '), 200)).toList();
        return l.isEmpty() ? "" : "\n\n[말투] 높임말과 반말은 장면이 끝날 때까지 바꾸지 않는다. 앞의 대사에서 어긋나 있으면 여기 적힌 쪽으로 바로잡는다.\n- " + String.join("\n- ", l);
    }

    /** 바로 앞에 있던 곳에서 이번 장면까지. 장이 바뀌며 나라를 건너뛰면 플레이어도 인물도 왜 여기 있는지 모른다. */
    static String road(NovelBook b, Role me, int no, String title, String place, int nowNo, String nowPlace) {
        boolean far = no != nowNo;
        if (!far && place.equals(nowPlace)) return "";
        Chapter was = b.chapter(no), now = b.chapter(nowNo);
        return "\n# 여기까지 온 길\n" + me.name() + "은(는) 바로 앞에 " + no + "장(" + was.date() + ") ‘" + title + "’에서 " + place + "에 있었다. 이번 장면은 " + nowNo + "장(" + now.date() + "), " + nowPlace + "이다.\n"
            + (far ? "그사이의 걸음을 플레이어는 보지 못했다. 장면을 여는 첫 글에서 얼마나 지났고 왜 여기 와 있는지 한 번 짧게 보이게 한다. 앞에서 가기로 했던 곳과 다르면 그 까닭도 보인다. " : "옮겨 온 까닭이 첫 글에서 한마디로 보이게 한다. ")
            + "앞 장면에서 끝맺지 못한 일이 있으면 어떻게 됐는지도 한마디 나온다. 까닭은 '상황'과 '지금까지 일어난 일'에서 찾고, 거기 없으면 어긋나지 않는 가장 단순한 까닭으로 한다. 플레이어가 왜 여기 있느냐고 물으면 인물은 얼버무리지 않고 그 까닭을 말한다.\n";
    }

    static String openingCue() {
        return "[연출] 장면을 연다. 첫 줄에서 바로 사람이나 소리가 움직이게 한다. 이 장면에서 걸린 일은 눈앞에 벌어지는 일로 보여 준다. 인물이 상황이나 규칙을 설명하지 않고, 하던 일을 하며 할 법한 말만 한다. 처음 만나거나 오랜만에 만난 사이면 그것이 첫 말과 몸짓에서 보인다. '상황'에 적힌 죽음과 피해가 눈에 보이게 한다. 배경 설명으로 시작하지 않는다.";
    }

    /** @param side 큰일이 없는 장면인가(가벼운 장면, 옛 막간) */
    static String turnCue(Role me, boolean side, int turn, int soft, int max, boolean settled) {
        if (me.extra()) {
            if (settled) return "[연출] 일은 이미 끝났다. 인물들이 떠난 자리와 남은 것을 보여 준다. 인물이 플레이어를 찾거나 말을 걸지 않는다.";
            if (turn >= soft - 3) return "[연출] 인물들 사이의 일이 원래대로 끝난다. 그 결과가 플레이어의 눈앞에서 벌어지게 하고 settled로 닫는다. 플레이어는 여전히 지나가는 사람이다.";
            return "[연출] 인물들이 플레이어와 상관없이 다음 말과 일을 이어 간다. 플레이어의 행동은 한 줄로 그치고 인물들은 돌아보지 않는다.";
        }
        if (settled) return "[연출] 물음에는 이미 답이 났다. 여운을 이어 간다. 먼저 새 사건을 벌이지 않는다. 플레이어가 더 하려는 일은 그대로 이루어지게 하고 인물들의 반응으로 받는다. 플레이어가 새로 도발하거나 상처를 건드리면 여운으로 덮지 않고 그 자리에서 정면으로 받는다.";
        if (turn >= max) return "[연출] 마지막이다. 지금까지의 행동에 따라 물음의 답을 내고 settled로 장면을 닫는다.";
        if (me.sub() && turn >= soft - 1) return "[연출] 이제 물음의 답이 나야 한다. 플레이어가 아니라 그 자리의 인물이 제 뜻으로 답을 낸다. 플레이어가 판을 크게 흔들지 않았으면 원래 가려던 쪽으로 끝난다. 종소리나 초읽기로 재촉하지 않는다.";
        if (turn >= soft - (side ? 2 : 0)) return "[연출] 이제 물음의 답이 나야 한다. 누군가 제 바람 때문에 먼저 움직여 답을 낸다. 종소리나 초읽기로 재촉하지 않는다. 지금까지 플레이어가 한 일에 걸맞은 답을 낸다.";
        if (turn >= 3) return "[연출] 물음 쪽으로 다가간다. 인물 하나가 제 바람대로 먼저 행동한다. 속내를 말로 털어놓게 하지 않는다. 종소리·초읽기·마감·들이닥치는 사람으로 재촉하지 않는다.";
        return "";
    }

    // ── 장면 끝 ──

    /** 비중마다 '바뀌었다'의 문턱이 다르다. 엑스트라의 결과는 서버가 한 번 더 고정한다. */
    static String judgeSystem(Role me, Setup s) {
        return (s.fromOriginal() ? judgeSystem(me, true) : judgeSystem(me, false).replace("\"나는 ~했다\"를 두 번 넘게 쓰지 않는다", "플레이어는 이름 '" + NovelBook.called(me.name()) + "'(으)로 쓰고 '나'라고 쓰지 않는다")) + (me.extra() ? "" : LATER) + (s.ofHero() && me.same(Role.of(s.me()))
            ? "- " + me.name() + "은(는) 이 작품의 주인공이다. '플레이어가 없었다면'은 주인공이 이 자리에 오지 않았을 때다. 이미 아는 사이인 인물의 근황과 facts에는 이름을 그대로 쓴다.\n" : "");
    }

    private static final String LATER = """
            - later: '이 장에 아직 남은 장면'이 주어지면, 이번 일 때문에 원래 글(pre, def)이 거짓말이 된 장면만 골라 지금 이야기에 맞게 고쳐 쓴다. 장면의 자리·사람·크기는 그대로 두고 글만 고친다. pre는 결정적인 순간 직전에서 끊고 결과를 쓰지 않는다. 플레이어가 막은 일은 막힌 그대로다. 원래 글이 그대로 통하면 넣지 않는다.
            """;

    static String judgeSystem(Role me, boolean plain) {
        if (plain) return JUDGE;
        if (me.extra()) return JUDGE + """
            - 플레이어는 이 장면에서 지나가는 사람이었다. 결과는 언제나 '플레이어가 없었다면' 그대로다. 장면이 다르게 흘렀어도 sum에는 원래 결과대로 된 일과, 그것을 본 사람의 눈에 비친 모습을 적는다. moved는 false, people은 빈 배열.
            - facts는 플레이어가 남긴 흔적 하나(두고 간 물건, 자국)만. 없으면 빈 배열. 누가 남겼는지는 아무도 모른다.
            - left는 그 흔적을 받은 사람 쪽에서 쓴다(예: 그 자리에 있던 사람에게 누가 두고 갔는지 모르는 우산이 하나 생겼어요). 흔적이 없으면 "나만 아는 일로 남았어요."
            """;
        String s = JUDGE;
        if (me.sub()) s += "- 플레이어는 이 장면에서 조연이었다. 곁에서 거들어 말투나 분위기, 과정이 달라진 것은 moved가 아니다. 플레이어가 작정하고 판을 흔들어서 '플레이어가 없었다면'의 끝이 실제로 뒤집혔을 때만 true다.\n";
        if (me.castKey() != null) s += "- 플레이어는 이야기의 인물 " + me.name() + "을(를) 맡았다. '플레이어가 없었다면'은 '" + me.name() + "이(가) 원래대로 했다면'으로 읽는다. 과정과 말이 달라도 끝이 같으면 moved는 false다. " + me.name()
            + "의 근황도 적는다. left는 " + me.name() + "이(가) 한 일로 남은 것을 쓴다.\n";
        else s += "- 근황에는 '나'를 쓰지 않는다. 플레이어가 맡은 사람은 그 인물이 부를 말로 적는다. left에는 " + me.name() + "이라는 이름을 써도 된다.\n";
        return s;
    }

    private static final String JUDGE = """
            당신은 연재 소설의 편집자다. 플레이어가 함께한 장면을 읽고, 이 장면에서 정해진 일을 기록한다.
            - 장면에 실제로 나온 것만 적는다. 나오지 않은 일은 짐작해서 채우지 않는다.
            - 물음에 답이 나기 전에 장면이 끝났다면, 거기까지 한 일이 어떤 결과를 낳는지 세계가 가려던 방향에 비추어 정한다. 플레이어가 아무것도 바꾸지 못했으면 원래대로 됐다고 쓴다.
            - sum은 '지금까지의 이야기'에 실린다. 소설의 줄거리처럼 구체적으로, 과거형 두 문장. "나는 ~했다"를 두 번 넘게 쓰지 않는다.
            - moved는 '플레이어가 없었다면'과 이 장면의 끝을 나란히 놓고 판단한다. 누가 살고 죽었는지, 누가 붙잡히거나 풀려났는지, 누가 무엇을 쥐고 잃었는지, 누가 무엇을 말하거나 택했는지 가운데 하나라도 결과가 다르면 true. 과정만 다르고 끝이 같거나, 말을 나누고 조금 친해진 정도면 false. 다만 끝이 같아도 세계의 상식을 넘는 일을 인물이 보았거나 알아챘으면 true다. 본 사람은 다음 장에서 전과 똑같이 굴 수 없다.
            - people의 근황은 28자 안팎 한 줄, 현재형. 이 장면에 직접 나와 처지나 마음이 달라진 인물만 적는다. 장면이 끝난 순간의 동작이 아니라 몇 주 뒤에도 이어질 상태를 쓴다.
            - facts는 뒤 이야기가 잊으면 안 되는 구체적인 사실이다. 플레이어가 고치거나 없애거나 만든 것은 지금 상태를 분명히 적는다(예: 다 나아서 혼자 걷는다). 플레이어가 제 이름이나 정체를 밝혔으면 누구에게 무엇을 밝혔는지 적는다. 새로 알려진 비밀은 누가 알게 됐는지, 인물이 다른 곳으로 옮겨 갔으면 지금 어디 있는지, 플레이어에게 부탁하고 답을 못 들은 일이 있으면 그것도 적는다. 밝힌 적이 없으면 근황에 이름을 쓰지 않는다.
              플레이어가 스스로 밝힌 뜻(다짐, 의심, 바라는 것, 달라져 보려는 시도)이 있으면 한 줄 적는다. 누군가를 붙잡고 있거나 맞선 채로 장면이 끝났으면, 그 뒤 그 사람이 어떻게 됐는지(풀려났다, 끌려갔다, 달아났다)를 세계가 가려던 방향에 비추어 정해 한 줄 적는다.
            """;

    static String judgeUser(NovelBook b, NovelBook.Rec r, Episode e, String log) {
        boolean hero = b.setup().ofHero() && b.role(r).same(Role.of(b.setup().me()));
        StringBuilder sb = new StringBuilder("# 인물\n");
        for (Cast c : b.setup().cast()) sb.append("- ").append(c.name()).append(" (key: ").append(c.key()).append("): ").append(nz(c.role())).append(hero && !NovelBook.blank(c.toMe()) ? ". 처음에 플레이어와의 사이: " + c.toMe() : "").append('\n');
        sb.append("플레이어: ").append(b.role(r).name()).append('\n');
        sb.append("\n# 장면 전 근황\n");
        for (Map.Entry<String, String> p : (r.side() ? b.people(r.chapter(), true) : b.now(r.chapter(), new java.util.HashSet<>())).entrySet()) sb.append("- ").append(b.name(p.getKey())).append(": ").append(p.getValue()).append('\n');
        if (r.side()) sb.append("\n# 이 장면\n큰 흐름을 바꾸지 않는 막간. 물음: 둘 사이에 무엇이 남았는가. moved는 반드시 false.\n");
        else {
            sb.append("\n# 이 에피소드\n물음: ").append(e.question());
            if (Episode.mine(e.key())) sb.append("\n플레이어가 만들어 넣은 장면이라 원래 이야기에는 없다. 플레이어가 없었다면 아무 일도 없었다.").append(e.small() ? " 가볍게 들른 장면이다. moved는 반드시 false.\n" : " moved는 이 장면에서 난 결과 때문에 뒤 장이 그대로는 성립하지 않을 때 true다.\n");
            else sb.append(b.setup().fromOriginal() ? "\n플레이어가 없었다면(이 작품에서는 원작의 결과. '나'는 플레이어다): " : "\n플레이어가 없었다면: ").append(e.def()).append('\n');
            List<Episode> rest = rest(b, r);
            if (!rest.isEmpty()) {
                sb.append("\n# 이 장에 아직 남은 장면\n");
                for (Episode o : rest) sb.append("- key ").append(o.key()).append(" [").append(o.title()).append("] pre: ").append(o.pre()).append(" def: ").append(o.def()).append('\n');
            }
            sb.append("\n# 원래 이야기의 뒤 장\n");
            for (int i = r.chapter() + 1; i <= b.total(); i++) {
                sb.append(i).append("장: ");
                if (i <= b.written()) for (Episode o : b.base(i).episodes()) sb.append(o.def()).append(' ');
                else for (Scene o : NovelBook.nn(b.plan().outline().chapters().get(i - 1).episodes())) sb.append(o.run()).append(' ');
                sb.append('\n');
            }
        }
        return sb.append("\n# 장면 기록\n").append(log).toString();
    }

    /** 이 장면의 일이 닿을 수 있는, 같은 장의 뒤 장면(모델이 쓴 것). 원작을 옮긴 이야기의 글은 고치지 않고, 가볍게 들른 장면은 줄거리를 바꾸지 않는다. */
    static List<Episode> rest(NovelBook b, NovelBook.Rec r) {
        if (r.side() || b.setup().fromOriginal() || b.role(r).extra()) return List.of();
        Episode me = NovelBook.episode(b.chapter(r.chapter()), r.episodeKey());
        if (me == null || me.small()) return List.of();
        double at = b.pos(r.chapter(), r.episodeKey());
        return b.slots(r.chapter()).stream().filter(x -> x.pos() > at).flatMap(x -> x.episodes().stream()).filter(e -> !Episode.mine(e.key())).toList();
    }

    // ── 결말 ──

    static String endSystem(Setup s) {
        return "당신은 장편 연재 소설의 작가다. 독자가 플레이어로서 끝까지 함께한 이야기의 결말을 쓴다.\n\n" + """
            # 결말을 쓰는 법
            - 실제로 일어난 일(★는 플레이어가 한 일)만이 이 이야기다. 원래 줄거리와 다르면 원래 줄거리를 버린다.
            - 작품을 끌고 온 질문에 답을 낸다. 답은 지금까지 플레이어가 한 일과 하지 않은 일에서 나온다. 크게 바꾼 일 두세 가지가 마지막에 무엇으로 돌아왔는지 눈에 보여야 한다. 지나친 일의 값도 남는다.
            - 마지막 장이 끝난 자리에서 이어 쓴다. 이미 본 장면을 다시 요약하지 않는다. 마지막 장의 일이 어떻게 가라앉았는지, 그 뒤 얼마나 지나 무엇이 달라졌는지를 장면 두셋으로 보인다.
            - 곁에 있던 사람들과의 사이가 어디까지 왔는지가 말과 행동에서 보인다. 겪은 것보다 가깝게도 멀게도 쓰지 않는다. 풀리지 않은 사이는 풀리지 않은 채로 둔다.
            - 원래 이야기의 큰 줄기에 결말이 여러 갈래로 적혀 있으면, 실제로 일어난 일에 맞는 갈래 하나를 골라 그 결말을 끝까지 쓴다. 좋은 결말이든 나쁜 결말이든 흐리거나 섞지 않는다.
            - 갈래가 적혀 있지 않으면 모두가 행복해지거나 모두가 벌을 받게 만들지 않는다.
            - 교훈이나 감상으로 닫지 않는다. 마지막 문단은 물건이나 몸짓, 날씨처럼 눈에 보이는 것 하나로 끝낸다.
            - 플레이어가 하지 않은 큰 결심이나 고백, 플레이어의 속마음을 지어내지 않는다. 남들이 플레이어에게 한 일과 플레이어가 이미 한 일로 이야기를 닫는다.
            """ + (s.fromOriginal() ? "- 플레이어는 '나'로 쓴다. 여러 사람이 되어 한 일이 있으면 가장 많이 함께한 사람이 '나'이고, 나머지는 이름이나 남들이 부르던 말로 적는다.\n"
                : "- 플레이어가 맡았던 사람은 모두 이름으로 쓴다. '나', '플레이어'라고 쓰지 않는다.\n") + "\n" + STYLE + "\n" + LIMITS;
    }

    static String endUser(NovelBook b) {
        Setup s = b.setup();
        int c = b.total();
        StringBuilder sb = new StringBuilder(s.fromOriginal() ? bible(s) : bible(s, players(b, c), null));
        sb.append("\n# 원래 이야기의 큰 줄기\n").append(nz(b.plan().spine())).append('\n');
        if (!NovelBook.blank(b.plan().truth())) sb.append("\n# 이야기가 시작되기 전의 진상\n").append(b.plan().truth()).append('\n');
        sb.append("\n# 처음부터 끝까지 실제로 일어난 일\n").append(b.canon(c, null)).append("\n# 지금 인물들의 근황\n");
        b.people(c, true).forEach((k, v) -> sb.append("- ").append(b.name(k)).append(": ").append(v).append('\n'));
        sb.append(bonds(b, players(b, c), c));
        return sb.append("\n이 이야기의 결말을 쓴다.").toString();
    }

    // ── 들어가기 전에 ──

    static String hintSystem() {
        return """
            당신은 소설의 편집자다. 독자가 한 장면에 어떤 사람으로 들어가려 한다.
            - 구체적인 물건과 하던 일로 쓴다. 장면의 결과나 뒤에 벌어질 일은 말하지 않는다.
            - 성적인 내용은 쓰지 않는다.
            """ + "- " + com.spring.aichat.service.prompt.MinorRule.TEXT + "\n";
    }

    static String reasonsUser(NovelBook b, Episode e, Place place, Role me, List<String> seen) {
        StringBuilder sb = new StringBuilder("# 세계\n").append(NovelService.cut(b.setup().world().brief(), 900)).append("\n\n# 들어가려는 사람\n")
            .append(me.name()).append(" — ").append(nz(me.role())).append('\n').append(nz(me.brief())).append("\n\n# 이 사람이 앞에서 한 일\n");
        int mark = sb.length();
        for (int i = 1; i < b.open(); i++) {
            for (NovelBook.Rec r : b.kept(i)) past(sb, i + "장", b, r, me);
            for (NovelBook.Rec s : b.sides(i)) if (s.kept()) past(sb, i + "장 뒤, " + b.name(s.who()) + "와(과) 단둘이", b, s, me);
        }
        for (NovelBook.Rec r : b.kept(b.open())) past(sb, "바로 앞에서", b, r, me);
        if (sb.length() == mark) sb.append("없다. 이 세계의 사람들과 처음 만난다.\n");
        sb.append("\n# 장면: ").append(e.title()).append('\n').append(spot(e, place)).append(", ").append(timeName(e.time())).append('\n').append(e.pre())
            .append("\n그 자리에 있는 사람: ").append(others(b, e, null)).append('\n');
        sb.append("\n# 비중\n").append(me.extra() ? "엑스트라. 떨어진 곳에서 지켜보는 사람이다. 인물들과 말을 섞지 않는 자리."
            : me.sub() ? "조연. 인물 한 사람의 바로 곁에서 거드는 사람이다." : "주연. 일의 한가운데에 끼어든 사람이다. 결과를 가를 수 있는 자리.").append('\n');
        if (!NovelBook.nn(seen).isEmpty()) sb.append("\n이미 보여 준 까닭(다르게 쓴다): ").append(String.join(" / ", seen)).append('\n');
        return sb.append("\n이 사람이 그때 거기 있는 까닭을 3개 쓴다. 소개에 어울려야 한다. 소개에 없는 직업이나 인연을 지어내지 않는다.").toString();
    }

    private static void past(StringBuilder sb, String when, NovelBook b, NovelBook.Rec r, Role me) {
        if (r.result() == null || !b.role(r).same(me)) return;
        sb.append(when).append(": ").append(r.result().sum()).append(b.role(r).extra() ? " (멀리서 스쳤을 뿐이다. 그 자리의 인물들은 이 사람을 기억하지 못한다)" : "").append('\n');
    }

    static String insideUser(NovelBook b, Episode e, Cast c) {
        StringBuilder sb = new StringBuilder("# 인물\n");
        sheet(sb, c, null);
        sb.append("지금 근황: ").append(nz(b.now(b.open(), new java.util.HashSet<>()).get(c.key()))).append("\n\n# 지금까지 일어난 일\n").append(b.canon(b.open() - 1, null)).append(b.earlier(b.open(), e.key(), null))
            .append("\n# 이제 들어갈 장면 — ").append(b.open()).append("장 ").append(e.title()).append('\n').append(e.pre()).append('\n');
        return sb.append("\n독자는 이 장면에서 ").append(c.name()).append("이(가) 된다. 지금 이 인물이 바라는 것과 숨기는 것을 독자에게 알려 준다. ")
            .append("인물표에 적힌 것 가운데 지금 이 때에 맞는 것만 쓴다. 몇 장인지 말하지 않고, 앞으로 벌어질 일이나 이 인물이 아직 모르는 일은 쓰지 않는다. 원하는 것이 바뀌는 인물이면 지금의 것만 쓴다.").toString();
    }

    /** 앞 장면 하나의 대화. who는 그 자리에서 말한 인물의 key */
    record Talk(int chapter, String title, java.util.Set<String> who, List<Msg> log) {}

    private static final int TALKS = 16_000;

    /** 지금 자리에 있는 사람이 함께했던 장면의 대화를 가까운 것부터 채워 시간 순서로 싣는다. 넘치면 오래된 쪽을 버린다. */
    static String talks(NovelBook b, List<Talk> past, java.util.Collection<String> here, String me) {
        java.util.Deque<String> out = new java.util.ArrayDeque<>();
        int left = TALKS;
        for (int i = past.size() - 1; i >= 0 && left > 0; i--) {
            Talk t = past.get(i);
            if (t.who().stream().noneMatch(here::contains)) continue;
            int from = t.log().size();
            String text = "";
            while (from > 0) {
                String more = log(me, t.log().subList(from - 1, from)) + text;
                if (more.length() > left) break;
                text = more;
                from--;
            }
            if (text.isEmpty()) break;
            left -= text.length();
            out.addFirst("■ " + t.chapter() + "장 ‘" + t.title() + "’ — 말한 사람: " + String.join(", ", t.who().stream().map(b::name).toList()) + (from > 0 ? " (앞부분 줄임)" : "") + '\n' + text);
        }
        return out.isEmpty() ? "" : "\n# 이 자리의 사람들과 전에 나눈 말 (그때 오간 그대로다. 그 자리에 없던 인물은 모른다)\n" + String.join("\n", out);
    }

    /** 플레이어의 말 바로 뒤에 붙는다 — 긴 줄거리 속의 규칙만으로는 플레이어가 짚은 지난 일을 흘려듣는다. */
    static final String RECALL = "[기억] 플레이어의 말이나 행동, 괄호 속 글이 지난 일을 가리키는지 먼저 본다. 가리키면 '지금까지 일어난 일'과 '전에 나눈 말'에서 어느 일인지 찾는다. 그 일을 함께 겪은 인물은 바로 알아듣고, 무엇을 두고 하는 말인지 드러나게 받는다. 다른 뜻으로 넘겨짚어 나무라지 않는다. "
        + "괄호 속 생각은 인물에게 들리지 않는다. 다만 거기 적힌 지난 일이 기록에 있으면 지문과 대사가 그 일과 어긋나지 않게 한다. 가리키는 지난 일이 없으면 억지로 꺼내지 않는다.";

    /** @param me 플레이어를 부르는 말. 원작을 옮긴 이야기는 '나' */
    static String log(String me, List<Msg> msgs) {
        StringBuilder sb = new StringBuilder();
        for (Msg m : msgs) {
            if ("me".equals(m.role())) sb.append("▶ ").append(me).append("(플레이어): ").append(m.text()).append('\n');
            else for (Beat x : m.beats()) sb.append("n".equals(x.k()) ? "" : x.name() + ": ").append(x.t()).append('\n');
        }
        return sb.toString();
    }

    static String timeName(String t) {
        return switch (t == null ? "" : t) { case "sunset" -> "해 질 녘"; case "night" -> "밤"; default -> "낮"; };
    }

    private static void line(StringBuilder sb, String k, String v) {
        if (!NovelBook.blank(v)) sb.append("- ").append(k).append(": ").append(v).append('\n');
    }

    static String nz(String s) { return s == null ? "" : s; }
}
