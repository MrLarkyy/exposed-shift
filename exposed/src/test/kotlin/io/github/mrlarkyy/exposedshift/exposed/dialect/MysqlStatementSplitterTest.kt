package io.github.mrlarkyy.exposedshift.exposed.dialect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MysqlStatementSplitterTest {
    private fun texts(script: String): List<String> = checkNotNull(MysqlStatementSplitter.split(script)).map { it.text }

    @Test
    fun `statements are split at a semicolon and a missing last semicolon is accepted`() {
        assertEquals(
            listOf("CREATE TABLE a (id INT)", "INSERT INTO a VALUES (1)"),
            texts("CREATE TABLE a (id INT);\nINSERT INTO a VALUES (1)"),
        )
        assertEquals(listOf("SELECT 1"), texts("\n SELECT 1 ;; \n"))
        assertEquals(emptyList(), texts("-- nothing\n/* here */"))
    }

    @Test
    fun `a semicolon in a string or a quoted name does not end a statement`() {
        assertEquals(listOf("INSERT INTO t VALUES ('a;b', \"c;d\", `e;f`)"), texts("INSERT INTO t VALUES ('a;b', \"c;d\", `e;f`);"))
        assertEquals(listOf("SELECT 'it''s; fine'", "SELECT 2"), texts("SELECT 'it''s; fine'; SELECT 2;"))
        assertEquals(listOf("SELECT 'a\\';b'", "SELECT 2"), texts("SELECT 'a\\';b'; SELECT 2;"))
    }

    @Test
    fun `a semicolon in a comment does not end a statement`() {
        val script = "-- a; b\nSELECT 1; # c; d\n/* e; f */ SELECT 2 -- g; h\n;"
        assertEquals(listOf("SELECT 1", "SELECT 2 -- g; h"), texts(script))
    }

    @Test
    fun `a double dash is a comment only before a space`() {
        assertEquals(listOf("SELECT 5--2", "SELECT 1"), texts("SELECT 5--2; SELECT 1;"))
    }

    @Test
    fun `an executable comment belongs to its statement`() {
        assertEquals(
            listOf("/*!40101 SET @a = 1 */", "SELECT /*!50000 1 */ + 1"),
            texts("/*!40101 SET @a = 1 */;\nSELECT /*!50000 1 */ + 1;"),
        )
        assertEquals(listOf("/*M!100100 SET @a = 1 */"), texts("/*M!100100 SET @a = 1 */;"))
    }

    @Test
    fun `the start of a statement is the offset of its first token`() {
        val script = "-- c\nSELECT 1;\n\n  SELECT 2;"
        assertEquals(listOf(5, script.indexOf("SELECT 2")), checkNotNull(MysqlStatementSplitter.split(script)).map { it.start })
    }

    @Test
    fun `a script that creates a stored program is not split`() {
        for (head in listOf(
            "CREATE PROCEDURE p() BEGIN SELECT 1; END",
            "create  function f() returns int return 1",
            "CREATE DEFINER=`root`@`%` TRIGGER t BEFORE INSERT ON a FOR EACH ROW SET NEW.id = 1",
            "CREATE OR REPLACE PROCEDURE p() BEGIN SELECT 1; END",
            "CREATE EVENT e ON SCHEDULE EVERY 1 DAY DO SELECT 1",
            "BEGIN NOT ATOMIC IF 1 THEN SELECT 1; END IF; END",
            "create package p as function f return int; end",
            "CREATE OR REPLACE PACKAGE BODY p AS BEGIN SELECT 1; END",
            "ALTER EVENT e DO BEGIN SELECT 1; END",
            "IF @x THEN CREATE TABLE t1 (a INT); ELSE CREATE TABLE t2 (a INT); END IF",
            "CASE WHEN @x THEN SELECT 1; ELSE SELECT 2; END CASE",
            "lbl: BEGIN NOT ATOMIC SELECT 1; END lbl",
            "loop_1 : LOOP SELECT 1; LEAVE loop_1; END LOOP",
            "WHILE @x < 3 DO SET @x = @x + 1; END WHILE",
            "REPEAT SET @x = @x + 1; UNTIL @x > 3 END REPEAT",
            "CREATE DEFINER=`app user`@`%` PROCEDURE p() BEGIN SELECT 1; END",
            "CREATE DEFINER = 'app user'@'localhost' FUNCTION f() RETURNS int RETURN 1",
            "CREATE DEFINER=CURRENT_USER() TRIGGER t BEFORE INSERT ON a FOR EACH ROW SET NEW.id = 1",
            "/*!50003 CREATE*/ /*!50017 DEFINER=`root`@`%`*/ /*!50003 TRIGGER t BEFORE INSERT ON a FOR EACH ROW SET NEW.id = 1 */",
        )) {
            assertNull(MysqlStatementSplitter.split("CREATE TABLE a (id INT);\n$head;"), head)
        }
    }

    @Test
    fun `a table whose name starts like a stored program is split`() {
        assertEquals(2, texts("CREATE TABLE functions (id INT); CREATE TABLE events (id INT);").size)
        assertEquals(1, texts("INSERT INTO t VALUES ('CREATE PROCEDURE');").size)
        assertEquals(3, texts("BEGIN; INSERT INTO t VALUES (1); COMMIT;").size)
        assertEquals(2, texts("CREATE DEFINER=root@localhost SQL SECURITY DEFINER VIEW v AS SELECT 1; ALTER TABLE t ADD c INT;").size)
    }

    @Test
    fun `the delimiter command is refused with a hint`() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                MysqlStatementSplitter.split(
                    "DELIMITER ;;\nCREATE PROCEDURE p() BEGIN SELECT 1; END;;",
                )
            }
        assertTrue("DELIMITER" in error.message.orEmpty(), error.message)
    }

    @Test
    fun `scan leaves a stored program in pieces and never refuses`() {
        assertEquals(2, MysqlStatementSplitter.scan("CREATE PROCEDURE p() BEGIN SELECT 1; END").size)
        assertEquals(2, MysqlStatementSplitter.scan("DELIMITER ;;\nSELECT 1;").size)
    }

    @Test
    fun `an unterminated string or comment runs to the end without an error`() {
        assertEquals(listOf("SELECT 'open; string"), texts("SELECT 'open; string"))
        assertEquals(listOf("SELECT 1 /* open; comment"), texts("SELECT 1 /* open; comment"))
    }
}
