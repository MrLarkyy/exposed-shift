-- shift:no-transaction
CREATE UNIQUE INDEX CONCURRENTLY pg_dups_id ON pg_dups (id);
