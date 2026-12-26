package dev.jbang.idea.run

import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import dev.jbang.idea.settings.JBangProjectSettings
import dev.jbang.idea.settings.JBangSettings
import org.junit.Test
import java.io.File

class JBangDebugTest : LightJavaCodeInsightFixtureTestCase() {

    @Test
    fun testProjectPropertiesArePassedToDebugCommand() {
        val settings = JBangProjectSettings.getInstance(project)
        val previous = settings.properties
        try {
            settings.properties = linkedMapOf("miniterm.version" to "1.2.3")
            val config = RunManager.getInstance(project)
                .createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
                .configuration as JBangRunConfiguration
            config.scriptPath = "/tmp/tako.java"

            assertEquals(
                listOf("run", "--debug=4004", "-Dminiterm.version=1.2.3", "/tmp/tako.java"),
                JBangDebugRunState.buildDebugCommandLine(config, 4004).parametersList.list,
            )
            assertTrue(JBangDebugRunState.buildDebugShellCommand(config, 4004).contains("-Dminiterm.version=1.2.3"))
        } finally {
            settings.properties = previous
        }
    }

    @Test
    fun testPreviewFeaturesFlagIsPassedToDebugCommand() {
        val previous = JBangSettings.instance.previewFeatures
        try {
            JBangSettings.instance.previewFeatures = true
            val config = RunManager.getInstance(project)
                .createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
                .configuration as JBangRunConfiguration
            config.scriptPath = "/tmp/tako.java"

            assertEquals(
                listOf("--preview", "run", "--debug=4004", "/tmp/tako.java"),
                JBangDebugRunState.buildDebugCommandLine(config, 4004).parametersList.list,
            )
            // Not "jbang --preview run": the executable is a full path (and jbang.cmd on
            // Windows), so assert only that --preview is placed right before run.
            assertTrue(JBangDebugRunState.buildDebugShellCommand(config, 4004).contains("--preview run"))
        } finally {
            JBangSettings.instance.previewFeatures = previous
        }
    }

    @Test
    fun testDebugCommandLineHasDebugFlag() {
        val runManager = RunManager.getInstance(project)
        val settings = runManager.createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
        val config = settings.configuration as JBangRunConfiguration
        config.scriptPath = "/tmp/tako.java"
        config.scriptArgs = "--name \"hello world\""

        val cmd = JBangDebugRunState.buildDebugCommandLine(config, 4004)
        val cmdLine = cmd.commandLineString
        assertTrue("Should contain --debug", cmdLine.contains("--debug"))
        assertTrue("Should contain 4004", cmdLine.contains("4004"))
        assertTrue("Should contain run", cmdLine.contains("run"))
        assertTrue("Should contain script", cmdLine.contains("/tmp/tako.java"))
        assertEquals(listOf("run", "--debug=4004", "/tmp/tako.java", "--name", "hello world"), cmd.parametersList.list)
    }

    @Test
    fun testDebugCommandUsesCommonOptionsEnvironmentWorkingDirectoryAndMacros() {
        val config = RunManager.getInstance(project)
            .createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
            .configuration as JBangRunConfiguration
        config.scriptPath = "${'$'}PROJECT_DIR${'$'}/tako.java"
        config.jbangOptions = "--fresh"
        config.scriptArgs = "--root ${'$'}PROJECT_DIR${'$'}"
        config.environmentVariables = "GREETING=hello"
        config.workingDirectory = "${'$'}PROJECT_DIR${'$'}"
        config.isPassParentEnvs = false

        val command = JBangDebugRunState.buildDebugCommandLine(config, 4004)

        assertEquals(
            listOf("run", "--debug=4004", "--fresh", project.basePath + "/tako.java", "--root", project.basePath),
            command.parametersList.list,
        )
        assertEquals("hello", command.environment["GREETING"])
        assertEquals(File(project.basePath!!), command.workDirectory)
        assertEquals(GeneralCommandLine.ParentEnvironmentType.NONE, command.parentEnvironmentType)
    }

    @Test
    fun testDebugShellCommandHasDebugFlag() {
        val runManager = RunManager.getInstance(project)
        val settings = runManager.createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
        val config = settings.configuration as JBangRunConfiguration
        config.scriptPath = "/tmp/tako.java"
        config.scriptArgs = "--name \"hello world\""

        val cmd = JBangDebugRunState.buildDebugShellCommand(config, 4004)
        assertTrue("Should contain --debug", cmd.contains("--debug"))
        assertTrue("Should contain 4004", cmd.contains("4004"))
        assertTrue("Should contain run", cmd.contains("run"))
        assertTrue("Should quote parsed arguments", cmd.contains("--name 'hello world'"))
    }

    @Test
    fun testDebugStartsInConfiguredWorkingDirectory() {
        val runManager = RunManager.getInstance(project)
        val settings = runManager.createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
        val config = settings.configuration as JBangRunConfiguration
        config.scriptPath = "/tmp/aoc/java/day01.java"
        config.workingDirectory = "/tmp/aoc/java"
        config.runInTerminal = false

        val environment = com.intellij.execution.runners.ExecutionEnvironmentBuilder
            .create(project, DefaultDebugExecutor.getDebugExecutorInstance(), config)
            .build()
        val state = config.getState(DefaultDebugExecutor.getDebugExecutorInstance(), environment) as JBangDebugRunState

        assertEquals(java.io.File("/tmp/aoc/java"), state.commandLine().workDirectory)
    }

    @Test
    fun testDebugStateIsReturnedForDebugExecutor() {
        val runManager = RunManager.getInstance(project)
        val settings = runManager.createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
        val config = settings.configuration as JBangRunConfiguration
        config.scriptPath = "/tmp/tako.java"

        val executor = DefaultRunExecutor.getRunExecutorInstance()
        val environment = com.intellij.execution.runners.ExecutionEnvironmentBuilder
            .create(project, executor, config)
            .build()

        // Normal debug → JBangDebugRunState
        config.runInTerminal = false
        val debugState = config.getState(DefaultDebugExecutor.getDebugExecutorInstance(), environment)
        assertInstanceOf(debugState, JBangDebugRunState::class.java)

        config.runInTerminal = true
        val debugTermState = config.getState(DefaultDebugExecutor.getDebugExecutorInstance(), environment)
        if (SystemInfo.isWindows) {
            assertInstanceOf(debugTermState, JBangDebugRunState::class.java)
        } else {
            assertInstanceOf(debugTermState, JBangTerminalDebugRunState::class.java)
        }
    }

    @Test
    fun testDebugPortDefault() {
        assertEquals(4004, JBangDebugRunState.DEFAULT_DEBUG_PORT)
    }

    @Test
    fun testProgramRunnerSupportsDebugExecutor() {
        val runManager = RunManager.getInstance(project)
        val settings = runManager.createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
        val config = settings.configuration as JBangRunConfiguration

        // This is the actual check IntelliJ uses to decide whether to show the Debug button
        val debugRunner = com.intellij.execution.runners.ProgramRunner.getRunner(
            DefaultDebugExecutor.EXECUTOR_ID, config
        )
        assertNotNull("A ProgramRunner must exist for Debug executor + JBangRunConfiguration", debugRunner)
    }

    @Test
    fun testProgramRunnerSupportsRunExecutor() {
        val runManager = RunManager.getInstance(project)
        val settings = runManager.createConfiguration("test", JBangConfigurationFactory(JBangConfigurationType()))
        val config = settings.configuration as JBangRunConfiguration

        val runRunner = com.intellij.execution.runners.ProgramRunner.getRunner(
            DefaultRunExecutor.EXECUTOR_ID, config
        )
        assertNotNull("A ProgramRunner must exist for Run executor + JBangRunConfiguration", runRunner)
    }
}
