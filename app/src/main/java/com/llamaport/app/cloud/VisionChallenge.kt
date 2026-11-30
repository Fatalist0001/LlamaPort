package com.llamaport.app.cloud

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.random.Random

/** Synthetic fixture only: no screenshot permission, Android graphics, history or device data. */
internal class VisionChallenge private constructor(private val colors: List<Int>) {
    val prompt = "The image contains six equal vertical color stripes. From left to right, list their colors separated by spaces. Use only these English words: red, blue, green, yellow. Do not explain."
    val png: ByteArray = encodePng()

    fun matches(answer: String): Boolean {
        val words = answer.trim().trimEnd('.').lowercase(java.util.Locale.ROOT)
            .split(Regex("[\\s,;]+"))
        return words == colors.map { NAMES[it] }
    }

    private fun encodePng(): ByteArray {
        val width = 256
        val height = 96
        val scan = ByteArrayOutputStream()
        DeflaterOutputStream(scan).use { out ->
            val row = ByteArray(1 + width * 3) // PNG filter 0 followed by RGB triples
            for (x in 0 until width) {
                val color = RGB[colors[x * colors.size / width]]
                for (i in 0..2) row[1 + x * 3 + i] = (color ushr ((2 - i) * 8)).toByte()
            }
            repeat(height) { out.write(row) }
        }
        val png = ByteArrayOutputStream()
        DataOutputStream(png).use { out ->
            out.write(byteArrayOf(0x89.toByte(), 80, 78, 71, 13, 10, 26, 10))
            fun chunk(type: String, bytes: ByteArray) {
                val name = type.toByteArray(Charsets.US_ASCII)
                out.writeInt(bytes.size); out.write(name); out.write(bytes)
                out.writeInt(CRC32().apply { update(name); update(bytes) }.value.toInt())
            }
            val header = ByteArrayOutputStream()
            DataOutputStream(header).use { h ->
                h.writeInt(width); h.writeInt(height); h.write(byteArrayOf(8, 2, 0, 0, 0))
            }
            chunk("IHDR", header.toByteArray()); chunk("IDAT", scan.toByteArray()); chunk("IEND", byteArrayOf())
        }
        return png.toByteArray()
    }

    companion object {
        private val NAMES = listOf("red", "blue", "green", "yellow")
        private val RGB = listOf(0xef1919, 0x1945ef, 0x13b528, 0xffdf00)

        fun create(random: Random = Random.Default): VisionChallenge = VisionChallenge(buildList {
            repeat(6) { add(NAMES.indices.filter { it != lastOrNull() }.random(random)) }
        })
    }
}
