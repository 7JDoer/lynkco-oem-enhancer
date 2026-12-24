package com.cardesk.launcher.vehicle

/**
 * 车辆信号的**纯数学**换算（不碰 Android，可单测）。
 *
 * 口径逐条
 * - 续航：
 * - 油量：
 * - 环温：
 */
object CarSignalMath {

    /**
     * 剥到**最内层**的异常。
     *
     * ## 为什么需要
     *
     * 反射调用抛的异常会被包一层 `InvocationTargetException`，
     * 而它自己的 `message` 是 **null** ⇒ 以前只记到
     * 「InvocationTargetException: -」，什么信息都没有（真机日志实证）。
     *
     * 剥开之后看到的是车机抛的**真异常**，例如
     * `IllegalArgumentException: Invalid property type. Expected: class java.lang.Integer,
     * but was: class [B` —— **`but was: class X` 就是车机亲口告诉我们值的真实类型**。
     *
     * @param maxDepth 最多剥几层（防异常链成环）
     */
    fun rootCause(t: Throwable, maxDepth: Int = 5): Throwable {
        var cur = t
        var depth = 0
        while (depth < maxDepth) {
            val c = cur.cause
            if (c == null || c === cur) break
            cur = c
            depth++
        }
        return cur
    }

    /**
     * 把一次反射失败剥到最内层，描述成一行（外层 + 内层）。
     *
     * 格式：`外层类名: 外层消息 | cause[N]=内层类名: 内层消息`
     */
    fun describeFailure(t: Throwable, maxDepth: Int = 5): String {
        val outer = "${t.javaClass.simpleName}: ${t.message?.take(160) ?: "-"}"
        val root = rootCause(t, maxDepth)
        if (root === t) return outer
        val depth = countDepth(t, maxDepth)
        return "$outer | cause[$depth]=${root.javaClass.name}: ${root.message?.take(200) ?: "-"}"
    }

    /** 异常链的层数（自身算第 0 层）。 */
    private fun countDepth(t: Throwable, maxDepth: Int): Int {
        var cur = t
        var depth = 0
        while (depth < maxDepth) {
            val c = cur.cause
            if (c == null || c === cur) break
            cur = c
            depth++
        }
        return depth
    }

    /**
     * 续航原始值 → 公里数。
     *
     *
     * - `raw > 0` 才认；
     * - `raw <= 3000` 直接当公里数，否则除以 1000（毫米的单位）；
     * - 结果必须落在 `1..2999`。
     *
     * @return null 表示这个原始值不是有效续航
     */
    fun rangeKm(raw: Float): Int? {
        if (raw.isNaN() || raw == Float.MIN_VALUE || raw <= 0f) return null
        val km = Math.round(if (raw <= 3000f) raw else raw / 1000f)
        if (km <= 0 || km >= 3000) return null
        return km
    }

    /**
     * 车门位置原始值 → 是否关闭。
     *
     *
     * - `< 0` → 读不出来（null）；
     * - `0` → 关闭；
     * - `1` → 打开；
     * - `553844994 / 553844993 / 553779457` → 打开（车端这三个值表示「开」）；
     * - `(3, 100]` → `<= 5` 关闭，否则打开（车端用 0..100 表示开度）；
     * - 其它 → 读不出来（null）。
     *
     * ## `2` 不再算「关闭」
     *
     * `2` 是厂商的 `COMMON_VALUE_DEFAULT`（**默认值**），不是开度百分比。
     * 之前 `2..5 → 关闭` 这条分支把它判成了「门关着」。
     *
     * 而 `BCM_FUNC_DOOR_POS` 在这台车机上**根本没实现**（恒返回 255），
     * 这条分支基本没机会用上，留着只是纯风险 —— 现在按「读不出来」处理。
     *
     * @return null 表示这个原始值不是有效的开闭状态
     */
    fun interpretClosed(raw: Int): Boolean? {
        if (raw < 0) return null
        if (raw == 0) return true
        if (raw == 1) return false
        if (raw == 553844994 || raw == 553844993 || raw == 553779457) return false
        if (raw == 2 || raw > 100) return null
        return raw <= 5
    }

    /**
     * 这个原始值是不是「**固件不支持这个功能号 / 区域**」。
     *
     * ## 为什么单独拎出来
     *
     * 真机（领克 dcy11 / Android 9）诊断包里，Adapt 的四个门位全部返回 `raw=255`。
     * `255` 就是 `-1` 的无符号写法，jar 里带着这句话：
     * `is not supported for getFunctionValue BCM_FUNC_WINDOW_POS, returns -1`。
     *
     * 也就是说 `255` **不是**「门开着」，而是「**这台车不支持这么读**」。
     * 把它当成「读不出来」是对的，但**日志里要能区分**：
     * - 「不支持」→ zone / 功能号不对，要换读法；
     * - 「值解释不出来」→ 读到了但语义不明，要换映射表。
     *
     * 两种情况在桌面上的表现一样（显示 `--`），但在排障时必须分开。
     *
     * ## 把 253 / 254 也算进来
     *
     * 厂商的通用取值码（`ICarFunction`）有三个「不是真值」的：
     *
     * | 值 | 常量 | 含义 |
     * | --- | --- | --- |
     * | `253` | `COMMON_VALUE_ERROR` | 读取出错 |
     * | `254` | `COMMON_VALUE_NONE` | 无此能力 / 未定义 |
     * | `255` | `COMMON_VALUE_UNKNOWN` | 未知 / 未实现的功能号 |
     *
     * 之前只挡了 `255`，于是 `253` 会一路流进业务逻辑 ——
     * 最要命的是 **`HVAC_FUNC_TEMP` 的整型读恒返回 253**
     * （厂商源码 `CarFunctionValueImpl.java:399`）：
     * `253 / 2 = 126.5` → 被 clamp 成 **32℃**，
     * 也就是**「读不到」被伪装成「车机说 32 度」**。
     */
    fun isUnsupportedRaw(raw: Int): Boolean =
        raw == 255 || raw == 254 || raw == 253 || raw == -1 || raw == Int.MIN_VALUE

    /**
     * 车窗开闭原始值 → 是否打开（**true = 开**）。
     *
     * ## 口径
     *
     * `BCM_FUNC_WINDOW` 是**布尔**功能（不是百分比），所以只认：
     *
     * - `0` → 关（false）；
     * - `1` → 开（true）；
     * - `553844994` / `553844993` / `553779457` → 开（BCM 的「开」枚举，与车门同源）。
     *
     * 其它一律**读不出来**（null）。
     *
     * ## 为什么不套用车门那张表
     *
     * [interpretClosed] 里的 `2..5` 关闭 / `6..100` 打开是**位置百分比**的语义
     * （`BCM_FUNC_DOOR_POS` 返回的是开度）。车窗这一档返回的是**开 / 关**，
     * 把 `50` 解释成「开了一半」属于凭空捏造，所以不做。
     *
     * 文档也明确写了：车窗**开合百分比**是弱证据（`BCM_FUNC_WINDOW_POS` 可能整条
     * 不支持），**禁止**套用手机 BLE 的 `raw 2..26 → (raw-1)*4` 编码。
     * 真要拿百分比，等真机探测出 `BCM_FUNC_WINDOW_POS` 的实际值域再说。
     */
    fun interpretWindowOpen(raw: Int): Boolean? = when (raw) {
        0 -> false
        1 -> true
        553844994, 553844993, 553779457 -> true
        else -> null
    }

    /**
     * 逐扇车窗**开度** → 是否打开（**true = 开**）。
     *
     * ## 这条是才有的
     *
     * 车机端（`ecarx.adapterapi.jar`）里逐扇车窗只有一个信号：
     * `PaSpeechWinCtrlFrntLe` / `FrntRi` / `ReLe` / `ReRi`，
     * 它的 `data` 字段是**开度**（厂商给的合法区间是 `0..127`），
     * `status` 字段是 `NORMAL` / `ABNORMAL`。
     *
     * 厂商自己的取值函数（`getMappedFunctionValue`）的口径是：
     * - `data` 不在 `0..127` → 返回 `-1`（读不出来）；
     * - `status == ABNORMAL` → 返回 `-1`（读不出来）；
     * - 否则 → 返回 `data` 原值。
     *
     * 所以这里照搬同一套口径：
     *
     * - `< 0` → 读不出来（null）—— **异常 / 无数据**，不是「关着」；
     * - `0` → 关（false）；
     * - `> 0` → 开（true）。
     *
     * ## 为什么不用 [interpretWindowOpen]
     *
     * 那条是给**布尔**车窗信号（`BCM_FUNC_WINDOW`）用的；
     * 这条是给**开度**信号用的。两者值域不同，混用会把「开度 50」当成读不出来。
     *
     * ## `0` 可能是「关」，也可能是「读失败」
     *
     * 厂商的**浮点**读失败时返回 **`0.0f`，不是 `-1`**
     * （`status == ABNORMAL` / `data` 越界 / 信号为 null → 一律翻译成 `0.0f`，
     * 见文档 11 号「车窗」段）。
     * 而 `0.0f` 恰好又是「窗关着」的开度 ——
     * 于是**读不到会伪装成「窗全关」**。
     *
     * 单看数值分不开这两件事，只能靠「这个 zone 到底支不支持」来区分：
     * 调用方把 `isFunctionSupported(func, zone)` 的结论传进来，
     * 明确「不支持」时，`0` 也按「读不到」处理。
     *
     * @param supported 该区域是否被固件支持（true / false / 判不了=null）
     */
    fun interpretWindowPosition(raw: Int, supported: Boolean? = null): Boolean? = when {
        raw < 0 -> null
        supported == false -> null
        raw == 0 -> false
        else -> true
    }

    /**
     * 后备箱 / 引擎盖的开合原始值 → 是否关闭（**true = 关**）。
     *
     * ## 口径（按 jar 实测定）
     *
     * 厂商的 `getMappedFunctionValue(PaSpeechTrCtrl)` 把信号枚举翻译成 BCM 门值：
     *
     * | 信号枚举 | 翻译出的值 | 含义 |
     * | --- | --- | --- |
     * | `OPEN` | `1` | 开 |
     * | `CLOSE` | `0` | 关 |
     * | `IDLE` | `553844993` | 静止不动 —— **不确定** |
     * | `STOP` | `553844993` | 停在中间 —— **不确定** |
     *
     * 所以这里只认 `0` / `1`，其余一律**读不出来**：
     * `IDLE` / `STOP` 说成「关」或「开」都是编的。
     *
     * @param raw 原始值
     * @return true = 关；false = 开；null = 读不出来 / 不确定
     */
    fun interpretLatchClosed(raw: Int): Boolean? = when (raw) {
        0 -> true
        1 -> false
        else -> null
    }

    /**
     * 油量原始值 → 百分比。
     *
     *
     * - 油箱容量未知（`<= 0`）→ `raw` 在 `0..100` 就当百分比直接用，否则读不出来；
     * - 油箱容量很小（`0 < capacity <= 200`）→ `raw > 2 * capacity` 时先除以 1000，
     *   然后当百分比；
     * - 油箱容量已知（`> 200`）→ `raw` 在 `0..200` 且 `raw * 1000 <= 1.2 * capacity`
     *   时先乘 1000，再 `raw / capacity * 100`；
     * - 结果统一夹到 `0..100`。
     *
     * @return null 表示换算不出百分比
     */
    fun fuelPercent(raw: Float, capacity: Float): Int? {
        val cap = if (capacity == Float.MIN_VALUE) 0f else capacity
        return if (cap <= 200f) {
            if (cap <= 0f) {
                if (raw < 0f || raw > 100f) null else Math.round(raw).coerceIn(0, 100)
            } else {
                val v = if (raw > 2f * cap) raw / 1000f else raw
                Math.round(v).coerceIn(0, 100)
            }
        } else {
            var r = raw
            if (r > 0f && r <= 200f) {
                val scaled = 1000f * r
                if (scaled <= 1.2f * cap) r = scaled
            }
            Math.round((r / cap) * 100f).coerceIn(0, 100)
        }
    }

    /**
     * 车端 `ISensor` 推来的油量原始值 → 百分比（**含占位值口径**）。
     *
     * 与 [fuelPercent] 只有一处不同：**`raw <= 0` 一律当「没有数据」（null）**。
     *
     * 原因（真机实测，见 `analysis/findings/09-fuel-sensor-fix.md`）：
     * 这台车机（领克 dcy11 / Android 9）的油量传感器
     * 在**开机**和**车机服务重连**时会先推一个 `0.0` 的**占位值**，
     * 真实值（实测 `21000.0`，约 5 分钟后）才会推来。
     * 把占位值当成「油箱空了」会让桌面显示一个**假的 0%**。
     *
     * 口径取「宁可显示 `--%`，也不显示一个假的 0%」。
     */
    fun fuelPercentFromSensor(raw: Float, capacity: Float): Int? {
        if (raw <= 0f) return null
        return fuelPercent(raw, capacity)
    }

    /**
     * 油箱容量原始值 → **升**（纯函数）。
     *
     * ## 单位口径（真车实测，`analysis/findings/09-fuel-sensor-fix.md`）
     *
     * 这台车机 `getCarInfoFloat(INFO_FUEL_CAPACITY = 2097408)` 读到的容量是
     * **55263**，同一条通道的油量原始值是 **21000**（对应 38%）。
     * 反推 `21000 / 0.38 ≈ 55263` —— 两者**同单位**，
     * 且 `55263 / 1000 = 55.263 L` 正好是领克 01 的油箱容积（0.001 L 单位）。
     *
     * 但 [fuelPercent] 一直兼容「容量直接给升」的车型（`<= 200`），
     * 所以这里也保留那条分支：
     *
     * - `capacity > 200` → 按 **0.001 L** 单位，除以 1000；
     * - `0 < capacity <= 200` → 已经是**升**，直接用。
     *
     * @return null 表示容量读不到（**不猜**）
     */
    fun capacityLiters(capacityRaw: Float): Float? {
        if (capacityRaw.isNaN() || capacityRaw == Float.MIN_VALUE) return null
        if (capacityRaw <= 0f) return null
        return if (capacityRaw > 200f) capacityRaw / 1000f else capacityRaw
    }

    /**
     * 剩余油量（升）（纯函数）。
     *
     * 口径：**百分比 × 油箱容量（升）**。
     *
     * ## 为什么用百分比反推，而不是直接用原始值除以 1000
     *
     * 油量原始值有**两种形态**（见 [fuelPercent] 的换算分支）：
     * 有时是 0.001 L 单位（真车实测 21000），有时是「已经归一化的百分比」。
     * 直接除以 1000 在第二种形态下会得到 0.0 L —— **错得离谱还不报错**。
     *
     * 而百分比是桌面**已经在显示**的那个数（卡片上的 `燃料剩余 · 62%`），
     * 用它乘容量得到升数，口径与卡片上其它数字**自洽**，
     * 也顺带把「原始值的两种形态」这层复杂度挡在外面。
     *
     * 真车实测校核：`38% × 55.263 L = 21.0 L`，与原始值 `21000`（= 21.0 L）一致。
     *
     * @param percent 油量百分比；`null` / 负数 = 读不到
     * @param capacityRaw 油箱容量原始值（见 [capacityLiters]）
     * @return null 表示算不出（**不显示假的 0 L**）
     */
    fun fuelLiters(percent: Int?, capacityRaw: Float): Float? {
        if (percent == null || percent < 0) return null
        val cap = capacityLiters(capacityRaw) ?: return null
        return cap * percent / 100f
    }

    /**
     * 车端 `ISensor` 推来的**总里程**原始值 → 公里数（单位**确定就是 km**）。
     *
     * ## 为什么这条不能走 [core.VehicleStats.odometerKm] 那套换算
     *
     * 属性通道（`PERF_ODOMETER` / `ODOMETER`）的米/公里口径不明，
     * 所以老代码用「大于 10 万就当米、除以 1000」来猜。
     *
     * 而 `ISensor` 这条路的单位是**厂商写死在值域里的**：
     * `SensorPaUtil.getValue(PaDiDstTrVld)` 判 `data > 2000000 || data < 0` 即越界，
     * 即取值域 `0..2,000,000` —— 200 万**公里**是合理车龄上限，
     * 200 万**米**只有 2000 公里、不可能。所以单位就是 km。
     *
     * 走老那套猜测的话，一辆跑了 15 万公里的车会被当成
     * 「150000 米」再除以 1000 → 显示成 **150 km**，错得离谱。
     *
     * ## 为什么 `0` 判为无效
     *
     * `SensorPaUtil.getValue` 在「信号为 null」和「值越界」两种情况下
     * **都返回 `0.0f`** —— 它和真正的「0 公里」没法区分。
     * 宁可显示 `--`，也不显示一个假的 0 公里。
     *
     * @return null 表示这个原始值不是有效总里程
     */
    fun odometerKmFromSensor(raw: Float): Int? {
        if (raw.isNaN() || raw == Float.MIN_VALUE) return null
        if (raw <= 0f) return null
        // 厂商值域上限 2,000,000；超出说明车端给的不是公里数。
        if (raw > 2_000_000f) return null
        return Math.round(raw)
    }

    /**
     * 车端 `ISensor.SENSOR_TYPE_CAR_SPEED`（1048832）原始值（**m/s**）→ **km/h**。
     *
     * 双端反编译源码实证：
     * - 820A `SensorPaUtil.getValue(PaNaviVehSpeed)`：`pa.data / 100.0f`（值域 `0..12500` → `0..125 m/s` = `0..450 km/h`）；
     * - E03 `SensorPaUtil.getVehicleSpeedValuems(paSpeed, drvDes)`：`paSpeed * 0.00391`（单位 `m/s`，同文件 `getVehicleSpeedValue` 会再乘 `3.6` 才是 `km/h`）。
     *
     * 此前直接 `round(raw)` 把 m/s 当成了 km/h，导致车速显示偏小 3.6 倍、车速自动化条件阈值偏差。
     *
     * @return null 表示无效值（NaN / 负值 / 超过 125 m/s ≈ 450 km/h）
     */
    fun speedKmhFromSensorMs(raw: Float): Int? {
        if (raw.isNaN() || raw.isInfinite() || raw == Float.MIN_VALUE) return null
        if (raw < 0f || raw > 125.5f) return null
        return Math.round(raw * 3.6f)
    }

    /**
     * E03 `CarSignalManager.getVehSpdLgtSafe()`（`0x744B` = `29771`）原始整型值 → **km/h**。
     *
     * 实车行驶日志核验（E03 512）：`VehSpdLgtSafe = 0x9cc (2508)` 时，`ISensor(1048832)` 同帧输出
     * `2508 * 0.00391 = 9.80628 m/s`（即 `35.3 km/h` → `35 km/h`）；`> 18500`（如 `0x7FFF` 占位）判为无效。
     */
    fun speedKmhFromVehSpdRaw(raw: Int): Int? {
        if (raw < 0 || raw > 18_500) return null
        return Math.round(raw * 0.00391f * 3.6f)
    }

    /**
     * 在车机仅支持离散预设色表（如 E03 `CB_ML_ColorSetting` 的 7 个 ARGB 常量）时，
     * 将目标 RGB 映射到 RGB 欧氏距离最近的预设 ARGB 值。
     *
     * @param presets `getSupportedFunctionValue(SETTING_FUNC_AMBIENCE_LIGHT_COLOR_SET)` 返回的预设色表
     * @return 最近的预设值；色表为空时返回 null（调用方保持连续 RGB 写入）
     */
    fun nearestPresetColor(r: Int, g: Int, b: Int, presets: IntArray?): Int? {
        if (presets == null || presets.isEmpty()) return null
        val tr = r.coerceIn(0, 255)
        val tg = g.coerceIn(0, 255)
        val tb = b.coerceIn(0, 255)
        var best = presets[0]
        var bestDist = Long.MAX_VALUE
        for (p in presets) {
            val pr = (p ushr 16) and 0xFF
            val pg = (p ushr 8) and 0xFF
            val pb = p and 0xFF
            // 加权红绿蓝人眼感知近似距离（redmean）
            val rMean = (tr + pr) / 2L
            val dr = (tr - pr).toLong()
            val dg = (tg - pg).toLong()
            val db = (tb - pb).toLong()
            val dist = ((512L + rMean) * dr * dr shr 8) + 4L * dg * dg + ((767L - rMean) * db * db shr 8)
            if (dist < bestDist) {
                bestDist = dist
                best = p
            }
        }
        return best
    }

    /** `car_signal` 挡位信号（`29693`）映射：`1`=D、`2`=R、`0/3/4`=P（已精简去掉 N 挡显示）。 */
    fun gearFromSignal(raw: Int?): Char? = when (raw) {
        1 -> 'D'
        2 -> 'R'
        0, 3, 4 -> 'P'
        else -> null
    }

    /**
     * E03 车机极简 `P / R / D` 挡位判定（`GearIndcn` + `DrvrDesDir`）。
     *
     * E03 网关未向车机透传独立的变速箱 P 挡锁止信号（`P` 与 `N` 在车机侧同为 `GearIndcn=0`、`DrvrDesDir=3`），
     * 桌面车况屏顺应硬件边界直接精简为 `P / R / D` 三挡显示，仅依赖 100% 硬件直出的前进/倒车寄存器，零启发式误判：
     * - `GearIndcn in 1..13` 或 `DrvrDesDir == 1` → `D`
     * - `GearIndcn == 15` 或 `DrvrDesDir == 2` → `R`
     * - `GearIndcn == 0 / 14` 或 `DrvrDesDir == 3` → `P`
     */
    fun resolveE03Gear(
        gearIndcn: Int?,
        drvrDesDir: Int?,
    ): Char? {
        when (gearIndcn) {
            in 1..13 -> return 'D'
            15 -> return 'R'
        }
        when (drvrDesDir) {
            1 -> return 'D'
            2 -> return 'R'
        }
        if (gearIndcn == 0 || gearIndcn == 14 || drvrDesDir == 3) {
            return 'P'
        }
        return null
    }

    /**
     * 由**本行程油耗**反解出平均油耗（L/100km）。
     *
     * ## 为什么要反解，而不是直接拿行程油耗顶
     *
     * 厂商口径（`DrivingInfoManager`）：
     * - `getAvgFuelConsumption()` → **L/100km**；
     * - `getTripFuelConsumption()` → **L**（本行程总共烧了多少升），
     *   换算是 `avgFuel × odo / 100`。
     *
     * 这两个**差 100 倍**。之前平均油耗拿不到时直接顶行程油耗，
     * 128 km 跑掉 12.3 L 的车会显示成「12.3 L/100km」，
     * 而正确值是 `12.3 × 100 / 128 = 9.6 L/100km`。
     *
     * 按厂商公式反解即可：`avgFuel = tripFuel × 100 / tripKm`。
     *
     * @param tripFuelL 本行程油耗（**升**）
     * @param tripKm 本行程里程（**公里**）
     * @return null 表示反解不出来（任一缺失，或行程里程为 0）
     */
    fun avgFuelConsumptionFromTrip(tripFuelL: Double?, tripKm: Double?): Double? {
        if (tripFuelL == null || tripKm == null) return null
        if (tripFuelL.isNaN() || tripFuelL.isInfinite()) return null
        if (tripKm.isNaN() || tripKm.isInfinite()) return null
        if (tripFuelL < 0.0 || tripKm <= 0.0) return null
        return tripFuelL * 100.0 / tripKm
    }

    /**
     * 将 E03/CMA 仪表盘广播的 `CarSignalManager.getFuCnsAvg()` 原始整数换算为 **L/100km**。
     *
     * 口径依据（E03 512 `ecarx.car.jar` + 实车 `VehicleHal` 帧验证）：
     * - `FuCnsAvg` (`0x7356` / `29526`) 与 `DstToEmpty` / `FuLvlIndcdVal` 同属 DIM 仪表盘广播帧；
     * - 返回值为无符号定点数（CMA 仪表表显保留 1 位小数，通常分辨率 0.1，例如 `89 -> 8.9 L/100km`；
     *   部分固件分辨率 0.01，例如 `890 -> 8.90 L/100km`）；
     * - 单位字段 `FuCnsAvgUnit` (`0x7357` / `29527`) 对应 `FuCnsIndcdUnit`：
     *   `0 = L/100km`、`1 = km/L`、`2 = mpg(UK)`、`3 = mpg(US)`、`4 = UkwnUnit`；
     * - 过滤 `<= 0` 及常见位宽无效哨兵值（`0xFF / 0x1FF / 0x3FF / 0x7FF / 0xFFF / 0xFFFF`）。
     */
    fun normalizeClusterAvgFuel(raw: Int, unit: Int?): Double? {
        if (raw <= 0) return null
        if (raw == 255 || raw == 511 || raw == 1023 || raw == 2047 || raw == 4095 || raw == 65535) {
            return null
        }
        val scaled = when {
            raw in 10..450 -> raw / 10.0
            raw in 451..4500 -> raw / 100.0
            else -> return null
        }
        val l100 = when (unit) {
            1 -> if (scaled > 0.0) 100.0 / scaled else return null
            2 -> if (scaled > 0.0) 282.481 / scaled else return null
            3 -> if (scaled > 0.0) 235.215 / scaled else return null
            else -> scaled
        }
        return if (l100 in 1.0..40.0) l100 else null
    }

    /**
     * 环温原始值 → 摄氏度。
     *
     * 四舍五入后必须落在 `-40..80`，否则丢弃。
     *
     * @return null 表示这个原始值不是有效环温
     */
    fun ambientTempC(raw: Float): Int? {
        if (raw.isNaN() || raw == Float.MIN_VALUE) return null
        val t = Math.round(raw)
        return if (t in -40..80) t else null
    }

    /**
     * 将 E03/CMA `CarSignalManager.getAmbTIndcd()`（`0x7351`）原始整型解码为摄氏度（`Float`）。
     *
     * - 质量因子 `AmbTIndcdQf`（`0x7352`，`GenQf1`）：`0=Undef, 1=TmpUndef, 2=NotWithinSpcn, 3=AccurData`；
     *   当 `qf in 0..1` 且原始值为 `0` 或常见无符号满量程哨兵值（`255/511/1023/2047/4095/65535`）时判为未就绪；
     * - 物理量编码分段识别（互不重叠）：
     *   1. `800..1800`：Volvo SPA/CMA AUTOSAR 11/12-bit 定点（`factor = 0.1, offset = -100.0`，如 `1070 -> 7.0°C`）；
     *   2. `240..799`：10-bit 定点（`factor = 0.1, offset = -40.0`，如 `470 -> 7.0°C`）；
     *   3. `66..210`：8-bit 半度定点（`factor = 0.5, offset = -40.0`，如 `94 -> 7.0°C`）；
     *   4. `-45..65`：已换算有符号整度（当 `raw == 0` 且 `qf` 非有效态 `2/3` 时按未就绪过滤）；
     * - 单位枚举 `AmbTIndcdUnit`（`0x7353`）：`0=Celsius`、`1=Fahrenheit`（自动转摄氏度）。
     */
    fun normalizeAmbTIndcd(raw: Int, qf: Int?, unit: Int?): Float? {
        if (raw == Int.MIN_VALUE || raw == Int.MAX_VALUE) return null
        if (raw == 255 || raw == 511 || raw == 1023 || raw == 2047 || raw == 4095 || raw == 65535) {
            return null
        }
        val qfValid = qf == 2 || qf == 3
        if (qf != null && qf in 0..1 && !qfValid) {
            return null
        }
        val decoded = when {
            raw in 800..1800 -> raw * 0.1f - 100.0f
            raw in 240..799 -> raw * 0.1f - 40.0f
            raw in 66..210 -> raw * 0.5f - 40.0f
            raw in -45..65 -> {
                if (raw == 0 && !qfValid) return null
                raw.toFloat()
            }
            else -> return null
        }
        val celsius = if (unit == 1) {
            (decoded - 32.0f) * 5.0f / 9.0f
        } else {
            decoded
        }
        return if (!celsius.isNaN() && !celsius.isInfinite() && celsius in -45.0f..70.0f) {
            Math.round(celsius * 10.0f) / 10.0f
        } else {
            null
        }
    }

    /** E03 仪表盘 `行程2` 全程油耗还原结果（用于与 DIM 仪表表显 `ø L/100km` 对齐及诊断输出）。 */
    data class ClusterFuelReconstruction(
        val avgL100: Double,
        val totalLiters: Double,
        val effectiveKm: Double,
        val bucketedKm: Double,
        val bucketedLiters: Double,
        val tailKm: Double,
        val tailLiters: Double,
        val idleHours: Double,
        val idleLiters: Double,
        val mode: String,
    )

    /** 城市/混合路况行驶态参考均速（km/h）：高于该均速视为畅通巡航（零怠速补偿），低于该均速按驻车时长补算红绿灯怠速燃油。 */
    private const val CLUSTER_FUEL_ROLLING_REF_KMH = 35.0

    /** 领克 03（CMA 2.0TD/1.5TD）热车驻车怠速瞬时油耗（L/h，与实车仪表 P 挡表显 `0.6 l/h` 一致）。 */
    private const val CLUSTER_FUEL_IDLE_L_PER_HOUR = 0.60

    /**
     * 融合 `PA_TS_fuelStats100`（5km×20 桶）+ `PA_TS_fuelStats10`（0.5km×20 桶）+ 未满 0.5km 尾段 + 红绿灯驻车怠速燃油，
     * 还原与 E03 仪表盘 `行程2` 一致的全行程表显平均油耗（L/100km）。
     *
     * ## 根因说明（实车 27.8km 全程日志核验）
     * 1. `PA_TS_TripAverageConsumption` 仅等于 `PA_TS_fuelStats10` 20 个 0.5km 桶的算术均值（即**最近 10km 滚动窗口**），
     *    超过 10km 后会丢弃前段城市拥堵油耗（如实车 27.8km 时仅算 17.5~27.5km 高架段得 `7.55`，而仪表全程为 `8.4`）；
     * 2. `AvgEnergyInfoManager` 把未填满的 `0.0` 空桶一并除以 `20.0f`（且漏加 `data2`），导致 `<100km` 时算出 `1.61 L/100km`；
     * 3. `PA_TS_fuelStats*` 的 `formatValue` 记录了当前行程已完成的桶序号（`N10 = floor(tripKm / 0.5)`，`N100 = floor(tripKm / 5.0)`），
     *    且距离直方图仅累加行驶态里程脉冲燃油，不含红绿灯/车库驻车（`speed = 0`，仪表瞬时 `0.6 l/h`）烧掉的怠速燃油。
     */
    fun reconstructE03ClusterTripFuel(
        tripKm: Double?,
        tripDurationSec: Int?,
        stats10Buckets: FloatArray?,
        stats10Count: Int?,
        stats100Buckets: FloatArray?,
        stats100Count: Int?,
        fallbackTripAvgL100: Double?,
    ): ClusterFuelReconstruction? {
        val cleanTripKm = tripKm?.takeIf { !it.isNaN() && !it.isInfinite() && it > 0.05 }
        val s10 = stats10Buckets?.takeIf { it.size >= 20 }
        val s100 = stats100Buckets?.takeIf { it.size >= 20 }
        val n10Raw = stats10Count?.takeIf { it in 0..20_000 }
        val n100Raw = stats100Count?.takeIf { it in 0..2_000 }

        var bucketedKm = 0.0
        var bucketedLiters = 0.0
        var tailRateL100 = 0.0
        var mode = ""

        fun isValidBucket(v: Float): Boolean = !v.isNaN() && !v.isInfinite() && v > 0.05f && v < 60.0f

        fun latestTailRateFrom10(limitIndexExclusive: Int): Double {
            if (s10 == null) return 0.0
            var sum = 0.0
            var cnt = 0
            for (i in (limitIndexExclusive - 1).coerceAtMost(19) downTo 0) {
                val v = s10[i]
                if (isValidBucket(v)) {
                    sum += v.toDouble()
                    cnt++
                    if (cnt >= 3) break
                }
            }
            return if (cnt > 0) sum / cnt else 0.0
        }

        val inferredN100 = when {
            n100Raw != null && n100Raw > 0 -> n100Raw
            cleanTripKm != null && cleanTripKm >= 5.0 -> (cleanTripKm / 5.0).toInt()
            else -> 0
        }
        val inferredN10 = when {
            n10Raw != null && n10Raw > 0 -> n10Raw
            cleanTripKm != null && cleanTripKm >= 0.5 -> (cleanTripKm / 0.5).toInt()
            else -> 0
        }

        // 分支 A：行程 > 10km（优先使用 fuelStats100 前段 5km 桶 + fuelStats10 尾部余数 0.5km 桶无重叠拼接）
        if (s100 != null && (inferredN10 > 20 || (inferredN100 >= 2 && (cleanTripKm == null || cleanTripKm > 10.0)))) {
            val active100 = inferredN100.coerceIn(1, 20)
            var cnt100 = 0
            var sum100 = 0.0
            for (i in 0 until active100) {
                val v = s100[i]
                if (isValidBucket(v)) {
                    sum100 += v.toDouble()
                    cnt100++
                }
            }
            if (cnt100 > 0) {
                bucketedKm += cnt100 * 5.0
                bucketedLiters += sum100 * 5.0 / 100.0
                mode = if (inferredN100 <= 20) "full100(${cnt100}x5km)" else "win100(20x5km)"

                val rem10 = when {
                    n10Raw != null && n100Raw != null && n10Raw >= n100Raw * 10 ->
                        (n10Raw - n100Raw * 10).coerceIn(0, 19)
                    cleanTripKm != null ->
                        (((cleanTripKm - inferredN100 * 5.0).coerceAtLeast(0.0)) / 0.5).toInt().coerceIn(0, 19)
                    else -> 0
                }
                if (s10 != null && rem10 > 0) {
                    // N10 > 20 时 fuelStats10 为左移滑动队列，最新 rem10 个 0.5km 桶固定位于队尾 [20 - rem10 .. 19]
                    val startIdx = if (inferredN10 >= 20) (20 - rem10).coerceIn(0, 19) else (inferredN10 - rem10).coerceAtLeast(0)
                    val endExclusive = if (inferredN10 >= 20) 20 else inferredN10.coerceAtMost(20)
                    var cntRem = 0
                    var sumRem = 0.0
                    for (i in startIdx until endExclusive) {
                        val v = s10[i]
                        if (isValidBucket(v)) {
                            sumRem += v.toDouble()
                            cntRem++
                        }
                    }
                    if (cntRem > 0) {
                        bucketedKm += cntRem * 0.5
                        bucketedLiters += sumRem * 0.5 / 100.0
                        mode += "+rem10(${cntRem}x0.5km)"
                    }
                }
                tailRateL100 = latestTailRateFrom10(20)
                    .takeIf { it > 0.0 }
                    ?: (bucketedLiters / bucketedKm * 100.0)
            }
        }

        // 分支 B：行程 <= 10km（或 fuelStats100 尚未生成首桶），直接积分 fuelStats10 的有效 0.5km 桶
        if (bucketedKm <= 0.0 && s10 != null && inferredN10 > 0) {
            val active10 = inferredN10.coerceIn(1, 20)
            var cnt10 = 0
            var sum10 = 0.0
            for (i in 0 until active10) {
                val v = s10[i]
                if (isValidBucket(v)) {
                    sum10 += v.toDouble()
                    cnt10++
                }
            }
            if (cnt10 > 0) {
                bucketedKm = cnt10 * 0.5
                bucketedLiters = sum10 * 0.5 / 100.0
                tailRateL100 = latestTailRateFrom10(active10)
                    .takeIf { it > 0.0 }
                    ?: (bucketedLiters / bucketedKm * 100.0)
                mode = if (inferredN10 <= 20) "short10(${cnt10}x0.5km)" else "win10(20x0.5km)"
            }
        }

        // 分支 C：刚清零行程 < 0.5km 尚未产出任何桶时，退回 PA_TS_TripAverageConsumption
        if (bucketedKm <= 0.0) {
            val fb = fallbackTripAvgL100?.takeIf { !it.isNaN() && !it.isInfinite() && it in 1.0..40.0 }
                ?: return null
            val km = cleanTripKm ?: 0.5
            val liters = km * fb / 100.0
            return ClusterFuelReconstruction(
                avgL100 = fb,
                totalLiters = liters,
                effectiveKm = km,
                bucketedKm = 0.0,
                bucketedLiters = 0.0,
                tailKm = km,
                tailLiters = liters,
                idleHours = 0.0,
                idleLiters = 0.0,
                mode = "fallback_trip_avg",
            )
        }

        // 计算未满 0.5km 的当前尾段（例如 27.5 -> 27.8km 的 0.30km）
        val isSlidingOver100 = inferredN100 > 20
        val rawTailKm = when {
            cleanTripKm == null -> 0.0
            !isSlidingOver100 -> (cleanTripKm - bucketedKm).coerceIn(0.0, 0.75)
            else -> {
                val coveredTotalKm = inferredN100 * 5.0 + (bucketedKm - 100.0).coerceAtLeast(0.0)
                (cleanTripKm - coveredTotalKm).coerceIn(0.0, 0.75)
            }
        }
        val effectiveKm = if (!isSlidingOver100 && cleanTripKm != null) {
            maxOf(cleanTripKm, bucketedKm)
        } else {
            bucketedKm + rawTailKm
        }
        val tailLiters = rawTailKm * tailRateL100 / 100.0

        // 驻车怠速燃油补偿（仅当行程均速低于畅通参考速度 36.5 km/h 时生效；高速巡航 idleHours = 0 零偏移）
        var idleHours = 0.0
        var idleLiters = 0.0
        if (tripDurationSec != null && tripDurationSec > 60 && effectiveKm >= 0.5) {
            val fullTripHours = tripDurationSec / 3600.0
            val windowHours = if (cleanTripKm != null && cleanTripKm > effectiveKm + 0.5) {
                fullTripHours * (effectiveKm / cleanTripKm)
            } else {
                fullTripHours
            }
            val rollingHours = effectiveKm / CLUSTER_FUEL_ROLLING_REF_KMH
            idleHours = (windowHours - rollingHours).coerceAtLeast(0.0).coerceAtMost(windowHours * 0.70)
            idleLiters = idleHours * CLUSTER_FUEL_IDLE_L_PER_HOUR
        }

        val totalWindowLiters = bucketedLiters + tailLiters + idleLiters
        val avgL100 = (totalWindowLiters / effectiveKm) * 100.0
        if (avgL100.isNaN() || avgL100.isInfinite() || avgL100 !in 1.0..40.0) {
            return null
        }
        val fullTripLiters = if (cleanTripKm != null && cleanTripKm > effectiveKm) {
            cleanTripKm * avgL100 / 100.0
        } else {
            totalWindowLiters
        }
        return ClusterFuelReconstruction(
            avgL100 = avgL100,
            totalLiters = fullTripLiters,
            effectiveKm = effectiveKm,
            bucketedKm = bucketedKm,
            bucketedLiters = bucketedLiters,
            tailKm = rawTailKm,
            tailLiters = tailLiters,
            idleHours = idleHours,
            idleLiters = idleLiters,
            mode = mode,
        )
    }

    /**
     * 车机端 `FunctionStatus` 的**名字** → 「支不支持」三态结论。
     *
     * ## 为什么按名字而不是 ordinal
     *
     * 车机端 `com.ecarx.xui.adaptapi.FunctionStatus` 是个枚举：
     *
     * ```
     * active         支持且当前可用
     * notactive      支持但当前不可用（判不了）
     * notavailable   这台车不支持这一档
     * error          出错（判不了）
     * ```
     *
     * 枚举的 **ordinal 是实现细节**（增删一个常量就会整体错位），
     * 所以这里只认**名字**。
     *
     * @param name `FunctionStatus` 的枚举名；null / 认不出来 → 判不了
     * @return true = 支持；false = 这台车不支持；null = 判不了
     */
    fun functionSupported(name: String?): Boolean? = when (name?.lowercase()) {
        "active" -> true
        "notavailable" -> false
        else -> null
    }

    /**
     * 一个属性的**读法**（按车机登记的类型决定）。
     *
     * ## 车门属性「按类型读」的决策抽成纯函数
     *
     * 车门那组厂商属性（`PA_CP_Door*Sts` / `PA_CP_TrSts`）的类型
     * 写在**属性 id 的位域**里（`type << 16`），按 `0x70 << 16` 推断是
     * `VehiclePropertyType.BYTES` —— 也就是 `byte[]`。
     * 但那只是推断，**车机自己登记的类型才是权威**
     * （`CarPropertyConfig.getPropertyType()`）。
     *
     * 所以读之前先按类型名分派：
     * - `byte[]` → 走字节读（`getProperty(ByteArray.class, id, area)`）+ 解 varint；
     * - 数值型 → 走 `Integer` / 数值读；
     * - 问不出来 → 两种都试，**字节优先**。
     */
    enum class PropReadKind {
        /** 字节属性（`byte[]`）。 */
        BYTES,

        /** 数值属性（`Integer` / `Float` / `Short` …）。 */
        NUMERIC,

        /** 类型没问出来：两种都试。 */
        UNKNOWN,
    }

    /**
     * 按车机登记的类型名 → 读法。
     *
     * @param typeName `CarPropertyConfig.getPropertyType().simpleName`；null / `?` → [PropReadKind.UNKNOWN]
     */
    fun propReadKind(typeName: String?): PropReadKind = when {
        typeName == null || typeName.isEmpty() || typeName == "?" -> PropReadKind.UNKNOWN
        typeName.startsWith("byte", ignoreCase = true) -> PropReadKind.BYTES
        typeName in NUMERIC_TYPE_NAMES -> PropReadKind.NUMERIC
        else -> PropReadKind.UNKNOWN
    }

    /** 数值型属性的类型名（`getPropertyType()` 返回的是 Java 类型的 simpleName）。 */
    private val NUMERIC_TYPE_NAMES = setOf(
        "Integer", "int", "Short", "short", "Long", "long", "Float", "float", "Double", "double",
    )

    /**
     * 在候选属性 id 里挑一个「车机真的注册了」的。
     *
     * ## 为什么需要这个
     *
     * 同一个属性（AOSP `DOOR_POS` / `WINDOW_POS`）有两个号：
     * AOSP 标准号，和 ECARX 在自己那份 `android.car.VehiclePropertyIds` 里改过的号
     * （车门 `0x16400B00` vs `0x16401000`；车窗 `0x13400BC0` vs `0x13401000`）。
     *
     * 哪个是这台车机上真正注册的，硬编码猜不出来 ——
     * 但车机自己知道：`CarPropertyManager.getPropertyList()` 会把注册的属性全列出来。
     *
     * ## 口径
     *
     * - 候选按优先级排，**第一个在注册清单里的**胜出；
     * - 一个都没命中 → 用第一个候选（也许清单不完整，先照常用）；
     * - 清单读不到（空集合）→ 用第一个候选；
     * - 候选为空 → 返回 `0`（读不到）。
     */
    fun resolvePropertyId(candidates: IntArray, registered: Set<Int>): Int {
        if (candidates.isEmpty()) return 0
        if (registered.isEmpty()) return candidates.first()
        return candidates.firstOrNull { registered.contains(it) } ?: candidates.first()
    }
}
