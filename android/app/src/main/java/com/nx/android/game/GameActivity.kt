package com.nx.android.game

import android.annotation.SuppressLint
import android.app.Activity
import android.app.GameManager
import android.content.Intent
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.nx.android.NxApp
import com.nx.android.R
import com.nx.android.core.storage.AppPaths
import com.nx.android.core.ui.ProvideAppLocale
import com.nx.android.core.ui.theme.NxPalette
import com.nx.android.core.ui.theme.NxTheme
import com.nx.android.data.AppLocale
import com.nx.android.data.AppLog
import com.nx.android.data.CheatRepo
import com.nx.android.data.CheatSettings
import com.nx.android.data.DevSync
import com.nx.android.data.FrameGenSettings
import com.nx.android.data.GameLog
import com.nx.android.data.Gamespec
import com.nx.android.data.LosslessDll
import com.nx.android.data.MotionKnobs
import com.nx.android.data.MotionSettings
import com.nx.android.data.PadPlayers
import com.nx.android.data.PrefsStore
import com.nx.android.data.RatePin
import com.nx.android.data.RateSettings
import com.nx.android.data.RuntimeCompiler
import com.nx.android.data.RuntimeLibraries
import com.nx.android.data.RuntimeStorage
import com.nx.android.data.drivers.Drivers
import com.nx.android.data.hasGyroscope
import com.nx.android.data.library.LibraryFileScanner
import com.nx.android.data.playback.PackEnvStore
import com.nx.android.domain.RuntimeBuildMarker
import com.nx.android.game.GameActivity.Companion.prepareScope
import com.nx.android.game.hud.HudField
import com.nx.android.game.hud.HudOverlay
import com.nx.android.game.input.PadEditor
import com.nx.android.game.input.PadView
import com.nx.android.agent.runtime.GamespecExporter
import com.nx.android.agent.runtime.openGamespecIssue
import com.nx.android.agent.ui.AgentConversationState
import com.nx.android.agent.ui.AgentDrawerHost
import com.nx.android.agent.ui.AgentEdgeBadge
import com.nx.android.appstate.PageFacts
import com.nx.android.appstate.PageState
import com.nx.android.appstate.PageStateStore
import com.nx.android.game.overlay.DevBuildInfo
import com.nx.android.game.overlay.FloatingGlitchPill
import com.nx.android.game.overlay.GameDrawer
import com.nx.android.game.overlay.TextPrompt
import com.nx.android.input.GamepadScan
import com.nx.android.input.PadAssignment
import com.nx.android.input.PadAxes
import com.nx.android.input.PadCalibration
import com.nx.android.input.PadProfileStore
import com.nx.android.input.PadSpec
import com.nx.android.input.ui.PadCenterController
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.inject.Inject

/**
 * 音量键归 Android：游戏的音频走媒体音量组（AAUDIO_USAGE_GAME），系统拿不到这些键就永远调不了音量
 * （音量条不出现，游戏的声音也一点不变）。其余按键照旧交给游戏。
 */
internal fun forwardsKeyToGame(keyCode: Int): Boolean =
    keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
        keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
        keyCode != KeyEvent.KEYCODE_VOLUME_MUTE

/** 游戏页的准备阶段（Loading 页的状态）：进程级的，页面重建时新实例读到的是同一份 */
internal enum class PreparePhase { IDLE, RUNNING, READY, FAILED }

/**
 * One game in this process (":play"): the launch lands here first as a Loading page, and a prepare of
 * the process's own ([prepareScope], outliving any activity instance) brings the host in — the fingerprint
 * is checked against the pack, a stale runtime is rebuilt by a porter subprocess right here, and the host
 * is copied into the app's private folder. Only when that is done does the page load the host
 * ([System.load]), build the game UI (the SurfaceView last: its surfaceCreated must not fire before the
 * host is in) and start it ([Native.start]). The drawer (Compose, over the surface) holds the game's live
 * switches — the frame generation among them; Back stays with the game's own pause menu once the game is
 * up. The host ends the process when the game ends (one game per process), and [endProcess] kills it too —
 * a started host cannot be started again in the same process, so a recreated activity of a running game
 * only re-hands its window ([hostRunning]).
 */
@AndroidEntryPoint
class GameActivity : ComponentActivity(), SurfaceHolder.Callback {

    companion object {
        const val EXTRA_PACK = "pack"          // the data pack folder (the port's output, shared storage)
        const val EXTRA_TITLE_ID = "title_id"  // keeps the saves, the temp and the log apart per game
        const val EXTRA_NAME = "name"
        const val EXTRA_REBUILD = "rebuild"    // the runtime is rebuilt first, whatever it looks like now

        /** a start already happened in this process: a recreated activity takes the running game's window over */
        @Volatile var hostRunning = false

        /** the prepare runs on the process's own scope: an activity recreation does not kill it, and does not re-run it */
        private val prepareScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var prepareJob: Job? = null
        private var devExportJob: Job? = null

        // ---- the prepare's states, process-level: the Loading page of whichever instance is current reads these ----
        internal var preparePhase by mutableStateOf(PreparePhase.IDLE); private set
        internal var prepareStep by mutableStateOf("")       // what the prepare is doing right now (the porter's line)
        internal var prepareReason by mutableStateOf("")     // the failure's own reason (why the rebuild stopped)
        @Volatile private var preparedHostPath = ""          // where the prepared host landed (READY)
        @Volatile private var startClaimed = false           // exactly one instance turns a READY prepare into a game
        private var currentInstance = WeakReference<GameActivity?>(null)

        /** the game again (back from the app): the running page comes to the front, no new one is made */
        fun resume(activity: Activity) {
            activity.startActivity(
                Intent(activity, GameActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    @Inject lateinit var compiler: RuntimeCompiler
    @Inject lateinit var runtimeStorage: RuntimeStorage
    /** 攻关档案的导出：打包器在环境里跑 */
    @Inject lateinit var exporter: GamespecExporter
    /** 玩家的 nx2android 文件夹：攻关档案（gamespec/）落在里面 */
    @Inject lateinit var paths: AppPaths
    /** 助手的会话：整个 App 一份——首页的抽屉与这里的抽屉看的都是它 */
    @Inject lateinit var agentConversation: AgentConversationState
    /** 页面状态快照：助手想知道玩家此刻在哪一局，就读它 */
    @Inject lateinit var pageState: PageStateStore

    /** 界面语言：toast 与抽屉里的词从这里取 */
    private val locale: AppLocale get() = (application as NxApp).locale

    private var paused by mutableStateOf(false)
    private var drawerOpen by mutableStateOf(false)
    /** 助手的侧抽屉开着吗（游戏里从右边缘那枚徽标进来） */
    private var agentDrawerOpen by mutableStateOf(false)
    /** 抽屉第一次打开之后就一直留在组合里；之前不组合它（游戏启动时不必付这份开销） */
    private var agentEverOpened by mutableStateOf(false)
    private var fgSettings: FrameGenSettings? = null
    private var rateSettings: RateSettings? = null
    private var motionSettings: MotionSettings? = null
    private var cheatSettings: CheatSettings? = null
    private var cheatStatus by mutableStateOf(CheatStatus())   // 金手指页的状态（文件在不在、出处、下载到哪了）
    private var padPlayers: PadPlayers? = null
    private var packPath: String? = null
    private var packTitleId: String? = null
    private var packName: String = ""
    /** 这次进来是要重建运行库的（游戏闪退后玩家点的「重新构建」）：目录里那份对不上也不将就，重编一次 */
    private var forceRebuild = false

    /** 玩家在处理哪一局：助手据此知道这局是哪一局、运行参数是什么 */
    private fun gamePageState(): PageState {
        val facts = mutableMapOf<String, String>()
        // 运行参数：包里的 env.txt 写着它们（语言与 Vulkan 驱动）
        packPath?.let { pack ->
            val (lang, driver) = PackEnvStore.current(File(pack))
            if (!lang.isNullOrBlank()) facts[PageFacts.LANGUAGE] = lang
            if (!driver.isNullOrBlank()) facts[PageFacts.DRIVER] = driver
        }
        return PageState(
            page = "game",
            titleId = packTitleId.orEmpty(),
            name = packName,
            facts = facts,
        )
    }

    /** the game UI (surface, pad, drawer) is in the view tree: the native calls and the input paths are live */
    private var gameUiReady = false
    private lateinit var padView: PadView

    // 性能 HUD：两条线与它显示哪些字段（App 的偏好，重启后仍在）
    private var hudStats by mutableStateOf(false)
    private var hudDevice by mutableStateOf(false)
    private var hudFields by mutableStateOf(HudField.DEFAULT)
    private var hudFahrenheit by mutableStateOf(false)

    // 助手在游戏画面上的入口（右缘的那条把手）：玩家可以在设置里把它收走
    private var agentBadge by mutableStateOf(true)

    // In-game Developer QA overlay state (strictly gated on PrefsStore.DEV_AUTO_SYNC + nx2a_dev/<tid>/)
    private var devBuildInfo by mutableStateOf<DevBuildInfo?>(null)
    private var devGlitchPill by mutableStateOf(false)
    private var devAutoFlicker by mutableStateOf(false)
    private var devAutoReplay by mutableStateOf(false)

    /** 游戏要文字时（宿主的通知 3）：App 用系统输入法问玩家 */
    private data class TextReq(val title: String, val text: String, val max: Int)
    private var textReq by mutableStateOf<TextReq?>(null)

    /** 布局编辑器开着吗（App 自己的面板：游戏等着，触摸归编辑器） */
    private var editorOpen by mutableStateOf(false)
    private var pendingIconControl: String? = null
    private var iconRevision by mutableStateOf(0)
    private val iconPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val name = pendingIconControl
        pendingIconControl = null
        if (uri != null && name != null) {
            if (padView.setCustomIcon(name, uri)) iconRevision++
            else Toast.makeText(this, getString(R.string.editor_icon_failed), Toast.LENGTH_SHORT).show()
        }
    }

    // ---- 外接屏：游戏到大屏上，手机当手柄 ----
    private var externalDisplay: ExternalDisplay? = null
    private var externalOn by mutableStateOf(false)          // 玩家开了这个模式吗
    private var externalSupported by mutableStateOf(false)   // 这个包的运行库能接第二个窗口吗
    private lateinit var screenBlank: View                  // 外接屏接管时盖住手机上的旧画面

    // ---- 物理手柄：App 监听系统的输入设备，告诉宿主有几个在用（宿主不再自己轮询设备列表）----
    private val inputManager: InputManager get() = getSystemService(InputManager::class.java)
    private val ctrlDevices = mutableSetOf<Int>()   // 真正发过输入的手柄（发过才算在用）
    private var ctrlListener: InputManager.InputDeviceListener? = null
    private var ctrlCount = -1

    // ---- 手柄中心：每只手柄一份档案（App 侧），映射表推给宿主 ----
    private lateinit var padController: PadCenterController
    private var padSupported by mutableStateOf(false)   // 宿主有没有那三个入口（老包没有）
    private var scanSupported = true   // 宿主带扫描码的那个入口（老包没有）

    private fun isGamepad(deviceId: Int): Boolean {
        val d = inputManager.getInputDevice(deviceId) ?: return false
        if (d.isVirtual) return false   // 虚拟设备（小米常驻的 uinput-xiaomi 之类）：它说是手柄，却从不发输入
        val s = d.sources
        return (s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
               (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    /** 一个手柄发了输入：它算「在用」，虚拟手柄不算（老前端也是这个规矩：issue #22）。
     * 「在用」的手柄占着玩家 1 时，虚拟手柄（玩家 1 的那一份）让位 */
    private fun noteController(source: Int, deviceId: Int) {
        if ((source and (InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK)) == 0) return
        if (!isGamepad(deviceId)) return
        if (ctrlDevices.add(deviceId)) pushControllers()
    }

    private fun pushControllers() {
        val n = ctrlDevices.size
        if (n == ctrlCount) return
        ctrlCount = n
        runCatching { Native.padDevices(n) }   // 宿主还没载入时跳过
        updatePadVisibility()
    }

    /**
     * 虚拟手柄让不让位：玩家 1 被物理手柄占了才让。
     *
     * 玩家 1 永远是手机（抽屉的「谁玩谁」那一页这么写），虚拟按键是玩家 1 的手柄；物理手柄
     * 指派给玩家 2 之后它就空出来了，两个人一起玩（双人成行那样）才凑得齐。在用的手柄按
     * PadAssignment.playerOf 查：自动模式下没被指派走的手柄都算玩家 1。
     */
    private fun updatePadVisibility() {
        if (!::padView.isInitialized) return
        val assignment = padPlayers?.load() ?: PadAssignment()
        val infos = GamepadScan.devices.value
        val inUse = ctrlDevices.mapNotNull { id -> infos.firstOrNull { it.id == id }?.profileKey }
        padView.setPlayer1Taken(assignment.player1Taken(inUse))
    }

    private fun watchControllers() {
        val l = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) { pushControllers(); pushPadMapping() }   // 接上了不算在用：它得先发输入
            override fun onInputDeviceRemoved(id: Int) { if (ctrlDevices.remove(id)) pushControllers(); pushPadMapping() }
            override fun onInputDeviceChanged(id: Int) { pushControllers() }
        }
        ctrlListener = l
        runCatching { inputManager.registerInputDeviceListener(l, Handler(Looper.getMainLooper())) }
    }

    // ---- 手柄中心：档案、映射表与捕获 ----

    /**
     * 档案读进来（坏了就是空的：回到出厂映射，手柄中心照常能开）。
     *
     * 中心在首页与游戏里共用一份状态：这里改的是同一个文件（游戏下次起来读它）。
     */
    private fun loadPadProfiles() {
        padController = PadCenterController(
            PadProfileStore(File(filesDir, "pads/${PadProfileStore.FILE_NAME}")),
            onChanged = { pushPadMapping() },   // 档案改了：新表推给宿主（改完即时生效，不用重启游戏）
        )
    }

    /**
     * 每只手柄的档案推给宿主：它的表按设备寻址，同型号的两只各查各的。
     * 老包（没有那两个入口）推不动，这一层就当没有手柄中心。
     */
    private fun pushPadMapping(): Boolean {
        val devices = GamepadScan.devices.value
        // 谁玩谁（这个游戏里哪只手柄是几号玩家）：存的是手柄的指纹，拔了再插还是那个玩家
        val assignment = padPlayers?.load() ?: PadAssignment()
        val spec = PadSpec.build(devices.map { info ->
            val profile = padController.profiles[info.profileKey]
            PadSpec.Device(
                deviceId = info.id,
                labels = profile?.labels ?: false,
                printCoded = profile?.printCoded ?: false,
                player = assignment.playerOf(info.profileKey),
                calibration = profile?.calibration ?: PadCalibration(),
                zTrig = info.roles.zTrig,
                rxStick = info.roles.rxStick,
            )
        })
        val ok = runCatching { Native.padMapping(spec) }.isSuccess
        padSupported = ok
        return ok
    }

    private fun immersive() {
        window.decorView   // the decor must exist: the insets controller hangs off it (a plain Activity has none until it is asked for)
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else @Suppress("DEPRECATION") window.decorView.systemUiVisibility =
            (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    /**
     * 横屏时窗口铺满整块屏幕：默认的挖孔策略下，系统把整个窗口避开刘海/挖孔，窗口窄一条。
     * 游戏画面是在这个窗口里居中的，于是整幅画面被推到右边，左边多出一条黑带（挖孔正好在那条带上）。
     * 允许画进挖孔区之后，窗口就是整块屏幕，画面居中到整块屏上，左右黑边等宽，挖孔落在黑边里。
     *
     * 还要让内容自己铺满：挖孔的 inset 照样上报给 app（那是给内容避让用的），
     * 内容框若按它裁剪，游戏的画面仍旧窄一条、黑边依旧不对称。
     */
    private fun drawOverCutout() {
        if (Build.VERSION.SDK_INT < 28) return   // 挖孔从 Android 9 起才有；更早的设备本来就不避让
        val lp = window.attributes
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        window.attributes = lp
        WindowCompat.setDecorFitsSystemWindows(window, false)   // 内容铺满整块屏幕，inset 自己处理
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 游戏进程自己的日志（App 的日志只在主进程里开过，这里也开一份：游戏出问题时看得到）
        AppLog.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        currentInstance = WeakReference(this)
        packPath = intent.getStringExtra(EXTRA_PACK)
        packTitleId = intent.getStringExtra(EXTRA_TITLE_ID)?.ifEmpty { null }
        packName = intent.getStringExtra(EXTRA_NAME) ?: ""
        forceRebuild = intent.getBooleanExtra(EXTRA_REBUILD, false)
        immersive()
        drawOverCutout()
        if (hostRunning) { installGameUi(); setupExternalDisplay(); return }   // a recreation (the system rebuilt the activity): the running game takes the new window in surfaceCreated
        // 没带包的一条（resume 的自愈）：这个进程里没有正在跑的游戏，也没有准备在进行——
        // 它是「从不杀」模型下的清道夫，把幽灵进程收掉。
        if (packPath.isNullOrEmpty()) {
            toast(locale.str(R.string.game_no_game_to_run)); endProcess(); return
        }
        // 上一份准备已经就绪（页面在准备期被重建、又或上一个实例没了）：这份实例直接接手开跑
        if (preparePhase == PreparePhase.READY && !startClaimed && preparedHostPath.isNotEmpty()) {
            startClaimed = true
            startGame(preparedHostPath)
            return
        }
        // 出生即 Loading：Back 被接管，游戏 UI（SurfaceView/手柄/抽屉）一概不进视图树——
        // surfaceCreated 若早于 System.load 会抛 UnsatisfiedLinkError。准备在进程级的协程里做，
        // 页面重建时不重跑（新实例只接管 Loading 界面）。
        showLoading()
        startPrepare()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---- 出生即 Loading：准备期的唯一画面（进行中 / 失败，成功后整个被游戏 UI 换掉）----

    private fun showLoading() {
        gameUiReady = false
        val loading = ComposeView(this)
        loading.setViewTreeLifecycleOwner(this)
        loading.setViewTreeViewModelStoreOwner(this)
        loading.setViewTreeSavedStateRegistryOwner(this)
        loading.setContent { NxTheme { ProvideAppLocale(locale) { LoadingPage() } } }
        setContentView(loading)
    }

    @Composable
    private fun LoadingPage() {
        val name = packName
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (name.isNotBlank()) {
                    Text(name, color = Color.White,
                         style = MaterialTheme.typography.titleLarge,
                         maxLines = 1)
                    Spacer(Modifier.height(18.dp))
                }
                when (preparePhase) {
                    PreparePhase.RUNNING -> {
                        CircularProgressIndicator(color = NxPalette.Cream)
                        Spacer(Modifier.height(14.dp))
                        Text(stringResource(R.string.runtime_rebuilding), color = Color.White.copy(alpha = 0.75f),
                             style = MaterialTheme.typography.bodyMedium)
                        // 进度来自同进程读 porter 子进程的 stdout：它说到哪儿了，这里就写到哪儿
                        if (prepareStep.isNotBlank()) Text(prepareStep, color = Color.White.copy(alpha = 0.5f),
                             style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.runtime_rebuild_hint), color = Color.White.copy(alpha = 0.5f),
                             style = MaterialTheme.typography.bodySmall,
                             textAlign = TextAlign.Center)
                    }
                    PreparePhase.FAILED -> {
                        Text(prepareReason.ifBlank { stringResource(R.string.runtime_update_failed) },
                             color = Color.White, style = MaterialTheme.typography.bodyMedium,
                             textAlign = TextAlign.Center)
                        Spacer(Modifier.height(22.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { startPrepare() }) {   // 重试：重新判断一次并再准备
                                Text(stringResource(R.string.runtime_retry))
                            }
                            Button(onClick = { endProcess() }) {
                                Text(stringResource(R.string.drawer_exit))
                            }
                        }
                    }
                    PreparePhase.READY, PreparePhase.IDLE -> {}
                }
            }
        }
    }

    // ---- 准备：指纹检查 →（对不上就地重建）→ 拷进私有目录；全程在进程级协程里 ----

    private fun startPrepare() {
        if (prepareJob?.isActive == true) return   // 页面重建：协程还在，新实例只接管 Loading 界面
        val pack = packPath ?: return
        startClaimed = false
        preparePhase = PreparePhase.RUNNING
        prepareStep = ""
        prepareReason = ""
        prepareJob = prepareScope.launch {
            // 每次进游戏，单条金手指都从关开始：上一局开过的不再自动生效。金手指是社区的代码，
            // 有时会把游戏弄闪退——玩家闪退后重进要是还开着那条，就进不来了，也关不掉。
            clearCheatToggles()
            val outcome = prepareRuntime(File(pack))
            withContext(Dispatchers.Main) {
                if (outcome.ok) {
                    // 成功：Loading 收起。由「当下活着的那份实例」开跑（重建期间的新实例接手）
                    preparedHostPath = outcome.hostPath
                    val driver = currentInstance.get()
                    if (driver != null && !startClaimed) {
                        startClaimed = true
                        driver.startGame(outcome.hostPath)
                    } else preparePhase = PreparePhase.READY   // 没有活着的实例：下一次 onCreate 接手
                } else {
                    preparePhase = PreparePhase.FAILED
                    prepareReason = outcome.reason
                    // 起不来也是这局的事：记进那局的档案
                    Gamespec.appendEvent(
                        paths.nxHome,
                        packTitleId.orEmpty(),
                        Gamespec.LAUNCH_FAILED,
                        outcome.reason,
                    )
                }
            }
        }
    }

    private data class PrepareOutcome(val ok: Boolean = false, val hostPath: String = "", val reason: String = "")

    private suspend fun prepareRuntime(pack: File): PrepareOutcome {
        val ported = LibraryFileScanner.portFromPack(pack)
            ?: return PrepareOutcome(reason = locale.str(R.string.main_cannot_run_not_a_pack, pack.name))
        val dir = runtimeStorage.dir(ported.titleId)
        // forceRebuild：玩家点名要重建（闪退后的「重新构建」）——目录里那份对不上也不将就，一律重编。
        // 旧格式的包（清单带 host，运行库在包里）：目录里那份对得上就直接用（旧包也能零拷贝）；
        // 包能跑而目录没有（或对不上）→ 晋升拷贝；包跑不了（接口对不上、宿主没了）→ 就地重建。
        if (ported.hostDeclared) {
            if (ported.runnable && !forceRebuild) {
                if (runtimeStorage.complete(dir) && runtimeStorage.matches(ported, runtimeStorage.readMarker(dir))) {
                    return PrepareOutcome(ok = true, hostPath = runtimeStorage.hostOf(dir).absolutePath)
                }
                try {
                    prepareStep = locale.str(R.string.runtime_promoting)
                    withContext(Dispatchers.IO) {
                        RuntimeLibraries.copyForLaunch(ported, dir)
                    }
                    // 拷完由 App 写入构建标记（否则下次启动无从判版本）。旧包的清单没有记 lsfg，
                    // 晋升出来的运行库标记里就留着这一项不参与比对。
                    runtimeStorage.writeMarker(dir, RuntimeBuildMarker(
                        playerApiRevision = ported.playerApiRevision, profileH = ported.profileH, noLsfg = null))
                } catch (e: Exception) {
                    return PrepareOutcome(reason = e.message.orEmpty().ifBlank { e.javaClass.simpleName })
                }
                if (!runtimeStorage.complete(dir)) {
                    return PrepareOutcome(reason = locale.str(R.string.main_cannot_run_no_host, pack.name))
                }
                return PrepareOutcome(ok = true, hostPath = runtimeStorage.hostOf(dir).absolutePath)
            }
            rebuild(pack)?.let { return it }
        } else {
            // 新格式：运行库是统一目录里的正本，标记在、指纹对得上就零拷贝加载；对不上（app 升级让
            // 接口版本变了、标记没了、档案换了）就地重建——重建把运行库写回目录，启动判断只读目录侧。
            if (!forceRebuild && runtimeStorage.complete(dir) && runtimeStorage.matches(ported, runtimeStorage.readMarker(dir))) {
                return PrepareOutcome(ok = true, hostPath = runtimeStorage.hostOf(dir).absolutePath)
            }
            rebuild(pack)?.let { return it }
        }
        // 重建之后（或目录里已就位的那份）：清单与标记都核对过了，这里只认目录
        val fresh = LibraryFileScanner.portFromPack(pack) ?: ported
        val freshMarker = runtimeStorage.readMarker(ported.titleId)
        if (!runtimeStorage.complete(dir) || !runtimeStorage.matches(fresh, freshMarker)) {
            return PrepareOutcome(reason = locale.str(R.string.game_needs_report))
        }
        return PrepareOutcome(ok = true, hostPath = runtimeStorage.hostOf(dir).absolutePath)
    }

    /**
     * 就地重建（porter 子进程，stdout 读进来就是 Loading 的进度）；成功返回 null，失败返回原因。
     *
     * 这一步的输出写进游戏自己的文件夹（rebuild.log，每次重建覆盖）：重建只发生在启动这一刻，
     * 它属于这个游戏，游戏详情抽屉的日志包会把它一起带走。
     */
    private suspend fun rebuild(pack: File): PrepareOutcome? {
        val writer = try {
            val log = File(pack, GameLog.REBUILD_FILE)
            log.writeText("")
            log.writer()
        } catch (e: Exception) {
            null
        }
        val result = compiler.rebuild(pack.absolutePath) { line ->
            prepareStep = line
            try {
                writer?.write(line + "\n")
                writer?.flush()
            } catch (e: Exception) {
            }
        }
        try { writer?.close() } catch (e: Exception) {}
        if (PrefsStore(this).bool(PrefsStore.DEV_AUTO_SYNC, true)) {
            val tid = packTitleId ?: LibraryFileScanner.manifestTitleId(pack).orEmpty()
            runCatching { DevSync.exportOutputs(applicationContext, pack, tid) }
        }
        // 重建是这局的事：记进那局的档案（玩家问「刚才为什么重编了一遍」时查得到）
        Gamespec.appendEvent(
            paths.nxHome,
            packTitleId.orEmpty(),
            Gamespec.REBUILD,
            if (result.success) "runtime rebuild done" else "runtime rebuild failed: ${result.reason}",
        )
        if (!result.success) return PrepareOutcome(reason = result.reason)
        return null
    }

    // ---- 开跑：加载宿主 → 游戏进视图树 → Native.start（全部在主线程上，SurfaceView 最后进）----

    private fun startGame(host: String) {
        preparePhase = PreparePhase.IDLE
        try {
            System.load(host)
        } catch (t: Throwable) {
            preparePhase = PreparePhase.FAILED
            prepareReason = locale.str(R.string.game_cannot_load_host, t.message)
            showLoading()
            Gamespec.appendEvent(
                paths.nxHome,
                packTitleId.orEmpty(),
                Gamespec.LAUNCH_FAILED,
                prepareReason,
            )
            return
        }
        installGameUi()
        val pack = packPath ?: return endProcess()
        val titleId = packTitleId
        // the title id keeps this game's saves, temp and log apart from the others' (host_start_common)
        fgSettings = titleId?.let { FrameGenSettings(PrefsStore(this), it) }
        rateSettings = titleId?.let { RateSettings(PrefsStore(this), it) }
        motionSettings = titleId?.let { MotionSettings(PrefsStore(this), it) }
        cheatSettings = titleId?.let { CheatSettings(PrefsStore(this), it) }
        padPlayers = PadPlayers(this, PadPlayers.GLOBAL)   // 谁玩谁是全局一份（手柄中心与这里读写同一份）
        // 手柄的档案（每只手柄一份）与手柄的枚举：中心靠它
        loadPadProfiles()
        GamepadScan.start(this)
        // the default driver: a game whose driver was never picked runs on the app's built-in one (the row goes
        // into the pack's env.txt, which the host reads). A driver the player picked is left alone.
        PackEnvStore.ensureKcdDefaults(File(pack), titleId, rateSettings?.load()?.fps)
        applyDefaultDriver(File(pack))
        // the performance HUD's own preferences: the two lines, the fields, the temperature's unit
        val prefs = PrefsStore(this)
        hudStats = prefs.bool(PrefsStore.HUD_STATS, false)
        hudDevice = prefs.bool(PrefsStore.HUD_DEVICE, false)
        hudFields = HudField.of(prefs.str(PrefsStore.HUD_FIELDS, "").split(",").filter { it.isNotBlank() })
            .ifEmpty { HudField.DEFAULT }
        hudFahrenheit = prefs.bool(PrefsStore.HUD_TEMP_F, false)
        // 助手的游戏内入口：默认在画面上，玩家可以在设置里收走
        agentBadge = prefs.bool(PrefsStore.AGENT_BADGE, true)
        val devDir: File? = null
        val hostFile = File(host)
        if (devDir != null) {
            devGlitchPill = prefs.bool(PrefsStore.DEV_GLITCH_PILL, false)
            devAutoFlicker = prefs.bool(PrefsStore.DEV_AUTO_FLICKER, false)
            devAutoReplay = prefs.bool(PrefsStore.DEV_AUTO_REPLAY, false)
            devBuildInfo = DevBuildInfo(
                titleId = titleId!!,
                soSizeBytes = hostFile.length(),
                soMtimeMs = hostFile.lastModified(),
                packDir = pack,
                devDir = devDir.absolutePath,
            )
        } else {
            devBuildInfo = null
            devGlitchPill = false
            devAutoFlicker = false
            devAutoReplay = false
        }
        val replayLaunch = devDir != null && (intent.getBooleanExtra(DevSync.EXTRA_DEV_REPLAY, false) || devAutoReplay)
        val devEnv = if (devDir != null) arrayOf(
            "DM_DEV_QA=1",
            "DM_DEV_AUTO_FLICKER=${if (devAutoFlicker) "1" else "0"}",
            "DM_DEV_REPLAY=${if (replayLaunch) "1" else "0"}",
        ) else arrayOf("DM_DEV_QA=0")
        // 体感的两行也交给宿主：开不开（默认按设备有没有陀螺仪）与保留甩动方向（每个游戏各一份）
        val env = (fgSettings?.load()?.envLines(LosslessDll.ensure(this)?.absolutePath) ?: emptyArray()) +
            (motionSettings?.load(hasGyroscope(this))?.envLines() ?: emptyArray()) +
            (cheatSettings?.envLine(cheatsDir()) ?: emptyArray()) +
            devEnv
        if (!Native.start(pack, filesDir.path, titleId, resources.displayMetrics.densityDpi, env, this)) {
            endProcess()   // the save import asked to end: it happens at the next start
            return
        }
        hostRunning = true
        startDevExportLoop()
        // 手柄的显示与浓淡：App 的偏好是唯一真值，宿主只留运行时的副本（settings.txt 不再写这两项）
        runCatching { Native.padPrefs(padView.shown, padView.opacity) }
        // 手柄的映射表：每只手柄的档案推给宿主（老包没有那个入口，推不动就算了）
        pushPadMapping()
        // 外接屏：宿主能接第二个窗口吗（老包没有那个能力位，这个模式对它没有意义）
        setupExternalDisplay()
        // 玩家选的帧率档位：start 之后才下发——包的 env.txt 在宿主启动时读过，晚 setenv 的那份留下来，
        // 玩家的选择盖过档案自己的 DM_FPS_PIN。没选过就不下发，档案的默认继续说话。
        rateSettings?.load()?.let { pin -> runCatching { Native.perfPinSet(pin.fps) } }
        runCatching { Native.aspectModeSet(loadAspectMode()) }
        // 金手指页的状态：宿主起来了才知道这个 build 的编号（下载过的文件在不在、出处）
        refreshCheatStatus()
        awaitCheatBuild()
        watchControllers()
    }

    /** 游戏的视图树：SurfaceView + 外接屏遮罩 + 手柄层 + 抽屉（准备完成才建——见类注释） */
    private fun installGameUi() {
        val frame = FrameLayout(this)
        val surface = SurfaceView(this)
        surface.holder.addCallback(this)
        frame.addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 外接屏接管时盖住手机上的那块画面（宿主不再往它画，留在那里的是旧的一帧）
        screenBlank = View(this).apply { setBackgroundColor(android.graphics.Color.BLACK); visibility = View.GONE }
        frame.addView(screenBlank, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 虚拟手柄绘制层（android-virtual-pad）：画在游戏画面之上、抽屉之下；不消费触点——命中与分流在宿主
        padView = PadView(this, PrefsStore(this), packPath?.let { File(it) }, packTitleId)
        padView.onMenuTapped = { runOnUiThread { if (drawerOpen) drawerOpen = false else openDrawer() } }   // ☰ 按钮：App 开自己的抽屉
        frame.addView(padView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // the drawer's layer: a ComposeView over the game's surface (the composition needs the activity's owners on the view)
        val compose = ComposeView(this)
        compose.setViewTreeLifecycleOwner(this)
        compose.setViewTreeViewModelStoreOwner(this)
        compose.setViewTreeSavedStateRegistryOwner(this)
        compose.setContent { NxTheme { ProvideAppLocale(locale) { DrawerRoot() } } }
        frame.addView(compose, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        immersive()
        gameUiReady = true
    }

    // ---- 外接屏：游戏到大屏上，手机当手柄 ----

    /**
     * 外接屏的承载：这个宿主能不能接第二个窗口，开关与那块屏的 presentation。
     * 宿主启动之后才问得出能力位（老运行时没有那个入口）；页面被重建时也走这里，
     * 外接屏的模式跟着新页面继续（上一个页面收掉时游戏先回到手机，新页面再把它送上去）。
     */
    private fun setupExternalDisplay() {
        if (externalDisplay != null) return
        externalSupported = runCatching { Native.frontCaps() }.getOrDefault(0) and Native.FRONT_CAPS_EXTERNAL != 0
        externalDisplay = ExternalDisplay(this, object : ExternalDisplay.Listener {
            override fun surfaceChanged(surface: Surface, width: Int, height: Int) {
                runCatching { Native.externalSurface(surface) }   // 游戏画到那块屏上
                setScreenBlank(true)                            // 手机上的旧画面盖住
            }
            override fun surfaceLost() {
                runCatching { Native.externalSurface(null) }      // 屏没了：游戏回到手机
                setScreenBlank(false)
            }
        })
        // 玩家开过这个模式吗（App 的偏好是唯一真值）
        externalOn = PrefsStore(this).bool(PrefsStore.EXTERNAL_DISPLAY, false)
        if (externalOn && externalSupported) startExternal()
    }

    /** 开始找外接屏：找到了就把它的画面交给宿主（游戏就到大屏上去了，手机剩下手柄） */
    private fun startExternal() {
        externalDisplay?.start()
    }

    /** 不找外接屏了：宿主把游戏放回手机自己的画面 */
    private fun stopExternal() {
        externalDisplay?.stop()
    }

    /** 外接屏现在接上了吗（问系统，实时：插上拔下都要看得见） */
    private fun externalScreenAttached(): Boolean = externalDisplay?.available() == true

    /**
     * 外接屏接管了游戏：手机上那块画面是旧的（宿主不再往它画），盖住它——
     * 手机上只剩手柄，玩家不会以为游戏还在手机上。
     */
    private fun setScreenBlank(on: Boolean) {
        if (::screenBlank.isInitialized) screenBlank.visibility = if (on) View.VISIBLE else View.GONE
    }

    /** 抽屉的开关：外接屏模式（即时生效：插上屏就切过去，拔掉就切回来） */
    private fun setExternal(on: Boolean) {
        externalOn = on
        PrefsStore(this).put(PrefsStore.EXTERNAL_DISPLAY, on)
        if (on) startExternal() else stopExternal()
    }

    // ---- 金手指（宿主那边跑，App 只下发开关）----

    /** App 自己的金手指目录（下载来的文件在这里：重打包不动它） */
    private fun cheatsDir(): String? {
        val tid = packTitleId ?: return null
        val dir = CheatRepo.dir(filesDir, tid)
        return if (dir.isDirectory) dir.absolutePath else null
    }

    /**
     * 金手指的总开关：开着就让宿主加载这个 build 的金手指文件（运行时就能开关每一条），
     * 关着就让宿主什么都不加载、不执行。开关本身按游戏记着（下次启动照旧）。
     */
    private fun setCheatsMaster(on: Boolean) {
        val s = cheatSettings ?: return
        s.setMaster(on)
        val dir = cheatsDir()
        if (on && dir != null) runCatching { Native.cheatsOpen(dir) } else runCatching { Native.cheatsClose() }
    }

    /** 开关一条金手指：宿主那边改状态并记下来（它自己知道这个 build 的编号与条目名） */
    private fun setCheat(index: Int, on: Boolean) {
        AppLog.line("cheats: cheat $index -> ${if (on) "on" else "off"}")
        runCatching { Native.cheatsSet(index, on) }
    }

    /**
     * 这个游戏的金手指文件在不在手机上（下载过没有）：宿主那边按 build 编号找文件，
     * 所以这里也按它的编号找。
     */
    private fun cheatFile(): File? {
        val tid = packTitleId ?: return null
        val build = cheatBuild() ?: return null
        return CheatRepo.file(CheatRepo.dir(filesDir, tid), build)
    }

    /**
     * 这个 build 的编号（金手指文件按它命名）：宿主知道自己这个 build（它加载完模块就有了），
     * 宿主还没加载完时先看数据包里的重写器表（同一份 BUILD_ID，不用等）。
     */
    private fun cheatBuild(): String? {
        val fromHost = runCatching { Native.cheatsBuild() }.getOrNull()?.takeIf { it.length >= 16 }
        return fromHost ?: packBuildId()
    }

    /**
     * 数据包里重写器记的 main 的 build ID（fixups 表的头一行，和宿主读到的是同一个值）：
     * 宿主还没加载完模块时，App 靠它知道这个游戏的版本。
     */
    private fun packBuildId(): String? {
        val pack = packPath ?: return null
        return CheatRepo.buildIdOf(File(pack))
    }

    /**
     * 清掉这个 build 的单条金手指开关（它们记在下载来的文件旁边，宿主启动时读）：
     * 单条开关不跨游戏次数——每次进游戏都从关开始。
     *
     * 在准备阶段做（宿主还没起，那时的编号从数据包的表里读）。
     */
    private fun clearCheatToggles() {
        val tid = packTitleId ?: return
        val build = packBuildId() ?: return
        val dir = CheatRepo.dir(filesDir, tid)
        if (!dir.isDirectory) return
        if (CheatRepo.clearToggles(dir, build)) {
            AppLog.line("cheats: this session starts with all cheats off ($build)")
        }
    }

    /**
     * 宿主在自己的线程里加载模块：它过一会儿才知道自己这个 build 的编号（金手指文件按它命名）。
     * 数据包里的表已经能回答了（不必等），这一轮只是等宿主自己知道，好让两边的值对齐。
     */
    private fun awaitCheatBuild() {
        lifecycleScope.launch {
            for (i in 0 until 60) {
                refreshCheatStatus()
                if (runCatching { Native.cheatsBuild() }.getOrNull()?.length?.let { it >= 16 } == true) return@launch
                // 老宿主没有金手指这个入口（调用即抛）：不用再等了
                if (runCatching { Native.cheatsList() }.isFailure) return@launch
                delay(500)
            }
        }
    }

    /** 抽屉打开：这时宿主该知道自己的 build 编号了（金手指页要拿它去库里挑文件） */
    private fun openDrawer() {
        // 两个抽屉不叠在一起：助手抽屉让位（游戏继续跑）
        if (agentDrawerOpen) closeAgentDrawer()
        AppLog.line("cheats: the drawer opened")
        drawerOpen = true
        refreshCheatStatus()
    }

    /** 助手的抽屉打开：游戏照常跑着——助手要看着它抓帧、翻日志，停了就什么都看不到 */
    private fun openAgentDrawer() {
        agentDrawerOpen = true
        drawerOpen = false        // 设置抽屉让位：两个抽屉不叠在一起
    }

    /** 助手抽屉收起：游戏本来就在跑，这里只是把抽屉收走 */
    private fun closeAgentDrawer() {
        agentDrawerOpen = false
    }

    /** 金手指页的状态：文件在不在、出处是什么（进游戏时读一遍，之后下载完再读） */
    private fun refreshCheatStatus() {
        var downloaded = false
        var credit = ""
        val file = cheatFile()
        if (file != null) {
            downloaded = file.isFile
            val note = CheatRepo.creditFile(file.parentFile, file.name.removeSuffix(".txt"))
            if (note.isFile) credit = runCatching { note.readText() }.getOrDefault("").trim()
        }
        // 能不能下载：得有这个游戏的 title ID（库的地址用它）与它这个 build 的编号（挑哪一节用它）
        val canDownload = packTitleId != null && cheatBuild() != null
        cheatStatus = cheatStatus.copy(downloaded = downloaded, credit = credit, canDownload = canDownload)
    }

    /**
     * 从社区库下载这个 build 的金手指（要联网）：文件下到 App 自己的目录里，
     * 下好了让宿主把新文件加载起来（总开关开着才跑）。
     */
    private fun downloadCheats() {
        val tid = packTitleId ?: return
        val build = cheatBuild()
        if (build == null) { cheatStatus = cheatStatus.copy(download = CheatDownload.NO_BUILD); return }
        if (cheatStatus.download == CheatDownload.DOWNLOADING) return
        cheatStatus = cheatStatus.copy(download = CheatDownload.DOWNLOADING)
        AppLog.line("cheats: fetching the library's file of $build for $tid")
        lifecycleScope.launch {
            val dir = CheatRepo.dir(filesDir, tid)
            val result = withContext(Dispatchers.IO) { CheatRepo.download(tid, build, dir) }
            result.fold(
                onSuccess = {
                    val credit = runCatching { CheatRepo.creditFile(dir, build).readText() }.getOrDefault("")
                    AppLog.line("cheats: $build downloaded (${it.length()} bytes) from $credit")
                },
                onFailure = { AppLog.line("[RED] cheats: the download failed: ${it.message}") },
            )
            if (result.isSuccess && cheatSettings?.master() == true) {
                runCatching { Native.cheatsOpen(dir.absolutePath) }
            }
            refreshCheatStatus()
            val state = if (result.isSuccess) CheatDownload.DONE
            else when (result.exceptionOrNull()) {
                is CheatRepo.NoSuchBuild -> CheatDownload.NO_BUILD
                is CheatRepo.NothingUsable -> CheatDownload.NO_USABLE
                else -> CheatDownload.FAILED
            }
            cheatStatus = cheatStatus.copy(download = state)
        }
    }

    /**
     * The default driver: the app's built-in one (the driver it ships), written into the pack when the player
     * never picked a driver for this game. The row is written once — a driver the player picked (the device's own
     * one included) stays what it is.
     */
    private fun applyDefaultDriver(pack: File) {
        val builtIn = Drivers.list(this).firstOrNull { it.shipped } ?: return
        PackEnvStore.ensureDriverDefault(pack, builtIn.library.absolutePath)
    }

    // ---- 性能 HUD 的开关与字段（App 的偏好，唯一真值）----

    private fun saveHudStats(on: Boolean) { hudStats = on; PrefsStore(this).put(PrefsStore.HUD_STATS, on) }
    private fun saveHudDevice(on: Boolean) { hudDevice = on; PrefsStore(this).put(PrefsStore.HUD_DEVICE, on) }
    private fun saveHudFields(fields: Set<HudField>) {
        hudFields = fields
        PrefsStore(this).put(PrefsStore.HUD_FIELDS, HudField.keys(fields))
    }
    private fun saveHudFahrenheit(on: Boolean) { hudFahrenheit = on; PrefsStore(this).put(PrefsStore.HUD_TEMP_F, on) }

    /**
     * 帧率档位：App 的偏好是唯一真值（按游戏记着），宿主那边只是运行时的副本——
     * 钉住一档（60/40/30）或放它自由自适应（0），即时生效（perf_android.c 的 fps_pin 每 30 帧重读一次）。
     */
    private fun aspectKey(): String = "aspect_mode.${titleId ?: "default"}"
    private fun loadAspectMode(): Int = PrefsStore(this).str(aspectKey()).toIntOrNull()?.coerceIn(0, 4) ?: 0
    private fun saveAspectMode(mode: Int) {
        val m = mode.coerceIn(0, 4)
        PrefsStore(this).put(aspectKey(), m.toString())
        runCatching { Native.aspectModeSet(m) }
    }

    private fun saveRatePin(pin: RatePin) {
        rateSettings?.save(pin)
        packPath?.let { PackEnvStore.updateFpsConfig(File(it), pin.fps) }
        runCatching { Native.perfPinSet(pin.fps) }
    }

    /** 宿主现在的体感开关（位 1 = 体感开着，位 2 = 保留甩动方向）：宿主是唯一真源 */
    private fun motionState(): Int =
        runCatching { Native.motionGet() }.getOrDefault(0)

    /** 抽屉的操作页：体感瞄准的两个开关（即时下发，顺手记下，下一次启动还是这个） */
    private fun saveMotion(on: Boolean, raw: Boolean) {
        motionSettings?.save(MotionKnobs(on, raw))
        runCatching { Native.motionSet(on, raw) }
    }

    /**
     * 宿主的上行通知（front_player.c 的 dm_app_notice）：宿主不知道抽屉，它只说发生了什么。
     * 1 = 玩家点了 ☰（轻点不是拖动）→ 抽屉开关；2 = 宿主打开了自己的面板（文本输入/布局编辑器/存档选择）
     * → 抽屉收起，面板画在游戏画面上，不被抽屉盖住；3 = 游戏要文字 → App 用系统输入法问玩家。
     * 通知可能来自宿主的任何线程（触摸那条在主线程，文本输入那条在游戏的线程上），状态只在主线程上改。
     */
    fun onHostNotice(what: Int) {
        runOnUiThread {
            when (what) {
                1 -> if (drawerOpen) drawerOpen = false else openDrawer()
                2 -> drawerOpen = false
                3 -> textReq = readTextRequest()
            }
        }
    }

    /** 游戏要问的内容（宿主那边挂着，等着 App 的回答） */
    private fun readTextRequest(): TextReq? = runCatching {
        val o = JSONObject(Native.textRequest())
        TextReq(o.optString("title"), o.optString("text"), o.optInt("max", 0))
    }.getOrNull()

    /** 玩家的回答：文字交回宿主，游戏的线程继续 */
    private fun submitText(ok: Boolean, text: String) {
        textReq = null
        runCatching { Native.textResult(ok, text) }
    }

    // ---- 布局编辑器（App 自己的面板）：游戏等着，触摸归编辑器 ----

    private fun openEditor() {
        drawerOpen = false
        editorOpen = true
        padView.openEditor()
        runCatching { Native.hold(true) }   // 游戏先等着（时钟不走，声音静下来）
    }

    /** 关闭编辑器：改动已经存好了（拖动松手就存，大小对话框确定才存），这里只是收尾 */
    private fun closeEditor() {
        editorOpen = false
        padView.closeEditor()
        runCatching { Native.hold(false) }
    }

    /** 恢复默认布局：控件回到布局自己放的地方与大小（存进数据包的 settings.txt） */
    private fun resetPadLayout() {
        padView.resetControls()
    }

    /** the drawer's tree: the HUD, the panel, and the paused overlay (the surface keeps presenting through it) */
    @Composable
    private fun DrawerRoot() {
        // 手柄：接着的设备与它们此刻的输入（中心的面板用）
        val padDevices by GamepadScan.devices.collectAsState()
        Box(Modifier.fillMaxSize()) {
            if (paused) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null) { paused = false; Native.lifecycle(1) },
                    contentAlignment = Alignment.Center,
                ) { Text(locale.str(R.string.drawer_paused_overlay), color = Color.White,
                    style = MaterialTheme.typography.titleLarge) }
            }
            // 性能 HUD：画在游戏画面之上（App 自己画，宿主不再往画面里画东西）；顶中，避开刘海与挖孔。
            // 它排在抽屉之前：抽屉是前景的面板，HUD 该在它下面——否则读数会压在抽屉的顶上。
            HudOverlay(
                enabled = hudStats,
                deviceLine = hudDevice,
                fields = hudFields,
                fahrenheit = hudFahrenheit,
                engineLabel = { fgSettings?.load()?.takeIf { it.on }?.let { "LSFG ${it.mult}x" } },
                chargingText = locale.str(R.string.hud_charging),
                packPath = packPath,
                modifier = Modifier.align(Alignment.TopCenter).displayCutoutPadding().padding(top = 8.dp),
            )
            FloatingGlitchPill(
                visible = devBuildInfo != null && devGlitchPill && !drawerOpen && !editorOpen && !paused,
                modifier = Modifier.align(Alignment.TopEnd),
            )
            GameDrawer(
                paused = paused,
                open = drawerOpen,
                onOpenChange = { if (it) openDrawer() else drawerOpen = false },
                settings = fgSettings,
                onRatePin = { saveRatePin(it) },
                aspectMode = { loadAspectMode() },
                onAspectMode = { saveAspectMode(it) },
                motion = { motionState() },
                motionHasGyro = hasGyroscope(this@GameActivity),
                onMotion = { on, raw -> saveMotion(on, raw) },
                padShown = { padView.shown },
                onPadShown = { padView.shown = it },
                padOpacity = { padView.opacity },
                onPadOpacity = { padView.opacity = it },
                cameraSensitivity = { padView.cameraSensitivity },
                onCameraSensitivity = { padView.cameraSensitivity = it },
                stickBorderColor = { padView.stickBorderColor },
                onStickBorderColor = { padView.stickBorderColor = it },
                anchoredLeftStick = { padView.anchoredLeftStick },
                onAnchoredLeftStick = { padView.anchoredLeftStick = it },
                padStyle = { padView.style },
                onPadStyle = { padView.style = it },
                hudStats = { hudStats },
                onHudStats = { saveHudStats(it) },
                hudDevice = { hudDevice },
                onHudDevice = { saveHudDevice(it) },
                hudFields = { hudFields },
                onHudFields = { saveHudFields(it) },
                hudFahrenheit = { hudFahrenheit },
                onHudFahrenheit = { saveHudFahrenheit(it) },
                // 谁玩谁：这个游戏里哪只手柄是几号玩家（存的是手柄的指纹）
                pads = { GamepadScan.devices.value },
                players = { padPlayers?.load() ?: PadAssignment() },
                onPlayers = { assignment ->
                    padPlayers?.save(assignment)
                    pushPadMapping()   // 新的表立刻推给宿主：手柄换人，游戏里立刻就是新的玩家
                    updatePadVisibility()   // 玩家 1 空出来了，虚拟按键回来（它是玩家 1 的手柄）
                },
                onLayoutEditor = { openEditor() },
                onResetPadLayout = { resetPadLayout() },
                // 外接屏：游戏到大屏上，手机当手柄
                externalSupported = { externalSupported },
                externalOn = { externalOn },
                externalAvailable = { externalScreenAttached() },
                onExternal = { setExternal(it) },
                // 金手指：总开关与每条的开关（宿主那边加载、跑、记）
                cheatsMaster = { cheatSettings?.master() == true },
                onCheatsMaster = { setCheatsMaster(it) },
                onCheatToggle = { i, on -> setCheat(i, on) },
                // 金手指文件：社区库下载的（那一行）或玩家导入的；这一页只显示状态
                cheatStatus = { cheatStatus },
                onCheatsDownload = { downloadCheats() },
                devBuildInfo = devBuildInfo,
                devGlitchPillShown = { devGlitchPill },
                onDevGlitchPillShown = { on ->
                    devGlitchPill = on
                    PrefsStore(this@GameActivity).put(PrefsStore.DEV_GLITCH_PILL, on)
                },
                devAutoFlicker = { devAutoFlicker },
                onDevAutoFlicker = { on ->
                    devAutoFlicker = on
                    PrefsStore(this@GameActivity).put(PrefsStore.DEV_AUTO_FLICKER, on)
                },
                devAutoReplay = { devAutoReplay },
                onDevAutoReplay = { on ->
                    devAutoReplay = on
                    PrefsStore(this@GameActivity).put(PrefsStore.DEV_AUTO_REPLAY, on)
                },
                onDevFlagGlitchNow = {
                    drawerOpen = false
                    lifecycleScope.launch {
                        delay(65)
                        runCatching { Native.qaFlagGlitch("manual") }
                    }
                },
                onDevRestartWithEnv = { updates ->
                    val pack = packPath?.let(::File)
                    val tid = packTitleId.orEmpty()
                    if (pack != null && tid.isNotEmpty()) {
                        DevSync.saveEnvToggles(pack, tid, updates)
                        val i = Intent(this@GameActivity, com.nx.android.MainActivity::class.java)
                            .setAction(DevSync.ACTION_LAUNCH)
                            .putExtra(DevSync.EXTRA_TITLE_ID, tid)
                            .putExtra(DevSync.EXTRA_SYNC, false)
                            .putExtra(DevSync.EXTRA_DEV_REPLAY, devAutoReplay)
                            .putExtra("wait_exit_ms", 1500L)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        startActivity(i)
                        endProcess()
                    }
                },
                // 暂停/继续：游戏原地停/起，抽屉不收——玩家可以一边停着一边调设置
                onPauseGame = {
                    paused = true
                    Native.lifecycle(0)
                },
                onResumeGame = {
                    paused = false
                    Native.lifecycle(1)
                },
                onExit = {
                    drawerOpen = false
                    endProcess()
                },
            )
            // 助手的侧抽屉：从右边滑出来的那张（与首页同一套），开着的时候游戏照常跑着
            // 第一次打开之前不组合它：徽标点开之后它才进组合，然后就一直留着
            LaunchedEffect(agentDrawerOpen) { if (agentDrawerOpen) agentEverOpened = true }
            if (agentEverOpened) {
                AgentDrawerHost(
                    open = agentDrawerOpen,
                    conversation = agentConversation,
                    chips = listOf(
                        R.string.agent_chip_game_crash,
                        R.string.agent_chip_game_fps,
                        R.string.agent_chip_game_build,
                    ),
                    haze = null,   // 游戏画面是 SurfaceView，磨砂糊不到它：走玻璃的兜底底色
                    onCollapse = { closeAgentDrawer() },
                    onExpand = {},
                    onOpenSettings = {},
                    onExportGamespec = { packTitleId?.let { exportGamespec(it) } },
                )
            }
            // 布局编辑器：App 自己的面板，画在游戏画面上（游戏先等着）
            if (editorOpen) {
                PadEditor(
                    controls = { padView.controls() },
                    onDrag = { c, cx, cy -> padView.moveControl(c, cx, cy) },
                    onDrop = { c, cx, cy -> padView.dropControl(c, cx, cy) },
                    onSizePreview = { c, s -> padView.previewSize(c, s) },
                    onSizeCommit = { c, s -> padView.commitSize(c, s) },
                    onSizeCancel = { c -> padView.cancelPreview(c) },
                    onLongPress = { c -> padView.hideControl(c) },   // 长按：把它藏起来
                    onShow = { c -> padView.showControl(c) },        // 点一下幽灵：把它找回来
                    onPickIcon = { name -> pendingIconControl = name; iconPicker.launch(arrayOf("image/png", "image/*")) },
                    onResetIcon = { name -> padView.clearCustomIcon(name); iconRevision++ },
                    hasCustomIcon = { name -> iconRevision >= 0 && padView.hasCustomIcon(name) },
                    viewHeightPx = { padView.height },
                    onDone = { closeEditor() },
                )
            }
            // 游戏的文本输入：系统的输入法（宿主那边挂起游戏等着）
            textReq?.let { req ->
                key(req.title + req.text) {
                    TextPrompt(req.title, req.text, req.max,
                        onOk = { submitText(true, it) },
                        onCancel = { submitText(false, "") })
                }
            }
        }
    }

    // ---- the surface: the window passes over owned, and dropping it destroys the swapchain before it returns ----
    override fun surfaceCreated(h: SurfaceHolder) { Native.setSurface(h.surface); padView.fetchLayout() }
    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) { Native.setSurface(h.surface); padView.fetchLayout() }
    override fun surfaceDestroyed(h: SurfaceHolder) = Native.setSurface(null)

    // ---- input: the touches are the app's now (it works out what they hit); the keys go to the host ----
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!gameUiReady) return true   // Loading 期：还没有手柄，触摸就地吃掉
        if (editorOpen) return true   // 编辑器开着：触摸归编辑器
        padView.onTouch(e)
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (!gameUiReady) return super.onGenericMotionEvent(e)   // Loading 期：宿主还没载入，别碰它
        noteController(e.source, e.deviceId)   // 手柄动了：它算「在用」（玩家 1 被占时虚拟手柄让位）
        Native.motion(e.source, e.deviceId, e.action, IntArray(0), FloatArray(0), FloatArray(0), axes(e))
        return true
    }

    private fun axes(e: MotionEvent): FloatArray = PadAxes.read(e)

    /**
     * everything is consumed here (as the NativeActivity's queue did) — except the volume keys, which belong to
     * Android (the game's audio is in the media volume group, so the system's volume bar is the game's volume).
     * Back goes to the frontmost thing:
     * the drawer closes it, the host's own panel (text entry, layout editor, save picker) steps back in it
     * (dm_menu_state: -1 closed, else a panel is up), and with nothing up Back opens the drawer.
     * 游戏暂停时也一样：暂停遮罩吃掉了所有触摸（菜单按钮点不到），Back 是那时唯一能叫出抽屉的入口。
     */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (!gameUiReady) {   // Loading 期：Back 接管（不可返回），其余按键也没有去处（宿主还没载入）
            return forwardsKeyToGame(e.keyCode)
        }
        if (!forwardsKeyToGame(e.keyCode)) return false   // 音量键：系统的事，游戏与宿主都不沾
        // 助手抽屉开着的时候，键是输入框的事：中文输入法的删除键走的是按键事件这条路，
        // 被这里转走就删不掉了（英文输入法走 deleteSurroundingText，所以它没事）。
        // 键也不进游戏——玩家在打字，不是在玩。
        if (agentDrawerOpen) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_DOWN) {
                closeAgentDrawer()
            }
            return super.dispatchKeyEvent(e)   // 交给焦点所在的输入框
        }
        // 游戏的文本输入框开着的时候，编辑键（删除、光标）也归输入框——
        // 中文输入法的删除键走按键事件这条路，转给宿主就删不掉了。
        // Back 照旧给宿主：那个提示框是它提的，它自己管。
        if (textReq != null && e.keyCode != KeyEvent.KEYCODE_BACK) {
            return super.dispatchKeyEvent(e)
        }
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_DOWN) {
                val hostPanel = !drawerOpen && hostPanelUp()   // 抽屉在前面时，Back 归抽屉
                when {
                    editorOpen -> closeEditor()   // 编辑器：Back 是收工（改动早就存好了）
                    drawerOpen -> drawerOpen = false
                    hostPanel -> Native.key(e.deviceId, e.source, e.keyCode, e.action, e.metaState, e.repeatCount)   // 宿主的面板在后退一步
                    else -> openDrawer()
                }
            }
            return true   // Back 只在宿主的面板开着时交给宿主
        }
        if (e.action == KeyEvent.ACTION_DOWN || e.action == KeyEvent.ACTION_UP) {
            noteController(e.source, e.deviceId)   // 手柄按了键：它算「在用」（玩家 1 被占时虚拟手柄让位）
            // 宿主带扫描码（新的运行时）就用带扫描码的那个入口；老运行时只有旧的那个。
            // 扫描码是位置（出厂字典按它判），丢了它整套面键就会按 Android 的名字走 —— 所以
            // 这里以「真的发不出去」为准，不靠上面那个标志：标志掉了也照样先试带扫描码的那个。
            if (scanSupported) {
                try {
                    Native.keyScan(e.deviceId, e.source, e.keyCode, e.scanCode, e.action, e.metaState, e.repeatCount)
                } catch (t: Throwable) {
                    scanSupported = false   // 老运行时：没有那个入口
                    Native.key(e.deviceId, e.source, e.keyCode, e.action, e.metaState, e.repeatCount)
                }
            } else {
                Native.key(e.deviceId, e.source, e.keyCode, e.action, e.metaState, e.repeatCount)
            }
        }
        return true
    }

    /** 宿主自己的面板开着吗（文本输入、布局编辑器、存档选择；dm_menu_state: -1 是关着的） */
    private fun hostPanelUp(): Boolean =
        runCatching { Native.menuState().substringBefore(' ').toIntOrNull() ?: -1 }.getOrDefault(-1) != -1

    // ---- lifecycle: the same dance as the NativeActivity's callbacks ----
    override fun onResume() {
        super.onResume()
        // 助手看得见的页面状态：游戏页在前台时它说了算（这一局是哪一局、跑的是什么参数）
        pageState.setGame(gamePageState())
        if (!gameUiReady) return   // Loading 期：宿主与手柄都还没就位
        Native.lifecycle(1)
        padView.fetchLayout()
        // 玩家可能刚在首页改过手柄的档案：重读一遍，再推给宿主
        if (::padController.isInitialized) {
            padController.reload()
            pushPadMapping()
        }
        pushGameMode()
    }

    /**
     * Android 的游戏模式：系统给的档位（性能 / 标准）推给宿主，宿主据此换节奏策略
     * （性能档里游戏自己的周期说话）。每次 resume 都问一遍 —— 玩家在游戏页时可以在系统里改模式
     * （上游的 #294：游戏在后台时模式可能变）。
     */
    private fun pushGameMode() {
        val mode = GameMode.forward(systemGameMode(), packGraphics())
        runCatching { Native.perfGameMode(mode) }
    }

    /** 系统现在给的档位（2 = 性能，1 = 标准，-1 = 不支持；没有那个服务就是 0） */
    private fun systemGameMode(): Int {
        if (Build.VERSION.SDK_INT < 31) return 0   // GameManager is Android 12 and later
        val gm = getSystemService(GameManager::class.java) ?: return 0
        return runCatching { gm.gameMode }.getOrDefault(0)
    }

    /** 这个游戏的图形接口（包的清单里的 graphics）：宿主自己画的那些才归宿主的节奏策略管 */
    private fun packGraphics(): String {
        val pack = packPath ?: return ""
        return runCatching {
            LibraryFileScanner.portFromPack(File(pack))?.graphics ?: ""
        }.getOrDefault("")
    }

    /**
     * 导出这局的攻关档案：在环境里跑打包器，把 zip 放进下载目录，再把玩家送到提 issue 的页面。
     *
     * 玩家拿去提 issue 用的是这个包（表单里自己附上）。档案本身不动——导出是快照，导出完了还能继续往里记。
     */
    private fun exportGamespec(titleId: String) {
        lifecycleScope.launch {
            val result = exporter.export(this@GameActivity, titleId)
            result.onSuccess { target ->
                toast(locale.str(R.string.agent_gamespec_exported, target.name))
                openGamespecIssue(this@GameActivity)
            }.onFailure {
                toast(locale.str(R.string.agent_gamespec_export_failed, it.message.orEmpty()))
            }
        }
    }

    /** The phone's language changed (configChanges holds it): the app's words are read again */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        locale.configurationChanged()
    }    override fun onPause() {
        super.onPause()
        if (gameUiReady) Native.lifecycle(0)
        mirrorLogsAsync()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
        if (gameUiReady) Native.lifecycle(if (hasFocus) 2 else 3)
    }

    override fun onDestroy() {
        // 这一局没了：助手看到的页面状态回到主界面那一页
        devExportJob?.cancel()
        mirrorLogsAsync()
        pageState.setGame(null)
        ctrlListener?.let { runCatching { inputManager.unregisterInputDeviceListener(it) } }
        ctrlListener = null
        externalDisplay?.stop()   // 外接屏：把它收起来，宿主那边也放回手机
        super.onDestroy()
    }

    private fun startDevExportLoop() {
        val pack = packPath?.let(::File) ?: return
        val tid = packTitleId ?: LibraryFileScanner.manifestTitleId(pack) ?: return
        if (!PrefsStore(this).bool(PrefsStore.DEV_AUTO_SYNC, true)) return
        devExportJob?.cancel()
        devExportJob = prepareScope.launch(Dispatchers.IO) {
            if (!DevSync.hasGameDevDir(tid)) return@launch
            while (!isDestroyed && !isFinishing) {
                runCatching { DevSync.exportOutputs(applicationContext, pack, tid) }
                delay(2500)
            }
        }
    }

    private fun mirrorLogsAsync() {
        val pack = packPath?.let(::File) ?: return
        val tid = packTitleId ?: LibraryFileScanner.manifestTitleId(pack) ?: return
        if (!PrefsStore(this).bool(PrefsStore.DEV_AUTO_SYNC, true)) return
        prepareScope.launch(Dispatchers.IO) {
            runCatching { DevSync.exportOutputs(applicationContext, pack, tid) }
        }
    }

    /**
     * 这一页没了，进程也走：宿主在一个进程里只能跑一次（见类注释）。
     * 游戏没起来也一样要把进程带走——只结束页面不结束进程，会留下一个「有进程没游戏」的幽灵，
     * 库页会以为游戏还在跑（点「运行」就会去回到一个已经不在的页面）。
     */
    private fun endProcess() {
        devExportJob?.cancel()
        mirrorLogsAsync()
        finish()
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 300)
    }
}
