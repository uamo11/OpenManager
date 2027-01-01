package me.zhanghai.android.files.provider.archive.archiver
import java.io.*
import kotlin.random.Random
import kotlin.system.exitProcess
internal class Files(names: List<String>) : RarDecryptor.Input {
    val files = names.map { RandomAccessFile(it, "r") }
    val volumes = ArrayList<RarDecryptor.Volume>().also { l -> var at = 0L; for (f in files) { l += RarDecryptor.Volume(at, at + f.length()); at += f.length() } }
    var reads = 0
    override val size get() = volumes.last().end
    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        ++reads
        val i = volumes.indexOfFirst { position < it.end }; if (i < 0) return -1
        files[i].seek(position - volumes[i].start); return files[i].read(buffer, offset, minOf(length.toLong(), volumes[i].end - position).toInt())
    }
}
internal fun whole(v: RarDecryptor.View, out: OutputStream, step: (Int) -> Int) { var at = 0L; val b = ByteArray(300_000); var i = 0
    while (at < v.size) { val n = v.read(at, b, 0, step(i++)); check(n > 0); out.write(b, 0, n); at += n } }
// <password or -> <out> <rar...>
fun main(a: Array<String>) {
    val input = Files(a.drop(2)); val passwords = if (a[0] == "-") emptyList() else listOf("other", a[0])
    try {
        print("names encrypted ${RarDecryptor.hasEncryptedNames(input)}; ")
        val t = System.nanoTime(); val plan = RarDecryptor.plan(input, input.volumes, passwords)
        if (plan == null) { println("no encryption"); exitProcess(3) }
        print("plan ${(System.nanoTime() - t) / 1000000} ms, ${input.reads} reads, files ${plan.files.size}, decrypted ${plan.files.count { it != null }}; ")
        input.reads = 0; val t2 = System.nanoTime()
        File(a[1]).outputStream().buffered().use { whole(RarDecryptor.View(plan, input, true), it) { 262144 } }
        print("${File(a[1]).length()} bytes in ${(System.nanoTime() - t2) / 1000000} ms, ${input.reads} reads; ")
        val good = File(a[1]).readBytes(); val r = Random(1)
        val odd = ByteArrayOutputStream(); whole(RarDecryptor.View(plan, input, true), odd) { r.nextInt(1, if (good.size > 3_000_000) 200000 else 700) }
        check(odd.toByteArray().contentEquals(good)) { "by pieces it is not the same" }
        val view = RarDecryptor.View(plan, input, true); val b = ByteArray(5000)
        repeat(300) { val p = r.nextLong(0, good.size.toLong()); val n = view.read(p, b, 0, r.nextInt(1, 5000)); check(n > 0 && (0 until n).all { b[it] == good[p.toInt() + it] }) { "at $p it is not the same" } }
        File(a[1] + ".list").outputStream().buffered().use { whole(RarDecryptor.View(plan, input, false), it) { 262144 } }
        println("random access ok")
    } catch (e: RarDecryptor.PasswordException) { println(e.message); exitProcess(if (e.isWrong) 5 else 4) }
}
