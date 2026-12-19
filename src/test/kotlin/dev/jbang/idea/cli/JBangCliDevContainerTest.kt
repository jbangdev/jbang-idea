package dev.jbang.idea.cli

import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import dev.jbang.idea.FakeDevContainer
import org.junit.Test
import java.io.File

/** Syncing a script of a Dev Container project must use the container's jbang and find its JARs (#193). */
class JBangCliDevContainerTest : LightJavaCodeInsightFixtureTestCase() {

    private val script = "${FakeDevContainer.ROOT}/IdeaProjects/app/day01.java"

    override fun shouldRunTest(): Boolean = !SystemInfo.isWindows && super.shouldRunTest()

    override fun setUp() {
        super.setUp()
        FakeDevContainer.mount(testRootDisposable)
    }

    @Test
    fun testSyncRunsContainerJBang() {
        val command = JBangCli.buildProcess(JBangCli.buildInfoToolsCommand(script), target = script, project = project)

        assertEquals("/bin/sh", command.exePath)
        assertEquals(File("${FakeDevContainer.ROOT}/IdeaProjects/app"), command.workDirectory)
        assertEquals(
            listOf("jbang", "info", "tools", "--quiet", "/IdeaProjects/app/day01.java"),
            command.parametersList.list.takeLast(5),
        )
        assertNull("A JDK of the host must not be used in the container", command.environment["JAVA_HOME"])
    }

    @Test
    fun testSyncOfLocalScriptStillRunsResolvedJBang() {
        val command = JBangCli.buildProcess(JBangCli.buildInfoToolsCommand("/tmp/a.java"), target = "/tmp/a.java", project = project)

        assertEquals(JBangCli.findJBangCmd(), command.exePath)
        assertEquals(listOf("info", "tools", "--quiet", "/tmp/a.java"), command.parametersList.list)
    }

    @Test
    fun testResolvedFilesAreReachableFromTheIde() {
        val json = """
            {
              "originalResource": "/IdeaProjects/app/day01.java",
              "backingResource": "/IdeaProjects/app/day01.java",
              "applicationJar": "/home/vscode/.jbang/cache/jars/day01.jar",
              "dependencies": ["info.picocli:picocli:4.7.5"],
              "resolvedDependencies": ["/home/vscode/.m2/repository/picocli-4.7.5.jar"],
              "availableJdkPath": "/usr/local/sdkman/candidates/java/26-tem",
              "sources": [{"originalResource": "util.java", "backingResource": "/IdeaProjects/app/util.java"}]
            }
        """.trimIndent()

        val info = JBangCli.parseScriptInfo(json, script)
        assertEquals(listOf("${FakeDevContainer.ROOT}/home/vscode/.m2/repository/picocli-4.7.5.jar"), info.classpathJars)
        assertEquals(script, info.backingResource)
        assertEquals("util.java", info.sources.single().originalResource)
        assertEquals("${FakeDevContainer.ROOT}/IdeaProjects/app/util.java", info.sources.single().backingResource)
        assertEquals(listOf("info.picocli:picocli:4.7.5"), info.dependencies)
        assertNull("Must not register a container JDK as a JDK of the host", info.availableJdkPath)

        val local = JBangCli.parseScriptInfo(json, "/IdeaProjects/app/day01.java")
        assertEquals(listOf("/home/vscode/.m2/repository/picocli-4.7.5.jar"), local.classpathJars)
    }
}
