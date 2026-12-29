package com.spring.aichat.service.novel;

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
        if (played != null) {
            sb.append("\n# 플레이어가 맡은 사람 — 이 이야기의 인물\n");
            for (Cast c : s.cast()) if (c.key().equals(played)) sheet(sb, c, null);
            sb.append(PLAYED);
        } else {
            sb.append(players.size() > 1 ? "\n# 플레이어가 지금까지 맡았던 사람들\n" : "\n# 플레이어가 맡은 사람\n");
            for (Role r : players) if (r.castKey() == null) sb.append(r.name()).append(" — ").append(nz(r.role())).append('\n').append(nz(r.brief())).append('\n');
            for (Role r : players) if (r.castKey() != null) sb.append(r.name()).append(" — 아래 인물표에 있는 그 사람이다. 플레이어가 맡아 한 일도 이 인물이 스스로 한 일이다.\n");
            if (!s.fromOriginal()) sb.append(PLAYER);
        }
        // '처음의 사이'는 작품에 적힌 사람의 것이다. 다른 사람으로 들어왔으면 남의 일이다
        String me = s.fromOriginal() ? "플레이어" : players.stream().anyMatch(r -> r.same(Role.of(s.me()))) ? s.me().name() : null;
        sb.append("\n# 인물\n");
        for (Cast c : s.cast()) if (!c.key().equals(played)) sheet(sb, c, me);
        sb.append("\n# 장소\n");
        for (Place p : s.places()) sb.append("- ").append(p.name()).append(" (key: ").append(p.key()).append("): ").append(nz(p.desc())).append('\n');
        if (!NovelBook.blank(s.tone())) sb.append("\n# 분위기\n").append(s.tone()).append('\n');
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

    private static final String PLAYED = """

        - 이 장면에서 이 인물은 플레이어가 움직인다. 서술자는 이 인물의 말·행동·생각·표정을 쓰지 않고, 이 인물 이름이 붙은 대사 줄도 내지 않는다. 지문에서는 '나'로 부른다.
        - 다른 인물은 이 사람을 전부터 알던 그대로 대한다. '숨기는 것'은 플레이어도 알지만 다른 인물은 모른다.
        - 플레이어는 이 인물이 원래 할 법한 일과 다르게 행동해도 된다. 막거나 고쳐 주지 않는다. 평소와 다르면 곁의 인물이 알아채고 이상하게 여긴다.
        """;

    /** 이 세계에는 제 이야기를 사는 인물들이 있고, 플레이어는 거기에 들어온 한 사람이다. 어떤 사람으로 들어와도 어색하지 않아야 한다. */
    private static final String PLAYER = """
        - 이 세계의 인물들은 저마다 제 이야기를 산다. 플레이어는 거기에 들어온 한 사람이다. 원래 이야기의 주인공이 누구든 그 자리를 빼앗거나 대신하지 않는다.
        - 인물들은 '지금까지 일어난 일'에서 겪은 만큼만 이 사람을 안다. 이름·정체·능력은 스스로 밝혔거나 눈앞에서 보인 만큼만 안다. 이름을 밝힌 적이 없으면 인물의 말, 근황, 소식에 이름을 쓰지 않고 겉모습이나 한 일로 부른다.
        - 위 소개에 적힌 힘과 처지는 사실이다. 세계의 규칙에 맞지 않아도 적힌 그대로 통한다. 다른 인물에게는 세계의 규칙이 그대로 적용된다.
        """;

    private static final String LIMITS = """
        # 넘지 않는 선
        - 등장인물은 모두 성인이다. 아이를 새로 등장시키지 않는다.
        - 성적인 장면은 쓰지 않는다. 끌림과 긴장은 눈길, 말, 거리로만 보인다.
        """;

    private static final String CRAFT = """
        # 이 형식의 규칙
        독자(플레이어)는 이 세계에 들어온 한 사람이 되어 한 장에서 에피소드 하나에만 함께한다. 나머지는 플레이어 없이 흘러가고 그 결과가 뒤 장에 남는다.
        1. 세계는 플레이어가 없어도 굴러간다. 인물은 저마다 바라는 것 때문에 움직이고, 모든 에피소드에는 플레이어가 없을 때의 결과(def)가 있다. def도 이야기로서 재미있어야 한다. "아무 일도 없었다"는 쓰지 않는다.
        2. 같은 장의 에피소드는 같은 날 서로 다른 곳에서 벌어지고, 서로의 원인이나 결과가 되지 않는다. 같은 인물이 같은 시각에 두 곳에 있지 않는다.
        3. 한 장의 에피소드는 하나만 고르기 아까워야 한다. 서로 다른 인물, 다른 걸린 것, 다른 맛(위험·다정함·비밀·우스움)으로 짝을 짓는다. 놓친 쪽의 결과가 아파야 한다.
        4. def에서 생긴 일은 뒤 장에서 반드시 쓰인다. 앞 장의 결과가 뒤 장의 전제가 되고, 던져 둔 것은 거둔다.
        5. pre는 결정적인 순간 직전에서 끊는다. hint는 결과가 아니라 조짐이다("칼집이 비어 있다"는 조짐, "그가 배신한다"는 결과).
        6. question은 플레이어의 행동으로 갈릴 수 있는 구체적인 일이다. 어느 쪽으로 가도 잃는 것이 있어야 한다.
        7. doors 2개는 서로 다른 사람 곁으로 들어가는 자리다. 어느 문으로 들어가느냐에 따라 알게 되는 것이 다르다.
        8. 가운데 장에서 판이 한 번 뒤집히고, 마지막 장은 처음에 건 질문에 답한다.
        9. 근황(people)은 화면에 늘 떠 있는 한 줄이다. 마음과 처지가 함께 보이게 쓴다("진 뒤로 말없이 검만 휘두른다").
        """;

    private static final String STYLE = """
        # 문장
        - 눈에 보이는 것으로 쓴다. 물건, 손, 날씨, 거리. 추상어(운명, 진실, 어둠, 그림자)로 분위기를 때우지 않는다.
        - 짧은 문장과 긴 문장을 섞는다. "~가 아니라 ~였다", "마치 ~처럼"을 되풀이하지 않는다.
        - 제목은 물건이나 사건 이름으로 짓는다(예: 맹주의 찻잔). "운명의 선택" 같은 제목은 쓰지 않는다.
        """;

    private static final String STYLE_ME = """
        - 플레이어는 언제나 ‘나’로 쓴다. 이름은 다른 인물의 말이나 근황 속에서만 나온다.
        """;

    /** 누가 들어올지는 장면마다 정해진다 — 이야기에 '나'를 적어 두면 아무나 그 사람이 되어 버린다. */
    private static final String STYLE_ANY = """
        - 누가 플레이어로 들어올지 정해져 있지 않다. 이야기의 글·소식·근황에는 '나'도 플레이어도 쓰지 않는다. 인물들만으로 쓴다.
        """;

    // ── 이야기 짜기 ──

    static String planSystem() {
        return "당신은 장편 연재 소설의 총괄 작가다. 독자가 플레이어가 되어 끼어들 수 있는 이야기 한 편을 처음부터 끝까지 짠다.\n\n"
            + CRAFT + "\n" + STYLE + STYLE_ANY + "\n" + LIMITS;
    }

    static String planUser(Setup s, int chapters) {
        return bible(s) + "\n# 이야기의 줄거리(작가의 메모)\n<story>\n" + nz(s.line()) + "\n</story>\n\n"
            + "이 메모로 " + chapters + "장짜리 이야기를 짠다. 먼저 큰 줄기(spine)를 결말까지 정하고, 1장부터 차례로 모든 장을 쓴다. "
            + "메모에 있는 사건과 결말은 지키고, 비어 있는 곳은 인물이 바라는 것에서 끌어내 채운다. 장 사이에는 시간이 흐른다.";
    }

    static String enrichUser(Setup s) {
        return bible(s) + "\n# 독자가 적은 메모\n<story>\n" + nz(s.line()) + "\n</story>\n\n"
            + "이 메모를 한 편의 이야기로 살을 붙인다. 메모에 적힌 것은 하나도 버리거나 뒤집지 않는다. 비어 있는 원인·대가·반전을 인물의 바람에서 끌어낸다.";
    }

    static String pitchUser(Setup s) {
        return bible(s) + "\n이 세계와 인물로 벌어질 만한, 결이 서로 다른 이야기 3개를 내놓는다. "
            + "누가 무엇을 바라다 무엇이 어그러지는지가 두 문장 안에 보여야 한다.";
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
            + CRAFT + "\n" + """
            # 다시 쓰는 법
            - 실제로 일어난 일(★는 플레이어가 한 일)이 원래 이야기보다 먼저다. 어긋나면 원래 이야기를 버린다.
            - 플레이어가 바꾼 일의 여파가 다음 장에서 눈에 보여야 한다. 누군가는 고마워하고, 누군가는 손해를 봤고, 누군가는 그 일을 캐거나 이용하려 한다. 좋은 일만 돌아오지는 않는다.
            - 플레이어가 막은 일, 고친 몸, 없앤 것은 그대로 둔다. 원래 이야기로 돌아가려고 같은 피해를 다른 까닭으로 다시 입히지 않는다. 지켜 낸 눈을 다치게 하거나, 다 나은 사람을 다시 앓게 하거나, 사라진 사람을 되돌리지 않는다. 새 어려움은 바뀐 결과 자체에서 나온다: 빈자리, 의심, 욕심, 뜻밖에 얻은 자유, 전에는 미뤄 둔 선택.
            - 세계의 상식을 넘는 일을 본 사람은 그냥 넘기지 않는다. 두려워하거나, 찾거나, 숨기거나, 기대려 한다. 적어도 한 사람의 행동이나 소식 하나에 드러나야 한다. 다만 모든 줄기를 그 이야기로 채우지는 않는다.
            - 그렇다고 세계가 플레이어만 바라보지는 않는다. 상관없는 줄기는 원래대로 흐른다.
            - 장 번호·장의 수는 바꾸지 않는다. 다음 장의 날짜와 규모도 되도록 지킨다. 큰 줄기의 끝(결말의 질문)은 살리되, 거기에 이르는 길과 답은 달라질 수 있다.
            - 원래 에피소드를 거의 그대로 써도 모순이 없으면 제목·장소·사람·결과를 원래대로 둔다. 제목은 벌어지는 일이 실제로 달라졌을 때만 바꾼다.
            - 죽었거나 떠난 인물을 이유 없이 되돌리지 않는다. 살아남은 인물에게는 살아남은 몫의 할 일을 준다.
            - course에는 다음 장보다 뒤의 모든 장을 적는다. 원래 이야기를 글자 그대로 써도 모순이 없을 때만 same을 true로 한다. 원래 장이 플레이어가 막거나 고치거나 없앤 것을 전제로 하면(다친 눈, 없어진 사람, 숨긴 비밀) 반드시 false다.
            """ + (s.fromOriginal() ? ORIGINAL : MANY) + "\n" + STYLE + (s.fromOriginal() ? STYLE_ME : "") + "\n" + LIMITS;
    }

    /** 다음 장에는 다른 사람으로 들어올 수도 있다 — '나'로 적어 두면 그 사람의 일이 되어 버린다. */
    private static final String MANY = """

            # 플레이어는 장마다 다른 사람일 수 있다
            - 독자는 다음 장에 지금과 다른 사람으로 들어오거나 들어오지 않을 수 있다. 에피소드는 누가 들어오든, 아무도 들어오지 않든 굴러가게 쓴다. 플레이어가 맡았던 사람이 그 자리에 있다고 정해 두지 않는다.
            - 다시 쓰는 장의 글·소식·근황에는 '나'를 쓰지 않는다. 플레이어가 한 일은 그 사람을 겪은 인물이 부를 법한 말로 적는다. 이름을 밝힌 적이 있을 때만 이름을 쓴다.
            - 등장인물을 맡아 한 일은 그 인물이 스스로 한 일로 이어 간다.
            """;

    static String flowUser(NovelBook b, int c) {
        boolean original = b.setup().fromOriginal();
        StringBuilder sb = new StringBuilder(original ? bible(b.setup()) : bible(b.setup(), b.players(c), null));
        sb.append("\n# 원래 이야기의 큰 줄기\n").append(nz(b.plan().spine())).append('\n');
        sb.append("\n# 지금까지 실제로 일어난 일\n").append(b.canon(c, null));
        NovelBook.Rec r = b.kept(c);
        if (r != null && r.result() != null) {
            Episode e = NovelBook.episode(b.chapter(c), r.episodeKey());
            if (e != null && !b.role(r).extra()) sb.append(original ? "\n방금 끝난 장은 원작에서는 이랬다: " : "\n방금 끝난 장에서 플레이어가 없었다면 이랬을 것이다: ").append(e.def()).append('\n');
        }
        sb.append("\n# 지금 인물들의 근황\n");
        b.people(c, true).forEach((k, v) -> sb.append("- ").append(b.name(k)).append(": ").append(v).append('\n'));
        sb.append("\n# 원래 써 둔 뒤 이야기\n");
        for (int i = c + 1; i <= b.total(); i++) {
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
        sb.append("\n").append(c + 1).append("장을 다시 쓴다.");
        return sb.toString();
    }

    // ── 장면 ──

    static String sceneSystem(Setup s, Role me) {
        return "당신은 소설 『이 이야기』의 서술자이자 플레이어를 뺀 모든 인물이다. 플레이어는 "
            + me.name() + "이(가) 되어 장면 안에서 말하고 움직인다.\n\n" + bible(s, List.of(me), me.castKey()) + """

            # 장면을 쓰는 법
            1. 한 번에 지문 1~3줄, 대사 1~3줄. 모두 합쳐 150~350자. 대사 하나는 한두 문장이다. 끝은 플레이어가 받아칠 수 있는 자리에서 멈춘다.
            2. 플레이어의 말·행동·생각·표정을 대신 쓰지 않는다. 플레이어가 적은 행동의 결과만 쓴다. 지문에서 플레이어는 '나'로 부른다.
               플레이어가 적은 행동은 작은 것이라도 장면에 한 번 드러난다. 방금 큰일을 했거나 처음 나타난 플레이어를 인물들이 잊은 듯 자기들끼리만 말하지 않는다. 누군가는 보고, 묻고, 경계하고, 값을 따진다. 플레이어가 물음에 답하지 않으면 인물이 그 침묵을 제 나름대로 읽고 움직인다.
            3. 매번 무언가 달라져야 한다. 새로 알게 된 것, 가까워지거나 멀어진 거리, 닥쳐온 위험, 줄어든 시간 가운데 하나. 같은 자리에서 맴돌지 않는다.
            4. 인물은 플레이어의 비위를 맞추지 않는다. 바라는 것이 있어서 거절하고, 되묻고, 거짓말하고, 먼저 움직인다. 마음은 말보다 행동에서 새어 나온다. 쉽게 고백하거나 쉽게 용서하지 않는다. 플레이어의 힘은 사건을 바꾸지만 인물이 마음을 여는 속도까지 바꾸지는 않는다. 오래 묵은 일은 한 장면에서 다 풀리지 않는다.
            5. 인물은 자기가 보고 들은 것만 안다. '숨기는 것'은 스스로 먼저 털어놓지 않는다. 플레이어가 단서를 쥐고 파고들 때 조금씩 드러난다.
            6. 플레이어의 시도가 말이 되면 통한다. 무리하면 대가를 치른다. 소개에 없는 힘으로 세계의 규칙을 넘는 일은 일어나지 않는다. 실패도 이야기로 이어진다.
               소개에 적힌 힘을 쓰면 적힌 만큼 그대로 이루어진다. 빗나가게 하거나, 막은 위험을 바로 다른 위험으로 바꿔 끼우지 않는다. 그럴 때 긴장은 힘이 통하느냐가 아니라 힘으로 풀리지 않는 것에서 나온다: 본 사람들의 반응, 고마움과 두려움, 인물이 스스로 골라야 하는 일.
            7. 앞에서 한 약속, 다친 곳, 건넨 물건을 기억하고 써먹는다.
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

            """ + LIMITS;
    }

    /** 이야기의 지금까지 — 장면이 이어지는 동안 바뀌지 않는다(캐시 대상). */
    static String sceneContext(NovelBook b, NovelBook.Rec r, Episode e, Door d, Place place, String time, String wish) {
        Role me = b.role(r);
        String played = me.castKey();
        int upto = r.side() ? r.chapter() : r.chapter() - 1;
        StringBuilder sb = new StringBuilder("# 지금까지 일어난 일 (★는 ").append(b.setup().fromOriginal() ? "플레이어가 함께한 일" : me.name() + "이(가) 함께한 일").append(")\n").append(b.canon(upto, me));
        sb.append("\n# 지금 인물들의 근황\n");
        b.people(upto, true).forEach((k, v) -> sb.append("- ").append(b.name(k)).append(": ").append(v).append('\n'));
        boolean original = b.setup().fromOriginal();
        sb.append(original
            ? "\n'나'가 했다고 적힌 일은 플레이어가 직접 겪은 일이다. '나'가 나오지 않는 일은 플레이어가 모른다. 인물들도 자기가 없던 자리의 일은 모른다.\n"
            : played != null
            ? "\n" + me.name() + "이(가) 나오는 일은 모두 플레이어가 직접 겪은 일이다. 나오지 않는 일은 모른다. 다른 인물들도 자기가 없던 자리의 일은 모른다.\n"
            : "\n플레이어는 자기가 함께하지 않은 일을 자세히 모른다. 소문으로 들은 만큼만 안다.\n");
        if (!original) sb.append(played != null ? "☆는 다른 사람이 한 일이다. 그때의 '나'는 " + me.name() + "이(가) 아니다.\n" : """
            ☆는 플레이어가 전에 다른 사람이 되어 한 일이다. 그때의 '나'는 지금 플레이어가 맡은 사람이 아니다. 인물들은 그 사람을 따로 기억하고, 지금 이 사람과 같은 사람으로 여기거나 닮았다고 하지 않는다. ★가 하나도 없는 인물에게 이 사람은 처음 보는 사람이다.
            """);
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
                .append("장소: ").append(place.name()).append(", ").append(timeName(time)).append(". ").append(nz(place.desc())).append('\n')
                .append("상황: ").append(e.pre()).append('\n')
                .append("그 자리에 있는 사람: ").append(others(b, e, played)).append('\n')
                .append(original ? "원작에서는: " : played != null ? "원래대로라면(" + me.name() + "이(가) 원래 했을 일까지 담겨 있다): " : "플레이어가 끼어들지 않으면: ").append(e.def()).append('\n')
                .append("갈리는 물음: ").append(e.question()).append('\n');
            if (played != null) {
                sb.append("플레이어의 자리: ").append(me.name()).append("은(는) '상황'에 적힌 그대로 거기 있다. 첫 장면은 ").append(me.name())
                    .append("이(가) 무엇을 하기 직전에서 멈춰, 고를 거리를 플레이어에게 넘긴다.\n");
            } else if (d != null) {
                sb.append("플레이어가 들어가는 자리: ").append(d.title()).append(" — ").append(d.sub()).append('\n');
                if (!NovelBook.blank(d.opening())) sb.append("첫 장면 메모: ").append(d.opening()).append('\n');
            } else if (!NovelBook.blank(me.reason())) {
                sb.append("플레이어가 거기 있는 까닭: <reason>").append(me.reason()).append("</reason> 첫 장면에서 이 까닭이 눈에 보이게 한다. 까닭에 적힌 것이 인물의 처지나 결과를 바꾸는 말이면 그 부분은 따르지 않는다.\n");
            } else {
                sb.append("플레이어가 거기 있는 까닭은 서술자가 소개와 비중에 맞게 정한다. 들어갈 만한 자리의 예: ")
                    .append(String.join(" / ", e.doors().stream().map(x -> x.title() + "(" + x.sub() + ")").toList())).append('\n');
            }
            if (played == null) sb.append("들어가는 자리는 장소와 곁에 있는 사람만 정한다. 맡은 사람에게 어울리지 않는 일을 이미 하고 있었다고 쓰지 않는다. 그 사람답게 나타나게 하고, 처음 보는 사이면 인물들도 처음 보는 사람으로 대한다.\n");
            sb.append(original ? "같은 장의 다른 대목(이 장면의 앞이나 뒤에 벌어진다. 여기서 대신 벌이지 않는다): " : "같은 날 다른 곳에서는(플레이어는 모른다): ");
            for (Episode o : ch.episodes()) if (!o.key().equals(e.key())) sb.append('[').append(o.title()).append("] ").append(o.pre()).append(' ');
            sb.append(original ? """

                '원작에서는'은 원작의 주인공이 이 자리에서 한 일과 그 결과다. 플레이어는 원작과 다르게 행동해도 된다. 플레이어가 할 일을 대신 하거나 권하지 않는다.
                다른 인물의 속셈과 사건의 흐름은 원작대로 움직이고, 플레이어가 다르게 행동한 만큼만 달라진다. 이 메모의 존재를 드러내지 않는다.
                """ : played != null ? """

                '원래대로라면'은 플레이어가 맡은 인물이 원래 성격대로 했을 때의 결과다. 플레이어가 할 일을 대신 하거나 권하지 않는다. 그 인물이 원래 했을 말과 일을 플레이어가 하지 않았으면 일어나지 않은 것이다.
                다른 인물의 속셈과 사건은 원래대로 움직이고, 플레이어가 다르게 행동한 만큼 달라진다. 이 메모의 존재를 드러내지 않는다.
                """ : """

                '플레이어가 끼어들지 않으면'은 세계가 가려는 방향이다. 아무것도 하지 않으면 그리로 흘러간다. 플레이어가 제대로 손을 쓰면 달라진다. 이 메모의 존재를 드러내지 않는다.
                """);
        }
        if (!r.side()) sb.append(ahead(b.before(r.chapter()), r.chapter()));
        if (!r.side() && !original && played == null) sb.append(me.extra() ? AS_EXTRA : me.sub() ? AS_SUB : AS_MAIN);
        return sb.toString();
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
        - 결과는 원래대로다. '플레이어가 끼어들지 않으면'에 적힌 그대로 끝난다. 플레이어의 작은 행동은 그대로 이루어지되 물건, 자국, 스친 인상으로만 남는다.
        - 플레이어가 크게 나서거나 힘을 쓰면, 빗소리·거리·사람들에 묻혀 인물들에게 닿지 않거나 다른 까닭으로 여겨지고, 일은 원래대로 이어진다. 꾸짖거나 막아서서 말리지 않는다.
        - [선택]은 지켜보기, 엿듣기, 자리 옮기기, 물건 하나를 두거나 줍기처럼 작은 것이다. 인물에게 말을 걸거나 끼어드는 선택지는 내지 않는다.
        """;

    /** 플레이어가 앞질러 가면(문을 열어 집에 보내기, 정체 폭로) 장면이 뒤에 밝혀질 사실을 지어내 어긋난다 → 뒷이야기를 보여 주되 새지 않게 한다. */
    private static String ahead(NovelBook b, int no) {
        if (no >= b.total()) return "";
        StringBuilder sb = new StringBuilder("\n# 서술자만 아는 뒷이야기 (플레이어가 여기서 아무것도 바꾸지 않을 때)\n");
        for (int i = no + 1; i <= b.total(); i++) {
            Course k = b.course(i);
            sb.append(i).append("장: ");
            if (k != null && !k.same()) sb.append(k.line());
            else for (Episode e : b.chapter(i).episodes()) sb.append(e.pre()).append(" → ").append(e.def()).append(' ');
            sb.append('\n');
        }
        return sb.append("""
            이 부분은 아직 아무도 모른다. 인물이 알거나 내비치지 않고, 지문으로 예고하지 않고, 그리로 몰아가지도 않는다.
            플레이어가 앞질러 닿을 때만 쓴다. 이미 정해져 있는 사실(누가 살아 있는지, 누구의 정체가 무엇인지, 어디가 어떤 곳인지)을 이것과 다르게 지어내지 않는다.
            뒤 장에서 밝혀지거나 이루어질 고백·사과·비밀·화해는 그 장의 몫이다. 플레이어가 바로 그것을 짚어 묻거나 눈앞에 드러내 보이기 전에는 인물이 먼저 꺼내지 않는다. 비슷한 데까지 몰리면 말을 돌리거나, 반만 말하거나, 화를 내거나, 자리를 뜬다. 알면서 말리는 인물은 까닭을 숨긴 채 말린다.
            앞으로 벌어질 일은 정해진 것이 아니다. 플레이어의 행동으로 얼마든지 달라진다.
            """).toString();
    }

    static String openingCue() {
        return "[연출] 장면을 연다. 첫 줄에서 바로 사람이나 소리가 움직이게 한다. 이 장면에서 걸린 일이 무엇인지 인물의 대사 한마디로 알 수 있게 한다. 배경 설명으로 시작하지 않는다.";
    }

    static String turnCue(Role me, boolean side, int turn, int soft, int max, boolean settled) {
        if (me.extra()) {
            if (settled) return "[연출] 일은 이미 끝났다. 인물들이 떠난 자리와 남은 것을 보여 준다. 인물이 플레이어를 찾거나 말을 걸지 않는다.";
            if (turn >= soft - 3) return "[연출] 인물들 사이의 일이 원래대로 끝난다. 그 결과가 플레이어의 눈앞에서 벌어지게 하고 settled로 닫는다. 플레이어는 여전히 지나가는 사람이다.";
            return "[연출] 인물들이 플레이어와 상관없이 다음 말과 일을 이어 간다. 플레이어의 행동은 한 줄로 그치고 인물들은 돌아보지 않는다.";
        }
        if (settled) return "[연출] 물음에는 이미 답이 났다. 여운을 이어 간다. 먼저 새 사건을 벌이지 않는다. 플레이어가 더 하려는 일은 그대로 이루어지게 하고 인물들의 반응으로 받는다.";
        if (turn >= max) return "[연출] 마지막이다. 지금까지의 행동에 따라 물음의 답을 내고 settled로 장면을 닫는다.";
        if (me.sub() && turn >= soft - 1) return "[연출] 이제 물음의 답이 나야 한다. 플레이어가 아니라 그 자리의 인물이 제 뜻으로 답을 낸다. 플레이어가 판을 크게 흔들지 않았으면 원래 가려던 쪽으로 끝난다. 종소리나 초읽기로 재촉하지 않는다.";
        if (turn >= soft - (side ? 2 : 0)) return "[연출] 이제 물음의 답이 나야 한다. 누군가 제 바람 때문에 먼저 움직여 답을 낸다. 종소리나 초읽기로 재촉하지 않는다. 지금까지 플레이어가 한 일에 걸맞은 답을 낸다.";
        if (turn >= 3) return "[연출] 물음 쪽으로 다가간다. 인물 하나가 제 바람대로 먼저 행동한다. 속내를 말로 털어놓게 하지 않는다. 종소리·초읽기·마감·들이닥치는 사람으로 재촉하지 않는다.";
        return "";
    }

    // ── 장면 끝 ──

    /** 비중마다 '바뀌었다'의 문턱이 다르다. 엑스트라의 결과는 서버가 한 번 더 고정한다. */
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
            """;

    static String judgeUser(NovelBook b, NovelBook.Rec r, Episode e, String log) {
        StringBuilder sb = new StringBuilder("# 인물\n");
        for (Cast c : b.setup().cast()) sb.append("- ").append(c.name()).append(" (key: ").append(c.key()).append("): ").append(nz(c.role())).append('\n');
        sb.append("플레이어: ").append(b.role(r).name()).append('\n');
        int upto = r.side() ? r.chapter() : r.chapter() - 1;
        sb.append("\n# 장면 전 근황\n");
        for (Map.Entry<String, String> p : b.people(upto, true).entrySet()) sb.append("- ").append(b.name(p.getKey())).append(": ").append(p.getValue()).append('\n');
        if (r.side()) sb.append("\n# 이 장면\n큰 흐름을 바꾸지 않는 막간. 물음: 둘 사이에 무엇이 남았는가. moved는 반드시 false.\n");
        else {
            sb.append("\n# 이 에피소드\n물음: ").append(e.question()).append(b.setup().fromOriginal() ? "\n플레이어가 없었다면(이 작품에서는 원작의 결과. '나'는 플레이어다): " : "\n플레이어가 없었다면: ").append(e.def()).append('\n');
            sb.append("\n# 원래 이야기의 뒤 장\n");
            for (int i = r.chapter() + 1; i <= b.total(); i++) {
                sb.append(i).append("장: ");
                for (Episode o : b.base(i).episodes()) sb.append(o.def()).append(' ');
                sb.append('\n');
            }
        }
        return sb.append("\n# 장면 기록\n").append(log).toString();
    }

    // ── 들어가기 전에 ──

    static String hintSystem() {
        return """
            당신은 소설의 편집자다. 독자가 한 장면에 어떤 사람으로 들어가려 한다.
            - 구체적인 물건과 하던 일로 쓴다. 장면의 결과나 뒤에 벌어질 일은 말하지 않는다.
            - 등장인물은 모두 성인이다. 성적인 내용은 쓰지 않는다.
            """;
    }

    static String reasonsUser(NovelBook b, Episode e, Place place, Role me, List<String> seen) {
        StringBuilder sb = new StringBuilder("# 세계\n").append(NovelService.cut(b.setup().world().brief(), 900)).append("\n\n# 들어가려는 사람\n")
            .append(me.name()).append(" — ").append(nz(me.role())).append('\n').append(nz(me.brief())).append("\n\n# 이 사람이 앞에서 한 일\n");
        int mark = sb.length();
        for (int i = 1; i < b.open(); i++) {
            NovelBook.Rec r = b.kept(i);
            if (r != null) past(sb, i + "장", b, r, me);
            for (NovelBook.Rec s : b.sides(i)) if (s.kept()) past(sb, i + "장 뒤, " + b.name(s.who()) + "와(과) 단둘이", b, s, me);
        }
        if (sb.length() == mark) sb.append("없다. 이 세계의 사람들과 처음 만난다.\n");
        sb.append("\n# 장면: ").append(e.title()).append('\n').append(place.name()).append(", ").append(timeName(e.time())).append('\n').append(e.pre())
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
        sb.append("지금 근황: ").append(nz(b.people(b.open() - 1, true).get(c.key()))).append("\n\n# 지금까지 일어난 일\n").append(b.canon(b.open() - 1, null))
            .append("\n# 이제 들어갈 장면 — ").append(b.open()).append("장 ").append(e.title()).append('\n').append(e.pre()).append('\n');
        return sb.append("\n독자는 이 장면에서 ").append(c.name()).append("이(가) 된다. 지금 이 인물이 바라는 것과 숨기는 것을 독자에게 알려 준다. ")
            .append("인물표에 적힌 것 가운데 지금 이 때에 맞는 것만 쓴다. 몇 장인지 말하지 않고, 앞으로 벌어질 일이나 이 인물이 아직 모르는 일은 쓰지 않는다. 원하는 것이 바뀌는 인물이면 지금의 것만 쓴다.").toString();
    }

    static String log(Setup s, List<Msg> msgs) {
        StringBuilder sb = new StringBuilder();
        for (Msg m : msgs) {
            if ("me".equals(m.role())) sb.append("▶ ").append("나(플레이어): ").append(m.text()).append('\n');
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
