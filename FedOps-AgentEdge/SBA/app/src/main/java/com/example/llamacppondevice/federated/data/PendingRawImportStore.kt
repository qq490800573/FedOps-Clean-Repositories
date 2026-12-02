package com.example.llamacppondevice.federated.data

import com.fedops.data.RawImportFormat
import java.security.MessageDigest
import java.io.File
import java.io.InputStream

/** Private raw-import inbox. Data remains unbound until a live verified installation consumes it. */
object PendingRawImportStore {
    private val pattern=Regex("[a-f0-9]{64}\\.(csv|json|zip|idx|npz|gz)")
    private fun sha(file:File):String {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)} }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    private const val MAX_FILES=32
    private const val MAX_BYTES=256L*1024*1024
    private fun validRoot(root:File):File {
        require(root.absoluteFile==root.canonicalFile) { "RAW_IMPORT_PATH_INVALID" }
        return root
    }
    @Synchronized fun list(root:File):List<File> {
        val safe=validRoot(root)
        return safe.listFiles()?.filter { it.isFile && it.absoluteFile==it.canonicalFile && pattern.matches(it.name) }
            ?.sortedBy { it.name } ?: emptyList()
    }
    @Synchronized fun open(root:File,id:String):File {
        require(pattern.matches(id)) { "RAW_IMPORT_ID_INVALID" }
        val file=File(validRoot(root),id)
        require(file.isFile && file.absoluteFile==file.canonicalFile && sha(file)==id.substringBefore('.')) { "RAW_IMPORT_INTEGRITY_FAILED" }
        require(RawImportFormat.detect(file).extension==id.substringAfter('.')) { "RAW_IMPORT_FORMAT_CHANGED" }
        return file
    }
    @Synchronized fun stage(root:File,input:InputStream,requireSession:()->Unit):File {
        requireSession()
        val safe=validRoot(root);check(safe.isDirectory || safe.mkdirs()) { "RAW_IMPORT_STORAGE_UNAVAILABLE" }
        val existing=list(safe); val used=existing.sumOf { it.length() }
        require(existing.size<MAX_FILES && used<MAX_BYTES) { "RAW_IMPORT_STORAGE_LIMIT" }
        val tmp=File.createTempFile("raw-", ".tmp",safe)
        try {
            tmp.outputStream().use { output ->
                val buffer=ByteArray(65536);var total=0L
                while(true){val n=input.read(buffer);if(n<0)break;if(n==0)continue;total+=n
                    require(total<=RawImportFormat.LIMIT && used+total<=MAX_BYTES) { "RAW_IMPORT_STORAGE_LIMIT" }
                    output.write(buffer,0,n)
                }
            }
            val kind=RawImportFormat.detect(tmp)
            val id=sha(tmp)+"."+kind.extension
            requireSession()
            val target=File(safe,id)
            if(target.exists())return open(safe,id)
            check(tmp.renameTo(target)) { "RAW_IMPORT_COMMIT_FAILED" }
            return target
        } finally { tmp.delete() }
    }
}
