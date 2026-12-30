-- [LLM 라우팅 · docs/74] 호출 지점별 1~3순위 경로 설정 이력. 저장·되돌리기·비우기마다 1행(불변). 라이브 = 최대 version_no 행.
-- config_json = {"routes":{"FREE.NORMAL":[{"provider":"CLAUDE","model":"..."}, ...]}} — 없는 호출 지점은 코드 경로.
-- 되돌리기(스키마): 코드를 먼저 되돌린 뒤 DROP TABLE llm_route_versions; + flyway_schema_history의 이 버전 행 삭제(다른 테이블이 참조하지 않는다).
--   ⚠ 운영은 ddl-auto=validate — 이 코드가 떠 있는 채로 테이블만 지우면 엔티티 검증에서 기동이 실패한다.
CREATE TABLE IF NOT EXISTS llm_route_versions (
    id BIGSERIAL PRIMARY KEY,
    version_no INTEGER NOT NULL,
    kind VARCHAR(10) NOT NULL,
    config_json TEXT NOT NULL,
    changed_points VARCHAR(500),
    saved_by VARCHAR(100) NOT NULL,
    reason TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT uk_llm_route_versions_no UNIQUE (version_no)
);
