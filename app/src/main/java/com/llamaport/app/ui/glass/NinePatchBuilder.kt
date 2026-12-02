package com.llamaport.app.ui.glass

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Builds the serialized `Res_png_9patch` chunk the platform's NinePatch parser
 * expects. Ported from exteraless (GPLv3), `NinePatchBuilder.createNinePatchChunk`,
 * kept only for the white rim masks where one draw call beats nine slices.
 *
 * Layout: 4 int8 counters, 2 reserved ints, 4 padding ints (l, r, t, b), 4 reserved
 * bytes, then xDivs, yDivs and the 3x3 colour hints. All tinting happens at draw
 * time through a PorterDuff SRC_IN filter, so every hint stays [NO_COLOR].
 */
internal object NinePatchBuilder {

    const val NO_COLOR: Int = 0x00000001

    fun createChunk(
        x1: Int,
        x2: Int,
        y1: Int,
        y2: Int,
        padLeft: Int,
        padTop: Int,
        padRight: Int,
        padBottom: Int,
        centralColorHint: Int = NO_COLOR,
    ): ByteArray {
        val xDivsCount = 2
        val yDivsCount = 2
        val colorsCount = 9
        val size = 4 + 8 + 16 + 4 + (xDivsCount + yDivsCount + colorsCount) * 4

        val buffer = ByteBuffer.allocate(size).order(ByteOrder.nativeOrder())
        buffer.put(1) // wasDeserialized
        buffer.put(xDivsCount.toByte())
        buffer.put(yDivsCount.toByte())
        buffer.put(colorsCount.toByte())

        buffer.putInt(0)
        buffer.putInt(0)

        buffer.putInt(padLeft)
        buffer.putInt(padRight)
        buffer.putInt(padTop)
        buffer.putInt(padBottom)

        buffer.putInt(0)

        buffer.putInt(x1)
        buffer.putInt(x2)
        buffer.putInt(y1)
        buffer.putInt(y2)

        repeat(4) { buffer.putInt(NO_COLOR) }
        buffer.putInt(centralColorHint)
        repeat(4) { buffer.putInt(NO_COLOR) }

        return buffer.array()
    }
}
