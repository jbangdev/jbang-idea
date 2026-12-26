package dev.jbang.idea.cli

import com.intellij.execution.wsl.WslPath
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/*
 * When a project is opened natively in a Dev Container, IntelliJ addresses container files with
 * routed paths such as `/$devcontainer.ij/<id>/IdeaProjects/app`. Inside the container only the
 * container's own path (`/IdeaProjects/app`) exists: that is what a shell and jbang understand,
 * and what jbang prints.
 */

/**
 * The container [path] belongs to, or null for a file of the host. WSL paths are routed too, but
 * the plugin supported WSL before Dev Containers and runs jbang there its own way (see [JBangCli]).
 */
private fun containerOf(path: String): EelDescriptor? = try {
    if (WslPath.parseWindowsUncPath(path) != null) null
    else Path.of(path).takeIf { it.isAbsolute }?.getEelDescriptor()?.takeIf { it != LocalEelDescriptor }
} catch (_: InvalidPathException) {
    null
}

/** Whether [path] is a file of a container rather than of the host. */
internal fun isInContainer(path: String): Boolean = containerOf(path) != null

/**
 * [value] as seen inside its container, also when it is the value of a `key=value` argument such as
 * `--java-home=<path>` or `-Dconfig=<path>`. Anything but a routed path is returned unchanged.
 */
internal fun toShellPath(value: String): String {
    if (isInContainer(value)) return Path.of(value).asEelPath().toString()
    val key = value.substringBefore('=', missingDelimiterValue = "")
    val path = value.substringAfter('=')
    return if (key.isNotEmpty() && isInContainer(path)) "$key=${Path.of(path).asEelPath()}" else value
}

/** The opposite of [toShellPath]: the routed path of [path], an absolute path in the container of [reference]. */
internal fun toIdePath(path: String, reference: String): String {
    val container = containerOf(reference) ?: return path
    return try {
        EelPath.parse(path, container).asNioPath().invariantSeparatorsPathString
    } catch (_: EelPathException) {
        path // relative path, URL, ...
    }
}

/** The jbang command to type into a shell started in [workingDirectory]. */
internal fun toShellExecutable(executable: String, workingDirectory: String): String {
    val container = containerOf(workingDirectory)
    return when {
        container == null || containerOf(executable) == container -> toShellPath(executable)
        // Found on the host, so it doesn't exist in the container: rely on the container's PATH.
        else -> "jbang"
    }
}

/** The command that starts jbang as a process for [path], a file or directory of the host or of a container. */
internal fun jbangLauncher(executable: String, path: String): List<String> {
    val container = containerOf(path)
    return if (container == null || containerOf(executable) == container) listOf(executable)
    // Tool managers such as SDKMAN add jbang to the PATH of login shells only.
    else listOf("/bin/sh", "-lc", "PATH=\"\$PATH:\$HOME/.jbang/bin\"; exec \"\$0\" \"\$@\"", "jbang")
}
