package dev.jbang.idea.cli

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.wsl.WSLCommandLineOptions
import com.intellij.execution.wsl.WslPath
import com.intellij.openapi.util.SystemInfo
import com.intellij.util.EnvironmentUtil
import dev.jbang.idea.debug
import dev.jbang.idea.jbangLog
import dev.jbang.idea.settings.JBangProjectSettings
import dev.jbang.idea.settings.JBangSettings
import java.io.File

private val log = jbangLog<JBangCli>()

// --- Data classes for `jbang info tools` JSON output ---

data class SourceEntry(
    val originalResource: String = "",
    val backingResource: String = "",
    val error: String? = null
)

data class ResourceEntry(
    val originalResource: String = "",
    val backingResource: String = "",
    val target: String? = null,
    val error: String? = null,
)

data class ScriptInfo(
    val originalResource: String = "",
    val backingResource: String = "",
    val applicationJar: String? = null,
    val dependencies: List<String> = emptyList(),
    val resolvedDependencies: List<String> = emptyList(),
    val javaVersion: String? = null,
    val requestedJavaVersion: String? = null,
    val availableJdkPath: String? = null,
    val compileOptions: List<String> = emptyList(),
    val runtimeOptions: List<String> = emptyList(),
    val sources: List<SourceEntry> = emptyList(),
    val files: List<ResourceEntry> = emptyList(),
    val commandErrors: List<String> = emptyList(),
) {
    /** All resolved JAR paths for the classpath. */
    val classpathJars: List<String>
        get() = resolvedDependencies.ifEmpty {
            // Fallback: applicationJar alone when deps didn't resolve
            listOfNotNull(applicationJar)
        }

    val dependencyErrors: List<String>
        get() = if (dependencies.isNotEmpty() && resolvedDependencies.isEmpty()) {
            dependencies.map { "Unable to resolve dependency: $it" }
        } else emptyList()

    val resolutionErrors: List<String>
        get() = commandErrors + dependencyErrors + sources.mapNotNull { it.error } + files.mapNotNull { it.error }
}

data class TemplateProperty(
    val description: String = "",
    @SerializedName("default") val defaultValue: String? = null,
)

data class TemplateInfo(
    val name: String = "",
    val fullName: String = "",
    val description: String = "",
    val properties: Map<String, TemplateProperty> = emptyMap(),
)

data class TemplateLookupResult(
    val reference: String,
    val template: TemplateInfo? = null,
    val catalogName: String? = null,
    val catalogRef: String? = null,
    val error: String? = null,
)

private data class TemplateCatalogInfo(
    val name: String = "",
    val resourceRef: String? = null,
    val templates: List<TemplateInfo> = emptyList(),
)

private val gson = Gson()

/** Strip any JVM diagnostic lines before the JSON object. */
private fun String.trimToJson(): String {
    val start = indexOf('{')
    return if (start > 0) substring(start) else this
}

// --- CLI invocation ---

object JBangCli {

    /**
     * Resolve the absolute path to the `jbang` command.
     * Checks: settings → JBANG_HOME/bin → ~/.jbang/bin → IntelliJ console PATH → process PATH.
     */
    fun findJBangCmd(): String = resolveJBangPath() ?: if (SystemInfo.isWindows) "jbang.cmd" else "jbang"

    internal fun withPreview(command: List<String>, enabled: Boolean): List<String> = if (enabled && command.getOrNull(1) != "--preview") {
        command.toMutableList().apply { add(1, "--preview") }
    } else command

    /**
     * Resolves the actual jbang executable path, or null if not found.
     * Checks: settings → JBANG_HOME/bin → ~/.jbang/bin → IntelliJ console PATH → process PATH.
     */
    fun resolveJBangPath(): String? = resolveJBangPath(
        settingsPath = JBangSettings.instance.jbangPath,
        isWindows = SystemInfo.isWindows,
        jbangHome = System.getenv("JBANG_HOME"),
        userHome = System.getProperty("user.home"),
        pathDirs = splitPath(System.getenv("PATH")),
        consolePathDirs = splitPath(EnvironmentUtil.getValue("PATH")),
    )

    /**
     * Testable path resolution logic — all environment dependencies injected.
     */
    internal fun resolveJBangPath(
        settingsPath: String,
        isWindows: Boolean,
        jbangHome: String?,
        userHome: String,
        pathDirs: List<String>,
        consolePathDirs: List<String> = emptyList(),
    ): String? {
        if (settingsPath.isNotBlank() && File(settingsPath).canExecute()) return settingsPath

        // On Windows, the extensionless "jbang" file is a bash script that
        // File.canExecute() matches but CreateProcess cannot run (error=193).
        // Always prefer jbang.cmd on Windows.
        val binaryName = if (isWindows) "jbang.cmd" else "jbang"

        if (!jbangHome.isNullOrBlank()) {
            val cmd = File(jbangHome, "bin/$binaryName").absolutePath
            if (File(cmd).canExecute()) return cmd
        }

        val userDir = File(userHome, ".jbang/bin/$binaryName")
        if (userDir.canExecute()) return userDir.absolutePath

        val searchedDirs = mutableSetOf<String>()
        fun findInDirs(dirs: List<String>): String? {
            for (dir in dirs) {
                if (!searchedDirs.add(dir)) continue
                val candidate = File(dir, binaryName)
                if (candidate.canExecute()) return candidate.absolutePath
            }
            return null
        }
        findInDirs(consolePathDirs)?.let { return it }
        findInDirs(pathDirs)?.let { return it }

        return null
    }

    private fun splitPath(path: String?): List<String> =
        path?.split(File.pathSeparatorChar)?.filter { it.isNotBlank() }.orEmpty()

    /**
     * Detects shim errors from tool managers (mise, asdf, sdkman) and returns
     * a user-friendly message, or null if the error is not a shim issue.
     */
    private fun parseShimError(stderr: String): String? {
        if (stderr.contains("No version is set for shim") || stderr.contains("no aqua-registry")) {
            return "JBang is not configured in your tool manager (mise/asdf). " +
                "Run 'mise use -g jbang@latest' or install JBang directly from Settings > Tools > JBang."
        }
        if (stderr.contains("not currently installed") || stderr.contains("not available")) {
            return "JBang shim found but not installed. Install it from Settings > Tools > JBang."
        }
        return null
    }

    /**
     * Finds a usable JAVA_HOME from IntelliJ's registered JDKs.
     * Used to bootstrap jbang when JAVA_HOME isn't in the process environment.
     */
    private fun findIdeaJavaHome(project: com.intellij.openapi.project.Project?): String? {
        return try {
            // Prefer the current project's SDK
            if (project != null) {
                com.intellij.openapi.roots.ProjectRootManager.getInstance(project).projectSdk
                    ?.takeIf { it.sdkType.name == "JavaSDK" }
                    ?.homePath
                    ?.let { return it }
            }
            // Fall back to any registered JDK
            com.intellij.openapi.projectRoots.ProjectJdkTable.getInstance().allJdks
                .filter { it.sdkType.name == "JavaSDK" && it.homePath != null }
                .maxByOrNull { it.versionString ?: "" }
                ?.homePath
        } catch (_: Exception) {
            null
        }
    }

    /** Platform-appropriate shell command to install JBang. */
    fun installCommand(): String = if (SystemInfo.isWindows)
        "iex \"& { \$(iwr -useb https://ps.jbang.dev) } app setup\""
    else
        "curl -Ls https://sh.jbang.dev | bash -s - app setup"

    /**
     * Calls `jbang info tools --quiet <scriptPath>` and parses the JSON.
     * Returns error details in [ScriptInfo.commandErrors] when JBang fails.
     */
    fun resolveScriptInfo(scriptPath: String, project: com.intellij.openapi.project.Project? = null): ScriptInfo? {
        return try {
            val wsl = if (SystemInfo.isWindows) WslPath.parseWindowsUncPath(scriptPath) else null
            val effectivePath = wsl?.linuxPath ?: scriptPath
            val properties = project?.let {
                JBangProjectSettings.getInstance(it).asDFlags()
            }.orEmpty()
            val output = exec(*buildInfoToolsCommand(effectivePath, properties).toTypedArray(),
                env = mapOf("JBANG_DOWNLOAD_SOURCES" to "true"),
                target = if (wsl != null) null else scriptPath,
                wslDistributionId = wsl?.distributionId,
                project = project)
            parseScriptInfo(output, scriptPath)
        } catch (e: Exception) {
            val error = e.message ?: "jbang info tools failed"
            log.warn("jbang info tools failed for $scriptPath: $error")
            ScriptInfo(originalResource = scriptPath, commandErrors = listOf(error))
        }
    }

    internal fun parseScriptInfo(output: String, scriptPath: String): ScriptInfo =
        gson.fromJson(output.trimToJson(), ScriptInfo::class.java).let {
            if (isInContainer(scriptPath)) it.withIdePaths(scriptPath) else it
        }

    /** jbang prints the container's own paths; the IDE reaches these files through routed paths. */
    private fun ScriptInfo.withIdePaths(scriptPath: String): ScriptInfo {
        fun ide(path: String) = toIdePath(path, scriptPath)
        return copy(
            originalResource = ide(originalResource),
            backingResource = ide(backingResource),
            applicationJar = applicationJar?.let(::ide),
            resolvedDependencies = resolvedDependencies.map(::ide),
            // JDKs are registered by version ("JBang 26") for all projects, so a container's JDK
            // would be mixed up with the host's. IntelliJ configures the container's JDK itself.
            availableJdkPath = null,
            sources = sources.map { it.copy(originalResource = ide(it.originalResource), backingResource = ide(it.backingResource)) },
            files = files.map { it.copy(backingResource = ide(it.backingResource)) },
        )
    }

    /**
     * `jbang info tools --quiet [-Dname=value ...] <script>`. Property flags are placed
     * after `info tools` (jbang rejects `-D` before the subcommand) and before the script.
     */
    internal fun buildInfoToolsCommand(scriptPath: String, properties: List<String> = emptyList()): List<String> =
        listOf("jbang", "info", "tools", "--quiet") + properties + scriptPath

    /**
     * Calls `jbang template list --format=json` and returns available templates.
     */
    fun listTemplates(): List<TemplateInfo> {
        return try {
            val output = exec(*buildTemplateListCommand().toTypedArray())
            gson.fromJson<List<TemplateInfo>>(output, object : TypeToken<List<TemplateInfo>>() {}.type)
        } catch (e: Exception) {
            log.warn("jbang template list failed: ${e.message}")
            emptyList()
        }
    }

    internal fun buildTemplateListCommand(previewFeatures: Boolean = false): List<String> = withPreview(
        listOf("jbang", "template", "list", "--show-properties", "--format=json"),
        previewFeatures,
    )

    fun lookupTemplate(reference: String): TemplateLookupResult {
        val catalogName = reference.substringAfterLast('@', missingDelimiterValue = "")
        if (catalogName.isBlank()) {
            return TemplateLookupResult(reference, error = "Use a catalog-qualified ID such as template@catalog")
        }
        return try {
            val output = exec(*buildTemplateLookupCommand(reference).toTypedArray())
            parseTemplateLookup(reference, output)
        } catch (e: Exception) {
            log.warn("jbang template lookup failed for $reference: ${e.message}")
            TemplateLookupResult(reference, catalogName = catalogName, error = e.message ?: "Template lookup failed")
        }
    }

    internal fun buildTemplateLookupCommand(
        reference: String,
        previewFeatures: Boolean = false,
    ): List<String> {
        val catalogName = reference.substringAfterLast('@', missingDelimiterValue = "")
        require(catalogName.isNotBlank()) { "Template reference must include @catalog" }
        return withPreview(listOf(
            "jbang", "template", "list", catalogName,
            "--show-properties", "--show-origin", "--format=json",
        ), previewFeatures)
    }

    internal fun parseTemplateLookup(reference: String, json: String): TemplateLookupResult {
        val catalogName = reference.substringAfterLast('@', missingDelimiterValue = "")
        val catalogs = gson.fromJson<List<TemplateCatalogInfo>>(
            json,
            object : TypeToken<List<TemplateCatalogInfo>>() {}.type,
        )
        val catalog = catalogs.firstOrNull { it.name == catalogName } ?: catalogs.firstOrNull()
        val templateName = reference.substringBeforeLast('@')
        val template = catalog?.templates?.firstOrNull {
            it.fullName == reference || it.name == templateName
        }
        return TemplateLookupResult(
            reference = reference,
            template = template,
            catalogName = catalog?.name ?: catalogName,
            catalogRef = catalog?.resourceRef,
            error = if (template == null) "Template '$templateName' was not found" else null,
        )
    }

    /** Calls `jbang init [properties] [--template <template>] <filePath>`. */
    fun initScript(
        filePath: String,
        templateName: String? = null,
        properties: Map<String, String> = emptyMap(),
    ) {
        val wsl = if (SystemInfo.isWindows) WslPath.parseWindowsUncPath(filePath) else null
        val effectivePath = wsl?.linuxPath ?: filePath
        exec(*buildInitCommand(effectivePath, templateName, properties).toTypedArray(),
            target = filePath.takeIf(::isInContainer),
            wslDistributionId = wsl?.distributionId)
    }

    internal fun buildInitCommand(
        filePath: String,
        templateName: String? = null,
        properties: Map<String, String> = emptyMap(),
        previewFeatures: Boolean = false,
    ): List<String> = withPreview(buildList {
        add("jbang")
        add("init")
        properties.forEach { (key, value) -> add("-D$key=$value") }
        templateName?.let {
            add("--template")
            add(it)
        }
        add(filePath)
    }, previewFeatures)

    private fun exec(
        vararg command: String,
        env: Map<String, String> = emptyMap(),
        target: String? = null,
        wslDistributionId: String? = null,
        project: com.intellij.openapi.project.Project? = null,
    ): String {
        val isWsl = wslDistributionId != null
        var cmd = buildProcess(command.toList(), env, target, isWsl, project)

        if (isWsl && SystemInfo.isWindows) {
            try {
                val distro = WslPath.getDistributionByWindowsUncPath("//wsl.localhost/$wslDistributionId/")
                if (distro != null) {
                    cmd = distro.patchCommandLine(cmd, null, WSLCommandLineOptions())
                }
            } catch (e: Exception) {
                log.warn("WSL command patching failed: ${e.message}")
            }
        }

        log.info("exec: ${cmd.commandLineString}")
        val handler = CapturingProcessHandler(cmd)
        val result = handler.runProcess(30_000)

        if (result.exitCode != 0) {
            val stderr = result.stderr.trim()
            val message = parseShimError(stderr) ?: "jbang exited ${result.exitCode}: $stderr"
            error(message)
        }
        return result.stdout
    }

    /** The process for a `jbang ...` [command] working on the [target] file, started in the directory of that file. */
    internal fun buildProcess(
        command: List<String>,
        env: Map<String, String> = emptyMap(),
        target: String? = null,
        isWsl: Boolean = false,
        project: com.intellij.openapi.project.Project? = null,
    ): GeneralCommandLine {
        val previewCommand = withPreview(command, JBangSettings.instance.previewFeatures)
        val inContainer = target != null && isInContainer(target)
        val exeCommand = when {
            isWsl -> previewCommand
            inContainer -> jbangLauncher(findJBangCmd(), target) + previewCommand.drop(1).map(::toShellPath)
            else -> listOf(findJBangCmd()) + previewCommand.drop(1)
        }
        val cmd = GeneralCommandLine(exeCommand)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
            .withEnvironment("NO_COLOR", "true")
            .withEnvironment(env)
        // If JAVA_HOME isn't set (e.g. IDEA launched from desktop shortcut),
        // inject one from IntelliJ's known JDKs so jbang can bootstrap itself.
        // Not in a container, where the JDKs of the host don't exist.
        if (!inContainer && cmd.environment["JAVA_HOME"] == null && System.getenv("JAVA_HOME") == null) {
            findIdeaJavaHome(project)?.let { cmd.withEnvironment("JAVA_HOME", it) }
        }
        if (target != null) cmd.withWorkDirectory(File(target).absoluteFile.parentFile)
        return cmd
    }
}
