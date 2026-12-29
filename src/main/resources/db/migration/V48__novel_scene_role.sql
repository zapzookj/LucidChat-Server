-- [docs/76 10절] 장면마다 누구로(페르소나·등장인물), 얼마나 나서며(주연·조연·엑스트라) 들어갔는지 적는다.
-- NULL = 작품에 적힌 '나'로 주연(옛 장면). 되돌리기: ALTER TABLE novel_scenes DROP COLUMN IF EXISTS role_json;
ALTER TABLE novel_scenes ADD COLUMN IF NOT EXISTS role_json TEXT;
