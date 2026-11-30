-- [프롬프트 실험실 1단계 · docs/67 §3] 버전 이력 + 실행 기록(메타). 멱등(IF NOT EXISTS) — 운영은 ddl-auto 기록이 있어도 이 파일이 정본.
-- prompt_lab_versions: 저장·되돌리기·해제마다 1행(불변). 라이브 = 모드별 최대 version_no 행. kind=CLEAR면 config_json NULL(= 운영 코드 경로).
--   config_json은 서버 기본 구성 대비 오버라이드만 담는다(코드를 포크하지 않는다). base_hashes_json = 저장 시점 블록별 기본값 해시.
-- prompt_lab_runs: 턴 메타(라이브)와 어드민 시험 호출(TEST — request_body는 TEST만). enum 성격 컬럼은 CHECK 없이 문자열(앱 검증).
CREATE TABLE IF NOT EXISTS prompt_lab_versions (
    id BIGSERIAL PRIMARY KEY,
    mode VARCHAR(20) NOT NULL,
    version_no INTEGER NOT NULL,
    kind VARCHAR(10) NOT NULL,
    config_json TEXT,
    base_hashes_json TEXT,
    saved_by VARCHAR(100) NOT NULL,
    reason TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT uk_prompt_lab_versions_mode_no UNIQUE (mode, version_no)
);

CREATE TABLE IF NOT EXISTS prompt_lab_runs (
    id BIGSERIAL PRIMARY KEY,
    created_at TIMESTAMP NOT NULL,
    mode VARCHAR(20) NOT NULL,
    slot VARCHAR(20) NOT NULL,
    version_no INTEGER,
    kind VARCHAR(8) NOT NULL,
    provider VARCHAR(20),
    request_model VARCHAR(100),
    response_model VARCHAR(100),
    fallback_used BOOLEAN NOT NULL DEFAULT FALSE,
    fallback_reason VARCHAR(80),
    input_tokens INTEGER,
    output_tokens INTEGER,
    cached_tokens INTEGER,
    latency_ms BIGINT,
    stop_reason VARCHAR(40),
    success BOOLEAN NOT NULL DEFAULT FALSE,
    error_kind VARCHAR(40),
    request_body TEXT,
    -- [3단계] 실행 식별 키 — 극장 배치 "room:{id}/a{막}/c{챕터}/b{배치}"(생성 시점 기록, 캐시 HIT 서빙은 기록 안 함). 채팅 턴은 NULL.
    run_key VARCHAR(120)
);
-- 테이블이 3단계 이전 정의로 이미 있으면(개발 DB·ddl-auto) 열만 더한다 — 멱등.
ALTER TABLE prompt_lab_runs ADD COLUMN IF NOT EXISTS run_key VARCHAR(120);
CREATE INDEX IF NOT EXISTS idx_prompt_lab_runs_mode_version ON prompt_lab_runs(mode, version_no, slot, created_at);
-- 14일 삭제 잡(1c)이 created_at 범위로 지운다.
CREATE INDEX IF NOT EXISTS idx_prompt_lab_runs_created ON prompt_lab_runs(created_at);

-- [1단계 수리 · 리뷰 하-11] 지표 집계(aggregate)는 slot 조건 없이 (mode, version_no, kind, created_at) 범위로 읽는다.
CREATE INDEX IF NOT EXISTS idx_prompt_lab_runs_mode_ver_kind_created ON prompt_lab_runs(mode, version_no, kind, created_at);
