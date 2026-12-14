package `in`.gauthama.galvanizer.slm

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream

/**
 * Reads one string from a GGUF file's metadata (header only; the tensors are not read). Used for the prompt format tag
 * (`general.description`) before llama.cpp loads the model, so a model this SDK cannot drive fails with a clear message.
 */
object Gguf {
    const val DESCRIPTION = "general.description"

    /** The string value of [key], or null if the file has no such key. Throws if the file is missing or not GGUF. */
    fun string(path: String, key: String = DESCRIPTION): String? =
        DataInputStream(BufferedInputStream(File(path).inputStream(), 1 shl 16)).use { read(it, key, path) }

    internal fun read(input: InputStream, key: String, source: String = "the file"): String? {
        val d = input as? DataInputStream ?: DataInputStream(input)
        val magic = ByteArray(4); d.readFully(magic)
        check(String(magic, Charsets.US_ASCII) == "GGUF") { "$source is not a GGUF file" }
        val version = u32(d)
        check(version in 2..3) { "$source: GGUF version $version is not supported" }
        u64(d) // tensor count
        val kvs = u64(d)
        for (i in 0 until kvs) {
            val k = str(d)
            val t = u32(d).toInt()
            if (k == key) return if (t == STRING) str(d) else { skip(d, t); null }
            skip(d, t)
        }
        return null
    }

    private const val STRING = 8
    private const val ARRAY = 9
    /** Byte sizes of the fixed-size value types (uint8 .. float64, bool). */
    private val SIZE = mapOf(0 to 1, 1 to 1, 2 to 2, 3 to 2, 4 to 4, 5 to 4, 6 to 4, 7 to 1, 10 to 8, 11 to 8, 12 to 8)

    private fun skip(d: DataInputStream, t: Int) {
        when (t) {
            STRING -> skipBytes(d, u64(d))
            ARRAY -> {
                val et = u32(d).toInt(); val n = u64(d)
                val size = SIZE[et]
                if (size != null) skipBytes(d, n * size) else for (i in 0 until n) skip(d, et)
            }
            else -> skipBytes(d, (SIZE[t] ?: error("unknown GGUF value type $t")).toLong())
        }
    }

    private fun skipBytes(d: DataInputStream, n: Long) {
        var left = n
        while (left > 0) {
            val s = d.skip(left)
            if (s <= 0) { if (d.read() < 0) throw EOFException("GGUF header cut short"); left-- } else left -= s
        }
    }

    private fun u32(d: DataInputStream): Long = Integer.toUnsignedLong(Integer.reverseBytes(d.readInt()))
    private fun u64(d: DataInputStream): Long = java.lang.Long.reverseBytes(d.readLong()).also { check(it >= 0) { "GGUF length too large" } }
    private fun str(d: DataInputStream): String {
        val n = u64(d); check(n < 1 shl 24) { "GGUF string too long" }
        val b = ByteArray(n.toInt()); d.readFully(b); return String(b, Charsets.UTF_8)
    }
}
