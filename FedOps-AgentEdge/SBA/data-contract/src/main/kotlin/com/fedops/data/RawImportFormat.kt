package com.fedops.data

import java.io.File
import java.util.zip.ZipFile

/** Content recognition only; no claim of parse or model compatibility. */
object RawImportFormat {
    const val LIMIT = 128L * 1024 * 1024
    enum class Kind(val extension: String) { CSV("csv"), JSON_OBJECT("json"), ZIP("zip"), IDX("idx"), NPZ("npz"), GZIP("gz") }
    fun detect(file: File): Kind {
        require(file.isFile && file.length() in 1..LIMIT) { "DATA_SOURCE_SIZE_UNSUPPORTED" }
        val head = file.inputStream().use { it.readNBytesCompat(8192) }
        fun b(i: Int) = if (i < head.size) head[i].toInt() and 255 else -1
        if (b(0)==0x50 && b(1)==0x4b && ((b(2)==3 && b(3)==4)||(b(2)==5 && b(3)==6))) {
            return ZipFile(file).use { zip ->
                require(zip.size() in 1..2048) { "DATA_ARCHIVE_LIMIT" }
                val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
                require(entries.isNotEmpty() && entries.map { it.name }.distinct().size==entries.size) { "DATA_ARCHIVE_INVALID" }
                require(entries.none { it.name.startsWith('/') || it.name.contains('\\') || it.name.split('/').any { p -> p==".." } }) { "DATA_ARCHIVE_PATH_INVALID" }
                if(entries.all { it.name.endsWith(".npy",ignoreCase=true) }) Kind.NPZ else Kind.ZIP
            }
        }
        if (b(0)==0x1f && b(1)==0x8b) return Kind.GZIP
        if (b(0)==0 && b(1)==0 && b(2) in setOf(8,9,11,12,13,14) && b(3) in 1..8) return Kind.IDX
        require(head.none { (it.toInt() and 255) in 0..8 || (it.toInt() and 255) in 14..31 }) { "DATA_FORMAT_UNRECOGNIZED" }
        val text = head.toString(Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
        if(text.startsWith('{')) return Kind.JSON_OBJECT
        // A comma outside quoted fields in the first record is a CSV candidate.
        var quoted=false; var commas=0; var i=0
        while(i<text.length) {
            val c=text[i++]
            if(c=='"') { if(quoted && i<text.length && text[i]=='"') i++ else quoted=!quoted }
            else if(!quoted && c==',') commas++
            else if(!quoted && (c=='\n'||c=='\r')) break
        }
        require(commas>0 && !quoted && !text.startsWith('[')) { "DATA_FORMAT_UNRECOGNIZED" }
        return Kind.CSV
    }
    private fun java.io.InputStream.readNBytesCompat(max:Int):ByteArray {
        val bytes=ByteArray(max);var offset=0
        while(offset<max){val n=read(bytes,offset,max-offset);if(n<0)break;if(n==0)break;offset+=n}
        return bytes.copyOf(offset)
    }
}
