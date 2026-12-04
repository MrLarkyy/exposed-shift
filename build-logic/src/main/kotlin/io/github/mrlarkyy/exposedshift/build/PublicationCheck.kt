package io.github.mrlarkyy.exposedshift.build

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Pure checks over the generated POM, Gradle module metadata and jar entry listings of one publication. */
object PublicationCheck {
    private const val OWN_GROUP = "io.github.mrlarkyy"
    private const val OWN_ARTIFACT_PREFIX = "exposed-shift-"
    private val moduleDependency = Regex(""""group"\s*:\s*"io\.github\.mrlarkyy"\s*,\s*"module"\s*:\s*"([^"]*)"""")
    private val testFixtures = Regex("test-?fixtures", RegexOption.IGNORE_CASE)
    private val testClass = Regex("""(Test|Tests)(\$.*)?\.class$""")

    /** Returns every problem found in [pomXml] and [moduleJson] against [expected]; empty when the publication is complete. */
    fun problems(
        pomXml: String,
        moduleJson: String,
        expected: ExpectedPublication,
    ): List<String> {
        val problems = mutableListOf<String>()
        val project = parse(pomXml, problems)
        if (project != null) pomProblems(project, expected, problems)
        moduleProblems(moduleJson, problems)
        return problems
    }

    /** Returns the problems of one jar's [entries] for the module named [module]. */
    fun jarProblems(
        jar: PublicationJar,
        entries: List<String>,
        module: String,
    ): List<String> {
        val problems = mutableListOf<String>()
        val label = jar.name.lowercase()
        if (entries.none { !it.endsWith("/") }) problems += "$label jar is empty"
        when (jar) {
            PublicationJar.MAIN -> {
                val prefix = "io/github/mrlarkyy/exposedshift/$module/"
                if (entries.none { it.startsWith(prefix) && it.endsWith(".class") }) {
                    problems += "main jar has no classes under $prefix"
                }
                entries.filter { testClass.containsMatchIn(it) }.forEach { problems += "main jar contains the test class $it" }
            }
            PublicationJar.SOURCES ->
                if (entries.none { it.endsWith(".kt") }) problems += "sources jar has no .kt files"
            PublicationJar.JAVADOC -> Unit
        }
        if ("META-INF/LICENSE" !in entries) problems += "$label jar has no META-INF/LICENSE"
        return problems
    }

    private fun parse(
        pomXml: String,
        problems: MutableList<String>,
    ): Element? {
        val factory = DocumentBuilderFactory.newInstance()
        return try {
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            factory.isNamespaceAware = true
            factory.isXIncludeAware = false
            factory.isExpandEntityReferences = false
            factory.newDocumentBuilder().parse(InputSource(StringReader(pomXml))).documentElement
        } catch (e: SAXException) {
            problems += "POM is not acceptable XML: ${e.message}"
            null
        }
    }

    private fun pomProblems(
        project: Element,
        expected: ExpectedPublication,
        problems: MutableList<String>,
    ) {
        fun same(
            field: String,
            wanted: String,
        ) {
            val actual = project.text(field)
            if (actual != wanted) problems += "POM $field is '${actual ?: "missing"}', expected '$wanted'"
        }
        same("groupId", expected.groupId)
        same("artifactId", expected.artifactId)
        same("version", expected.version)
        listOf("name", "description", "url").forEach { field ->
            if (project.text(field).isNullOrBlank()) problems += "POM $field is missing or blank"
        }

        val license = project.child("licenses")?.children("license")?.firstOrNull()
        if (license == null) {
            problems += "POM has no license"
        } else {
            listOf("name", "url").forEach { if (license.text(it).isNullOrBlank()) problems += "POM license $it is missing or blank" }
        }

        val scm = project.child("scm")
        listOf("url", "connection", "developerConnection").forEach { field ->
            if (scm?.text(field).isNullOrBlank()) problems += "POM scm $field is missing or blank"
        }

        if (project.child("developers")?.children("developer").isNullOrEmpty()) problems += "POM has no developer"

        project.child("dependencies")?.children("dependency")?.forEach { dependency ->
            val group = dependency.text("groupId").orEmpty()
            val artifact = dependency.text("artifactId").orEmpty()
            val id = "$group:$artifact"
            if (dependency.text("version").isNullOrBlank()) problems += "POM dependency $id has no version"
            if (dependency.text("scope") == "test") problems += "POM dependency $id has test scope"
            if (group == OWN_GROUP && !artifact.startsWith(OWN_ARTIFACT_PREFIX)) {
                problems += "POM dependency $id is not a published exposed-shift artifact"
            }
        }
    }

    private fun moduleProblems(
        moduleJson: String,
        problems: MutableList<String>,
    ) {
        moduleDependency.findAll(moduleJson).map { it.groupValues[1] }.distinct().forEach { module ->
            if (!module.startsWith(OWN_ARTIFACT_PREFIX)) {
                problems += "module metadata dependency $OWN_GROUP:$module is not a published exposed-shift artifact"
            }
        }
        if (testFixtures.containsMatchIn(moduleJson)) problems += "module metadata publishes a testFixtures variant"
    }

    private fun Element.children(name: String): List<Element> {
        val found = mutableListOf<Element>()
        var node: Node? = firstChild
        while (node != null) {
            if (node is Element && (node.localName ?: node.nodeName) == name) found += node
            node = node.nextSibling
        }
        return found
    }

    private fun Element.child(name: String): Element? = children(name).firstOrNull()

    private fun Element.text(name: String): String? = child(name)?.textContent?.trim()
}
