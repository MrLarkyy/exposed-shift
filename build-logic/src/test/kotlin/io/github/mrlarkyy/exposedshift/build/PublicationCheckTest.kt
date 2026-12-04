package io.github.mrlarkyy.exposedshift.build

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PublicationCheckTest {
    private val expected = ExpectedPublication("io.github.mrlarkyy", "exposed-shift-exposed", "0.1.0")
    private val moduleJson =
        """{"component":{"group":"io.github.mrlarkyy","module":"exposed-shift-exposed","version":"0.1.0"},""" +
            """"variants":[{"name":"apiElements","dependencies":[""" +
            """{"group":"io.github.mrlarkyy","module":"exposed-shift-core","version":{"requires":"0.1.0"}}]}]}"""

    private fun pom(
        artifactId: String = "exposed-shift-exposed",
        description: String = "<description>Exposed integration</description>",
        license: String =
            "<licenses><license><name>Apache</name><url>https://example.org/license</url></license></licenses>",
        dependencies: String =
            """<dependency><groupId>io.github.mrlarkyy</groupId><artifactId>exposed-shift-core</artifactId>
               <version>0.1.0</version><scope>compile</scope></dependency>""",
        prolog: String = "",
        developers: String = "<developers><developer><id>dev</id></developer></developers>",
        scm: String =
            "<scm><url>https://example.org</url><connection>scm:git:a</connection><developerConnection>scm:git:b</developerConnection></scm>",
    ) = """$prolog<project xmlns="http://maven.apache.org/POM/4.0.0">
        <groupId>io.github.mrlarkyy</groupId><artifactId>$artifactId</artifactId><version>0.1.0</version>
        <name>$artifactId</name>$description<url>https://example.org</url>$license
        $developers
        $scm
        <dependencies>$dependencies</dependencies></project>"""

    private fun problems(
        pom: String = pom(),
        module: String = moduleJson,
    ) = PublicationCheck.problems(pom, module, expected)

    private fun assertOneProblem(
        fragment: String,
        found: List<String>,
    ) {
        assertEquals(1, found.size, "expected one problem containing '$fragment' but got $found")
        assertTrue(fragment in found.single(), "'$fragment' not in ${found.single()}")
    }

    @Test
    fun `a complete publication has no problems`() {
        assertEquals(emptyList(), problems())
    }

    @Test
    fun `a missing license is reported`() {
        assertOneProblem("no license", problems(pom(license = "")))
    }

    @Test
    fun `a blank license name or url is reported`() {
        val blankName = "<licenses><license><name> </name><url>https://example.org/license</url></license></licenses>"
        val blankUrl = "<licenses><license><name>Apache</name><url></url></license></licenses>"
        assertOneProblem("license name", problems(pom(license = blankName)))
        assertOneProblem("license url", problems(pom(license = blankUrl)))
    }

    @Test
    fun `a missing scm is reported for each of its fields`() {
        val found = problems(pom(scm = ""))
        assertEquals(3, found.size, "expected three scm problems but got $found")
        listOf("scm url", "scm connection", "scm developerConnection").forEach { field ->
            assertTrue(found.any { field in it }, "'$field' not reported in $found")
        }
    }

    @Test
    fun `a missing developer is reported`() {
        assertOneProblem("no developer", problems(pom(developers = "")))
        assertOneProblem("no developer", problems(pom(developers = "<developers></developers>")))
    }

    @Test
    fun `a blank description is reported`() {
        assertOneProblem("description", problems(pom(description = "<description> </description>")))
    }

    @Test
    fun `a wrong artifactId is reported`() {
        assertOneProblem("artifactId", problems(pom(artifactId = "exposed")))
    }

    @Test
    fun `an unmapped project dependency is reported in the POM and in the module metadata`() {
        val unmapped =
            """<dependency><groupId>io.github.mrlarkyy</groupId><artifactId>core</artifactId><version>0.1.0</version></dependency>"""
        assertOneProblem("io.github.mrlarkyy:core", problems(pom(dependencies = unmapped)))
        assertOneProblem("io.github.mrlarkyy:core", problems(module = moduleJson.replace("exposed-shift-core", "core")))
    }

    @Test
    fun `a test scope dependency is reported`() {
        val test =
            """<dependency><groupId>org.junit</groupId><artifactId>junit</artifactId><version>1</version><scope>test</scope></dependency>"""
        assertOneProblem("test scope", problems(pom(dependencies = test)))
    }

    @Test
    fun `a dependency without a version is reported`() {
        val unversioned = """<dependency><groupId>org.example</groupId><artifactId>lib</artifactId></dependency>"""
        assertOneProblem("no version", problems(pom(dependencies = unversioned)))
    }

    @Test
    fun `a testFixtures variant in the module metadata is reported`() {
        val withFixtures = moduleJson.replace("apiElements", "testFixturesApiElements")
        assertOneProblem("testFixtures", problems(module = withFixtures))
    }

    @Test
    fun `a DOCTYPE in the POM is rejected`() {
        val hostile = """<!DOCTYPE project [<!ENTITY x SYSTEM "file:///etc/passwd">]>"""
        assertOneProblem("not acceptable XML", problems(pom(prolog = hostile)))
    }

    @Test
    fun `a main jar needs the module classes and the license and no test classes`() {
        val good = listOf("io/github/mrlarkyy/exposedshift/exposed/Foo.class", "META-INF/LICENSE")
        assertEquals(emptyList(), PublicationCheck.jarProblems(PublicationJar.MAIN, good, "exposed"))
        assertOneProblem(
            "no classes under",
            PublicationCheck.jarProblems(PublicationJar.MAIN, listOf("META-INF/LICENSE"), "exposed"),
        )
        assertOneProblem(
            "test class",
            PublicationCheck.jarProblems(PublicationJar.MAIN, good + "io/github/mrlarkyy/exposedshift/exposed/FooTest.class", "exposed"),
        )
        assertOneProblem(
            "META-INF/LICENSE",
            PublicationCheck.jarProblems(PublicationJar.MAIN, good - "META-INF/LICENSE", "exposed"),
        )
    }

    @Test
    fun `a sources jar needs Kotlin files and a javadoc jar must not be empty`() {
        assertOneProblem(
            "no .kt files",
            PublicationCheck.jarProblems(PublicationJar.SOURCES, listOf("META-INF/LICENSE", "a.txt"), "core"),
        )
        assertEquals(
            listOf("javadoc jar is empty", "javadoc jar has no META-INF/LICENSE"),
            PublicationCheck.jarProblems(PublicationJar.JAVADOC, listOf("META-INF/"), "core"),
        )
    }
}
