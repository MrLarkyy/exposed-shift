-- Index outside a transaction.
-- shift:no-transaction
CREATE INDEX plain_id ON plain (id);
