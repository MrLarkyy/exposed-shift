-- shift:no-transaction
CREATE TABLE pg_two (id INT NOT NULL);
CREATE INDEX CONCURRENTLY pg_two_id ON pg_two (id);
