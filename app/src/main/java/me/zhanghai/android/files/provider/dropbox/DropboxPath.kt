package me.zhanghai.android.files.provider.dropbox

import android.os.Parcel
import android.os.Parcelable
import java8.nio.file.FileSystem
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.ProviderMismatchException
import java8.nio.file.WatchEvent
import java8.nio.file.WatchKey
import java8.nio.file.WatchService
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.ByteStringListPath
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.UriAuthority
import me.zhanghai.android.files.util.readParcelable
import java.io.File
import java.io.IOException

internal class DropboxPath : ByteStringListPath<DropboxPath> {
    private val fileSystem: DropboxFileSystem

    constructor(
        fileSystem: DropboxFileSystem,
        path: ByteString
    ) : super(DropboxFileSystem.SEPARATOR, path) {
        this.fileSystem = fileSystem
    }

    private constructor(
        fileSystem: DropboxFileSystem,
        absolute: Boolean,
        segments: List<ByteString>
    ) : super(DropboxFileSystem.SEPARATOR, absolute, segments) {
        this.fileSystem = fileSystem
    }

    override fun isPathAbsolute(path: ByteString): Boolean =
        path.isNotEmpty() && path[0] == DropboxFileSystem.SEPARATOR

    override fun createPath(path: ByteString): DropboxPath = DropboxPath(fileSystem, path)

    override fun createPath(absolute: Boolean, segments: List<ByteString>): DropboxPath =
        DropboxPath(fileSystem, absolute, segments)

    override val uriScheme: String
        get() = DropboxFileSystemProvider.scheme

    override val uriAuthority: UriAuthority
        get() = UriAuthority(null, fileSystem.authority.host, null)

    override val defaultDirectory: DropboxPath
        get() = fileSystem.defaultDirectory

    override fun getFileSystem(): FileSystem = fileSystem

    override fun getRoot(): DropboxPath? = if (isAbsolute) fileSystem.rootDirectory else null

    @Throws(IOException::class)
    override fun toRealPath(vararg options: LinkOption): DropboxPath {
        throw UnsupportedOperationException()
    }

    override fun toFile(): File {
        throw UnsupportedOperationException()
    }

    @Throws(IOException::class)
    override fun register(
        watcher: WatchService,
        events: Array<WatchEvent.Kind<*>>,
        vararg modifiers: WatchEvent.Modifier
    ): WatchKey {
        if (watcher !is LocalWatchService) {
            throw ProviderMismatchException(watcher.toString())
        }
        return watcher.register(this, events, *modifiers)
    }

    val authority: Authority
        get() = fileSystem.authority

    private constructor(source: Parcel) : super(source) {
        fileSystem = source.readParcelable()!!
    }

    override fun writeToParcel(dest: Parcel, flags: Int) {
        super.writeToParcel(dest, flags)

        dest.writeParcelable(fileSystem, flags)
    }

    companion object {
        @JvmField
        val CREATOR = object : Parcelable.Creator<DropboxPath> {
            override fun createFromParcel(source: Parcel): DropboxPath = DropboxPath(source)

            override fun newArray(size: Int): Array<DropboxPath?> = arrayOfNulls(size)
        }
    }
}

val Path.isDropboxPath: Boolean
    get() = this is DropboxPath
