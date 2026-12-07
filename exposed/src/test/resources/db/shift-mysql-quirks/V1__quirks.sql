-- a comment; with a semicolon
CREATE TABLE quirks (id INT PRIMARY KEY, note VARCHAR(100));
INSERT INTO quirks VALUES (1, 'a;b'), (2, 'it''s'), (3, 'back\\slash;'); # a comment; too
/*!40101 SET @shift_quirk = 1 */;
INSERT INTO quirks VALUES (4, "dq;x"); -- end; of the file
