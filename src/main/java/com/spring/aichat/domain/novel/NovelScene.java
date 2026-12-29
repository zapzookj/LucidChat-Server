package com.spring.aichat.domain.novel;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * [docs/76] 내가 함께한 장면 하나. EPISODE = 한 장에서 고른 에피소드, SIDE = 닫힌 장과 열린 장 사이에 넣은 장면.
 * 한 장에는 남긴(KEPT) 에피소드가 많아야 하나, 하던(PLAYING) 에피소드가 많아야 하나다 — {@code NovelService}가 지킨다.
 * SIDE의 {@code chapterNo}는 그 장면 바로 앞의 닫힌 장이다.
 */
@Getter
@NoArgsConstructor
@Entity
@Table(name = "novel_scenes", indexes = @Index(name = "idx_novel_scenes_novel", columnList = "novel_id, chapter_no"))
public class NovelScene {

    public static final String EPISODE = "EPISODE";
    public static final String SIDE = "SIDE";
    public static final String PLAYING = "PLAYING";
    public static final String KEPT = "KEPT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;   // 초기값을 주면 Spring Data가 새 엔티티를 merge해 id 없는 객체가 남는다

    @Column(name = "novel_id", nullable = false)
    private Long novelId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "kind", nullable = false, length = 10)
    private String kind;

    @Column(name = "chapter_no", nullable = false)
    private int chapterNo;

    @Column(name = "episode_key", length = 40)
    private String episodeKey;

    @Column(name = "door")
    private Integer door;

    @Column(name = "who_key", length = 40)
    private String whoKey;

    @Column(name = "place_key", length = 40)
    private String placeKey;

    @Column(name = "time_key", length = 10)
    private String timeKey;

    @Column(name = "wish", length = 300)
    private String wish;

    /** 누구로, 얼마나 나서며 들어갔는가({@code NovelDocs.Role}). NULL이면 작품에 적힌 '나'로 주연이다. */
    @Column(name = "role_json", columnDefinition = "TEXT")
    private String roleJson;

    @Column(name = "status", nullable = false, length = 10)
    private String status;

    @Column(name = "turn", nullable = false)
    private int turn = 0;

    /** 이 에피소드의 물음에 답이 났는가. */
    @Column(name = "settled", nullable = false)
    private boolean settled = false;

    @Column(name = "messages_json", nullable = false, columnDefinition = "TEXT")
    private String messagesJson = "[]";

    @Column(name = "result_json", columnDefinition = "TEXT")
    private String resultJson;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }

    public static NovelScene episode(Novel n, int chapterNo, String episodeKey, Integer door, String who, String place, String time, String roleJson) {
        NovelScene s = base(n, EPISODE, chapterNo, who, place, time);
        s.episodeKey = episodeKey;
        s.door = door;
        s.roleJson = roleJson;
        return s;
    }

    public static NovelScene side(Novel n, int afterChapter, String who, String place, String time, String wish, String roleJson) {
        NovelScene s = base(n, SIDE, afterChapter, who, place, time);
        s.wish = wish;
        s.roleJson = roleJson;
        return s;
    }

    private static NovelScene base(Novel n, String kind, int chapterNo, String who, String place, String time) {
        NovelScene s = new NovelScene();
        s.novelId = n.getId();
        s.userId = n.getUserId();
        s.kind = kind;
        s.chapterNo = chapterNo;
        s.whoKey = who;
        s.placeKey = place;
        s.timeKey = time;
        s.status = PLAYING;
        return s;
    }

    public NovelScene copyTo(Long newNovelId) {
        NovelScene s = new NovelScene();
        s.novelId = newNovelId;
        s.userId = userId;
        s.kind = kind;
        s.chapterNo = chapterNo;
        s.episodeKey = episodeKey;
        s.door = door;
        s.whoKey = whoKey;
        s.placeKey = placeKey;
        s.timeKey = timeKey;
        s.wish = wish;
        s.roleJson = roleJson;
        s.status = status;
        s.turn = turn;
        s.settled = settled;
        s.messagesJson = messagesJson;
        s.resultJson = resultJson;
        return s;
    }

    public boolean isEpisode() { return EPISODE.equals(kind); }
    public boolean isSide() { return SIDE.equals(kind); }
    public boolean isKept() { return KEPT.equals(status); }

    /** 한 턴을 적는다. 새 대사가 생기면 앞서 낸 결과는 무효다. */
    public void append(String messagesJson, boolean userTurn, boolean settled) {
        if (isKept()) throw new IllegalStateException("남긴 장면에는 더 쓸 수 없습니다: " + id);
        this.messagesJson = messagesJson;
        if (userTurn) this.turn++;
        this.settled = settled;
        this.resultJson = null;
    }

    public void result(String resultJson) { this.resultJson = resultJson; }

    public void keep() {
        if (resultJson == null) throw new IllegalStateException("결과가 없는 장면은 남길 수 없습니다: " + id);
        this.status = KEPT;
    }
}
