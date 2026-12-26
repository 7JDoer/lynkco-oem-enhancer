package com.cardesk.launcher.core.cloud

/**
 * 零第三方依赖 ISO/IEC 18004 标准字节模式（Byte Mode · 纠错等级 L）QR 二维码矩阵生成器（纯 Kotlin，支持 JVM 单测）。
 *
 * 支持 Version 1~7（最高容量 `154` UTF-8 字节），足以承载 `Neon Cloud` 扫码配对 URL（约 `95` 字节），
 * 输出 `BooleanArray` 方形点阵（`true` = 深色模块，`false` = 浅色模块），在车机设置页直接渲染高清无锯齿位图。
 */
object QrCodeMatrix {

    data class Matrix(
        val size: Int,
        val modules: BooleanArray,
    ) {
        fun get(row: Int, col: Int): Boolean =
            if (row in 0 until size && col in 0 until size) modules[row * size + col] else false
    }

    private data class VersionSpec(
        val version: Int,
        val totalDataCodewords: Int,
        val ecCodewordsPerBlock: Int,
        val numBlocks: Int,
        val alignCenters: IntArray,
    ) {
        val size: Int get() = 17 + version * 4
        val maxBytePayload: Int get() = totalDataCodewords - 2
    }

    // ISO/IEC 18004 Table 9 (Error Correction Level L = 0b01)
    private val SPECS = arrayOf(
        VersionSpec(1, totalDataCodewords = 19, ecCodewordsPerBlock = 7, numBlocks = 1, alignCenters = intArrayOf()),
        VersionSpec(2, totalDataCodewords = 34, ecCodewordsPerBlock = 10, numBlocks = 1, alignCenters = intArrayOf(6, 18)),
        VersionSpec(3, totalDataCodewords = 55, ecCodewordsPerBlock = 15, numBlocks = 1, alignCenters = intArrayOf(6, 22)),
        VersionSpec(4, totalDataCodewords = 80, ecCodewordsPerBlock = 20, numBlocks = 1, alignCenters = intArrayOf(6, 26)),
        VersionSpec(5, totalDataCodewords = 108, ecCodewordsPerBlock = 26, numBlocks = 1, alignCenters = intArrayOf(6, 30)),
        VersionSpec(6, totalDataCodewords = 136, ecCodewordsPerBlock = 18, numBlocks = 2, alignCenters = intArrayOf(6, 34)),
        VersionSpec(7, totalDataCodewords = 156, ecCodewordsPerBlock = 20, numBlocks = 2, alignCenters = intArrayOf(6, 22, 38)),
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if ((x and 0x100) != 0) {
                x = x xor 0x11D
            }
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    fun encode(text: String): Matrix? {
        val payload = text.toByteArray(Charsets.UTF_8)
        if (payload.isEmpty()) return null
        val spec = SPECS.firstOrNull { payload.size <= it.maxBytePayload } ?: return null

        val dataCw = buildDataCodewords(payload, spec.totalDataCodewords)
        val finalCodewords = interleaveWithEc(dataCw, spec)

        val size = spec.size
        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)
        drawFunctionPatterns(spec, baseModules, isFunction)
        placeCodewords(spec, baseModules, isFunction, finalCodewords)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestGrid = baseModules.copyOf()

        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            applyMask(size, candidate, isFunction, mask)
            drawFormatBits(size, candidate, mask)
            if (spec.version >= 7) {
                drawVersionBits(spec.version, size, candidate)
            }
            val pen = penaltyScore(size, candidate)
            if (pen < bestPenalty) {
                bestPenalty = pen
                bestMask = mask
                bestGrid = candidate
            }
        }
        // 确保最终网格写入最佳掩码的格式信息
        val out = baseModules.copyOf()
        applyMask(size, out, isFunction, bestMask)
        drawFormatBits(size, out, bestMask)
        if (spec.version >= 7) {
            drawVersionBits(spec.version, size, out)
        }
        return Matrix(size = size, modules = if (bestGrid.isNotEmpty()) out else bestGrid)
    }

    private fun buildDataCodewords(payload: ByteArray, capacity: Int): IntArray {
        val bitBuf = ArrayList<Int>(capacity * 8)
        fun pushBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                bitBuf.add((value ushr i) and 1)
            }
        }
        // Byte Mode = 0100, Character Count = 8 bits (for Version 1..9)
        pushBits(0b0100, 4)
        pushBits(payload.size, 8)
        for (b in payload) {
            pushBits(b.toInt() and 0xFF, 8)
        }
        val maxBits = capacity * 8
        val term = minOf(4, maxBits - bitBuf.size)
        repeat(term) { bitBuf.add(0) }
        while (bitBuf.size % 8 != 0) {
            bitBuf.add(0)
        }
        val out = IntArray(capacity)
        var cwIdx = 0
        var bitIdx = 0
        while (bitIdx + 7 < bitBuf.size && cwIdx < capacity) {
            var v = 0
            for (k in 0 until 8) {
                v = (v shl 1) or bitBuf[bitIdx + k]
            }
            out[cwIdx++] = v
            bitIdx += 8
        }
        var padToggle = true
        while (cwIdx < capacity) {
            out[cwIdx++] = if (padToggle) 0xEC else 0x11
            padToggle = !padToggle
        }
        return out
    }

    private fun interleaveWithEc(dataCw: IntArray, spec: VersionSpec): IntArray {
        val blockSize = spec.totalDataCodewords / spec.numBlocks
        val gen = rsGeneratorPoly(spec.ecCodewordsPerBlock)
        val dataBlocks = Array(spec.numBlocks) { b ->
            IntArray(blockSize) { i -> dataCw[b * blockSize + i] }
        }
        val ecBlocks = Array(spec.numBlocks) { b ->
            rsComputeRemainder(dataBlocks[b], gen, spec.ecCodewordsPerBlock)
        }
        val total = spec.totalDataCodewords + spec.numBlocks * spec.ecCodewordsPerBlock
        val out = IntArray(total)
        var k = 0
        for (i in 0 until blockSize) {
            for (b in 0 until spec.numBlocks) {
                out[k++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecCodewordsPerBlock) {
            for (b in 0 until spec.numBlocks) {
                out[k++] = ecBlocks[b][i]
            }
        }
        return out
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else GF_EXP[GF_LOG[a] + GF_LOG[b]]

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val root = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
        }
        // 去掉首项系数 1，保留余下 degree 项
        return IntArray(degree) { idx -> poly[idx + 1] }
    }

    private fun rsComputeRemainder(data: IntArray, genTail: IntArray, degree: Int): IntArray {
        val rem = IntArray(degree)
        for (byteVal in data) {
            val factor = byteVal xor rem[0]
            for (i in 0 until degree - 1) {
                rem[i] = rem[i + 1] xor gfMul(genTail[i], factor)
            }
            rem[degree - 1] = gfMul(genTail[degree - 1], factor)
        }
        return rem
    }

    private fun drawFunctionPatterns(spec: VersionSpec, grid: BooleanArray, isFunc: BooleanArray) {
        val size = spec.size
        fun setFunc(r: Int, c: Int, dark: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                val idx = r * size + c
                grid[idx] = dark
                isFunc[idx] = true
            }
        }

        fun drawFinder(topR: Int, leftC: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val r = topR + dr
                    val c = leftC + dc
                    if (r !in 0 until size || c !in 0 until size) continue
                    val dark = dr in 0..6 && dc in 0..6 &&
                        (dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4))
                    setFunc(r, c, dark)
                }
            }
        }

        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        // Timing patterns
        for (i in 8 until size - 8) {
            setFunc(6, i, i % 2 == 0)
            setFunc(i, 6, i % 2 == 0)
        }

        // Alignment patterns (skip corners overlapping Finder patterns)
        val centers = spec.alignCenters
        for (i in centers.indices) {
            for (j in centers.indices) {
                if ((i == 0 && j == 0) ||
                    (i == 0 && j == centers.lastIndex) ||
                    (i == centers.lastIndex && j == 0)
                ) {
                    continue
                }
                val cr = centers[i]
                val cc = centers[j]
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        val dist = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc))
                        setFunc(cr + dr, cc + dc, dist != 1)
                    }
                }
            }
        }

        // Dark module
        setFunc(size - 8, 8, true)

        // Reserve Format Info slots
        for (i in 0..8) {
            if (i != 6) {
                if (!isFunc[8 * size + i]) setFunc(8, i, false)
                if (!isFunc[i * size + 8]) setFunc(i, 8, false)
            }
        }
        for (i in 0 until 8) {
            setFunc(8, size - 1 - i, false)
        }
        for (i in 0 until 7) {
            setFunc(size - 1 - i, 8, false)
        }

        // Reserve Version Info slots (Version >= 7)
        if (spec.version >= 7) {
            for (i in 0 until 6) {
                for (j in 0 until 3) {
                    setFunc(i, size - 11 + j, false)
                    setFunc(size - 11 + j, i, false)
                }
            }
        }
    }

    private fun placeCodewords(
        spec: VersionSpec,
        grid: BooleanArray,
        isFunc: BooleanArray,
        codewords: IntArray,
    ) {
        val size = spec.size
        var bitCursor = 0
        val totalBits = codewords.size * 8
        var upward = true
        var rightCol = size - 1
        while (rightCol >= 1) {
            if (rightCol == 6) rightCol = 5
            for (step in 0 until size) {
                val r = if (upward) (size - 1 - step) else step
                for (offset in 0..1) {
                    val c = rightCol - offset
                    val idx = r * size + c
                    if (isFunc[idx]) continue
                    val dark = if (bitCursor < totalBits) {
                        val cw = codewords[bitCursor ushr 3]
                        val shift = 7 - (bitCursor and 7)
                        bitCursor++
                        ((cw ushr shift) and 1) != 0
                    } else {
                        false
                    }
                    grid[idx] = dark
                }
            }
            upward = !upward
            rightCol -= 2
        }
    }

    private fun applyMask(size: Int, grid: BooleanArray, isFunc: BooleanArray, mask: Int) {
        for (r in 0 until size) {
            for (c in 0 until size) {
                val idx = r * size + c
                if (isFunc[idx]) continue
                val invert = when (mask) {
                    0 -> (r + c) % 2 == 0
                    1 -> r % 2 == 0
                    2 -> c % 3 == 0
                    3 -> (r + c) % 3 == 0
                    4 -> ((r / 2) + (c / 3)) % 2 == 0
                    5 -> ((r * c) % 2) + ((r * c) % 3) == 0
                    6 -> (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
                    else -> (((r + c) % 2) + ((r * c) % 3)) % 2 == 0
                }
                if (invert) grid[idx] = !grid[idx]
            }
        }
    }

    private fun drawFormatBits(size: Int, grid: BooleanArray, mask: Int) {
        // EC Level L = 0b01
        val data = (0b01 shl 3) or mask
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor (((rem ushr 9) and 1) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        fun bit(i: Int): Boolean = ((bits ushr i) and 1) != 0

        // Top-left copy (MSB = bit 14 -> LSB = bit 0)
        val tlCoords = arrayOf(
            8 to 0, 8 to 1, 8 to 2, 8 to 3, 8 to 4, 8 to 5, 8 to 7, 8 to 8,
            7 to 8, 5 to 8, 4 to 8, 3 to 8, 2 to 8, 1 to 8, 0 to 8,
        )
        for (k in 0..14) {
            val (r, c) = tlCoords[k]
            grid[r * size + c] = bit(14 - k)
        }

        // Bottom-left + Top-right copy
        for (k in 0..6) {
            val r = size - 1 - k
            grid[r * size + 8] = bit(14 - k)
        }
        for (k in 7..14) {
            val c = size - 15 + k
            grid[8 * size + c] = bit(14 - k)
        }
        grid[(size - 8) * size + 8] = true
    }

    private fun drawVersionBits(version: Int, size: Int, grid: BooleanArray) {
        var rem = version
        repeat(12) {
            rem = (rem shl 1) xor (((rem ushr 11) and 1) * 0x1F25)
        }
        val bits = (version shl 12) or rem
        for (i in 0 until 18) {
            val dark = ((bits ushr i) and 1) != 0
            val a = i / 3
            val b = i % 3
            grid[a * size + (size - 11 + b)] = dark
            grid[(size - 11 + b) * size + a] = dark
        }
    }

    private fun penaltyScore(size: Int, grid: BooleanArray): Int {
        var score = 0
        // Rule 1: 5+ consecutive same-color modules in row/col
        for (r in 0 until size) {
            var runLen = 1
            for (c in 1 until size) {
                if (grid[r * size + c] == grid[r * size + c - 1]) {
                    runLen++
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else {
                    runLen = 1
                }
            }
        }
        for (c in 0 until size) {
            var runLen = 1
            for (r in 1 until size) {
                if (grid[r * size + c] == grid[(r - 1) * size + c]) {
                    runLen++
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else {
                    runLen = 1
                }
            }
        }
        // Rule 2: 2x2 blocks
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val v = grid[r * size + c]
                if (v == grid[r * size + c + 1] &&
                    v == grid[(r + 1) * size + c] &&
                    v == grid[(r + 1) * size + c + 1]
                ) {
                    score += 3
                }
            }
        }
        return score
    }
}
