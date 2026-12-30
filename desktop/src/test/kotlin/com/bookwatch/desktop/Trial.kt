package com.bookwatch.desktop

import com.bookwatch.server.Bench

/** The desktop app without its window, for trying its page in a browser. Says the address to open. */
object Trial : Bench() {
    @JvmStatic fun main(args: Array<String>) {
        val p = Program(kotlin.io.path.createTempDirectory("trial").toFile(), ForgetfulSecrets())
        val s = Service(p); p.start(); s.start()
        println("Open ${s.door}")
        Thread.currentThread().join()
    }
}
