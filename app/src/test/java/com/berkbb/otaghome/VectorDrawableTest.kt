package com.berkbb.otaghome

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Android 8's vector renderer starts a relative move (`m`) that follows a close (`z`) from the last
 * point drawn instead of the start of the closed shape, which puts the next shape in the wrong
 * place (the "previous track" icon came out as a bar and a stray corner). Icons name the place of
 * each new shape outright (`M`).
 */
class VectorDrawableTest {

    private val resDir = listOf(File("src/main/res"), File("app/src/main/res")).firstOrNull { it.isDirectory }
        ?: File("src/main/res")

    @Test
    fun noShapeStartsWithARelativeMoveAfterAClose() {
        val pathData = Regex("""android:pathData="([^"]*)"""")
        val relativeMoveAfterClose = Regex("""[zZ][\s,]*m""")
        val drawables = resDir.listFiles { dir -> dir.isDirectory && dir.name.startsWith("drawable") }.orEmpty()
            .flatMap { it.listFiles { file -> file.extension == "xml" }.orEmpty().toList() }
        assertTrue("no drawables found under ${resDir.path}", drawables.isNotEmpty())
        val offenders = drawables.filter { file ->
            pathData.findAll(file.readText()).any { relativeMoveAfterClose.containsMatchIn(it.groupValues[1]) }
        }.map { it.name }
        assertTrue("relative move after close in: $offenders", offenders.isEmpty())
    }
}
