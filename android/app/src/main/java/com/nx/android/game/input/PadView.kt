package com.nx.android.game.input

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SweepGradient
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import com.nx.android.R
import com.nx.android.data.PrefsStore
import com.nx.android.game.Native
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 虚拟手柄的绘制层（android-virtual-pad）：只画，命中判定与输入分流在 App 自己手里
 * （PadModel 的 PadHit / PadRouter），宿主只收结果（Native.padInput）。
 *
 * App 自己知道按住了什么、摇杆的帽在哪：不再每帧轮询宿主的状态，也没有「让位标志」那一套。
 * 布局来自宿主（dm_pad_layout_json）：控件的位置与大小（按屏幕密度缩放好的），还有圆角与可达范围。
 * 绘制优先用数据包自带的主题贴图（overlay/theme.tsv + 图册，与宿主主题同一套数据），没有主题时退回矢量绘制。
 *
 * 画的时候每帧不分配：贴图按控件分好组（theme.tsv 读进来时就分），名字到下标的表也是，
 * 贴图的源与目标矩形是复用的，控件表缓存着（编辑器改了它才重算）。
 */
class PadView(context: Context, private val prefs: PrefsStore, private val pack: File?, private val titleId: String?) : View(context) {

    companion object {
        const val KEY_SHOWN = "pad.shown"
        const val KEY_OPACITY = "pad.opacity"
        const val KEY_CAMERA_SENS = "pad.camera_sensitivity"
        /** 默认主题包（ergo）在 app 自己的 assets 里：移植器把整棵 nxnative 树打进了 APK */
        const val DEFAULT_THEME_DIR = "tool/nxnative/dm/android/themes/ergo"
        private const val TAG = "nx2a.pad"
        private val LABELS = mapOf("plus" to "+", "minus" to "−")
        private const val TAP_MS = 14      // 按下那一下的时长（照旧宿主 haptics_android.c 的 vib_tap）
        private const val TAP_AMP = 140    // 它的振幅（1..255）
        private const val GHOST_ALPHA = 0.30f   // 藏起来的控件在编辑器里只画这么亮（它只是一团影子）
        private const val BTN_GLOW_FADE_MS = 110f
        private const val HYBRID_RING_RATIO = 170.5f / 186f
        private const val DPAD_RING_RATIO = 232f / 272f
        private val DPAD_SPLIT_NAMES = setOf("dpad_up", "dpad_down", "dpad_left", "dpad_right")
        private val HYBRID_BUTTON_RES = mapOf(
            "y" to R.drawable.btn_y,
            "b" to R.drawable.btn_b,
            "a" to R.drawable.btn_a,
            "x" to R.drawable.btn_x,
            "l" to R.drawable.btn_l,
            "zl" to R.drawable.btn_zl,
            "r" to R.drawable.btn_r,
            "zr" to R.drawable.btn_zr,
            "ls" to R.drawable.btn_l3,
            "l3" to R.drawable.btn_l3,
            "rs" to R.drawable.btn_r3,
            "r3" to R.drawable.btn_r3,
            "minus" to R.drawable.btn_minus,
            "plus" to R.drawable.btn_plus,
            "dpad_up" to R.drawable.btn_dpad_up,
            "dpad_down" to R.drawable.btn_dpad_down,
            "dpad_left" to R.drawable.btn_dpad_left,
            "dpad_right" to R.drawable.btn_dpad_right,
        )
    }

    /** 主题从哪来：自带读数据包的 overlay/，默认读 app 里的默认主题包 */
    private class ThemeSource(
        /** 主题表（theme.tsv）的文本 */
        val text: () -> String?,
        /** 图册（atlas）的位图 */
        val atlas: (String) -> Bitmap?,
    )

    /** 一个贴图：图册里的位置与大小、相对控件中心的偏移（设计用的 CSS px） */
    private class Sp(
        val part: String, val state: String,
        val ax: Int, val ay: Int, val aw: Int, val ah: Int, val ox: Float, val oy: Float,
    )

    /** 控件的一个部分（十字键的一个方向，按键就是它自己）：静止与按住的两张贴图 */
    private class Part(val part: String) {
        var idle: Sp? = null
        var held: Sp? = null
        /** 十字键的方向位（别的控件是 0）：按住了这个方向就画它的按住贴图 */
        val dirBit: Long = PadRouter.DPAD_BITS[part] ?: 0L
    }

    /** 一个控件的贴图：装饰（在别的下面）、摇杆的帽、它的各部分 */
    private class CtlSp {
        val decor = ArrayList<Sp>(1)
        val knob = ArrayList<Sp>(1)
        val parts = ArrayList<Part>(4)
        fun part(name: String): Part {
            for (p in parts) if (p.part == name) return p
            val p = Part(name); parts.add(p); return p
        }
    }

    /** 「显示手柄」每个游戏一份（键 pad.shown.<title id>） */
    private val shownKey = if (titleId.isNullOrEmpty()) KEY_SHOWN else "$KEY_SHOWN.$titleId"

    /** 手柄的设置：自己一份文件（只有游戏页这个进程写，见 PadPrefs） */
    private val padPrefs = PadPrefs(context)

    /** 「按键风格」也是每个游戏一份（键 pad.style.<title id>） */
    private val styleKey = PadStyle.key(titleId)

    /** 藏起来的控件：也是每个游戏一份（键 pad.hidden.<title id>） */
    private val hiddenKey = PadHidden.key(titleId)
    private val defaultsV2Key = if (titleId.isNullOrEmpty()) "pad.defaults_v5" else "pad.defaults_v5.$titleId"
    private val dpadSplitKey = if (titleId.isNullOrEmpty()) "pad.dpad_split" else "pad.dpad_split.$titleId"
    private var nativeIndexOf = IntArray(0)
    private var hidden: MutableSet<String> = PadHidden.parse(padPrefs.str(hiddenKey)).toMutableSet()

    /** 当前风格：自带（主题贴图）或透明（简化的半透明形状）。它只改绘制，不动输入 */
    private var styleState: PadStyle = PadStyle.PACK

    /** 布局（宿主给的）与路由（App 自己的） */
    var layout: PadLayout = PadLayout()
        private set
    private val router = PadRouter()
    private var layoutName = "tablet"
    private var layoutVer = -1
    private var layoutW = 0f        // 布局算出来的宿主窗口尺寸
    private var layoutH = 0f
    private var player1Taken = false // 玩家 1 被物理手柄占了（有的话，虚拟手柄让位）

    /** 编辑器：控件下标 → 覆盖（拖动中的位置、大小对话框的预览）。改动只留在 App 这里，存盘时才写进宿主 */
    private class Pend(val cx: Float, val cy: Float, val s: Float)
    private val pend = HashMap<Int, Pend>()

    /** 控件表（画的时候用）：缓存着，编辑器的改动与布局重读让它失效 */
    private var controlsCache: List<PadControl>? = null

    /** 编辑器开着吗（画的时候压暗画面，给每个控件画一圈细白框） */
    var editing = false
        private set

    private var themeReady = false
    private var themeAlpha = 1f
    private var themeScale = 1f       // atlas texels per CSS px
    private var themeTravel = 10f     // CSS px
    private var designH = 0f
    private var atlas: Bitmap? = null

    /** 贴图按控件分好组：名字 → 它的贴图（读 theme.tsv 时分好，画的时候不再分） */
    private val themeByCtl = HashMap<String, CtlSp>()
    /** 每个控件（下标）的贴图：与布局里的控件一一对应 */
    private var spriteOf = ArrayList<CtlSp?>()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val stickGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val stickPath = Path()
    private var stickSweepColor = 0
    private var stickSweepShader: SweepGradient? = null
    private var wasLeftActive = false
    private var leftExpand = 0f
    private var leftAnimStartMs = 0L
    private var leftAnimFrom = 0f
    private var leftAnimTo = 0f
    private var leftLastAnchorX = 0f
    private var leftLastAnchorY = 0f
    private val ghostLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }   // 幽灵的虚线框
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val spPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dimPaint = Paint()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val customIcons = HashMap<String, Bitmap?>()
    private val hybridIcons = HashMap<Int, Bitmap?>()
    private val btnGlow = FloatArray(32)
    private val btnGlowStartMs = LongArray(32)
    private val btnGlowFrom = FloatArray(32)
    private val btnWasHeld = BooleanArray(32)

    private fun hybridButtonBitmap(name: String): Bitmap? {
        val resId = HYBRID_BUTTON_RES[name.lowercase()] ?: return null
        if (hybridIcons.containsKey(resId)) return hybridIcons[resId]
        val bmp = runCatching { BitmapFactory.decodeResource(resources, resId) }.getOrNull()
        hybridIcons[resId] = bmp
        return bmp
    }

    private fun customIconFile(name: String): File {
        val safe = name.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(File(context.filesDir, "pad_icons"), "$safe.png")
    }

    fun hasCustomIcon(name: String): Boolean = customIconFile(name).isFile

    private fun customIcon(name: String): Bitmap? {
        if (customIcons.containsKey(name)) return customIcons[name]
        val f = customIconFile(name)
        val bmp = if (f.isFile) runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() else null
        customIcons[name] = bmp
        return bmp
    }

    fun setCustomIcon(name: String, uri: Uri): Boolean = runCatching {
        val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return false
        val out = customIconFile(name)
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        customIcons[name] = bmp
        invalidate()
        true
    }.getOrDefault(false)

    fun clearCustomIcon(name: String) {
        customIconFile(name).delete()
        customIcons.remove(name)
        invalidate()
    }

    var shown: Boolean
        get() = padPrefs.bool(shownKey, true)
        set(v) { padPrefs.put(shownKey, v); pushPrefs(); answerControls(); invalidate() }
    var opacity: Int
        get() = padPrefs.str(KEY_OPACITY).toIntOrNull() ?: 60
        set(v) { padPrefs.put(KEY_OPACITY, v.coerceIn(10, 100).toString()); pushPrefs(); invalidate() }
    var cameraSensitivity: Int
        get() = (padPrefs.str(KEY_CAMERA_SENS).toIntOrNull() ?: 300).coerceIn(50, 300)
        set(v) { padPrefs.put(KEY_CAMERA_SENS, v.coerceIn(50, 300).toString()) }
    var stickBorderColor: Int
        get() = prefs.prefs.getInt(PrefsStore.PAD_STICK_COLOR, PrefsStore.DEFAULT_STICK_COLOR)
        set(v) {
            val c = v or (0xFF shl 24)
            if (prefs.prefs.getInt(PrefsStore.PAD_STICK_COLOR, PrefsStore.DEFAULT_STICK_COLOR) == c) return
            prefs.prefs.edit().putInt(PrefsStore.PAD_STICK_COLOR, c).apply()
            stickSweepColor = 0
            stickSweepShader = null
            invalidate()
        }
    var anchoredLeftStick: Boolean
        get() = prefs.prefs.getBoolean(PrefsStore.PAD_STICK_ANCHORED, true)
        set(v) {
            prefs.prefs.edit().putBoolean(PrefsStore.PAD_STICK_ANCHORED, v).apply()
        }

    private var cameraLoopRunning = false
    private var lastCameraFrameNs = 0L

    private val cameraFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!cameraLoopRunning) return
            val dtSec = if (lastCameraFrameNs > 0L) {
                ((frameTimeNanos - lastCameraFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.033f)
            } else {
                0.016f
            }
            lastCameraFrameNs = frameTimeNanos
            val (rx, ry) = router.drainRightCamera(dtSec, SystemClock.uptimeMillis())
            val changed = rx != out.rx || ry != out.ry
            out.rx = rx
            out.ry = ry
            runCatching {
                Native.padInput(out.buttons, out.lx, out.ly, out.rx, out.ry, out.ids, out.xs, out.ys)
            }
            if (changed || router.isStickActive(true)) invalidate()
            if (router.isStickActive(true) || router.hasPendingRightCamera()) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                cameraLoopRunning = false
                lastCameraFrameNs = 0L
            }
        }
    }

    private fun startCameraLoop() {
        if (cameraLoopRunning) return
        cameraLoopRunning = true
        lastCameraFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(cameraFrameCallback)
    }

    private fun stopCameraLoop() {
        if (!cameraLoopRunning && lastCameraFrameNs == 0L) return
        cameraLoopRunning = false
        lastCameraFrameNs = 0L
        Choreographer.getInstance().removeFrameCallback(cameraFrameCallback)
    }

    /**
     * 按键风格：自带（数据包的主题贴图）或默认（app 里的默认主题包）。
     * 换个风格只动绘制的主题状态——路由器的按键状态不碰（不会出现「幽灵按键」）。
     */
    var style: PadStyle
        get() = styleState
        set(v) {
            if (v == styleState) return
            styleState = v
            padPrefs.put(styleKey, v.key)
            applyStyle()
        }

    init {
        // 迁移：旧版本把手柄的设置写在 nx2a 里（那文件主进程也在写，会互相覆盖），
        // 第一次见到这个游戏时把它们搬进手柄自己的文件。
        // --touch 的数据包写着 overlay=0（手柄先藏着），而宿主会重写 settings.txt
        // （那两项不再由它保存），所以第一次见到就由 App 收下
        if (!padPrefs.contains(shownKey)) {
            val old = prefs.prefs
            padPrefs.put(shownKey, when {
                old.contains(shownKey) -> old.getBoolean(shownKey, true)
                old.contains(KEY_SHOWN) -> old.getBoolean(KEY_SHOWN, true)   // 旧版的全局开关
                else -> true
            })
        }
        if (!padPrefs.contains(hiddenKey)) {
            hidden.add("stick_r")
            padPrefs.put(hiddenKey, PadHidden.format(hidden))
        }
        if (!padPrefs.contains(KEY_OPACITY)) padPrefs.put(KEY_OPACITY, prefs.str(KEY_OPACITY, "60"))
        // 风格：玩家上次选的那套（没选过或认不出来就是自带）
        styleState = PadStyle.of(padPrefs.str(styleKey))
    }

    /** 数据包的第一份设置里写着 overlay=0 吗（--touch 的游戏：手柄先藏着） */
    private fun packSaysHidden(): Boolean = runCatching {
        val f = pack?.let { File(it, "settings.txt") } ?: return@runCatching false
        if (!f.isFile) return@runCatching false
        f.readLines().any { it.trim().startsWith("overlay=0") }
    }.getOrDefault(false)

    /** 把这两个值告诉宿主（宿主只留运行时的副本） */
    private fun pushPrefs() = runCatching { Native.padPrefs(shown, opacity) }   // 宿主还没载入时跳过

    /**
     * 手柄可见吗（玩家 1 被物理手柄占了才让位）。
     *
     * 玩家 1 永远是手机（抽屉的「谁玩谁」那一页这么写）：触屏的虚拟按键是玩家 1 的手柄。
     * 所以物理手柄占着玩家 1 时它让位；那只物理手柄被指派给玩家 2 之后，虚拟按键就是玩家 1 的了，
     * 两个人一起玩（双人成行那样）才凑得齐。
     */
    fun visible(): Boolean = shown && !player1Taken

    /**
     * 手柄回答触摸吗（它回答就是按键，不回答就每一根手指都是游戏的触摸）。
     *
     * 规矩照旧宿主 overlay_layout.h 的 ov_answer：画出来=全部控件回答，藏着=什么都不回答。
     * 手柄让位时也是这样（front_player.c 的注释：这时每一根触摸都是游戏的）。
     * 手柄藏起来时它看不见，所以它不能还按着键，也不能还抢触摸。
     */
    private fun answering(): Boolean = visible()

    /** 上一次它回答吗（null = 还没看过：第一次只看，不放键） */
    private var answeringLast: Boolean? = null

    /** 空的控件表：没有控件命中，每一根手指都是游戏的触摸（空列表是个单例，不分配） */
    private val noCtrls = emptyList<PadControl>()

    /**
     * 这一刻该给宿主什么控件：手柄画着就给它全部，藏着就一个都不给
     * （藏着的那一片地方不回答：每一根手指都是游戏的触摸）。
     *
     * 刚藏起来（或刚出现）时：手里按着的键放掉（藏了就没人看得见它按着），
     * 摇杆的量与菜单按钮的按住也跟着放，并且告诉宿主「没有键按着了」
     * （宿主只收 App 给的结果；游戏的触点照旧留着，那是 out 里上一次路由出来的）。
     */
    private fun answerControls(): List<PadControl> {
        val a = answering()
        if (answeringLast != null && a != answeringLast) {
            answeringLast = a
            stopCameraLoop()
            router.release()
            lastButtons = 0L
            out.rx = 0; out.ry = 0
            runCatching { Native.padInput(0, 0, 0, 0, 0, out.ids, out.xs, out.ys) }
        }
        answeringLast = a
        return if (a) controls() else noCtrls
    }

    /** 玩家 1 被物理手柄占了没有（App 算的：在用的手柄里有玩家 1 的那份） */
    fun setPlayer1Taken(taken: Boolean) {
        if (player1Taken == taken) return
        player1Taken = taken
        answerControls()
        invalidate()
    }

    // ---- 布局：宿主给的，版本或窗口尺寸变了就重读 ----

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        fetchLayout()
        loadTheme()
    }

    override fun onDetachedFromWindow() {
        stopCameraLoop()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            stopCameraLoop()
            router.release()
            lastButtons = 0L
            out.rx = 0; out.ry = 0
            runCatching { Native.padInput(0, 0, 0, 0, 0, out.ids, out.xs, out.ys) }
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w > 0 && h > 0 && (w != ow || h != oh)) fetchLayout()   // 尺寸一变（旋转/满屏切换）重拉布局
    }

    private fun applySplitDpad(l: PadLayout): PadLayout {
        if (l.controls.any { it.name == "dpad_up" }) {
            nativeIndexOf = IntArray(l.controls.size) { it }
            return l
        }
        val aspect = if (l.w > 0f && l.h > 0f) l.w / l.h else 1f
        val savedRaw = padPrefs.str(dpadSplitKey)
        val savedObj = runCatching { if (savedRaw.isNotEmpty()) JSONObject(savedRaw) else null }.getOrNull()
        val outControls = ArrayList<PadControl>(l.controls.size + 3)
        val nativeIdxList = ArrayList<Int>(l.controls.size + 3)
        for ((ni, c) in l.controls.withIndex()) {
            if (c.isDpad) {
                val baseButtons = splitLegacyDpad(c, l.scale)
                val toSave = savedObj ?: JSONObject()
                for (b in baseButtons) {
                    val entry = savedObj?.optJSONObject(b.name)
                    if (entry != null) {
                        val scx = entry.optDouble("cx", (b.cx / aspect).toDouble()).toFloat() * aspect
                        val scy = entry.optDouble("cy", b.cy.toDouble()).toFloat()
                        val ss = entry.optDouble("s", b.s.toDouble()).toFloat()
                        outControls.add(padResized(b, ss, l.scale, scx, scy))
                    } else {
                        val (defCx, defCy) = when (b.name) {
                            "dpad_left" -> 0.050f to 0.255f
                            "dpad_right" -> 0.047f to 0.555f
                            "dpad_up" -> 0.239f to 0.861f
                            "dpad_down" -> 0.311f to 0.859f
                            else -> (b.cx / aspect) to b.cy
                        }
                        toSave.put(b.name, JSONObject().apply {
                            put("cx", defCx.toDouble())
                            put("cy", defCy.toDouble())
                            put("s", b.s.toDouble())
                        })
                        outControls.add(padResized(b, b.s, l.scale, defCx * aspect, defCy))
                    }
                    nativeIdxList.add(-1)
                }
                if (savedObj == null) {
                    padPrefs.put(dpadSplitKey, toSave.toString())
                }
            } else {
                outControls.add(c)
                nativeIdxList.add(ni)
            }
        }
        nativeIndexOf = nativeIdxList.toIntArray()
        return l.copy(controls = outControls)
    }

    /** 布局重读（宿主的版本号或窗口尺寸变了） */
    fun fetchLayout() {
        runCatching {
            val o = JSONObject(Native.padLayout())
            var l = PadLayout.parse(o.toString())
            if (l.w <= 0f || l.h <= 0f) return   // 宿主还没拿到窗口：这份布局没有意义，等下一次
            if (!padPrefs.bool(defaultsV2Key, false) && l.controls.isNotEmpty()) {
                padPrefs.put(defaultsV2Key, true)
                padPrefs.put(dpadSplitKey, "")
                var changed = false
                for ((i, c) in l.controls.withIndex()) {
                    val spec = when (c.name.lowercase()) {
                        "menu" -> Triple(0.4940f, 0.0860f, 1.000f)
                        "plus" -> Triple(0.9660f, 0.1460f, 1.000f)
                        "minus" -> Triple(0.1250f, 0.2530f, 1.000f)
                        "l" -> Triple(0.0684f, 0.4776f, 1.150f)
                        "r" -> Triple(0.7022f, 0.6685f, 1.300f)
                        "rs", "r3" -> Triple(0.9325f, 0.3935f, 1.000f)
                        "zl" -> Triple(0.7927f, 0.4534f, 1.250f)
                        "b" -> Triple(0.1671f, 0.3750f, 1.000f)
                        "x" -> Triple(0.9413f, 0.8370f, 0.800f)
                        "y" -> Triple(0.9372f, 0.6253f, 0.800f)
                        "zr" -> Triple(0.7748f, 0.8016f, 1.550f)
                        "stick_l" -> Triple(0.1571f, 0.6753f, 0.800f)
                        "a" -> Triple(0.9343f, 0.5120f, 1.000f)
                        "ls", "l3" -> Triple(0.9384f, 0.7292f, 0.950f)
                        "stick_r" -> Triple(0.6303f, 0.9234f, 0.500f)
                        else -> null
                    }
                    if (spec != null) {
                        Native.padLayoutSet(i, spec.first, spec.second, spec.third)
                        changed = true
                    }
                }
                if (changed) {
                    Native.padLayoutSave()
                    l = PadLayout.parse(JSONObject(Native.padLayout()).toString())
                }
            }
            l = applySplitDpad(l)
            layoutVer = l.ver
            layoutW = l.w; layoutH = l.h
            if (l.name != layoutName) { layoutName = l.name; loadTheme() }   // 布局换了（旋转跨过 1.9）：图册与精灵跟着换
            layout = l
            controlsCache = null
            buildCtlIndex()
            invalidate()
        }
    }

    /** 控件的名字 → 它在布局里的下标（画的时候不用每帧在列表里找） */
    private fun buildCtlIndex() {
        spriteOf = ArrayList(layout.controls.size)
        for (c in layout.controls) spriteOf.add(themeByCtl[c.name])
    }

    // ---- 触摸：路由，然后把结果送给宿主 ----

    /** 触摸的快照（复用的：一次触摸不分配） */
    private val tIds = IntArray(16)
    private val tXs = FloatArray(16)
    private val tYs = FloatArray(16)
    private val out = PadOutput()

    /**
     * 一次触摸：算出每个手指落在哪个控件上，给游戏按键位、摇杆与触点。
     * 返回 true：这个事件 App 吃掉了（游戏的触点已经由路由分好）。
     */
    fun onTouch(e: MotionEvent): Boolean {
        val n = minOf(e.pointerCount, 16)
        for (i in 0 until n) { tIds[i] = e.getPointerId(i); tXs[i] = e.getX(i); tYs[i] = e.getY(i) }
        // 手柄画着才回答触摸：藏起来的时候它那片地方什么都不回答，每根手指都是游戏的触摸
        // （旧宿主 overlay_layout.h 的 ov_answer：画出来=全部控件回答，藏着=什么都不回答；
        // 手柄让位时也是这样）
        val ctrls = answerControls()
        // actionMasked，不是 action：getAction() 给的是「动作 | 手指下标 << 8」的合成值，
        // 第二根手指的 POINTER_DOWN 是 261 而不是 5，路由就认不出来（那样两个键不能一起按）
        router.route(e.actionMasked, e.actionIndex, tIds, tXs, tYs, n, ctrls, height.toFloat(), out, width.toFloat(), cameraSensitivity / 100f, e.eventTime, anchoredLeftStick)
        // 菜单按钮：拖动就是挪按钮（立刻存进宿主的布局），点按就是开抽屉
        if (router.menuPointer >= 0) {
            val i = tIds.indexOf(router.menuPointer)
            if (i >= 0 && router.menuMoved(tXs[i], tYs[i], height.toFloat())) {
                val c = ctrls.indexOfFirst { it.isMenu }
                if (c >= 0) {
                    val pos = router.menuPosition(tXs[i], tYs[i], ctrls[c], width.toFloat(), height.toFloat())
                    runCatching {
                        Native.padLayoutSet(c, pos.first, pos.second, ctrls[c].s)
                        Native.padLayoutSave()
                    }
                    fetchLayout()
                }
            }
        }
        if (router.takeMenuTap()) onMenuTapped()
        runCatching {
            Native.padInput(out.buttons, out.lx, out.ly, out.rx, out.ry, out.ids, out.xs, out.ys)
        }
        if (router.isStickActive(true) || router.hasPendingRightCamera()) {
            startCameraLoop()
        } else {
            stopCameraLoop()
        }
        // 按下的那一下震：新的键被按住就震一下（旧宿主也是这样：dm_haptics_android_tap）
        if ((out.buttons and lastButtons.inv()) != 0L) tapVibration()
        for (idx in router.pressedControls()) {
            if (idx in btnGlow.indices) {
                btnGlow[idx] = 1f
                btnWasHeld[idx] = true
                btnGlowStartMs[idx] = 0L
            }
        }
        lastButtons = out.buttons
        invalidate()
        return true
    }

    /** 上一次路由出来的按键位（拿来算「哪个键是刚按下的」） */
    private var lastButtons = 0L

    /**
     * 按键按下的那一下短震：照旧宿主 haptics_android.c 的 vib_tap（14 ms、振幅 140；
     * 机器没有振幅控制就打系统的点击效果）。系统自己的触感反馈（performHapticFeedback）跟随
     * 「触摸振动」这个设置，很多机器上根本不震，所以这里直接用 Vibrator。
     */
    private fun tapVibration() {
        val v = vibrator ?: return
        if (!rumbleOn()) return
        runCatching {
            when {
                v.hasAmplitudeControl() -> v.vibrate(VibrationEffect.createOneShot(TAP_MS.toLong(), TAP_AMP))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                else -> @Suppress("DEPRECATION") v.vibrate(TAP_MS.toLong())
            }
        }
    }

    /** 抽屉里的「震动」开关：它也是宿主自己的设置（旧宿主给按键 tick 用的就是它） */
    private fun rumbleOn(): Boolean = runCatching { Native.menuGet(2) != 0 }.getOrDefault(true)

    /** 机器的振动器（API 31 起走 VibratorManager） */
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }.getOrNull()

    /** 点按了菜单按钮（App 开自己的抽屉） */
    var onMenuTapped: () -> Unit = {}

    /** 画哪些控件（编辑器开着时用改动过的那一份） */
    fun controls(): List<PadControl> {
        controlsCache?.let { return it }
        val base = layout.controls
        val outList: List<PadControl> = if (pend.isEmpty()) {
            // 藏起来的控件还在表里（只是带个标志）：这样下标不变，贴图、暂存、菜单键的写入都不会错位
            if (hidden.isEmpty()) base else base.map { if (hidden.contains(it.name)) it.copy(hidden = true) else it }
        } else {
            val l = ArrayList<PadControl>(base.size)
            for ((i, c) in base.withIndex()) {
                val p = pend[i]
                val sized = if (p == null) c else padResized(c, p.s, layout.scale, p.cx, p.cy)
                l += if (hidden.contains(sized.name)) sized.copy(hidden = true) else sized
            }
            l
        }
        controlsCache = outList
        return outList
    }

    // ---- 编辑器：改动记在 App 这里，存盘时写进宿主的布局 ----

    fun openEditor() {
        editing = true
        pend.clear()
        controlsCache = null
        invalidate()
    }

    fun closeEditor() {
        editing = false
        pend.clear()
        controlsCache = null
        invalidate()
    }

    /** 拖动一个控件（窗口高度为单位）：只改 App 这里的画面 */
    fun moveControl(ctl: Int, cx: Float, cy: Float) {
        val c = layout.controls.getOrNull(ctl) ?: return
        val p = pend[ctl]
        pend[ctl] = Pend(cx, cy, p?.s ?: c.s)
        controlsCache = null
        invalidate()
    }

    /** 松手：把位置写进宿主并存进数据包的 settings.txt */
    fun dropControl(ctl: Int, cx: Float, cy: Float) {
        val c = layout.controls.getOrNull(ctl) ?: return
        val s = pend[ctl]?.s ?: c.s
        writeLayout(ctl, cx, cy, s)
        pend.remove(ctl)
        controlsCache = null
        fetchLayout()
    }

    /** 大小对话框：滑杆拖着的时候先看看多大（只改 App 这里的画面） */
    fun previewSize(ctl: Int, size: Float) {
        val c = layout.controls.getOrNull(ctl) ?: return
        val p = pend[ctl]
        pend[ctl] = Pend(p?.cx ?: c.cx, p?.cy ?: c.cy, size)
        controlsCache = null
        invalidate()
    }

    /** 大小对话框：确定，把大小写进宿主并存进数据包的 settings.txt */
    fun commitSize(ctl: Int, size: Float) {
        val c = layout.controls.getOrNull(ctl) ?: return
        val p = pend[ctl]
        writeLayout(ctl, p?.cx ?: c.cx, p?.cy ?: c.cy, size)
        pend.remove(ctl)
        controlsCache = null
        fetchLayout()
    }

    /** 大小对话框：取消，回到原来的大小 */
    fun cancelPreview(ctl: Int) {
        if (pend.remove(ctl) == null) return
        controlsCache = null
        invalidate()
    }

    /** 写进宿主：位置是窗口的分数（横向按宽高比换一下），大小是系数 */
    private fun writeLayout(ctl: Int, cx: Float, cy: Float, size: Float) {
        val aspect = if (layout.w > 0f && layout.h > 0f) layout.w / layout.h else 1f
        val c = layout.controls.getOrNull(ctl)
        if (c != null && c.name in DPAD_SPLIT_NAMES) {
            val raw = padPrefs.str(dpadSplitKey)
            val obj = runCatching { if (raw.isNotEmpty()) JSONObject(raw) else JSONObject() }.getOrElse { JSONObject() }
            obj.put(c.name, JSONObject().apply {
                put("cx", (cx / aspect).toDouble())
                put("cy", cy.toDouble())
                put("s", size.toDouble())
            })
            padPrefs.put(dpadSplitKey, obj.toString())
            return
        }
        val ni = nativeIndexOf.getOrElse(ctl) { -1 }
        if (ni < 0) return
        runCatching {
            Native.padLayoutSet(ni, cx / aspect, cy, size)
            Native.padLayoutSave()
        }
    }

    /** 恢复默认（布局自己放的地方与大小）：宿主把存着的偏移清掉，控件回到布局给的位置 */
    fun resetControls() {
        pend.clear()
        controlsCache = null
        padPrefs.put(defaultsV2Key, false)
        padPrefs.put(dpadSplitKey, "")
        if (hidden.isNotEmpty()) {   // 恢复默认也把藏起来的键放回来
            hidden.clear()
            padPrefs.put(hiddenKey, PadHidden.format(hidden))
        }
        runCatching { Native.padLayoutReset(); Native.padLayoutSave() }
        fetchLayout()
        invalidate()
    }

    // ---- 藏起来的控件（编辑器长按藏起来，点幽灵找回来）----

    /** 把一个控件藏起来：记下来，对局里它不出现、那片触摸归游戏 */
    fun hideControl(ctl: Int): Boolean {
        val c = layout.controls.getOrNull(ctl) ?: return false
        if (c.isMenu) return false   // 菜单键是抽屉入口，永远可见
        if (!hidden.add(c.name)) return false
        padPrefs.put(hiddenKey, PadHidden.format(hidden))
        controlsCache = null
        invalidate()
        tellHidden(c)
        return true
    }

    /** 把藏起来的控件找回来（编辑器里点一下那个半透明的幽灵） */
    fun showControl(ctl: Int): Boolean {
        val c = layout.controls.getOrNull(ctl) ?: return false
        if (!hidden.remove(c.name)) return false
        padPrefs.put(hiddenKey, PadHidden.format(hidden))
        controlsCache = null
        invalidate()
        return true
    }

    /** 藏起来的时候给个反馈：短震一下 + 一条 Toast（说清藏了哪个、怎么找回来） */
    private fun tellHidden(c: PadControl) {
        tapVibration()
        runCatching {
            Toast.makeText(context, context.getString(R.string.editor_hidden_toast, padControlLabel(c, context)), Toast.LENGTH_SHORT).show()
        }
    }

    // ---- 主题：数据包的 overlay/theme.tsv + 图册（与宿主主题同源数据）----

    /** 换风格：只动绘制的主题状态，输入状态不碰 */
    private fun applyStyle() {
        loadTheme()
        invalidate()
    }

    /** 丢掉主题：没有主题可读时绘制走矢量退路 */
    private fun clearTheme() {
        atlas = null
        themeReady = false
        themeAlpha = 1f
        themeByCtl.clear()
        buildCtlIndex()
    }

    /** 当前风格的主题从哪来：自带 = 数据包的 overlay/，默认 = 极简透明中性矢量（无蓝光贴图） */
    private fun themeSource(): ThemeSource? = when (styleState) {
        PadStyle.PACK -> pack?.let { p ->
            ThemeSource(
                text = { File(p, "overlay/theme.tsv").takeIf { it.isFile }?.readText() },
                atlas = { name -> BitmapFactory.decodeFile(File(File(p, "overlay"), name).absolutePath) },
            )
        }
        PadStyle.DEFAULT -> null
    }

    /** 读主题：自带读数据包自带的 overlay/，默认读 app 里的默认主题包；都没有就走矢量退路 */
    private fun loadTheme() {
        clearTheme()
        val src = themeSource() ?: return
        runCatching {
            val tsv = src.text() ?: return@runCatching
            var atlasName: String? = null
            val groups = HashMap<String, CtlSp>()
            var dw = 0f; var dh = 0f
            for (raw in tsv.split('\n')) {
                val line = raw.trimEnd('\r')
                if (line.isEmpty() || line.startsWith("#")) continue
                val c = line.split('\t')
                when {
                    c.size >= 2 && c[0] == "alpha" -> themeAlpha = c[1].toFloatOrNull() ?: 1f
                    c.size >= 7 && c[0] == "layout" -> if (c[1] == layoutName) {
                        atlasName = c[4]; dh = c[3].toFloatOrNull() ?: 0f
                        themeScale = c[5].toFloatOrNull() ?: 1f; themeTravel = c[6].toFloatOrNull() ?: 10f
                    }
                    c.size >= 10 && c[0] == "sprite" && c[1] == layoutName -> {
                        // sprite <layout> <control> <part> <state> <atlas x> <y> <w> <h> <ox> <oy>
                        val set = groups.getOrPut(c[2]) { CtlSp() }
                        val sp = Sp(c[3], c[4], c[5].toIntOrNull() ?: 0, c[6].toIntOrNull() ?: 0,
                                    c[7].toIntOrNull() ?: 0, c[8].toIntOrNull() ?: 0,
                                    c[9].toFloatOrNull() ?: 0f, c.getOrNull(10)?.toFloatOrNull() ?: 0f)
                        when (sp.state) {
                            "decor" -> set.decor.add(sp)
                            "knob" -> set.knob.add(sp)
                            "idle" -> set.part(sp.part).idle = sp
                            "held" -> set.part(sp.part).held = sp
                        }
                    }
                }
            }
            val name = atlasName ?: return@runCatching
            val bmp = src.atlas(name) ?: return@runCatching
            atlas = bmp; designH = dh
            themeByCtl.clear(); themeByCtl.putAll(groups)
            themeReady = groups.isNotEmpty() && dh > 0
            buildCtlIndex()
        }
    }

    private fun label(n: String) = LABELS[n] ?: n.uppercase()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val ctrls = controls()
        if (editing) {
            // 编辑态：画面压暗（游戏本来就等着），手柄照常画，每个控件一圈细白框提示它的边界
            dimPaint.color = Color.argb(76, 0, 0, 0)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            drawPad(canvas, ctrls)
            drawFrames(canvas, ctrls)
            return
        }
        if (!visible() || ctrls.isEmpty()) return
        drawPad(canvas, ctrls)
    }

    /** 手柄本身：主题贴图（没有主题时退回矢量） */
    private fun drawPad(canvas: Canvas, ctrls: List<PadControl>) {
        val H = height.toFloat()
        val a = (opacity / 100f) * themeAlpha
        text.textSize = H * 0.022f
        val pressed = router.pressedControls()

        val atlasB = atlas
        if (themeReady && atlasB != null) {
            // 主题贴图：精灵矩形在图册上，位置 = 控件中心（窗口高度 × 视图高度）+ 偏移（CSS px × 缩放）。
            // 缩放与宿主 ov_tsp 一样：窗口高 / 设计高 × 密度系数 × 控件自己的大小系数——少了后两个，
            // 贴图就比命中框小，按键看着没变大
            val kBase = (H / designH) * layout.scale
            // 装饰：在别的下面（宿主 ov_theme_draw 也是先画装饰）
            for ((i, c) in ctrls.withIndex()) {
                if (c.hidden && !editing) continue   // 藏起来的：对局里不画，编辑器里画成幽灵
                if (c.isDpad || c.isMenu || (c.isStick && c.name != "stick_r")) continue
                if (c.kind == "button" && (customIcon(c.name) != null || hybridButtonBitmap(c.name) != null)) continue
                val set = spriteOf.getOrNull(i) ?: continue
                spPaint.alpha = alphaOf(c, a)
                for (s in set.decor) drawSp(canvas, atlasB, s, c, kBase * c.s, 0f, 0f)
            }
            // 控件：一个一个来（布局的顺序）
            var animNeeded = false
            val nowMs = SystemClock.uptimeMillis()
            for ((i, c) in ctrls.withIndex()) {
                if (c.hidden && !editing) continue
                val f = if (c.hidden) GHOST_ALPHA else 1f
                if (c.isStick && c.name != "stick_r") {
                    if (!editing) {
                        val active = router.isStickActive(false)
                        val expand = updateLeftExpand(active)
                        if (active) {
                            leftLastAnchorX = router.stickAnchorX(false)
                            leftLastAnchorY = router.stickAnchorY(false)
                        }
                        val idleX = c.cx * H
                        val idleY = c.cy * H
                        val cx = if (active) leftLastAnchorX else if (expand > 0.001f && leftLastAnchorX > 0f) idleX + (leftLastAnchorX - idleX) * expand else idleX
                        val cy = if (active) leftLastAnchorY else if (expand > 0.001f && leftLastAnchorY > 0f) idleY + (leftLastAnchorY - idleY) * expand else idleY
                        val vis = a * f * (0.65f + 0.35f * expand)
                        drawAcMirageLeftStick(canvas, cx, cy, c.hw * H, vis, expand, router.knobs[0], router.knobs[1], customIcon(c.name))
                    } else {
                        drawAcMirageLeftStick(canvas, c.cx * H, c.cy * H, c.hw * H, a * f, 0f, 0f, 0f, customIcon(c.name))
                    }
                    continue
                }
                if (c.isStick && !editing && router.isStickActive(true)) {
                    drawDynamicStick(canvas, ctrls, H, a, true)
                    continue
                }
                if (c.isMenu) {
                    val held = pressed.contains(i)
                    val glow = if (editing) 0f else updateButtonGlow(i, held, nowMs)
                    if (glow > 0f) animNeeded = true
                    drawMenuPill(canvas, c, H, a, f, held, glow)
                    continue
                }
                if (c.kind == "button") {
                    val custom = customIcon(c.name)
                    val hybrid = if (custom == null) hybridButtonBitmap(c.name) else null
                    val bmp = custom ?: hybrid
                    if (bmp != null) {
                        val halfBox = min(c.hw, c.hh) * H
                        val cx = c.cx * H
                        val cy = c.cy * H
                        spPaint.alpha = alphaOf(c, a)
                        srcRect.set(0, 0, bmp.width, bmp.height)
                        dstRect.set(cx - halfBox, cy - halfBox, cx + halfBox, cy + halfBox)
                        canvas.drawBitmap(bmp, srcRect, dstRect, spPaint)
                        if (!editing) {
                            val glow = updateButtonGlow(i, pressed.contains(i), nowMs)
                            if (glow > 0f) {
                                animNeeded = true
                                val ratio = if (c.name in DPAD_SPLIT_NAMES) DPAD_RING_RATIO else HYBRID_RING_RATIO
                                val ringR = if (hybrid != null) halfBox * ratio else halfBox
                                drawPressedRingGlow(canvas, cx, cy, ringR, glow, a * f)
                            }
                        }
                        continue
                    }
                }
                val set = spriteOf.getOrNull(i) ?: continue
                val kc = kBase * c.s
                spPaint.alpha = alphaOf(c, a)
                // 摇杆的帽：跟着手指走（宿主 ov_theme_draw 乘的是 travel × 自己的缩放）
                for (s in set.knob) {
                    val ki = if (c.name == "stick_r") 2 else 0
                    drawSp(canvas, atlasB, s, c, kc,
                           router.knobs[ki] * themeTravel * kc, router.knobs[ki + 1] * themeTravel * kc)
                }
                // 按键自己：按住了画按住的那张（十字键：按着哪个方向就亮哪个方向，斜向亮两个）
                for (p in set.parts) {
                    val on = if (c.isDpad) p.dirBit != 0L && (router.dpadDir and p.dirBit) != 0L
                             else pressed.contains(i)
                    val s = if (on) (p.held ?: p.idle) else p.idle
                    if (s != null) drawSp(canvas, atlasB, s, c, kc, 0f, 0f)
                }
            }
            if (animNeeded) postInvalidateOnAnimation()
            return
        }

        // Clean minimal translucent neutral vector style (no bluish glow)
        var drewLeftStick = false
        var drewRightStick = false
        var animNeeded = false
        val nowMs = SystemClock.uptimeMillis()
        for ((i, c) in ctrls.withIndex()) {
            if (c.hidden && !editing) continue
            val f = if (c.hidden) GHOST_ALPHA else 1f
            if (c.isStick && c.name != "stick_r" && editing) {
                drewLeftStick = true
                drawAcMirageLeftStick(canvas, c.cx * H, c.cy * H, c.hw * H, a * f, 0f, 0f, 0f, customIcon(c.name))
                continue
            }
            if (c.isMenu) {
                val held = pressed.contains(i)
                val glow = if (editing) 0f else updateButtonGlow(i, held, nowMs)
                if (glow > 0f) animNeeded = true
                drawMenuPill(canvas, c, H, a, f, held, glow)
                continue
            }
            if (c.isStick && !editing) {
                val isRight = c.name == "stick_r"
                if (isRight) drewRightStick = true else drewLeftStick = true
                if (!isRight) {
                    val active = router.isStickActive(false)
                    val expand = updateLeftExpand(active)
                    if (active) {
                        leftLastAnchorX = router.stickAnchorX(false)
                        leftLastAnchorY = router.stickAnchorY(false)
                    }
                    val idleX = c.cx * H
                    val idleY = c.cy * H
                    val cx = if (active) leftLastAnchorX else if (expand > 0.001f && leftLastAnchorX > 0f) idleX + (leftLastAnchorX - idleX) * expand else idleX
                    val cy = if (active) leftLastAnchorY else if (expand > 0.001f && leftLastAnchorY > 0f) idleY + (leftLastAnchorY - idleY) * expand else idleY
                    val vis = a * f * (0.65f + 0.35f * expand)
                    drawAcMirageLeftStick(canvas, cx, cy, c.hw * H, vis, expand, router.knobs[0], router.knobs[1], customIcon(c.name))
                    continue
                }
                val active = router.isStickActive(true)
                val cx = if (active) router.stickAnchorX(true) else c.cx * H
                val cy = if (active) router.stickAnchorY(true) else c.cy * H
                val rr = c.hw * H
                val vis = if (active) a * f else a * f * 0.45f
                fill.color = Color.argb(((if (active) 28 else 10) * vis).toInt().coerceIn(0, 255), 255, 255, 255)
                canvas.drawCircle(cx, cy, rr, fill)
                line.color = Color.argb(((if (active) 190 else 120) * vis).toInt().coerceIn(0, 255), 255, 255, 255)
                line.strokeWidth = max(2f, H * 0.0025f)
                canvas.drawCircle(cx, cy, rr, line)
                val tx = cx + router.knobs[2] * rr
                val ty = cy + router.knobs[3] * rr
                val tr = if (active) rr * 0.42f else rr * 0.24f
                val icon = customIcon(c.name)
                if (icon != null) {
                    spPaint.alpha = (255 * vis).toInt().coerceIn(0, 255)
                    srcRect.set(0, 0, icon.width, icon.height)
                    dstRect.set(tx - tr, ty - tr, tx + tr, ty + tr)
                    canvas.drawBitmap(icon, srcRect, dstRect, spPaint)
                } else {
                    fill.color = Color.argb(((if (active) 95 else 45) * vis).toInt().coerceIn(0, 255), 255, 255, 255)
                    canvas.drawCircle(tx, ty, tr, fill)
                }
                continue
            }
            val cx = c.cx * H; val cy = c.cy * H; val rr = c.hw * H
            val held = pressed.contains(i)
            val custom = customIcon(c.name)
            val hybrid = if (custom == null && c.kind == "button") hybridButtonBitmap(c.name) else null
            val icon = custom ?: hybrid
            if (icon != null) {
                val halfBox = min(c.hw, c.hh) * H
                spPaint.alpha = alphaOf(c, a)
                srcRect.set(0, 0, icon.width, icon.height)
                dstRect.set(cx - halfBox, cy - halfBox, cx + halfBox, cy + halfBox)
                canvas.drawBitmap(icon, srcRect, dstRect, spPaint)
                if (!editing) {
                    val glow = updateButtonGlow(i, held, SystemClock.uptimeMillis())
                    if (glow > 0f) {
                        postInvalidateOnAnimation()
                        val ratio = if (c.name in DPAD_SPLIT_NAMES) DPAD_RING_RATIO else HYBRID_RING_RATIO
                        val ringR = if (hybrid != null) halfBox * ratio else halfBox
                        drawPressedRingGlow(canvas, cx, cy, ringR, glow, a * f)
                    }
                }
            } else {
                fill.color = Color.argb(((if (held) 75 else 20) * a * f).toInt().coerceIn(0, 255), 255, 255, 255)
                canvas.drawCircle(cx, cy, rr, fill)
                line.color = Color.argb(((if (held) 225 else 145) * a * f).toInt().coerceIn(0, 255), 255, 255, 255)
                line.strokeWidth = max(2f, H * 0.0025f)
                canvas.drawCircle(cx, cy, rr, line)
                if (!c.hidden) {
                    text.color = Color.argb(((if (held) 245 else 200) * a).toInt().coerceIn(0, 255), 255, 255, 255)
                    canvas.drawText(label(c.name), cx, cy + text.textSize / 3, text)
                }
            }
        }
        if (!editing) {
            if (!drewLeftStick && router.isStickActive(false)) {
                drawDynamicStick(canvas, ctrls, H, a, false)
            }
            if (!drewRightStick && router.isStickActive(true)) {
                drawDynamicStick(canvas, ctrls, H, a, true)
            }
        }
        if (animNeeded) postInvalidateOnAnimation()
    }

    private fun drawMenuPill(
        canvas: Canvas,
        c: PadControl,
        H: Float,
        a: Float,
        f: Float,
        held: Boolean,
        glow: Float,
    ) {
        val cx = c.cx * H
        val cy = c.cy * H
        val pillW = max(c.hw * H * 1.9f, H * 0.068f)
        val pillH = max(c.hh * H * 0.92f, H * 0.032f)
        val rx = pillH * 0.5f
        val idleDim = if (held || glow > 0f) 1f else 0.72f
        val vis = a * f * idleDim

        dstRect.set(cx - pillW * 0.5f, cy - pillH * 0.5f, cx + pillW * 0.5f, cy + pillH * 0.5f)
        fill.color = Color.argb((86 * vis).toInt().coerceIn(0, 255), 12, 14, 18)
        canvas.drawRoundRect(dstRect, rx, rx, fill)

        val borderStroke = max(1.6f, H * 0.0022f)
        line.color = Color.argb((125 * vis).toInt().coerceIn(0, 255), 210, 214, 220)
        line.strokeWidth = borderStroke
        canvas.drawRoundRect(dstRect, rx, rx, line)

        // Centered white "≡" with rounded caps
        val barHalfW = pillW * 0.19f
        val barGap = pillH * 0.22f
        val prevCap = line.strokeCap
        line.strokeCap = Paint.Cap.ROUND
        line.color = Color.argb((215 * vis).toInt().coerceIn(0, 255), 255, 255, 255)
        line.strokeWidth = max(2f, pillH * 0.095f)
        for (row in -1..1) {
            val ly = cy + row * barGap
            canvas.drawLine(cx - barHalfW, ly, cx + barHalfW, ly, line)
        }
        line.strokeCap = prevCap

        if (glow > 0f) {
            val coreW = max(2.2f, pillH * 0.11f)
            val gAlpha = glow * a * f
            line.color = Color.argb((38 * gAlpha).toInt().coerceIn(0, 255), 255, 255, 255)
            line.strokeWidth = coreW * 3.4f
            canvas.drawRoundRect(dstRect, rx, rx, line)

            line.color = Color.argb((74 * gAlpha).toInt().coerceIn(0, 255), 255, 255, 255)
            line.strokeWidth = coreW * 2.1f
            canvas.drawRoundRect(dstRect, rx, rx, line)

            line.color = Color.argb((125 * gAlpha).toInt().coerceIn(0, 255), 255, 255, 255)
            line.strokeWidth = coreW * 1.45f
            canvas.drawRoundRect(dstRect, rx, rx, line)

            line.color = Color.argb((250 * gAlpha).toInt().coerceIn(0, 255), 255, 255, 255)
            line.strokeWidth = coreW
            canvas.drawRoundRect(dstRect, rx, rx, line)
        }
    }

    private fun updateButtonGlow(idx: Int, held: Boolean, nowMs: Long): Float {
        if (idx !in btnGlow.indices) return if (held) 1f else 0f
        if (held) {
            btnWasHeld[idx] = true
            btnGlow[idx] = 1f
            btnGlowStartMs[idx] = 0L
            return 1f
        }
        if (btnWasHeld[idx]) {
            btnWasHeld[idx] = false
            btnGlowFrom[idx] = btnGlow[idx]
            btnGlowStartMs[idx] = nowMs
        }
        val g = btnGlow[idx]
        if (g > 0f) {
            val u = ((nowMs - btnGlowStartMs[idx]) / BTN_GLOW_FADE_MS).coerceIn(0f, 1f)
            val eased = (1f - u) * (1f - u)
            btnGlow[idx] = if (u >= 1f) 0f else btnGlowFrom[idx] * eased
        }
        return btnGlow[idx]
    }

    private fun drawPressedRingGlow(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        ringR: Float,
        glow: Float,
        vis: Float,
    ) {
        val coreW = max(2.5f, ringR * 0.08f)
        val gAlpha = glow * vis
        line.color = Color.argb((38 * gAlpha).toInt().coerceIn(0, 255), 255, 255, 255)
        line.strokeWidth = coreW * 3.4f
        canvas.drawCircle(cx, cy, ringR, line)

        line.color = Color.argb((74 * gAlpha).toInt().coerceIn(0, 255), 255, 255, 255)
        line.strokeWidth = coreW * 2.1f
        canvas.drawCircle(cx, cy, ringR, line)

        line.color = Color.argb((125 * gAlpha).toInt().coerceIn(0, 255), 255, 255, 255)
        line.strokeWidth = coreW * 1.45f
        canvas.drawCircle(cx, cy, ringR, line)

        line.color = Color.argb((250 * gAlpha).toInt().coerceIn(0, 255), 255, 255, 255)
        line.strokeWidth = coreW
        canvas.drawCircle(cx, cy, ringR, line)
    }

    private fun updateLeftExpand(active: Boolean): Float {
        val nowMs = SystemClock.uptimeMillis()
        if (active != wasLeftActive) {
            wasLeftActive = active
            leftAnimFrom = leftExpand
            leftAnimTo = if (active) 1f else 0f
            leftAnimStartMs = nowMs
        }
        if (leftExpand != leftAnimTo) {
            val dur = if (leftAnimTo > leftAnimFrom) 120f else 160f
            val u = ((nowMs - leftAnimStartMs) / dur).coerceIn(0f, 1f)
            val eased = if (leftAnimTo > leftAnimFrom) {
                val inv = 1f - u
                1f - inv * inv * inv
            } else {
                u * u
            }
            leftExpand = leftAnimFrom + (leftAnimTo - leftAnimFrom) * eased
            if (u < 1f) postInvalidateOnAnimation()
        }
        return leftExpand
    }

    private fun drawAcMirageLeftStick(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        fullR: Float,
        vis: Float,
        expand: Float,
        kx: Float,
        ky: Float,
        icon: Bitmap?,
    ) {
        val accent = stickBorderColor
        val ar = Color.red(accent)
        val ag = Color.green(accent)
        val ab = Color.blue(accent)
        val r = fullR * (0.35f + 0.65f * expand)
        val baseStroke = max(2f, fullR * 0.032f)

        fill.color = Color.argb(((56 + 44 * expand) * vis).toInt().coerceIn(0, 255), 10, 12, 16)
        canvas.drawCircle(cx, cy, r, fill)

        val borderAlpha = ((105 + 125 * expand) * vis).toInt().coerceIn(0, 255)
        line.color = Color.argb(borderAlpha, ar, ag, ab)
        line.strokeWidth = baseStroke * (0.8f + 0.25f * expand)
        canvas.drawCircle(cx, cy, r, line)

        if (expand < 0.05f) {
            fill.color = Color.argb((125 * vis).toInt().coerceIn(0, 255), ar, ag, ab)
            canvas.drawCircle(cx, cy, max(3f, fullR * 0.075f), fill)
            return
        }

        val mag = hypot(kx, ky)
        if (mag > PadRouter.STICK_DEAD) {
            val normMag = ((mag - PadRouter.STICK_DEAD) / (1f - PadRouter.STICK_DEAD)).coerceIn(0f, 1f)
            val angleDeg = Math.toDegrees(atan2(ky, kx).toDouble()).toFloat()
            if (stickSweepShader == null || stickSweepColor != accent) {
                stickSweepColor = accent
                val bright = Color.argb(255, ar, ag, ab)
                val mid = Color.argb(115, ar, ag, ab)
                val faint = Color.argb(0, ar, ag, ab)
                stickSweepShader = SweepGradient(
                    0f, 0f,
                    intArrayOf(bright, mid, faint, faint, mid, bright),
                    floatArrayOf(0f, 0.16f, 0.36f, 0.64f, 0.84f, 1f),
                )
            }
            stickGlowPaint.shader = stickSweepShader

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(angleDeg)

            val glowScale = vis * normMag * expand
            stickGlowPaint.strokeWidth = baseStroke * 6.5f
            stickGlowPaint.alpha = (38 * glowScale).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, r, stickGlowPaint)

            stickGlowPaint.strokeWidth = baseStroke * 3.6f
            stickGlowPaint.alpha = (72 * glowScale).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, r, stickGlowPaint)

            stickGlowPaint.strokeWidth = baseStroke * 1.9f
            stickGlowPaint.alpha = (145 * glowScale).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, r, stickGlowPaint)

            stickGlowPaint.strokeWidth = baseStroke * 1.15f
            stickGlowPaint.alpha = (235 * glowScale).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, r, stickGlowPaint)

            val arrowLen = fullR * (0.20f + 0.08f * normMag)
            val wingY = r * 0.24f
            val wingBackX = r * 0.965f
            val notchX = r + arrowLen * 0.18f
            val tipX = r + arrowLen
            stickPath.reset()
            stickPath.moveTo(tipX, 0f)
            stickPath.quadTo(r + arrowLen * 0.35f, -wingY * 0.45f, wingBackX, -wingY)
            stickPath.quadTo(notchX, 0f, wingBackX, wingY)
            stickPath.quadTo(r + arrowLen * 0.35f, wingY * 0.45f, tipX, 0f)
            stickPath.close()
            fill.color = Color.argb((225 * glowScale).toInt().coerceIn(0, 255), ar, ag, ab)
            canvas.drawPath(stickPath, fill)

            fill.color = Color.argb((210 * glowScale).toInt().coerceIn(0, 255), 255, 255, 255)
            canvas.drawCircle(tipX - arrowLen * 0.16f, 0f, max(1.8f, baseStroke * 0.55f), fill)

            canvas.restore()
        }

        val tx = cx + kx * r * 0.72f
        val ty = cy + ky * r * 0.72f
        val tr = r * 0.22f
        if (icon != null) {
            spPaint.alpha = (255 * vis * expand).toInt().coerceIn(0, 255)
            srcRect.set(0, 0, icon.width, icon.height)
            dstRect.set(tx - tr, ty - tr, tx + tr, ty + tr)
            canvas.drawBitmap(icon, srcRect, dstRect, spPaint)
        } else {
            fill.color = Color.argb((140 * vis * expand).toInt().coerceIn(0, 255), 255, 255, 255)
            canvas.drawCircle(tx, ty, tr, fill)
        }
    }

    private fun drawDynamicStick(canvas: Canvas, ctrls: List<PadControl>, H: Float, a: Float, isRight: Boolean) {
        val cx = router.stickAnchorX(isRight)
        val cy = router.stickAnchorY(isRight)
        val rr = router.stickRadius(isRight, ctrls, H)
        if (!isRight) {
            val expand = updateLeftExpand(true)
            leftLastAnchorX = cx
            leftLastAnchorY = cy
            drawAcMirageLeftStick(canvas, cx, cy, rr, a, expand, router.knobs[0], router.knobs[1], customIcon("stick_l"))
            return
        }
        val ki = 2
        fill.color = Color.argb((28 * a).toInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawCircle(cx, cy, rr, fill)
        line.color = Color.argb((190 * a).toInt().coerceIn(0, 255), 255, 255, 255)
        line.strokeWidth = max(2f, H * 0.0025f)
        canvas.drawCircle(cx, cy, rr, line)
        val tx = cx + router.knobs[ki] * rr
        val ty = cy + router.knobs[ki + 1] * rr
        fill.color = Color.argb((95 * a).toInt().coerceIn(0, 255), 255, 255, 255)
        canvas.drawCircle(tx, ty, rr * 0.42f, fill)
    }

    /** 一个控件的不透明度：藏起来的（编辑器里的幽灵）只有一小半亮 */
    private fun alphaOf(c: PadControl, a: Float): Int {
        val f = if (c.hidden) GHOST_ALPHA else 1f
        return (255 * a * f).toInt().coerceIn(0, 255)
    }

    /** 一个贴图：源矩形在图册上，目标矩形在控件中心加偏移的地方（矩形是复用的，不分配） */
    private fun drawSp(canvas: Canvas, atlasB: Bitmap, s: Sp, c: PadControl, k: Float, ox: Float, oy: Float) {
        val vw = s.aw / themeScale * k; val vh = s.ah / themeScale * k
        val dx = s.ox * k + ox; val dy = s.oy * k + oy
        val cx = c.cx * height + dx; val cy = c.cy * height + dy
        srcRect.set(s.ax, s.ay, s.ax + s.aw, s.ay + s.ah)
        dstRect.set(cx, cy, cx + vw, cy + vh)
        canvas.drawBitmap(atlasB, srcRect, dstRect, spPaint)
    }

    /**
     * 编辑器里的框：每个控件一圈细白框，提示它的边界（宿主从前也是这样画的：ov_render 的 edit 分支，
     * SP_WHITE 细框，透明度 0.35）。
     *
     * 藏起来的控件画虚线框 + 它的名字：它藏了，但还在那儿（点一下就回来），
     * 跟正常控件的实线框要一眼分得开。
     */
    private fun drawFrames(canvas: Canvas, ctrls: List<PadControl>) {
        val H = height.toFloat()
        val t = max(2f, H * 0.003f)
        line.color = Color.argb(90, 255, 255, 255)
        line.strokeWidth = t
        for (c in ctrls) {
            val cx = c.cx * H; val cy = c.cy * H
            val hw = c.hw * H; val hh = c.hh * H
            if (c.hidden) {
                ghostLine.color = Color.argb(170, 255, 255, 255)
                ghostLine.strokeWidth = t
                ghostLine.pathEffect = DashPathEffect(floatArrayOf(t * 3f, t * 2f), 0f)
                canvas.drawRect(cx - hw, cy - hh, cx + hw, cy + hh, ghostLine)
                ghostLine.pathEffect = null
                text.color = Color.argb(210, 255, 255, 255)
                text.textSize = H * 0.024f
                canvas.drawText(padControlLabel(c, context), cx, cy + text.textSize / 3, text)
            } else {
                canvas.drawRect(cx - hw, cy - hh, cx + hw, cy + hh, line)
            }
        }
    }
}

/** 控件的名字（幽灵上写着它是谁，大小对话框的标题也是它） */
fun padControlLabel(c: PadControl, ctx: Context): String = when {
    c.kind == "stick" -> ctx.getString(if (c.name == "stick_r") R.string.editor_ctl_stick_r else R.string.editor_ctl_stick_l)
    c.kind == "dpad" -> ctx.getString(R.string.editor_ctl_dpad)
    c.kind == "menu" -> ctx.getString(R.string.editor_ctl_menu)
    c.name == "minus" -> ctx.getString(R.string.editor_ctl_minus)
    c.name == "plus" -> ctx.getString(R.string.editor_ctl_plus)
    c.name == "ls" -> "L3"
    c.name == "rs" -> "R3"
    c.name == "dpad_up" -> "D-Pad ↑"
    c.name == "dpad_down" -> "D-Pad ↓"
    c.name == "dpad_left" -> "D-Pad ←"
    c.name == "dpad_right" -> "D-Pad →"
    else -> c.name.uppercase()
}
