package com.cardesk.launcher.core.car3d

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * 纯深灰无拉花领克 03 **Tesla 数字孪生绘制器**：
 *
 * 1. 底层贴入 APK 内置的 `assets/car3d/lynk03_clean_darkgray.png`（透明底、无拉花、无右侧灰条、零联网）；
 * 2. 常态全关时保持极简静默（零多余绿点、零杂色角标）；
 * 3. 任意门/盖开启时，在精确测量的车身几何位置上叠加 **Tesla 风格动态警示高亮层**：
 *    - 四门（左前 / 右前 / 左后 / 右后）：自铰链向外展开 38° 半透明警示红橙扇形光晕 + 锐利高亮门翼 + 门缝光条；
 *    - 前机盖：引擎盖轮廓警示渐变填充 + 前缘抬升弧光带（原生补齐旧 32 态资源包不支持前机盖的缺口）；
 *    - 后备箱：尾门轮廓警示渐变填充 + 尾缘抬升弧光带；
 *    - 四窗（对应车门关闭且车窗开启时，如「一键透气」）：车窗玻璃侧缘柔和琥珀光条提示。
 */
object Car3dPainter {

    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val opaqueCache = java.util.WeakHashMap<Bitmap, RectF>()
    private val EMPTY_BOUNDS = RectF(0f, 0f, -1f, -1f)

    // —— 实测 `lynk03_clean_darkgray.png`（360×480）车身归一化几何 ——
    private const val FLANK_LEFT = 0.256f
    private const val FLANK_RIGHT = 0.744f
    private const val FRONT_DOOR_HINGE_Y = 0.375f
    private const val FRONT_DOOR_LEN = 0.195f
    private const val REAR_DOOR_HINGE_Y = 0.582f
    private const val REAR_DOOR_LEN = 0.185f
    private const val DOOR_SWING_RAD = 0.6632251f // 38°

    // 警示红 / 信号橙配色（高辨识，日夜均醒目）
    private const val ALERT_CORE = 0xFFFF4D4F.toInt()
    private const val ALERT_EDGE = 0xFFFF6B2B.toInt()
    private const val ALERT_HALO = 0x55FF4D4F
    private const val ALERT_FILL_START = 0x66FF4D4F
    private const val ALERT_FILL_END = 0x10FF6B2B
    private const val WINDOW_VENT_LINE = 0xD8F59E0B.toInt()
    private const val WINDOW_VENT_HALO = 0x44F59E0B

    private fun pixelBounds(bmp: Bitmap): RectF? {
        synchronized(opaqueCache) {
            opaqueCache[bmp]?.let { return if (it.isEmpty) null else it }
        }
        val bw = bmp.width
        val bh = bmp.height
        if (bw <= 0 || bh <= 0) return null
        val px = IntArray(bw * bh)
        bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
        var minX = bw
        var minY = bh
        var maxX = -1
        var maxY = -1
        for (y in 0 until bh) {
            val row = y * bw
            for (x in 0 until bw) {
                if (((px[row + x] ushr 24) and 0xFF) >= 200) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }
        val rect = if (maxX < 0) {
            EMPTY_BOUNDS
        } else {
            RectF(minX.toFloat(), minY.toFloat(), (maxX + 1).toFloat(), (maxY + 1).toFloat())
        }
        synchronized(opaqueCache) { opaqueCache[bmp] = rect }
        return if (maxX < 0) null else rect
    }

    /** 单个槽位（卡片 / 弹窗 / 车辆详情页）的绘制实例。 */
    class Scene(private val host: View) {

        /** 最近一次绘制里「车体实心像素」的外接框（画布坐标），供胎压胶囊锚定。 */
        var lastCarBounds: RectF? = null
            private set

        private var pose: CarPose? = null
        private val wingPath = Path()
        private val arcPath = Path()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        val hasPose: Boolean get() = pose != null

        fun setPose(
            context: Context,
            dir: String?,
            pose: CarPose,
            rich: Boolean,
            view: String = Car3dAssets.VIEW_TOP,
        ) {
            if (this.pose?.sameAs(pose) == true) return
            this.pose = pose
        }

        /**
         * 把内置纯深灰 03 + 数字孪生开关门/机盖/后备箱高亮层画到 [rect]。
         * 始终保持 3:4 等比居中，避免车体在任何槽位中变形。
         */
        fun paint(
            canvas: Canvas,
            context: Context,
            view: String = Car3dAssets.VIEW_TOP,
            rect: RectF,
            fit: Boolean = false,
        ): Boolean {
            if (rect.width() <= 0f || rect.height() <= 0f) return false
            val bmp = Car3dAssets.baseBitmap(context) ?: return false

            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            val dst = if (bw > 0f && bh > 0f) {
                val s = minOf(rect.width() / bw, rect.height() / bh)
                val dw = bw * s
                val dh = bh * s
                val cx = rect.centerX()
                val cy = rect.centerY()
                RectF(cx - dw / 2f, cy - dh / 2f, cx + dw / 2f, cy + dh / 2f)
            } else {
                rect
            }

            canvas.drawBitmap(bmp, null, dst, filterPaint)
            lastCarBounds = opaqueBounds(bmp, dst)

            val currentPose = pose ?: return true
            drawDigitalTwinOverlay(canvas, dst, currentPose)
            return true
        }

        private fun drawDigitalTwinOverlay(canvas: Canvas, dst: RectF, p: CarPose) {
            val w = dst.width()
            val h = dst.height()
            val unit = (w / 180f).coerceIn(0.6f, 2.2f)

            // 1. 车窗微开提示（仅当该侧车门关闭且车窗打开时，避免与开门红警混叠）
            for (i in 0 until CarPose.DOOR_COUNT) {
                if (p.windows.getOrNull(i) == true && p.doors.getOrNull(i) != true) {
                    drawWindowVent(canvas, dst, i, unit)
                }
            }

            // 2. 四门开启：Tesla 扇形门翼光晕 + 高亮门刃 + 门缝光条
            if (p.doors.getOrNull(0) == true) {
                drawDoorWing(canvas, dst, leftSide = true, hingeNormY = FRONT_DOOR_HINGE_Y, lenNorm = FRONT_DOOR_LEN, unit = unit)
            }
            if (p.doors.getOrNull(1) == true) {
                drawDoorWing(canvas, dst, leftSide = false, hingeNormY = FRONT_DOOR_HINGE_Y, lenNorm = FRONT_DOOR_LEN, unit = unit)
            }
            if (p.doors.getOrNull(2) == true) {
                drawDoorWing(canvas, dst, leftSide = true, hingeNormY = REAR_DOOR_HINGE_Y, lenNorm = REAR_DOOR_LEN, unit = unit)
            }
            if (p.doors.getOrNull(3) == true) {
                drawDoorWing(canvas, dst, leftSide = false, hingeNormY = REAR_DOOR_HINGE_Y, lenNorm = REAR_DOOR_LEN, unit = unit)
            }

            // 3. 前机盖开启：引擎盖渐变高亮 + 前缘抬升弧光
            if (p.hood) {
                drawHoodHighlight(canvas, dst, unit)
            }

            // 4. 后备箱开启：尾门渐变高亮 + 尾缘抬升弧光
            if (p.trunk) {
                drawTrunkHighlight(canvas, dst, unit)
            }
        }

        private fun drawDoorWing(
            canvas: Canvas,
            dst: RectF,
            leftSide: Boolean,
            hingeNormY: Float,
            lenNorm: Float,
            unit: Float,
        ) {
            val w = dst.width()
            val h = dst.height()
            val hx = dst.left + w * (if (leftSide) FLANK_LEFT else FLANK_RIGHT)
            val hy = dst.top + h * hingeNormY
            val doorLen = h * lenNorm
            val sillEndY = hy + doorLen

            val dx = sin(DOOR_SWING_RAD.toDouble()).toFloat() * doorLen * (if (leftSide) -1f else 1f)
            val dy = cos(DOOR_SWING_RAD.toDouble()).toFloat() * doorLen
            val tipX = hx + dx
            val tipY = hy + dy

            // 扇形外弧控制点（略向外鼓起，贴近真实门扇扫掠轨迹）
            val ctrlX = (tipX + hx) * 0.5f + (if (leftSide) -doorLen * 0.14f else doorLen * 0.14f)
            val ctrlY = sillEndY + doorLen * 0.04f

            wingPath.reset()
            wingPath.moveTo(hx, hy)
            wingPath.lineTo(tipX, tipY)
            wingPath.quadTo(ctrlX, ctrlY, hx, sillEndY)
            wingPath.close()

            fillPaint.shader = LinearGradient(
                hx,
                hy,
                tipX,
                sillEndY,
                ALERT_FILL_START,
                ALERT_FILL_END,
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(wingPath, fillPaint)
            fillPaint.shader = null

            // 车身侧门缝微亮提示线
            linePaint.color = ALERT_EDGE
            linePaint.strokeWidth = 2.0f * unit
            canvas.drawLine(hx, hy + 2f * unit, hx, sillEndY - 2f * unit, linePaint)

            // 展开门刃外光晕 + 锐利门翼核心线
            haloPaint.color = ALERT_HALO
            haloPaint.strokeWidth = 6.2f * unit
            canvas.drawLine(hx, hy, tipX, tipY, haloPaint)

            linePaint.color = ALERT_CORE
            linePaint.strokeWidth = 2.6f * unit
            canvas.drawLine(hx, hy, tipX, tipY, linePaint)

            // 门尖高亮节点
            dotPaint.color = ALERT_HALO
            canvas.drawCircle(tipX, tipY, 4.4f * unit, dotPaint)
            dotPaint.color = ALERT_CORE
            canvas.drawCircle(tipX, tipY, 2.3f * unit, dotPaint)
        }

        private fun drawHoodHighlight(canvas: Canvas, dst: RectF, unit: Float) {
            val w = dst.width()
            val h = dst.height()
            val left = dst.left + w * 0.305f
            val right = dst.left + w * 0.695f
            val cx = dst.centerX()
            val cowlY = dst.top + h * 0.275f
            val noseY = dst.top + h * 0.068f
            val tipY = dst.top + h * 0.036f

            wingPath.reset()
            wingPath.moveTo(left, cowlY)
            wingPath.lineTo(dst.left + w * 0.325f, noseY)
            wingPath.quadTo(cx, tipY, dst.left + w * 0.675f, noseY)
            wingPath.lineTo(right, cowlY)
            wingPath.quadTo(cx, cowlY - h * 0.018f, left, cowlY)
            wingPath.close()

            fillPaint.shader = LinearGradient(
                cx,
                tipY,
                cx,
                cowlY,
                ALERT_FILL_START,
                ALERT_FILL_END,
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(wingPath, fillPaint)
            fillPaint.shader = null

            // 前缘抬升弧光
            arcPath.reset()
            arcPath.moveTo(dst.left + w * 0.315f, noseY + h * 0.012f)
            arcPath.quadTo(cx, tipY - h * 0.008f, dst.left + w * 0.685f, noseY + h * 0.012f)

            haloPaint.color = ALERT_HALO
            haloPaint.strokeWidth = 6.5f * unit
            canvas.drawPath(arcPath, haloPaint)

            linePaint.color = ALERT_CORE
            linePaint.strokeWidth = 2.6f * unit
            canvas.drawPath(arcPath, linePaint)
        }

        private fun drawTrunkHighlight(canvas: Canvas, dst: RectF, unit: Float) {
            val w = dst.width()
            val h = dst.height()
            val left = dst.left + w * 0.315f
            val right = dst.left + w * 0.685f
            val cx = dst.centerX()
            val hingeY = dst.top + h * 0.840f
            val edgeY = dst.top + h * 0.946f
            val tipY = dst.top + h * 0.976f

            wingPath.reset()
            wingPath.moveTo(left, hingeY)
            wingPath.quadTo(cx, hingeY + h * 0.015f, right, hingeY)
            wingPath.lineTo(dst.left + w * 0.665f, edgeY)
            wingPath.quadTo(cx, tipY, dst.left + w * 0.335f, edgeY)
            wingPath.close()

            fillPaint.shader = LinearGradient(
                cx,
                tipY,
                cx,
                hingeY,
                ALERT_FILL_START,
                ALERT_FILL_END,
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(wingPath, fillPaint)
            fillPaint.shader = null

            // 尾缘抬升弧光
            arcPath.reset()
            arcPath.moveTo(dst.left + w * 0.320f, edgeY - h * 0.006f)
            arcPath.quadTo(cx, tipY + h * 0.008f, dst.left + w * 0.680f, edgeY - h * 0.006f)

            haloPaint.color = ALERT_HALO
            haloPaint.strokeWidth = 6.5f * unit
            canvas.drawPath(arcPath, haloPaint)

            linePaint.color = ALERT_CORE
            linePaint.strokeWidth = 2.6f * unit
            canvas.drawPath(arcPath, linePaint)
        }

        private fun drawWindowVent(canvas: Canvas, dst: RectF, index: Int, unit: Float) {
            val w = dst.width()
            val h = dst.height()
            val leftSide = (index == 0 || index == 2)
            val front = (index == 0 || index == 1)
            val wx = dst.left + w * (if (leftSide) 0.278f else 0.722f)
            val topY = dst.top + h * (if (front) 0.415f else 0.605f)
            val botY = dst.top + h * (if (front) 0.545f else 0.725f)

            haloPaint.color = WINDOW_VENT_HALO
            haloPaint.strokeWidth = 5.0f * unit
            canvas.drawLine(wx, topY, wx, botY, haloPaint)

            linePaint.color = WINDOW_VENT_LINE
            linePaint.strokeWidth = 2.0f * unit
            canvas.drawLine(wx, topY, wx, botY, linePaint)
        }

        private fun opaqueBounds(bmp: Bitmap, dst: RectF): RectF? {
            val px = pixelBounds(bmp) ?: return null
            val bw = bmp.width
            val bh = bmp.height
            if (bw <= 0 || bh <= 0) return null
            val sx = dst.width() / bw
            val sy = dst.height() / bh
            return RectF(
                dst.left + px.left * sx,
                dst.top + px.top * sy,
                dst.left + px.right * sx,
                dst.top + px.bottom * sy,
            )
        }

        fun reset() {
            pose = null
        }
    }
}
