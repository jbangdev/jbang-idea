package dev.jbang.idea

import com.intellij.openapi.Disposable
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.nioFs.impl.MultiRoutingFileSystemBackend
import com.intellij.platform.eel.provider.EelDescriptorOwner
import java.nio.file.FileStore
import java.nio.file.FileSystem
import java.nio.file.Path

/**
 * Mounts an empty Dev Container at [ROOT], so the platform treats the paths below it as container
 * paths, as it does when a project is opened natively in a Dev Container. No Docker needed.
 */
object FakeDevContainer {
    const val ROOT = "/\$devcontainer.ij/28f418baf022@u~var~run~docker.sock"

    fun mount(disposable: Disposable) {
        MultiRoutingFileSystemBackend.EP_NAME.point.registerExtension(Backend, disposable)
    }

    private object Backend : MultiRoutingFileSystemBackend {
        override fun compute(localFS: FileSystem, sanitizedPath: String): FileSystem? =
            if (sanitizedPath == ROOT || sanitizedPath.startsWith("$ROOT/")) ContainerFileSystem(localFS) else null

        override fun getCustomRoots(): Collection<String> = listOf(ROOT)
        override fun getCustomFileStores(localFS: FileSystem): Collection<FileStore> = emptyList()
    }

    private object Descriptor : EelPathBoundDescriptor {
        override val rootPath: Path get() = Path.of(ROOT)
        override val name: String get() = "Fake Dev Container"
        override val osFamily: EelOsFamily get() = EelOsFamily.Posix
    }

    private class ContainerPath(private val local: Path, private val fs: FileSystem) : Path by local {
        override fun getFileSystem(): FileSystem = fs
        override fun toString(): String = local.toString()
    }

    private class ContainerFileSystem(private val local: FileSystem) : FileSystem(), EelDescriptorOwner {
        override val eelDescriptor: EelDescriptor get() = Descriptor
        override fun getPath(first: String, vararg more: String): Path = ContainerPath(local.getPath(first, *more), this)
        override fun provider() = local.provider()
        override fun close() = Unit
        override fun isOpen() = true
        override fun isReadOnly() = true
        override fun getSeparator() = "/"
        override fun getRootDirectories(): Iterable<Path> = listOf(getPath(ROOT))
        override fun getFileStores(): Iterable<FileStore> = emptyList()
        override fun supportedFileAttributeViews(): Set<String> = local.supportedFileAttributeViews()
        override fun getPathMatcher(syntaxAndPattern: String) = local.getPathMatcher(syntaxAndPattern)
        override fun getUserPrincipalLookupService() = local.userPrincipalLookupService
        override fun newWatchService() = local.newWatchService()
    }
}
