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
    fun `scan leaves a stored program without DELIMITER in pieces`() {
        assertEquals(2, MysqlStatementSplitter.scan("CREATE PROCEDURE p() BEGIN SELECT 1; END").size)
    }

    @Test
    fun `an unterminated string or comment runs to the end without an error`() {
        assertEquals(listOf("SELECT 'open; string"), texts("SELECT 'open; string"))
        assertEquals(listOf("SELECT 1 /* open; comment"), texts("SELECT 1 /* open; comment"))
    }

    private val procedure = "CREATE PROCEDURE p()\nBEGIN\n  SELECT 'a;//b';\n  SELECT 2;\nEND"

    @Test
    fun `a procedure under DELIMITER is one statement and the script is always split`() {
        val script = "CREATE TABLE a (id INT);\nDELIMITER //\n$procedure//\nDELIMITER ;\nCALL p();\nSELECT 1;"
        val pieces = checkNotNull(MysqlStatementSplitter.split(script))
        assertEquals(listOf("CREATE TABLE a (id INT)", procedure, "CALL p()", "SELECT 1"), pieces.map { it.text })
        val starts = listOf("CREATE TABLE a", "CREATE PROCEDURE", "CALL p()", "SELECT 1")
        assertEquals(starts.map { script.indexOf(it) }, pieces.map { it.start })
        assertEquals(listOf(1, 3, 9, 10), pieces.map { ScriptLines.lineOf(script, it.start) })
    }

    @Test
    fun `the mysqldump form with executable comments is one statement`() {
        val body = "/*!50003 CREATE*/ /*!50020 DEFINER=`root`@`%`*/ /*!50003 PROCEDURE p() BEGIN SELECT 1; END */"
        assertEquals(listOf(body), texts("DELIMITER ;;\n$body;;\nDELIMITER ;\n"))
    }

    @Test
    fun `the delimiter inside a string, a name or a comment does not split`() {
        val script =
            "DELIMITER //\nSELECT '//', \"//\", `//`; # //\n-- //\n/* // */ /*! // */ 1//\nSELECT 2//"
        assertEquals(
            listOf("SELECT '//', \"//\", `//`; # //\n-- //\n/* // */ /*! // */ 1", "SELECT 2"),
            texts(script),
        )
    }

    @Test
    fun `a semicolon is text under another delimiter and splits again after DELIMITER semicolon`() {
        val script = "DELIMITER $$\nSELECT 1; SELECT 2$$ SELECT 3$$\nDELIMITER ;\nSELECT 4;"
        assertEquals(listOf("SELECT 1; SELECT 2", "SELECT 3", "SELECT 4"), texts(script))
    }

    @Test
    fun `the command is case insensitive, may be indented and takes the rest of the line`() {
        assertEquals(listOf("SELECT 1", "SELECT 2"), texts("  \t delimiter   \$\$  \nSELECT 1\$\$\nDeLiMiTeR ;\nSELECT 2;"))
    }

    @Test
    fun `the word at a statement start that is not the command is refused before anything runs`() {
        val scripts =
            listOf(
                "DELIMITER //\nSELECT 1// DELIMITER ;\nSELECT 2;",
                "SELECT 1; DELIMITER //\nSELECT 2//",
                "DELIMITER |\nSELECT 1|DELIMITER ;\nSELECT 2;",
                "SELECT 1;\nDELIMITER;\nSELECT 2;",
                "SELECT 1;\nDELIMITER",
            )
        for (script in scripts) lineOfError(script)
        assertEquals(2, lineOfError("SELECT 1;\nDELIMITER;\nSELECT 2;").first)
        assertEquals(2, lineOfError("SELECT 1;\nSELECT 2; DELIMITER //").first)
    }

    @Test
    fun `the command line ends at a line feed and a lone carriage return in it is refused`() {
        assertEquals(listOf("SELECT 1"), texts("DELIMITER //\r\nSELECT 1//\r\n"))
        assertEquals(1, lineOfError("DELIMITER //\r-- note\rSELECT 1//").first)
        assertEquals(1, lineOfError("DELIMITER //\r#x\n").first)
        assertEquals(listOf("SELECT 1"), texts("DELIMITER //\nSELECT 1//\r"))
    }

    @Test
    fun `a delimiter that would cut every comment is refused`() {
        for (argument in listOf("/", "-")) {
            val (line, message) = lineOfError("SELECT 1;\nDELIMITER $argument\nSELECT 2$argument")
            assertEquals(2, line)
            assertTrue(argument in message, message)
        }
        assertEquals(listOf("SELECT 1"), texts("DELIMITER //\nSELECT 1//"))
    }

    @Test
    fun `a star slash inside a string in an executable comment does not end it`() {
        val body = "/*!50003 CREATE TRIGGER t BEFORE INSERT ON a FOR EACH ROW SET NEW.x = '*/'; SELECT 1 */"
        assertEquals(listOf(body), texts("DELIMITER ;;\n$body;;\nDELIMITER ;\n"))
        val plain = "SELECT 1 /* '*/ , 2"
        assertEquals(listOf("SELECT 1 /* '*/ , 2"), texts("DELIMITER //\n$plain//"))
    }

    @Test
    fun `a star slash inside a string in an executable comment does not end it without DELIMITER`() {
        assertEquals(
            listOf("SELECT /*!50000 '*/;' */ 1", "SELECT 2"),
            texts("SELECT /*!50000 '*/;' */ 1;\nSELECT 2;"),
        )
    }

    @Test
    fun `an unterminated string inside an executable comment in a DELIMITER file is an error at the quote`() {
        assertEquals(5, lineOfError("DELIMITER //\n\nSELECT 1//\n/*!50000\nSELECT 'open */ 2").first)
    }

    @Test
    fun `the word is text when a statement is pending, inside a string or comment or in mid line`() {
        assertEquals(listOf("SELECT a,\ndelimiter INT FROM t"), texts("SELECT a,\ndelimiter INT FROM t;"))
        assertEquals(listOf("SELECT 'x\nDELIMITER //\n'"), texts("SELECT 'x\nDELIMITER //\n';"))
        assertEquals(listOf("SELECT 1 /*\nDELIMITER //\n*/"), texts("SELECT 1 /*\nDELIMITER //\n*/;"))
        assertEquals(listOf("DELIMITER2 x"), texts("DELIMITER2 x;"))
    }

    @Test
    fun `a last statement without a delimiter runs and a custom delimiter may stay active at the end`() {
        assertEquals(listOf("SELECT 1", "SELECT 2"), texts("DELIMITER //\nSELECT 1//\nSELECT 2"))
        assertEquals(listOf("SELECT 1"), texts("DELIMITER //\nSELECT 1//\n"))
        assertEquals(emptyList(), texts("DELIMITER //\n"))
    }

    @Test
    fun `lines count LF, CRLF and a lone CR`() {
        for (eol in listOf("\n", "\r\n", "\r")) {
            val script = listOf("SELECT 1;", "DELIMITER //", "SELECT 2//", "", "SELECT 3//", "DELIMITER", "").joinToString(eol)
            val error = assertFailsWith<ScriptSyntaxException> { MysqlStatementSplitter.split(script) }
            // A lone CR ends no command line, so the first command is the refused one.
            val expected = if (eol == "\r") 2 else 6
            assertEquals(expected, error.line, eol.replace("\r", "CR").replace("\n", "LF"))
        }
    }

    private fun lineOfError(script: String): Pair<Int, String> {
        val error = assertFailsWith<ScriptSyntaxException> { MysqlStatementSplitter.split(script) }
        assertTrue(error.message.orEmpty().startsWith("line ${error.line}: "), error.message)
        assertTrue(error.message.orEmpty().none { it < ' ' }, "no raw control characters")
        return error.line to error.message.orEmpty()
    }

    @Test
    fun `a malformed DELIMITER command is a located error`() {
        val head = "SELECT 1;\nSELECT 2;\n"
        val blanksAndLength = listOf("", "   ", "a b", "////////////////")
        val characters = listOf("\\\\", "'", "\"", "`", "#", "--", "/*", "a", "1", "/a/", "//\u0001")
        for (argument in blanksAndLength + characters) {
            assertEquals(3, lineOfError("${head}DELIMITER $argument\nSELECT 3;").first, "argument [$argument]")
        }
        assertEquals(3, lineOfError("${head}DELIMITER").first)
        assertEquals(1, lineOfError("DELIMITER ////////////////").first)
    }

    @Test
    fun `a delimiter of fifteen characters is accepted`() {
        assertEquals(listOf("SELECT 1"), texts("DELIMITER ///////////////\nSELECT 1///////////////"))
    }

    @Test
    fun `an untrusted delimiter is shown escaped and cut in the message`() {
        val (_, message) = lineOfError("DELIMITER \"" + "x".repeat(500))
        assertTrue(message.length < 400, message)
    }

    @Test
    fun `an unterminated string, name or comment in a DELIMITER file is an error at its opener`() {
        for (tail in listOf("SELECT 'open;\nmore", "SELECT \"open", "SELECT `open", "SELECT 1 /* open", "/*! open", "SELECT 'a\\")) {
            val script = "DELIMITER //\n\n$tail"
            assertEquals(3, lineOfError(script).first, tail)
        }
    }

    @Test
    fun `a DELIMITER word inside an unterminated string is text, so the lenient lexing stays`() {
        assertEquals(listOf("SELECT 'open\nDELIMITER //"), texts("SELECT 'open\nDELIMITER //\n"))
    }

    @Test
    fun `more than the limit of pieces is an error at the first piece over it`() {
        val limit = MysqlStatementSplitter.MAX_SCRIPT_STATEMENTS
        val script = StringBuilder("DELIMITER //\n")
        repeat(limit - 1) { script.append("S//\n") }
        assertEquals(limit - 1, checkNotNull(MysqlStatementSplitter.split(script.toString())).size)
        script.append("S//\n")
        assertEquals(limit + 1, lineOfError(script.toString()).first)
    }

    @Test
    fun `a file without the command is not limited by the count`() {
        val script = "S;".repeat(MysqlStatementSplitter.MAX_SCRIPT_STATEMENTS + 1)
        assertEquals(MysqlStatementSplitter.MAX_SCRIPT_STATEMENTS + 1, checkNotNull(MysqlStatementSplitter.split(script)).size)
    }
}
