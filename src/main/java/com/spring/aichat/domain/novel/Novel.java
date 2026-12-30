package com.spring.aichat.domain.novel;

import com.spring.aichat.domain.user.EnergySplit;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * [docs/76] 이야기 한 편. 본문은 JSON 세 덩이로 들고 있다.
 * setup = 세계·인물·장소·나 / plan = 설계도와 지금까지 쓴 장(쓴 장은 <b>고치지 않는다</b>. 부에 도착할 때마다 뒤에 붙는다) /
 * state = 장과 장 사이마다 다시 쓴 결과(flows), 내가 만든 장면, 결말. 지금 보이는 이야기는 plan 위에 flows를 덮어 계산한다({@code NovelBook}).
 *
 * <p>상태 값은 일반 문자열 컬럼이다(§2-7 — Hibernate enum CHECK 함정).
 */
@Getter
@NoArgsConstructor
@Entity
@Table(name = "novels", indexes = @Index(name = "idx_novels_user", columnList = "user_id, updated_at"))
public class Novel {

    public static final String MAKING = "MAKING";
    public static final String READY = "READY";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;   // 초기값을 주면 Spring Data가 새 엔티티를 merge해 id 없는 객체가 남는다

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "title", nullable = false, length = 100)
    private String title;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    /** 지금 열린 장(1부터). total + 1이면 완결. */
    @Column(name = "open_no", nullable = false)
    private int openNo = 1;

    /** 만드는 중 표시용 — 지금까지 온 걸음 수. */
    @Column(name = "made", nullable = false)
    private int made = 0;

    @Column(name = "total", nullable = false)
    private int total = 0;

    @Column(name = "setup_json", nullable = false, columnDefinition = "TEXT")
    private String setupJson;

    @Column(name = "plan_json", columnDefinition = "TEXT")
    private String planJson;

    @Column(name = "state_json", columnDefinition = "TEXT")
    private String stateJson;

    @Column(name = "error", length = 200)
    private String error;

    /** 이야기 짜기 작업 식별자 — 늦게 끝난 옛 작업이 새 작업의 결과를 덮지 않게 한다. */
    @Column(name = "job_id", length = 40)
    private String jobId;

    @Column(name = "job_at")
    private LocalDateTime jobAt;

    @Column(name = "energy_free", nullable = false)
    private int energyFree = 0;

    @Column(name = "energy_paid", nullable = false)
    private int energyPaid = 0;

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

    public static Novel create(Long userId, String title, int total, String setupJson) {
        Novel n = new Novel();
        n.userId = userId;
        n.title = title;
        n.total = total;
        n.setupJson = setupJson;
        n.status = MAKING;
        return n;
    }

    /** '남기고 다시 쓰기'의 보관본 — 장면은 호출부가 따로 베낀다. */
    public Novel copy(String newTitle) {
        Novel n = new Novel();
        n.userId = userId;
        n.title = newTitle;
        n.status = READY;
        n.openNo = openNo;
        n.made = made;
        n.total = total;
        n.setupJson = setupJson;
        n.planJson = planJson;
        n.stateJson = stateJson;
        return n;
    }

    public boolean isReady() { return READY.equals(status); }
    public boolean isFinished() { return openNo > total; }

    public void startMaking(String jobId, EnergySplit charge) {
        this.status = MAKING;
        this.made = 0;
        this.error = null;
        this.jobId = jobId;
        this.jobAt = LocalDateTime.now();
        this.energyFree = charge == null ? 0 : charge.fromFree();
        this.energyPaid = charge == null ? 0 : charge.fromPaid();
    }

    /** 처음부터 다시 쓸 때 — 예전 설정의 장 수로 멈춘 이야기도 지금 규격으로 쓴다. */
    public void setTotal(int total) { this.total = total; }

    public void progress(int made) { this.made = Math.min(made, total); }

    public void made(String title, String planJson, int total) {
        this.title = title;
        this.planJson = planJson;
        this.total = total;
        this.made = total;
        this.status = READY;
        this.openNo = 1;
        this.jobId = null;
        this.energyFree = 0;
        this.energyPaid = 0;
    }

    /** 실패로 표시하고 돌려줄 에너지를 낸다(두 번 불러도 한 번만 돌려준다). */
    public EnergySplit fail(String error) {
        this.status = FAILED;
        this.error = error != null && error.length() > 200 ? error.substring(0, 200) : error;
        this.jobId = null;
        EnergySplit back = new EnergySplit(energyFree, energyPaid);
        this.energyFree = 0;
        this.energyPaid = 0;
        return back;
    }

    public void setSetupJson(String setupJson) { this.setupJson = setupJson; }
    public void setPlan(String planJson) { this.planJson = planJson; }
    public void setState(String stateJson) { this.stateJson = stateJson; }
    public void moveTo(int openNo) { this.openNo = openNo; }
    public void rename(String title) { this.title = title; }
}
