package dev.jbang.idea.run

import com.intellij.application.options.PathMacrosImpl
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import dev.jbang.idea.FakeDevContainer
import dev.jbang.idea.cli.toShellExecutable
import org.junit.Test

/** The command typed into the terminal must use the paths that exist inside the Dev Container (#193). */
class JBangDevContainerTest : LightJavaCodeInsightFixtureTestCase() {

    // Run in terminal is not used on Windows hosts, where these paths are not absolute either.
    override fun shouldRunTest(): Boolean = !SystemInfo.isWindows && super.shouldRunTest()

    override fun setUp() {
        super.setUp()
        FakeDevContainer.mount(testRootDisposable)
    }

    private fun containerConfig(): JBangRunConfiguration =
        (RunManager.getInstance(project)
            .createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
            .configuration as JBangRunConfiguration).apply {
            scriptPath = "${FakeDevContainer.ROOT}/IdeaProjects/aoc-2026/java/day01.java"
            workingDirectory = "${FakeDevContainer.ROOT}/IdeaProjects/aoc-2026"
        }

    @Test
    fun testRunInTerminalUsesContainerPaths() {
        assertEquals(
            "cd /IdeaProjects/aoc-2026 && jbang run /IdeaProjects/aoc-2026/java/day01.java",
            JBangRunState.buildShellCommand(containerConfig()),
        )
    }

    @Test
    fun testDebugInTerminalUsesContainerPaths() {
        assertEquals(
            "cd /IdeaProjects/aoc-2026 && jbang run --debug=4004 /IdeaProjects/aoc-2026/java/day01.java",
            JBangDebugRunState.buildDebugShellCommand(containerConfig(), 4004),
        )
    }

    @Test
    fun testOptionsArgumentsAndEnvironmentUseContainerPaths() {
        val config = containerConfig().apply {
            jbangOptions = "--java-home \"${FakeDevContainer.ROOT}/opt/jdk\""
            scriptArgs = "\"${FakeDevContainer.ROOT}/IdeaProjects/aoc-2026/input.txt\" /etc/hosts plain"
            envs = linkedMapOf("INPUT_DIR" to "${FakeDevContainer.ROOT}/IdeaProjects/inputs")
        }

        assertEquals(
            "cd /IdeaProjects/aoc-2026 && INPUT_DIR=/IdeaProjects/inputs jbang run --java-home /opt/jdk " +
                "/IdeaProjects/aoc-2026/java/day01.java /IdeaProjects/aoc-2026/input.txt /etc/hosts plain",
            JBangRunState.buildShellCommand(config),
        )
    }

    @Test
    fun testExecutableConfiguredInContainerUsesContainerPath() {
        val jbang = "/usr/local/sdkman/candidates/jbang/current/bin/jbang"
        val directory = "${FakeDevContainer.ROOT}/IdeaProjects/aoc-2026"

        assertEquals(jbang, toShellExecutable(FakeDevContainer.ROOT + jbang, directory))
        assertEquals("Local projects keep the resolved executable", jbang, toShellExecutable(jbang, "/IdeaProjects/aoc-2026"))
    }

    @Test
    fun testProcessRunAndDebugStartContainerJBang() {
        // Outside the terminal, the platform starts the process in the container because of the
        // working directory, so the executable must exist there.
        listOf(
            JBangRunState.buildCommandLine(containerConfig()),
            JBangDebugRunState.buildDebugCommandLine(containerConfig(), 4004),
        ).forEach {
            assertEquals("/bin/sh", it.exePath)
            assertEquals("${FakeDevContainer.ROOT}/IdeaProjects/aoc-2026", it.workDirectory.path)
            assertTrue(it.parametersList.list.containsAll(listOf("jbang", "run")))
        }
    }

    @Test
    fun testProcessRunAndDebugPassContainerPaths() {
        val config = containerConfig().apply {
            scriptArgs = "${FakeDevContainer.ROOT}/IdeaProjects/aoc-2026/input.txt"
            envs = linkedMapOf("INPUT_DIR" to "${FakeDevContainer.ROOT}/IdeaProjects/inputs")
        }
        listOf(
            JBangRunState.buildCommandLine(config),
            JBangDebugRunState.buildDebugCommandLine(config, 4004),
        ).forEach {
            assertEquals(
                listOf("/IdeaProjects/aoc-2026/java/day01.java", "/IdeaProjects/aoc-2026/input.txt"),
                it.parametersList.list.takeLast(2),
            )
            assertEquals("/IdeaProjects/inputs", it.environment["INPUT_DIR"])
        }
    }

    @Test
    fun testPathsAfterEqualsSignUseContainerPaths() {
        val config = containerConfig().apply {
            jbangOptions = "--java-home=${FakeDevContainer.ROOT}/opt/jdk"
            scriptArgs = "-Dconfig=${FakeDevContainer.ROOT}/IdeaProjects/app.properties --name=x=y"
        }
        listOf(
            JBangRunState.buildCommandLine(config).parametersList.list,
            JBangDebugRunState.buildDebugCommandLine(config, 4004).parametersList.list,
        ).forEach {
            assertTrue(it.toString(), "--java-home=/opt/jdk" in it)
            assertEquals(listOf("-Dconfig=/IdeaProjects/app.properties", "--name=x=y"), it.takeLast(2))
        }
        assertTrue(
            JBangRunState.buildShellCommand(config).contains("--java-home=/opt/jdk"),
        )
    }

    @Test
    fun testValidationAcceptsJBangInstalledOnlyInContainer() {
        val macros = PathMacrosImpl.getInstanceEx()
        macros.setMacro("AOC_DIR", "${FakeDevContainer.ROOT}/IdeaProjects/aoc-2026")
        try {
            val config = containerConfig().apply { scriptPath = "\$AOC_DIR\$/java/day01.java" }
            config.checkJBangAvailable(hostJBang = null)

            config.scriptPath = "\$PROJECT_DIR\$/day01.java"
            assertThrows(RuntimeConfigurationError::class.java) { config.checkJBangAvailable(hostJBang = null) }
        } finally {
            macros.setMacro("AOC_DIR", null)
        }
    }
}
