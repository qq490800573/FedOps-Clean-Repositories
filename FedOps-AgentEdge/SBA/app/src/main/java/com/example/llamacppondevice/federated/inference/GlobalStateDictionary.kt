package com.example.llamacppondevice.federated.inference

import com.example.llamacppondevice.federated.flower.FlowerParameters
import com.example.llamacppondevice.federated.flower.FlowerTensor
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** Data-only reader for contiguous CPU float32 torch.save state dictionaries.
 * Symbols are tags. No Python code, imports, constructors or hooks are executed. */
internal object GlobalStateDictionary {
    private data class Symbol(val value: String)
    private data class Storage(val key: String, val count: Int)
    private data class Tensor(val storage: Storage, val shape: List<Int>)
    private object Mark

    private class Metadata(val bytes: ByteBuffer) {
        val stack = ArrayList<Any>()
        val memo = HashMap<Int,Any>()
        fun byte() = bytes.get().toInt() and 255
        fun pop() = stack.removeAt(stack.lastIndex)
        fun group(): List<Any> {
            val pos = stack.indexOfLast { it === Mark }
            require(pos >= 0)
            val values = stack.subList(pos + 1, stack.size).toList()
            stack.subList(pos,stack.size).clear()
            return values
        }
        fun line(): String = buildString {
            while (true) {
                val c = byte()
                if (c == 10) break
                require(c in 32..126 && length < 80)
                append(c.toChar())
            }
        }
        fun entries(dict: Any, args: List<Any>) {
            @Suppress("UNCHECKED_CAST") val target = dict as MutableMap<String,Any>
            require(args.size % 2 == 0)
            for (i in args.indices step 2) {
                val key = args[i] as String
                require(target.size < 4096 && !target.containsKey(key))
                target[key] = args[i+1]
            }
        }
        fun read(): Map<*,*> {
            require(byte()==128 && byte()==2)
            while (bytes.hasRemaining()) {
                require(stack.size < 16384 && memo.size < 16384)
                when (val op = byte()) {
                    99 -> stack.add(Symbol(line()+" "+line()))
                    113,114 -> { val index=if(op==113) byte() else bytes.int;require(index in 0..16383 && memo.put(index,stack.last())==null) }
                    104,106 -> stack.add(requireNotNull(memo[if(op==104) byte() else bytes.int]))
                    40 -> stack.add(Mark)
                    41 -> stack.add(emptyList<Any>())
                    116 -> stack.add(group())
                    133,134,135 -> { val items=List(op-132){pop()}.reversed();stack.add(items) }
                    88 -> { val length=bytes.int; require(length in 0..4096 && length<=bytes.remaining());stack.add(ByteArray(length).also { bytes.get(it) }.toString(Charsets.UTF_8)) }
                    75 -> stack.add(byte())
                    77 -> stack.add(bytes.short.toInt() and 65535)
                    74 -> stack.add(bytes.int)
                    137 -> stack.add(false)
                    125 -> stack.add(LinkedHashMap<String,Any>())
                    81 -> {
                        val v=pop() as List<*>;require(v.size==5 && v[0]=="storage" && v[1]==Symbol("torch FloatStorage") && v[3]=="cpu")
                        val key=v[2] as String;val count=v[4] as Int;require(key.matches(Regex("[0-9]+")) && count in 1..16777216)
                        stack.add(Storage(key,count))
                    }
                    82 -> {
                        val args=pop() as List<*>
                        when ((pop() as Symbol).value) {
                            "collections OrderedDict" -> {require(args.isEmpty());stack.add(LinkedHashMap<String,Any>())}
                            "torch._utils _rebuild_tensor_v2" -> {
                                require(args.size==6 && args[1]==0 && args[4]==false && (args[5] as Map<*,*>).isEmpty())
                                val storage=args[0] as Storage;val dims=(args[2] as List<*>).map { it as Int };val stride=args[3] as List<*>
                                require(dims.size in 1..8 && stride.size==dims.size)
                                var extent=1
                                for (i in dims.indices.reversed()) {require(dims[i]>0 && stride[i]==extent);extent=Math.multiplyExact(extent,dims[i])}
                                require(extent==storage.count);stack.add(Tensor(storage,dims))
                            }
                            else -> error("Unsupported checkpoint symbol")
                        }
                    }
                    115 -> {val value=pop();val key=pop();entries(stack.last(),listOf(key,value))}
                    117 -> {val pairs=group();entries(stack.last(),pairs)}
                    98 -> {val attrs=pop() as Map<*,*>;require(attrs.keys==setOf("_metadata") && attrs["_metadata"] is Map<*,*> && stack.last() is Map<*,*>)}
                    46 -> {require(!bytes.hasRemaining() && stack.size==1);return pop() as Map<*,*>}
                    else -> error("Unsupported state dictionary encoding")
                }
            }
            error("Incomplete checkpoint metadata")
        }
    }
    fun load(file: File): FlowerParameters = ZipFile(file).use { archive ->
        require(archive.size() in 3..4100)
        val names=archive.entries().asSequence().map { it.name }.toList()
        require(names.distinct().size==names.size)
        val metadata=names.single { it.matches(Regex("[^/]+/data\\.pkl")) }
        val prefix=metadata.substringBeforeLast('/')+"/"
        fun read(name:String,limit:Int):ByteArray {
            val entry=requireNotNull(archive.getEntry(prefix+name))
            require(entry.size in 1L..limit.toLong())
            return archive.getInputStream(entry).use { input ->
                val raw=ByteArray(entry.size.toInt());java.io.DataInputStream(input).readFully(raw);require(input.read()==-1);raw
            }
        }
        require(read("byteorder",8).toString(Charsets.US_ASCII)=="little")
        val rows=Metadata(ByteBuffer.wrap(read("data.pkl",1048576)).order(ByteOrder.LITTLE_ENDIAN)).read()
        require(rows.isNotEmpty() && rows.size<=4096)
        var total=0L
        val used=HashSet<String>()
        FlowerParameters(rows.map { (k,v) ->
            val t=v as Tensor
            total+=t.storage.count;require(total<=16777216 && used.add(t.storage.key))
            val raw=read("data/"+t.storage.key,t.storage.count*4);require(raw.size==t.storage.count*4)
            val buffer=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            FlowerTensor(k as String,t.shape.toIntArray(),FloatArray(t.storage.count).also { buffer.get(it);require(it.all(Float::isFinite)) })
        })
    }
}
