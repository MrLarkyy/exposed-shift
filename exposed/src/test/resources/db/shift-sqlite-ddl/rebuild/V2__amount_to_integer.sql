CREATE TABLE ledger_new (id INTEGER PRIMARY KEY, amount INTEGER NOT NULL);
INSERT INTO ledger_new (id, amount) SELECT id, CAST(amount AS INTEGER) FROM ledger;
DROP TABLE ledger;
ALTER TABLE ledger_new RENAME TO ledger;
