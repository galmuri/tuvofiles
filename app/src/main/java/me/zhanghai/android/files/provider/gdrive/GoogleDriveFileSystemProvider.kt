package me.zhanghai.android.files.provider.gdrive

import java8.nio.channels.FileChannel
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.AccessMode
import java8.nio.file.CopyOption
import java8.nio.file.DirectoryStream
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileStore
import java8.nio.file.FileSystem
import java8.nio.file.FileSystemAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.FileSystemNotFoundException
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.NotLinkException
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.ProviderMismatchException
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileAttribute
import java8.nio.file.attribute.FileAttributeView
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.provider.common.PathListDirectoryStream
import me.zhanghai.android.files.provider.common.PathObservable
import me.zhanghai.android.files.provider.common.PathObservableProvider
import me.zhanghai.android.files.provider.common.Searchable
import me.zhanghai.android.files.provider.common.WalkFileTreeSearchable
import me.zhanghai.android.files.provider.common.WatchServicePathObservable
import me.zhanghai.android.files.provider.common.decodedPathByteString
import me.zhanghai.android.files.provider.common.toAccessModes
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.common.toOpenOptions
import me.zhanghai.android.files.remote.RemoteGuard
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/** Google Drive as a file system. Files can be written only as a whole, not edited in place. */
object GoogleDriveFileSystemProvider : FileSystemProvider(), PathObservableProvider, Searchable {
    private const val SCHEME = "gdrive"

    private val HIDDEN_FILE_NAME_PREFIX = ".".toByteString()

    private val fileSystems = mutableMapOf<Authority, GoogleDriveFileSystem>()

    private val lock = Any()

    override fun getScheme(): String = SCHEME

    override fun newFileSystem(uri: URI, env: Map<String, *>): FileSystem {
        uri.requireSameScheme()
        val authority = Authority(uri.host)
        synchronized(lock) {
            if (fileSystems[authority] != null) {
                throw FileSystemAlreadyExistsException(authority.toString())
            }
            return newFileSystemLocked(authority)
        }
    }

    internal fun getOrNewFileSystem(authority: Authority): GoogleDriveFileSystem =
        synchronized(lock) { fileSystems[authority] ?: newFileSystemLocked(authority) }

    private fun newFileSystemLocked(authority: Authority): GoogleDriveFileSystem {
        val fileSystem = GoogleDriveFileSystem(this, authority)
        fileSystems[authority] = fileSystem
        return fileSystem
    }

    override fun getFileSystem(uri: URI): FileSystem {
        uri.requireSameScheme()
        val authority = Authority(uri.host)
        return synchronized(lock) { fileSystems[authority] }
            ?: throw FileSystemNotFoundException(authority.toString())
    }

    internal fun removeFileSystem(fileSystem: GoogleDriveFileSystem) {
        synchronized(lock) { fileSystems.remove(fileSystem.authority) }
    }

    override fun getPath(uri: URI): Path {
        uri.requireSameScheme()
        val path = uri.decodedPathByteString
            ?: throw IllegalArgumentException("URI must have a path")
        return getOrNewFileSystem(Authority(uri.host)).getPath(path)
    }

    private fun URI.requireSameScheme() {
        val scheme = scheme
        require(scheme == SCHEME) { "URI scheme $scheme must be $SCHEME" }
    }

    private fun Path.toGoogleDrivePath(): GoogleDrivePath =
        this as? GoogleDrivePath ?: throw ProviderMismatchException(toString())

    private fun isWriting(options: Set<OpenOption>): Boolean {
        val openOptions = options.toOpenOptions()
        return openOptions.write || openOptions.append || openOptions.truncateExisting ||
            openOptions.create || openOptions.createNew || openOptions.deleteOnClose
    }

    @Throws(IOException::class)
    override fun newInputStream(file: Path, vararg options: OpenOption): InputStream {
        RemoteGuard.checkReadable(file)
        val path = file.toGoogleDrivePath()
        if (isWriting(setOf(*options))) {
            throw UnsupportedOperationException(options.contentToString())
        }
        return GoogleDriveClient.download(path)
    }

    @Throws(IOException::class)
    override fun newOutputStream(file: Path, vararg options: OpenOption): OutputStream {
        val path = file.toGoogleDrivePath()
        RemoteGuard.checkWritable(path)
        val optionsSet = mutableSetOf(*options)
        if (optionsSet.isEmpty()) {
            optionsSet += StandardOpenOption.CREATE
            optionsSet += StandardOpenOption.TRUNCATE_EXISTING
        }
        optionsSet += StandardOpenOption.WRITE
        val openOptions = optionsSet.toOpenOptions()
        if (openOptions.append) {
            throw UnsupportedOperationException(StandardOpenOption.APPEND.toString())
        }
        if (!openOptions.truncateExisting && !openOptions.createNew) {
            throw UnsupportedOperationException("Missing ${StandardOpenOption.TRUNCATE_EXISTING}")
        }
        val metadata = GoogleDriveClient.findMetadata(path)
        if (openOptions.createNew && metadata != null) {
            throw FileAlreadyExistsException(path.toString())
        }
        if (!(openOptions.create || openOptions.createNew) && metadata == null) {
            throw NoSuchFileException(path.toString())
        }
        if (metadata != null && metadata.isDirectory) {
            throw FileSystemException(path.toString(), null, "Is a directory")
        }
        return GoogleDriveClient.upload(path, openOptions.createNew, null)
    }

    override fun newFileChannel(
        file: Path,
        options: Set<OpenOption>,
        vararg attributes: FileAttribute<*>
    ): FileChannel {
        file.toGoogleDrivePath()
        throw UnsupportedOperationException()
    }

    @Throws(IOException::class)
    override fun newByteChannel(
        file: Path,
        options: Set<OpenOption>,
        vararg attributes: FileAttribute<*>
    ): SeekableByteChannel {
        RemoteGuard.checkReadable(file)
        val path = file.toGoogleDrivePath()
        if (isWriting(options)) {
            RemoteGuard.checkWritable(path)
            // Creating an empty file then falls back to newOutputStream().
            if (options.toOpenOptions().createNew) {
                throw UnsupportedOperationException(StandardOpenOption.CREATE_NEW.toString())
            }
            throw FileSystemException(
                path.toString(), null, "Files on Google Drive can't be edited in place"
            )
        }
        if (attributes.isNotEmpty()) {
            throw UnsupportedOperationException(attributes.contentToString())
        }
        val metadata = GoogleDriveClient.getMetadata(path)
        if (metadata.isDirectory) {
            throw FileSystemException(path.toString(), null, "Is a directory")
        }
        return GoogleDriveFileByteChannel(path, metadata.size)
    }

    @Throws(IOException::class)
    override fun newDirectoryStream(
        directory: Path,
        filter: DirectoryStream.Filter<in Path>
    ): DirectoryStream<Path> {
        RemoteGuard.checkReadable(directory)
        val paths: List<Path> = GoogleDriveClient.listFolder(directory.toGoogleDrivePath())
        return PathListDirectoryStream(paths, filter)
    }

    @Throws(IOException::class)
    override fun createDirectory(directory: Path, vararg attributes: FileAttribute<*>) {
        val path = directory.toGoogleDrivePath()
        RemoteGuard.checkWritable(path)
        if (attributes.isNotEmpty()) {
            throw UnsupportedOperationException(attributes.contentToString())
        }
        GoogleDriveClient.createFolder(path)
    }

    override fun createSymbolicLink(link: Path, target: Path, vararg attributes: FileAttribute<*>) {
        link.toGoogleDrivePath()
        throw UnsupportedOperationException()
    }

    override fun createLink(link: Path, existing: Path) {
        link.toGoogleDrivePath()
        throw UnsupportedOperationException()
    }

    @Throws(IOException::class)
    override fun delete(path: Path) {
        val drivePath = path.toGoogleDrivePath()
        RemoteGuard.checkWritable(drivePath)
        GoogleDriveClient.delete(drivePath)
    }

    override fun readSymbolicLink(link: Path): Path {
        link.toGoogleDrivePath()
        throw NotLinkException(link.toString())
    }

    @Throws(IOException::class)
    override fun copy(source: Path, target: Path, vararg options: CopyOption) {
        val sourcePath = source.toGoogleDrivePath()
        val targetPath = target.toGoogleDrivePath()
        RemoteGuard.checkWritable(targetPath)
        GoogleDriveCopyMove.copy(sourcePath, targetPath, *options)
    }

    @Throws(IOException::class)
    override fun move(source: Path, target: Path, vararg options: CopyOption) {
        val sourcePath = source.toGoogleDrivePath()
        val targetPath = target.toGoogleDrivePath()
        RemoteGuard.checkWritable(sourcePath)
        RemoteGuard.checkWritable(targetPath)
        GoogleDriveCopyMove.move(sourcePath, targetPath, *options)
    }

    override fun isSameFile(path: Path, path2: Path): Boolean = path.toGoogleDrivePath() == path2

    override fun isHidden(path: Path): Boolean {
        val fileName = path.toGoogleDrivePath().fileNameByteString ?: return false
        return fileName.startsWith(HIDDEN_FILE_NAME_PREFIX)
    }

    override fun getFileStore(path: Path): FileStore {
        path.toGoogleDrivePath()
        throw UnsupportedOperationException()
    }

    @Throws(IOException::class)
    override fun checkAccess(path: Path, vararg modes: AccessMode) {
        val drivePath = path.toGoogleDrivePath()
        val accessModes = modes.toAccessModes()
        if (accessModes.execute) {
            throw UnsupportedOperationException(AccessMode.EXECUTE.toString())
        }
        GoogleDriveClient.getMetadata(drivePath)
    }

    override fun <V : FileAttributeView> getFileAttributeView(
        path: Path,
        type: Class<V>,
        vararg options: LinkOption
    ): V? {
        if (!supportsFileAttributeView(type)) {
            return null
        }
        @Suppress("UNCHECKED_CAST")
        return GoogleDriveFileAttributeView(path.toGoogleDrivePath()) as V
    }

    internal fun supportsFileAttributeView(type: Class<out FileAttributeView>): Boolean =
        type.isAssignableFrom(GoogleDriveFileAttributeView::class.java)

    @Throws(IOException::class)
    override fun <A : BasicFileAttributes> readAttributes(
        path: Path,
        type: Class<A>,
        vararg options: LinkOption
    ): A {
        if (!type.isAssignableFrom(BasicFileAttributes::class.java)) {
            throw UnsupportedOperationException(type.toString())
        }
        @Suppress("UNCHECKED_CAST")
        return GoogleDriveFileAttributeView(path.toGoogleDrivePath()).readAttributes() as A
    }

    override fun readAttributes(
        path: Path,
        attributes: String,
        vararg options: LinkOption
    ): Map<String, Any> {
        path.toGoogleDrivePath()
        throw UnsupportedOperationException()
    }

    override fun setAttribute(
        path: Path,
        attribute: String,
        value: Any,
        vararg options: LinkOption
    ) {
        path.toGoogleDrivePath()
        throw UnsupportedOperationException()
    }

    @Throws(IOException::class)
    override fun observe(path: Path, intervalMillis: Long): PathObservable =
        WatchServicePathObservable(path.toGoogleDrivePath(), intervalMillis)

    @Throws(IOException::class)
    override fun search(
        directory: Path,
        query: String,
        intervalMillis: Long,
        listener: (List<Path>) -> Unit
    ) {
        WalkFileTreeSearchable.search(
            directory.toGoogleDrivePath(), query, intervalMillis, listener
        )
    }
}
