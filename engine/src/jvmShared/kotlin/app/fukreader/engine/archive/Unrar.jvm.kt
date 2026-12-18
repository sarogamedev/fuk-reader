package app.fukreader.engine.archive

import com.github.junrar.Archive
import com.github.junrar.exception.RarException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

internal actual fun unrar(archive: ByteArray, size: Int): ByteArray? = guarded {
    Archive(ByteArrayInputStream(archive)).use { a ->
        val file = a.fileHeaders.firstOrNull { !it.isDirectory } ?: return null
        ByteArrayOutputStream(size).also { a.extractFile(file, it) }.toByteArray()
    }
}

internal actual fun unrarAll(archive: ByteArray, page: (String, ByteArray) -> Unit) = guarded {
    Archive(ByteArrayInputStream(archive)).use { a ->
        for (file in a.fileHeaders) if (!file.isDirectory) page(file.fileName.replace('\\', '/'), ByteArrayOutputStream().also { a.extractFile(file, it) }.toByteArray())
    }
}

private inline fun <T> guarded(block: () -> T): T = try { block() } catch (e: RarException) { throw CorruptArchive("Damaged page data") } catch (e: IndexOutOfBoundsException) { throw CorruptArchive("Damaged page data") }
