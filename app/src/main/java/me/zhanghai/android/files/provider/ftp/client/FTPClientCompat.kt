package me.zhanghai.android.files.provider.ftp.client

import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPCmd
import org.apache.commons.net.ftp.FTPFile
import java.io.File
import java.io.IOException
import java.util.Calendar
import java.util.Locale

private val DUMMY_ROOT_FTP_FILE = FTPFile().apply {
    rawListing = "Type=dir;Size=4096;Modify=19700101000000;Perm=cdeflmp; /"
    type = FTPFile.DIRECTORY_TYPE
    size = 4096
    timestamp = Calendar.getInstance().apply { timeInMillis = 0 }
    setPermission(FTPFile.USER_ACCESS, FTPFile.READ_PERMISSION, true)
    setPermission(FTPFile.USER_ACCESS, FTPFile.WRITE_PERMISSION, true)
    setPermission(FTPFile.USER_ACCESS, FTPFile.EXECUTE_PERMISSION, true)
    name = "/"
}

@Throws(IOException::class)
fun FTPClient.mlistFileCompat(pathname: String): FTPFile? {
    if (hasFeature(FTPCmd.MLST)) {
        return mlistFile(pathname)
    } else {
        val path = File(pathname)
        val parent = path.parent ?: return DUMMY_ROOT_FTP_FILE
        return mlistDirCompat(parent)?.firstOrNull { it.name == path.name }
    }
}

/**
 * Lists a directory after changing into it, without passing a path to the list command. Some servers
 * (e.g. older Serv-U) answer a list command that has a path with an entry for the directory itself,
 * so that the directory appears to contain only itself.
 */
@Throws(IOException::class)
fun FTPClient.mlistDirCompat(pathname: String): Array<FTPFile>? {
    if (!changeWorkingDirectory(pathname)) {
        return null
    }
    // Note that there is no distinct FEAT output for MLSD. The presence of the MLST feature
    // indicates that both MLST and MLSD are supported.
    // @see https://datatracker.ietf.org/doc/html/rfc3659#section-7.8
    // FTPClient silently returns an empty array even when server returns an error for unknown
    // command, so we have to rely on checking the feature.
    val files = if (hasFeature(FTPCmd.MLST)) mlistDir() else listWorkingDirectory()
    return files.filterNotNull().filterNot { it.isCurrentOrParentEntry }.toTypedArray()
}

@Throws(IOException::class)
private fun FTPClient.listWorkingDirectory(): Array<FTPFile> {
    val files = listFiles()
    if (files.isNotEmpty() || !listHiddenFiles) {
        return files
    }
    // The server may not understand "LIST -a", so try again with a plain "LIST".
    listHiddenFiles = false
    return try {
        listFiles()
    } finally {
        listHiddenFiles = true
    }
}

// MLSD may include entries for the listed directory and its parent, under their real names.
// @see https://datatracker.ietf.org/doc/html/rfc3659#section-7.5.1
private val FTPFile.isCurrentOrParentEntry: Boolean
    get() {
        val facts = rawListing?.substringBefore(' ')?.lowercase(Locale.ROOT)?.split(';')
            ?: return false
        return "type=cdir" in facts || "type=pdir" in facts
    }

@Throws(IOException::class)
fun FTPClient.setModificationTimeCompat(pathname: String, timeval: String): Boolean =
    // @see https://www.ietf.org/archive/id/draft-somers-ftp-mfxx-04.txt
    // This is frequently called during file operations, so in order to avoid wasting network
    // requests, we check the feature first which is cached locally.
    if (hasFeature(FTPCmd.MFMT)) {
        setModificationTime(pathname, timeval)
    } else {
        throw IOException("Missing feature ${FTPCmd.MFMT.command}")
    }
