-- 仅在独立向量库执行。旧 vector_store 只读，不改列、不删除数据。
CREATE EXTENSION IF NOT EXISTS vector;
CREATE TABLE IF NOT EXISTS recipe_watermark (
 dish_id bigint PRIMARY KEY, revision bigint NOT NULL, digest char(64) NOT NULL,
 space_id varchar(128) NOT NULL, chunk_count integer NOT NULL
);
CREATE TABLE IF NOT EXISTS recipe_chunk (
 dish_id bigint NOT NULL, chunk_id text NOT NULL, revision bigint NOT NULL,
 space_id varchar(128) NOT NULL, family_id bigint, difficulty integer, minutes integer,
 input_hash char(64) NOT NULL, embedding vector(768) NOT NULL,
 PRIMARY KEY(dish_id,chunk_id)
);
CREATE INDEX IF NOT EXISTS recipe_scope ON recipe_chunk(space_id, family_id, dish_id);

-- 旧记录授权版本保持空值，须经核实后逐菜替换。
ALTER TABLE recipe_watermark ADD COLUMN IF NOT EXISTS family_id bigint;
ALTER TABLE recipe_watermark ADD COLUMN IF NOT EXISTS auth_version bigint;
ALTER TABLE recipe_chunk ADD COLUMN IF NOT EXISTS auth_version bigint;
CREATE INDEX IF NOT EXISTS recipe_scope_v2 ON recipe_chunk(space_id,family_id,auth_version,dish_id);
