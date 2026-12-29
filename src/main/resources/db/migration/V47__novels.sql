-- [docs/76] 이야기 — 소설 한 편(novels)과 그 안에서 함께한 장면(novel_scenes).
-- 기존 테이블을 건드리지 않는다. 되돌리기: DROP TABLE IF EXISTS novel_scenes; DROP TABLE IF EXISTS novels;
-- 상태 값은 일반 VARCHAR(값 목록 CHECK 없음) — 허용 값은 엔티티 상수가 정한다.

CREATE TABLE IF NOT EXISTS novels (
    id           BIGSERIAL PRIMARY KEY,
    version      BIGINT       NOT NULL DEFAULT 0,
    user_id      BIGINT       NOT NULL,
    title        VARCHAR(100) NOT NULL,
    status       VARCHAR(20)  NOT NULL,
    open_no      INTEGER      NOT NULL DEFAULT 1,
    made         INTEGER      NOT NULL DEFAULT 0,
    total        INTEGER      NOT NULL DEFAULT 0,
    setup_json   TEXT         NOT NULL,
    plan_json    TEXT,
    state_json   TEXT,
    error        VARCHAR(200),
    job_id       VARCHAR(40),
    job_at       TIMESTAMP,
    energy_free  INTEGER      NOT NULL DEFAULT 0,
    energy_paid  INTEGER      NOT NULL DEFAULT 0,
    created_at   TIMESTAMP    NOT NULL DEFAULT now(),
    updated_at   TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_novels_user ON novels (user_id, updated_at);

CREATE TABLE IF NOT EXISTS novel_scenes (
    id            BIGSERIAL PRIMARY KEY,
    version       BIGINT      NOT NULL DEFAULT 0,
    novel_id      BIGINT      NOT NULL REFERENCES novels (id) ON DELETE CASCADE,
    user_id       BIGINT      NOT NULL,
    kind          VARCHAR(10) NOT NULL,
    chapter_no    INTEGER     NOT NULL,
    episode_key   VARCHAR(40),
    door          INTEGER,
    who_key       VARCHAR(40),
    place_key     VARCHAR(40),
    time_key      VARCHAR(10),
    wish          VARCHAR(300),
    status        VARCHAR(10) NOT NULL,
    turn          INTEGER     NOT NULL DEFAULT 0,
    settled       BOOLEAN     NOT NULL DEFAULT FALSE,
    messages_json TEXT        NOT NULL,
    result_json   TEXT,
    created_at    TIMESTAMP   NOT NULL DEFAULT now(),
    updated_at    TIMESTAMP   NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_novel_scenes_novel ON novel_scenes (novel_id, chapter_no);
