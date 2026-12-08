#!/usr/bin/env bash
# Run against a disposable PostgreSQL instance, never the application database.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
container="paaweb-independent-boards-test-$$"
trap 'docker stop "$container" >/dev/null 2>&1 || true' EXIT
docker run --rm -d --name "$container" -e POSTGRES_PASSWORD=test-only -e POSTGRES_DB=boards postgres:15-alpine >/dev/null
for attempt in {1..30}; do
    if docker exec "$container" pg_isready -h 127.0.0.1 -U postgres -d boards >/dev/null 2>&1; then
        break
    fi
    sleep 1
done
sql() {
    docker exec -i "$container" psql -X -U postgres -d boards -v ON_ERROR_STOP=1 "$@"
}

sql <<'SQL'
CREATE TABLE event (event_id BIGINT PRIMARY KEY, name VARCHAR(200) NOT NULL,
    is_external_open BOOLEAN, is_unfrozen BOOLEAN, actual_start_time TIMESTAMP,
    actual_end_time TIMESTAMP, freeze_time TIMESTAMP, medal_config TEXT);
CREATE TABLE event_problem (relation_id BIGINT PRIMARY KEY, event_id BIGINT NOT NULL REFERENCES event,
    display_id VARCHAR(10), problem VARCHAR(200), score INTEGER);
CREATE TABLE submit_record (submit_record_id BIGINT PRIMARY KEY, event_id BIGINT NOT NULL REFERENCES event,
    rid VARCHAR(200), code_content TEXT, result VARCHAR(20), score INTEGER, submit_time TIMESTAMP);
CREATE TABLE signup_personal (signup_id BIGINT PRIMARY KEY, event_id BIGINT NOT NULL REFERENCES event);

INSERT INTO event VALUES
    (7, '现有赛事', true, false, '2026-10-01 10:00:00', '2026-10-01 15:00:00', '2026-10-01 14:00:00', '{"gold":1}'),
    (42, '其他赛事', false, true, NULL, NULL, NULL, NULL);
INSERT INTO event_problem VALUES (11, 7, 'A', '原题目', 100);
INSERT INTO submit_record VALUES (101, 7, 'same-rid', 'legacy-source', 'Accepted', 100, '2026-10-01 11:00:00');
INSERT INTO signup_personal VALUES (300, 7);
SQL
sql < "$root/SQL/migration_multiple_external_boards.sql"
sql < "$root/SQL/migration_external_board_practice_url.sql"
sql -c "UPDATE external_board SET name='原有决赛', practice_url='https://practice.example.org/legacy' WHERE board_id=7;"
sql < "$root/SQL/migration_independent_external_boards.sql"

sql <<'SQL'
CREATE FUNCTION pg_temp.expect_failure(statement TEXT, expected_state TEXT)
RETURNS VOID LANGUAGE plpgsql AS $$
BEGIN
    EXECUTE statement;
    RAISE EXCEPTION 'Invalid change succeeded: %', statement;
EXCEPTION WHEN OTHERS THEN
    IF SQLSTATE = expected_state THEN
        RETURN;
    END IF;
    RAISE;
END;
$$;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM external_board WHERE board_id=7 AND event_id=7
        AND name='原有决赛' AND type IS NULL AND is_team IS NULL AND is_external_open AND medal_config='{"gold":1}'
        AND practice_url='https://practice.example.org/legacy')
        OR NOT EXISTS (SELECT 1 FROM event_problem WHERE relation_id=11 AND board_id=7 AND event_id=7 AND problem='原题目')
        OR NOT EXISTS (SELECT 1 FROM submit_record WHERE submit_record_id=101 AND board_id=7
            AND event_id=7 AND rid='same-rid' AND code_content='legacy-source')
        OR NOT EXISTS (SELECT 1 FROM signup_personal WHERE signup_id=300 AND event_id=7) THEN
        RAISE EXCEPTION 'Migration changed pre-existing board, problem, submission or registration';
    END IF;
    IF (SELECT count(*) FROM pg_constraint
        WHERE conname IN ('fk_event_problem_board_id', 'fk_submit_record_board_id') AND convalidated) <> 2 THEN
        RAISE EXCEPTION 'Direct board foreign keys were not validated';
    END IF;
END $$;

INSERT INTO external_board (name, event_id) VALUES ('另一个关联场次', 7);
INSERT INTO external_board (name, type, is_team) VALUES ('独立外榜', 'XCPC', 1);
SELECT pg_temp.expect_failure(
    $$INSERT INTO external_board (name, is_team) VALUES ('缺少赛制', 0)$$, '23514');
SELECT pg_temp.expect_failure(
    $$INSERT INTO external_board (name, type) VALUES ('缺少参赛方式', 'XCPC')$$, '23514');
SELECT pg_temp.expect_failure(
    $$INSERT INTO external_board (name, type, is_team) VALUES ('非法赛制', 'IMPOSSIBLE', 0)$$, '23514');
SELECT pg_temp.expect_failure(
    $$INSERT INTO external_board (name, type, is_team) VALUES ('非法参赛方式', 'XCPC', 2)$$, '23514');
SELECT pg_temp.expect_failure(
    $$INSERT INTO external_board (name, event_id, type, is_team) VALUES ('关联后重复设置赛制', 7, 'XCPC', 1)$$, '23514');

INSERT INTO event_problem (relation_id, board_id, display_id, problem, score)
SELECT 20, board_id, 'A', '独立题目', 100 FROM external_board WHERE name='独立外榜';
INSERT INTO submit_record (submit_record_id, board_id, rid, code_content)
SELECT 120, board_id, 'same-rid', 'standalone-source' FROM external_board WHERE name='独立外榜';

SELECT pg_temp.expect_failure(
    $$INSERT INTO event_problem (relation_id, board_id, display_id) VALUES (21, 7, 'B')$$, '23503');
SELECT pg_temp.expect_failure(
    $$INSERT INTO submit_record (submit_record_id, board_id, rid) VALUES (121, 7, 'missing-event')$$, '23503');
SELECT pg_temp.expect_failure(
    $$INSERT INTO event_problem (relation_id, board_id, event_id, display_id)
        SELECT 21, board_id, 7, 'B' FROM external_board WHERE name='独立外榜'$$, '23503');
SELECT pg_temp.expect_failure(
    $$INSERT INTO submit_record (submit_record_id, board_id, event_id, rid)
        SELECT 121, board_id, 7, 'wrong-event' FROM external_board WHERE name='独立外榜'$$, '23503');
SELECT pg_temp.expect_failure(
    $$INSERT INTO submit_record (submit_record_id, board_id, event_id, rid) VALUES (121, 7, 42, 'wrong-event')$$, '23503');
SELECT pg_temp.expect_failure(
    $$INSERT INTO event_problem (relation_id, board_id, display_id) VALUES (21, 999, 'B')$$, '23503');
SELECT pg_temp.expect_failure(
    $$INSERT INTO submit_record (submit_record_id, board_id, rid) VALUES (121, 999, 'missing-board')$$, '23503');
SELECT pg_temp.expect_failure(
    $$INSERT INTO submit_record (submit_record_id, board_id, rid)
        SELECT 121, board_id, 'same-rid' FROM external_board WHERE name='独立外榜'$$, '23505');
SELECT pg_temp.expect_failure(
    $$UPDATE event_problem SET board_id=7 WHERE relation_id=20$$, '23503');
SELECT pg_temp.expect_failure(
    $$UPDATE submit_record SET event_id=NULL WHERE submit_record_id=101$$, '23503');
SELECT pg_temp.expect_failure(
    $$UPDATE external_board SET event_id=7, type=NULL, is_team=NULL WHERE name='独立外榜'$$, '23514');
UPDATE external_board SET event_id = event_id, practice_url = 'https://practice.example.org' WHERE name='独立外榜';
SQL

sql < "$root/SQL/migration_independent_external_boards.sql"

sql <<'SQL'
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM external_board b JOIN event_problem p USING (board_id)
        JOIN submit_record s USING (board_id) WHERE b.name='独立外榜' AND b.board_id>42
        AND b.event_id IS NULL AND b.type='XCPC' AND b.is_team=1 AND b.practice_url='https://practice.example.org'
        AND p.relation_id=20 AND p.event_id IS NULL
        AND s.submit_record_id=120 AND s.event_id IS NULL AND s.rid='same-rid')
        THEN RAISE EXCEPTION 'Rerun changed independent board data';
    END IF;
END $$;
DELETE FROM external_board WHERE name='独立外榜';
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM event_problem WHERE relation_id=20)
        OR EXISTS (SELECT 1 FROM submit_record WHERE submit_record_id=120)
        OR NOT EXISTS (SELECT 1 FROM event_problem WHERE relation_id=11)
        OR NOT EXISTS (SELECT 1 FROM submit_record WHERE submit_record_id=101)
        THEN RAISE EXCEPTION 'Independent board deletion has an incorrect cascade';
    END IF;
END $$;
DELETE FROM external_board WHERE board_id=7;
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM event_problem WHERE relation_id=11)
        OR EXISTS (SELECT 1 FROM submit_record WHERE submit_record_id=101)
        OR NOT EXISTS (SELECT 1 FROM external_board WHERE name='另一个关联场次' AND event_id=7)
        OR NOT EXISTS (SELECT 1 FROM event WHERE event_id=7)
        OR NOT EXISTS (SELECT 1 FROM signup_personal WHERE signup_id=300 AND event_id=7)
        THEN RAISE EXCEPTION 'Linked board deletion changed another linked board, event or registration';
    END IF;
END $$;
SQL
printf '%s\n' 'PostgreSQL verified independent and linked boards, legacy preservation, association integrity, reruns and scoped cascade deletion.'
