package com.nextgenrouters.qminstaller

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Minimal telnet client: refuses all options, answers like a dumb terminal. */
class Telnet(private val host: String) {

    class Res(val code: Int, val text: String)

    private var sock: Socket? = null
    private var inp: InputStream? = null
    private var out: OutputStream? = null
    private val buf = StringBuilder()
    private var carry = ByteArray(0)

    fun connect(port: Int = Cfg.TELNET_PORT, timeoutMs: Int = 8000) {
        val s = Socket()
        s.connect(InetSocketAddress(host, port), timeoutMs)
        s.tcpNoDelay = true
        sock = s
        inp = s.getInputStream()
        out = s.getOutputStream()
    }

    fun close() {
        try { sock?.close() } catch (_: Exception) { }
    }

    fun rawOut(): OutputStream = out!!

    fun send(text: String) {
        val o = out!!
        o.write(text.toByteArray(Charsets.ISO_8859_1))
        o.flush()
    }

    fun clear() { buf.setLength(0) }

    private fun ub(b: Byte): Int = b.toInt() and 0xFF

    private fun pump(waitMs: Int) {
        val s = sock!!
        s.soTimeout = waitMs
        val tmp = ByteArray(8192)
        val n = try {
            inp!!.read(tmp)
        } catch (e: SocketTimeoutException) {
            return
        }
        if (n < 0) throw IOException("রাউটার সংযোগ বন্ধ করে দিয়েছে")
        val data = carry + tmp.copyOf(n)
        carry = ByteArray(0)
        val len = data.size
        var i = 0
        loop@ while (i < len) {
            val c = ub(data[i])
            if (c != 255) {
                if (c != 0) buf.append(c.toChar())
                i++
                continue@loop
            }
            if (i + 1 >= len) { carry = data.copyOfRange(i, len); break@loop }
            val cmd = ub(data[i + 1])
            if (cmd in 251..254) {
                if (i + 2 >= len) { carry = data.copyOfRange(i, len); break@loop }
                val opt = data[i + 2]
                // DO -> WONT, WILL -> DONT; DONT/WONT need no answer
                if (cmd == 253) {
                    out!!.write(byteArrayOf(255.toByte(), 252.toByte(), opt)); out!!.flush()
                } else if (cmd == 251) {
                    out!!.write(byteArrayOf(255.toByte(), 254.toByte(), opt)); out!!.flush()
                }
                i += 3
            } else if (cmd == 250) {
                var j = i + 2
                var found = false
                while (j + 1 < len) {
                    if (ub(data[j]) == 255 && ub(data[j + 1]) == 240) { found = true; break }
                    j++
                }
                if (!found) { carry = data.copyOfRange(i, len); break@loop }
                i = j + 2
            } else if (cmd == 255) {
                buf.append(255.toChar())
                i += 2
            } else {
                i += 2
            }
        }
    }

    /** Waits until [pattern] shows up; returns text up to and including the match, or null on timeout. */
    fun expect(pattern: Regex, timeoutMs: Long, onChunk: ((String) -> Unit)? = null): String? {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            val m = pattern.find(buf)
            if (m != null) {
                val cut = m.range.last + 1
                val text = buf.substring(0, cut)
                buf.delete(0, cut)
                return text
            }
            val left = end - System.currentTimeMillis()
            if (left <= 0) return null
            val before = buf.length
            pump(minOf(left, 500L).toInt())
            if (onChunk != null && buf.length > before) onChunk(buf.substring(before))
        }
    }

    /** Runs a shell command and returns its exit code (-999 on timeout) and the output. */
    fun exec(cmd: String, timeoutMs: Long = 20000, onChunk: ((String) -> Unit)? = null): Res {
        buf.setLength(0)
        send(cmd + "; echo QMEND_\$?_\n")
        val marker = Regex("QMEND_(\\d+)_")
        val t = expect(marker, timeoutMs, onChunk) ?: return Res(-999, buf.toString())
        val code = marker.find(t)!!.groupValues[1].toInt()
        return Res(code, t)
    }

    fun login(user: String, pass: String): Boolean {
        if (expect(Regex("(?i)login:"), 10000) == null) return false
        send(user + "\n")
        if (expect(Regex("(?i)assword:"), 8000) == null) return false
        send(pass + "\n")
        Thread.sleep(800)
        send("echo QM_\$((6*7))_OK\n")
        val r = expect(Regex("QM_42_OK|(?i)login incorrect"), 8000) ?: return false
        return r.contains("QM_42_OK")
    }
}
