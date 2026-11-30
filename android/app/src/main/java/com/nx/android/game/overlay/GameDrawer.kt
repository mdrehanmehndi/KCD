package com.nx.android.game.overlay

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.QueryStats
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nx.android.R
import com.nx.android.data.AppLog
import com.nx.android.data.FrameGenKnobs
import com.nx.android.data.FrameGenSettings
import com.nx.android.data.LosslessDll
import com.nx.android.data.RatePin
import com.nx.android.game.hud.HudField
import com.nx.android.game.Cheat
import com.nx.android.game.CheatDownload
import com.nx.android.game.CheatStatus
import com.nx.android.game.Native
import com.nx.android.game.parseCheats
import com.nx.android.game.input.PadStyle
import com.nx.android.input.GamepadScan
import com.nx.android.input.PadAssignment
import com.nx.android.core.ui.components.CapsuleButton
import com.nx.android.core.ui.components.Hint
import com.nx.android.core.ui.components.QuietButton
import com.nx.android.core.ui.theme.GlassSheet
import com.nx.android.core.ui.theme.NxPalette
import kotlinx.coroutines.delay

/** 抽屉的标签页（存档的导出与导入在库页的抽屉里，这里不再有） */
enum class DrawerTab(@StringRes val label: Int, val icon: ImageVector) {
    PERF(R.string.drawer_tab_perf, Icons.Filled.Speed),
    HUD(R.string.drawer_tab_hud, Icons.Filled.QueryStats),
    FRAMEGEN(R.string.drawer_tab_framegen, Icons.Filled.Bolt),
    CONTROLS(R.string.drawer_tab_controls, Icons.Filled.SportsEsports),
    AUDIO(R.string.drawer_tab_audio, Icons.AutoMirrored.Filled.VolumeUp),
    PLAYERS(R.string.drawer_tab_players, Icons.Filled.Groups),
    CHEATS(R.string.drawer_tab_cheats, Icons.Filled.Extension),
    DEV(R.string.drawer_tab_dev, Icons.Filled.Tune),
}

/**
 * 游戏内抽屉（:play 进程自己的 UI）：虚拟手柄的菜单按钮、物理手柄菜单键或系统返回手势唤出，
 * 玻璃卡样式与应用一致，五个标签页（性能 / HUD / 插帧 / 操作 / 音频）+ 底部动作行。
 *
 * 帧率档位与帧生成即改即生效（JNI）；手柄的显示与浓淡是 App 自己的偏好（唯一真值），其余是宿主自己的设置
 * （震动、底座模式，即改即生效并存进包的 settings.txt）。宿主不再画任何面板：没有暂停菜单、
 * 没有布局编辑器、没有存档选择器、没有软键盘——游戏的文本输入走系统输入法（App 弹自己的对话框）。
 *
 * 动作行只有两个：主按钮关抽屉（游戏在暂停时顺带恢复），退出的按钮是红的。暂停游戏本身在顶部
 * 的一条动作里，点了即暂停并收起抽屉——玩家看到画面上的暂停遮罩。
 *
 * 存档不在这里——导出与导入都在库页选中游戏后的抽屉里（下次启动游戏时生效）。
 * Back 不经过这里（GameActivity 分流）。
 */
@Composable
fun GameDrawer(
    paused: Boolean,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    settings: FrameGenSettings?,
    onRatePin: (RatePin) -> Unit,
    aspectMode: () -> Int = { 0 },
    onAspectMode: (Int) -> Unit = {},
    motion: () -> Int,
    motionHasGyro: Boolean,
    onMotion: (Boolean, Boolean) -> Unit,
    padShown: () -> Boolean,
    onPadShown: (Boolean) -> Unit,
    padOpacity: () -> Int,
    onPadOpacity: (Int) -> Unit,
    cameraSensitivity: () -> Int,
    onCameraSensitivity: (Int) -> Unit,
    stickBorderColor: () -> Int = { 0xFFF2D16B.toInt() },
    onStickBorderColor: (Int) -> Unit = {},
    anchoredLeftStick: () -> Boolean = { true },
    onAnchoredLeftStick: (Boolean) -> Unit = {},
    padStyle: () -> PadStyle,
    onPadStyle: (PadStyle) -> Unit,
    hudStats: () -> Boolean,
    onHudStats: (Boolean) -> Unit,
    hudDevice: () -> Boolean,
    onHudDevice: (Boolean) -> Unit,
    hudFields: () -> Set<HudField>,
    onHudFields: (Set<HudField>) -> Unit,
    hudFahrenheit: () -> Boolean,
    onHudFahrenheit: (Boolean) -> Unit,
    pads: () -> List<GamepadScan.Info>,
    players: () -> PadAssignment,
    onPlayers: (PadAssignment) -> Unit,
    onLayoutEditor: () -> Unit,
    onResetPadLayout: () -> Unit,
    externalSupported: () -> Boolean,
    externalOn: () -> Boolean,
    externalAvailable: () -> Boolean,
    onExternal: (Boolean) -> Unit,
    cheatsMaster: () -> Boolean,
    onCheatsMaster: (Boolean) -> Unit,
    onCheatToggle: (Int, Boolean) -> Unit,
    cheatStatus: () -> CheatStatus,
    onCheatsDownload: () -> Unit,
    devBuildInfo: DevBuildInfo? = null,
    devGlitchPillShown: () -> Boolean = { false },
    onDevGlitchPillShown: (Boolean) -> Unit = {},
    devAutoFlicker: () -> Boolean = { false },
    onDevAutoFlicker: (Boolean) -> Unit = {},
    devAutoReplay: () -> Boolean = { false },
    onDevAutoReplay: (Boolean) -> Unit = {},
    onDevFlagGlitchNow: () -> Unit = {},
    onDevRestartWithEnv: (Map<String, String?>) -> Unit = {},
    onPauseGame: () -> Unit,
    onResumeGame: () -> Unit,
    onExit: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = open,
            enter = slideInHorizontally { -it } + fadeIn(),
            exit = slideOutHorizontally { -it } + fadeOut(),
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable { onOpenChange(false) }) {
                var status by remember { mutableStateOf("-1 not tried") }
                var ratePin by remember { mutableStateOf(0) }
                // 宿主有没有帧率档位这个入口：老包里的旧宿主没有，调用会抛 UnsatisfiedLinkError——
                // 那就整个不显示（玩家不该点一个按不动的开关）
                val rateSupported = remember { runCatching { Native.perfPinGet() }.isSuccess }
                // 体感（设备的转动带动六轴传感器）：老宿主也没有这个入口，整组不显示
                val motionSupported = remember { runCatching { Native.motionGet() }.isSuccess }
                var motionState by remember { mutableIntStateOf(if (motionSupported) motion() else 0) }
                // 音频输出与 GPU 提频：老宿主也没有这两个入口（调用会抛 UnsatisfiedLinkError）——整行不显示
                val audioGet = remember { runCatching { Native.audioGet() } }
                val audioSupported = audioGet.isSuccess
                var audioId by remember { mutableIntStateOf(if (audioSupported) audioGet.getOrDefault(0) else 0) }
                val turboGet = remember { runCatching { Native.gpuTurboGet() } }
                val turboSupported = turboGet.isSuccess
                var turboMode by remember { mutableStateOf(if (turboSupported) GpuTurbo.normalize(turboGet.getOrNull()) else GpuTurbo.OFF) }
                // 系统现在有的输出设备：插上耳机就多一个，所以边开边读
                val context = LocalContext.current
                var audioDevices by remember { mutableStateOf(emptyList<AudioOutput>()) }
                // 手柄：插上拔下要看得见（玩家页指着它们指派）
                var pads by remember { mutableStateOf(emptyList<GamepadScan.Info>()) }
                // 外接屏：插上拔下也要看得见（开着这个模式却没有屏，要告诉玩家）
                var extAvailable by remember { mutableStateOf(externalAvailable()) }
                // 金手指：老宿主没有这个入口（调用即抛 UnsatisfiedLinkError）——那一页给一句话说明，别留一个空页
                val cheatsGet = remember { runCatching { Native.cheatsList() } }
                val cheatsSupported = cheatsGet.isSuccess
                // 总开关的样子自己记着：宿主那边的开关改了以后这一页未必会重画（金手指一条都没有时列表不变），
                // 玩家点了开关却看见它没动，就白按了
                var cheatsMasterOn by remember { mutableStateOf(cheatsMaster()) }
                // 宿主那边可能自己关掉一条（比如它要改游戏的代码，跑一次就关了），所以开着抽屉时每次轮询都读一遍
                var cheatList by remember { mutableStateOf(if (cheatsSupported) parseCheats(cheatsGet.getOrDefault("")) else emptyList()) }
                var tick by remember { mutableIntStateOf(0) }
                LaunchedEffect(open) {   // 打开期间 2 Hz 轮询宿主的状态串与帧率档位
                    while (open) {
                        runCatching { status = Native.frameGenStatus() }
                        if (rateSupported) runCatching { ratePin = Native.perfPinGet() }
                        if (motionSupported) runCatching { motionState = motion() }
                        if (audioSupported) runCatching { audioId = Native.audioGet() }
                        if (turboSupported) runCatching { turboMode = GpuTurbo.normalize(Native.gpuTurboGet()) }
                        // 设备列表：两秒读一次（插拔耳机要看得见）
                        if (audioSupported && tick % 4 == 0) runCatching { audioDevices = audioOutputDevices(context) }
                        // 手柄列表：每次都读（插上手柄要立刻看得见）
                        runCatching { pads = pads() }
                        // 外接屏：每次都读（插上显示器要立刻看得见）
                        if (externalSupported()) runCatching { extAvailable = externalAvailable() }
                        // 金手指：每次都读（宿主可能自己关掉了一条）
                        if (cheatsSupported) {
                            runCatching { cheatList = parseCheats(Native.cheatsList()) }
                            cheatsMasterOn = cheatsMaster()
                        }
                        tick++
                        delay(500)
                    }
                }
                Column(
                    // 抽屉是全屏高的：面板从屏幕顶边到下边，左边贴着屏幕边（直角），右边留圆角
                    Modifier.align(Alignment.CenterStart).width(420.dp).fillMaxHeight()
                        // 面板自己消费点击：点在行与行之间（或纯文本上）不至于冒泡到遮罩把抽屉关掉
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                ) {
                    GlassSheet(
                        modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                        shape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp),
                    ) {
                        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp)) {
                            val tabs = remember(devBuildInfo) {
                                if (devBuildInfo != null) DrawerTab.entries
                                else DrawerTab.entries.filter { it != DrawerTab.DEV }
                            }
                            var tab by remember(tabs) { mutableIntStateOf(0) }
                            val safeTab = tab.coerceIn(0, tabs.lastIndex)
                            // 顶部的页签行：图标在上、文字在下，选中项下面一条滑动的短杠
                            DrawerTabBar(tabs, safeTab) { tab = it; AppLog.line("drawer: the tab -> ${tabs[it].name}") }
                            Spacer(Modifier.height(10.dp))
                            // 内容页：滚动，占据动作行之上的全部空间（动作行在本列底部，不可能被挤出）
                            Column(
                                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                when (tabs[safeTab]) {
                                    // 性能页：帧率档位、GPU 提频与底座模式（都是性能取舍，与帧生成无关）
                                    DrawerTab.PERF -> PerfRows(ratePin, onRatePin, rateSupported,
                                        turboSupported, turboMode, { mode -> turboMode = mode; Native.gpuTurboSet(mode) },
                                        aspectMode, onAspectMode)
                                    DrawerTab.HUD -> HudRows(hudStats, onHudStats, hudDevice, onHudDevice,
                                        hudFields, onHudFields, hudFahrenheit, onHudFahrenheit)
                                    DrawerTab.FRAMEGEN -> if (settings == null) HintRow(stringResource(R.string.drawer_no_framegen))
                                        else FrameGenRows(settings, status)
                                    DrawerTab.CONTROLS -> ControlRows(padShown, onPadShown, padOpacity, onPadOpacity,
                                        cameraSensitivity, onCameraSensitivity,
                                        stickBorderColor, onStickBorderColor,
                                        anchoredLeftStick, onAnchoredLeftStick,
                                        padStyle, onPadStyle, onLayoutEditor, onResetPadLayout,
                                        motionSupported, { motionState }, motionHasGyro,
                                        onMotion = { on, raw ->
                                            onMotion(on, raw)
                                            // 即时反馈：开关的显示别等下一轮轮询（宿主的 env 已经改了）
                                            motionState = (if (on) 1 else 0) or (if (raw) 2 else 0)
                                        },
                                        externalSupported = { externalSupported() },
                                        externalOn = { externalOn() },
                                        externalAvailable = { extAvailable },
                                        onExternal = onExternal,
                                        )
                                    // 音频页：声音走哪个设备（宿主换了流，即时出声）
                                    DrawerTab.AUDIO -> AudioRows(audioSupported, audioId, audioDevices,
                                        onPick = { id -> audioId = id; Native.audioSet(id) })
                                    // 玩家页：谁玩谁（这个游戏里哪只手柄是几号玩家）
                                    DrawerTab.PLAYERS -> PlayerRows(pads, players, onPlayers)
                                    // 金手指页：这个游戏的金手指与它们的开关（宿主那边跑，App 只显示与下发）
                                    DrawerTab.CHEATS -> CheatRows(cheatList, cheatsMasterOn, cheatsSupported,
                                        cheatStatus(), { on -> cheatsMasterOn = on; onCheatsMaster(on) },
                                        onCheatToggle, onCheatsDownload)
                                    DrawerTab.DEV -> devBuildInfo?.let { info ->
                                        DevRows(
                                            buildInfo = info,
                                            glitchPillShown = devGlitchPillShown(),
                                            onGlitchPillShown = onDevGlitchPillShown,
                                            autoFlicker = devAutoFlicker(),
                                            onAutoFlicker = onDevAutoFlicker,
                                            autoReplayOnDevLaunch = devAutoReplay(),
                                            onAutoReplayOnDevLaunch = onDevAutoReplay,
                                            onFlagGlitchNow = onDevFlagGlitchNow,
                                            onRestartWithEnv = onDevRestartWithEnv,
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            // 动作行：暂停/继续（同一个按钮，词随状态翻转）与退出。
                            // 抽屉没有自己的关闭按钮——关它靠点遮罩或系统返回手势；
                            // 暂停也不收抽屉：玩家可以一边停着一边调设置。
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CapsuleButton(
                                    if (paused) stringResource(R.string.drawer_resume_game) else stringResource(R.string.drawer_pause_game),
                                    onClick = if (paused) onResumeGame else onPauseGame,
                                    modifier = Modifier.weight(1f))
                                ExitButton(stringResource(R.string.drawer_exit), onClick = onExit, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 抽屉顶部的页签行：图标在上、文字在下，选中的页签下面有一条滑动的短杠。
 *
 * 瓦片透明底、按下去弹性缩一点，短杠（2dp 的圆角胶囊）用动画滑到选中瓦片的下面。
 * 页签一行放不下就横着滚——短杠画在滚动内容里，跟着一起滚，不用另外算偏移。
 */
@Composable
private fun DrawerTabBar(tabs: List<DrawerTab>, selected: Int, onSelect: (Int) -> Unit) {
    val density = LocalDensity.current
    // 每个瓦片在滚动行里的位置与宽度：短杠照着选中瓦片走
    val bounds = remember { mutableStateMapOf<Int, Rect>() }
    val selectedBounds = bounds[selected]
    val indicatorX by animateDpAsState(
        targetValue = with(density) { selectedBounds?.left?.toDp() ?: 0.dp },
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "tabIndicatorX",
    )
    val indicatorWidth by animateDpAsState(
        targetValue = with(density) { selectedBounds?.width?.toDp() ?: 0.dp },
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "tabIndicatorWidth",
    )
    // 第一次量出位置之前不画短杠（否则它会从 0 滑过来）
    val indicatorAlpha by animateFloatAsState(
        targetValue = if (selectedBounds != null) 1f else 0f,
        animationSpec = tween(160),
        label = "tabIndicatorAlpha",
    )
    Box(Modifier.horizontalScroll(rememberScrollState())) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((i, t) in tabs.withIndex()) {
                DrawerTabTile(t, selected == i, onClick = { onSelect(i) }, onBounds = { bounds[i] = it })
            }
        }
        // 短杠：贴在页签行下沿
        Box(
            Modifier.align(Alignment.BottomStart)
                .offset(x = indicatorX)
                .width(indicatorWidth)
                .height(2.dp)
                .graphicsLayer { alpha = indicatorAlpha }
                .clip(RoundedCornerShape(1.dp))
                .background(NxPalette.Brand),
        )
    }
}

/** 一个页签瓦片：图标在上、文字在下；按下时弹性缩一点 */
@Composable
private fun DrawerTabTile(
    tab: DrawerTab,
    selected: Boolean,
    onClick: () -> Unit,
    onBounds: (Rect) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "tabTileScale",
    )
    val tint by animateColorAsState(
        targetValue = if (selected) NxPalette.Brand else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(160),
        label = "tabTileTint",
    )
    Column(
        Modifier
            .onGloballyPositioned { onBounds(it.boundsInParent()) }
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(12.dp))
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(tab.icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(2.dp))
        Text(stringResource(tab.label), fontSize = 11.sp, maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = tint)
    }
}

/** 退出：红色描边，和主按钮一眼分得开（误触的代价不对称） */
@Composable
private fun ExitButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = NxPalette.Danger),
        border = BorderStroke(1.dp, NxPalette.Danger.copy(alpha = 0.6f)),
        modifier = modifier.height(46.dp),
    ) { Text(text, fontSize = 14.sp) }
}

@Composable
internal fun HintRow(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** 分组的小标题：页里的东西按组走，一眼能扫 */
@Composable
internal fun GroupLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
         fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
}

/** 一行：图标 + 标题 + 小字提示 + 控件 */
@Composable
internal fun DrawerRow(
    icon: ImageVector,
    title: String,
    hint: String? = null,
    control: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(10.dp))
        control()
    }
}

/** 一行：图标 + 标题 + 小字提示 + 药丸开关（App 自己的那套）。enabled=false 时开关灰着，按不动 */
@Composable
internal fun ToggleRow(
    icon: ImageVector, title: String, hint: String? = null,
    checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    DrawerRow(icon, title, hint) {
        Box(
            Modifier.clip(RoundedCornerShape(50))
                .background(if (!enabled) Color.White.copy(alpha = 0.08f)
                           else if (checked) NxPalette.Ready.copy(alpha = 0.25f) else NxPalette.Unbuilt.copy(alpha = 0.25f))
                .clickable(enabled = enabled) { onChange(!checked) }.padding(horizontal = 14.dp, vertical = 5.dp),
        ) { Text(when {
                !enabled -> stringResource(R.string.common_unavailable)
                checked -> stringResource(R.string.common_on)
                else -> stringResource(R.string.common_off)
            }, fontSize = 12.sp,
                color = when {
                    !enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    checked -> NxPalette.Ready
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }, fontWeight = FontWeight.Bold) }
    }
}

/** 一行：图标 + 标题 + 小字提示 + 展开的箭头（点了去某个地方）。enabled=false 时灰着，按不动 */
@Composable
internal fun ActionRow(
    icon: ImageVector, title: String, hint: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onClick() }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else tint)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = tint)
            }
        }
        Icon(Icons.Filled.ChevronRight, null, tint = tint, modifier = Modifier.size(18.dp))
    }
}

/** HUD 页：画面上的信息（性能 HUD 与设备信息线） */
@Composable
private fun HudRows(
    hudStats: () -> Boolean, onHudStats: (Boolean) -> Unit,
    hudDevice: () -> Boolean, onHudDevice: (Boolean) -> Unit,
    hudFields: () -> Set<HudField>, onHudFields: (Set<HudField>) -> Unit,
    hudFahrenheit: () -> Boolean, onHudFahrenheit: (Boolean) -> Unit,
) {
    GroupLabel(stringResource(R.string.drawer_group_info))
    var stats by remember { mutableStateOf(hudStats()) }
    var device by remember { mutableStateOf(hudDevice()) }
    var fields by remember { mutableStateOf(hudFields()) }
    var fahrenheit by remember { mutableStateOf(hudFahrenheit()) }

    ToggleRow(Icons.Filled.QueryStats, stringResource(R.string.hud_stats), stringResource(R.string.drawer_hud_stats_hint), stats) {
        stats = it; onHudStats(it)
    }
    ToggleRow(Icons.Filled.Info, stringResource(R.string.hud_device), stringResource(R.string.drawer_hud_device_hint), device) {
        device = it; onHudDevice(it)
    }
    if (stats) {
        Text(stringResource(R.string.hud_fields), style = MaterialTheme.typography.bodyMedium)
        // 字段：chips（勾上的显示，没勾上的不采样）
        for (row in HUD_FIELD_ROWS) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                for ((f, label) in row) {
                    val on = f in fields
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(if (on) NxPalette.Ready.copy(alpha = 0.25f) else NxPalette.Unbuilt.copy(alpha = 0.25f))
                            .clickable {
                                fields = if (on) fields - f else fields + f
                                onHudFields(fields)
                            }.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text(stringResource(label), fontSize = 12.sp, color = if (on) NxPalette.Ready else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold) }
                }
            }
        }
        if (HudField.TEMP in fields) {
            OptionRow(Icons.Filled.Thermostat, stringResource(R.string.hud_temp_unit), listOf("°C", "°F"), if (fahrenheit) "°F" else "°C") {
                fahrenheit = it == "°F"; onHudFahrenheit(fahrenheit)
            }
        }
    }
}

/**
 * 性能页：帧率档位（钉住呈现的那一档）、GPU 提频与底座模式（更清晰的画面，更耗电）。
 * 宿主那边每 30 帧重读一次档位、每 60 个 present 重读一次提频，所以改完即时生效；底座模式是宿主自己的设置，即改即生效。
 */
@Composable
private fun PerfRows(pin: Int, onPick: (RatePin) -> Unit, rateSupported: Boolean,
                      turboSupported: Boolean, turboMode: String, onTurbo: (String) -> Unit,
                      aspectMode: () -> Int = { 0 }, onAspectMode: (Int) -> Unit = {}) {
    if (rateSupported) {
        GroupLabel(stringResource(R.string.drawer_group_rate))
        // 选项的词先取好：回调里不能取词
        val labels = rateLabels()
        OptionRow(Icons.Filled.Speed, stringResource(R.string.drawer_rate_row), labels, rateLabel(pin)) { name ->
            val i = labels.indexOf(name)
            onPick(RatePin(if (i >= 0) RatePin.PINS[i] else 0))
        }
        Hint(stringResource(R.string.drawer_rate_hint))
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
    // GPU 提频：老宿主没有这个入口，整组不显示
    if (turboSupported) {
        GroupLabel(stringResource(R.string.drawer_group_clock))
        val labels = turboLabels()
        OptionRow(Icons.Filled.Bolt, stringResource(R.string.drawer_gpu_turbo), labels, turboLabel(turboMode, labels)) { name ->
            val i = labels.indexOf(name)
            onTurbo(GpuTurbo.MODES.getOrNull(i) ?: GpuTurbo.OFF)
        }
        Hint(stringResource(R.string.drawer_gpu_turbo_hint))
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
    GroupLabel(stringResource(R.string.drawer_group_picture))
    var docked by remember { mutableStateOf(Native.menuGet(4) != 0) }
    ToggleRow(Icons.Filled.Tv, stringResource(R.string.drawer_docked), stringResource(R.string.drawer_docked_hint), docked) {
        docked = it; Native.menuSet(4, if (it) 1.0 else 0.0)
    }
    val aspectLabels = listOf(
        "16:9 Widescreen",
        "70mm IMAX (7:5 Fill)",
        "70mm IMAX (7:5 Crop)",
        "4:3 Classic (Fill)",
        "4:3 Classic (Crop)",
    )
    var aspect by remember { mutableStateOf(aspectMode().coerceIn(0, aspectLabels.lastIndex)) }
    OptionRow(Icons.Filled.Tv, "Aspect Ratio", aspectLabels, aspectLabels.getOrElse(aspect) { aspectLabels[0] }) { name ->
        val i = aspectLabels.indexOf(name).coerceAtLeast(0)
        aspect = i
        onAspectMode(i)
    }
}

/** 提频三档的词（顺序与 GpuTurbo.MODES 一致） */
@Composable
private fun turboLabels() = listOf(
    stringResource(R.string.drawer_gpu_turbo_off),
    stringResource(R.string.drawer_gpu_turbo_on),
    stringResource(R.string.drawer_gpu_turbo_auto),
)

/** 当前提频档的词（宿主不认得的值就是关） */
@Composable
private fun turboLabel(mode: String, labels: List<String>) =
    labels.getOrNull(GpuTurbo.MODES.indexOf(GpuTurbo.normalize(mode))) ?: labels[0]

/** 档位的选项：跟随游戏在前，后面是宿主的三档（顺序与 RatePin.PINS 一致） */
@Composable
private fun rateLabels() = listOf(stringResource(R.string.drawer_follow_game), "60", "40", "30")

/** 当前档位的词（宿主不认得的值就是自由自适应） */
@Composable
private fun rateLabel(pin: Int) =
    rateLabels().getOrNull(RatePin.indexOf(pin)) ?: stringResource(R.string.drawer_follow_game)

/** 操作页：手柄（显示、浓淡、布局）与宿主的震动 */
@Composable
private fun ControlRows(
    padShown: () -> Boolean, onPadShown: (Boolean) -> Unit,
    padOpacity: () -> Int, onPadOpacity: (Int) -> Unit,
    cameraSensitivity: () -> Int, onCameraSensitivity: (Int) -> Unit,
    stickBorderColor: () -> Int, onStickBorderColor: (Int) -> Unit,
    anchoredLeftStick: () -> Boolean, onAnchoredLeftStick: (Boolean) -> Unit,
    padStyle: () -> PadStyle, onPadStyle: (PadStyle) -> Unit,
    onLayoutEditor: () -> Unit,
    onResetPadLayout: () -> Unit,
    motionSupported: Boolean,
    motion: () -> Int,
    motionHasGyro: Boolean,
    onMotion: (Boolean, Boolean) -> Unit,
    externalSupported: () -> Boolean,
    externalOn: () -> Boolean,
    externalAvailable: () -> Boolean,
    onExternal: (Boolean) -> Unit,
) {
    var shown by remember { mutableStateOf(padShown()) }
    var opacity by remember { mutableStateOf(padOpacity()) }
    var camSens by remember { mutableStateOf(cameraSensitivity()) }
    var stickColor by remember { mutableIntStateOf(stickBorderColor()) }
    var stickAnchored by remember { mutableStateOf(anchoredLeftStick()) }
    var style by remember { mutableStateOf(padStyle()) }
    var rumble by remember { mutableStateOf(Native.menuGet(2) != 0) }
    // 两个选项的文案（自带 / 默认）：下拉里显示的就是它们
    val packLabel = stringResource(R.string.drawer_pad_style_pack)
    val defaultLabel = stringResource(R.string.drawer_pad_style_default)

    GroupLabel(stringResource(R.string.drawer_group_pad))
    ToggleRow(Icons.Filled.SportsEsports, stringResource(R.string.drawer_virtual_pad), null, shown) { shown = it; onPadShown(it) }
    OpacityRow(opacity) { opacity = it; onPadOpacity(it) }
    CameraSensitivityRow(camSens) { camSens = it; onCameraSensitivity(it) }
    ToggleRow(Icons.Filled.TouchApp, stringResource(R.string.drawer_stick_anchored), stringResource(R.string.drawer_stick_anchored_hint), stickAnchored) {
        stickAnchored = it
        onAnchoredLeftStick(it)
    }
    StickColorRow(stickColor) { stickColor = it; onStickBorderColor(it) }
    // 按键风格：自带（数据包的主题贴图）或默认（app 里的默认主题包）。只换皮，布局与命中不变
    OptionRow(Icons.Filled.Palette, stringResource(R.string.drawer_pad_style), listOf(packLabel, defaultLabel),
        if (style == PadStyle.DEFAULT) defaultLabel else packLabel) { name ->
        val picked = if (name == defaultLabel) PadStyle.DEFAULT else PadStyle.PACK
        style = picked
        onPadStyle(picked)
    }
    ActionRow(Icons.Filled.Tune, stringResource(R.string.drawer_layout_editor), onClick = onLayoutEditor)
    ActionRow(Icons.Filled.RestartAlt, stringResource(R.string.drawer_pad_reset_layout), onClick = onResetPadLayout)
    Spacer(Modifier.height(4.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ToggleRow(Icons.Filled.Vibration, stringResource(R.string.drawer_rumble), null, rumble) { rumble = it; Native.menuSet(2, if (it) 1.0 else 0.0) }
    // 体感：设备的转动带动游戏里的六轴传感器（王国之泪的弓）。宿主是唯一真源（档案的 env.txt 也可能写它），
    // 改完即时下发；老宿主没有这个入口，整组不显示。
    if (motionSupported) {
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        GroupLabel(stringResource(R.string.drawer_group_motion))
        val state = motion()
        val on = state and 1 != 0
        val raw = state and 2 != 0
        ToggleRow(Icons.Filled.ScreenRotation, stringResource(R.string.motion_on),
            if (motionHasGyro) null else stringResource(R.string.motion_no_gyro), on, enabled = motionHasGyro) {
            onMotion(!on, raw)
        }
        ToggleRow(Icons.Filled.TouchApp, stringResource(R.string.motion_raw), stringResource(R.string.motion_raw_note), raw) {
            onMotion(on, !raw)
        }
    }
    // 外接屏：游戏到大屏上，手机当手柄。老运行库没有这个能力（宿主接不了第二个窗口），整组不显示
    if (externalSupported()) {
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        GroupLabel(stringResource(R.string.drawer_group_display))
        var ext by remember { mutableStateOf(externalOn()) }
        // 没接上显示器时说清楚：开关开着也没有屏可去
        val hint = if (externalAvailable()) stringResource(R.string.drawer_external_hint)
                   else stringResource(R.string.drawer_external_no_display)
        ToggleRow(Icons.Filled.Cast, stringResource(R.string.drawer_external_display), hint, ext) {
            ext = !ext
            onExternal(ext)
        }
    }
}

/**
 * 玩家页：谁玩谁（这个游戏里哪只手柄是几号玩家）。
 *
 * 玩家 1 永远是手机：触屏的虚拟按键与手机的体感都是它的，它再接手柄。默认「自动」——
 * **没被指派走的手柄都算玩家 1**（跟今天一样：单人游戏插两只手柄都能玩）；也可以锁死某一只，
 * 别的就闲置了（按了没人管）。玩家 2~4 各自一只手柄，也可以空着。
 * 一只手柄只能属于一个玩家：把它指派给谁，它就从原来那个人手里挪走。
 */
@Composable
private fun PlayerRows(
    pads: List<GamepadScan.Info>,
    players: () -> PadAssignment,
    onAssign: (PadAssignment) -> Unit,
) {
    // 指派在抽屉里自己先改（画面的即时反馈），再存下发
    var assignment by remember { mutableStateOf(players()) }
    GroupLabel(stringResource(R.string.drawer_group_players))
    val auto = stringResource(R.string.drawer_player_auto)
    val none = stringResource(R.string.drawer_player_none)
    // 同型号的两只分不清：名字后面加设备号（跟手柄中心一样）
    val repeats = pads.groupingBy { it.name }.eachCount()
    val labels = pads.map { if ((repeats[it.name] ?: 0) > 1) "${it.name} · ${it.id}" else it.name }
    for (player in 0..3) {
        val key = assignment.padOf(player)
        val options = listOf(if (player == 0) auto else none) + labels
        val index = pads.indexOfFirst { it.profileKey == key }
        val current = when {
            key.isEmpty() && player == 0 -> auto
            key.isEmpty() -> none
            index < 0 -> key   // 那只手柄现在没接着：还是记着它（插回来还是这个玩家）
            else -> labels[index]
        }
        OptionRow(Icons.Filled.SportsEsports, stringResource(R.string.drawer_player_n, player + 1),
            options, current, width = 170.dp) { picked ->
            val i = options.indexOf(picked)
            val next = assignment.assign(player, if (i <= 0) "" else pads[i - 1].profileKey)
            assignment = next
            onAssign(next)
        }
    }
    HintRow(stringResource(R.string.drawer_players_note))
}

/**
 * 金手指页：总开关、这个游戏的金手指，以及把它们弄到手的那一行。
 *
 * 总开关关着的时候宿主不加载也不执行任何金手指（这一页不列条目）；打开后每条一个开关。
 * 不能跑的那条（要改游戏的代码）开关是灰的，小字写着原因。
 *
 * 金手指文件不在 App 里，两条路都有：抽屉里从社区库下载（那一行），或者玩家在设置里导入一个 zip
 * （设置 → 环境 → 金手指）。哪一条都行，提示一直写着（总开关开不开都看得见）。
 */
@Composable
private fun CheatRows(
    cheats: List<Cheat>,
    master: Boolean,
    supported: Boolean,
    status: CheatStatus,
    onMaster: (Boolean) -> Unit,
    onToggle: (Int, Boolean) -> Unit,
    onDownload: () -> Unit,
) {
    if (!supported) {
        HintRow(stringResource(R.string.drawer_cheats_unsupported))
        return
    }
    GroupLabel(stringResource(R.string.drawer_group_cheats))
    ToggleRow(Icons.Filled.Extension, stringResource(R.string.drawer_cheats_master),
        stringResource(R.string.drawer_cheats_master_hint), master, onChange = onMaster)
    // 怎么把金手指弄到手：一直写着（总开关关着的时候玩家也得知道去哪儿导入）
    HintRow(stringResource(R.string.drawer_cheats_get_hint))
    if (!master) {
        HintRow(stringResource(R.string.drawer_cheats_off_hint))
        return
    }
    if (!status.canDownload) {
        // 不知道这个游戏的编号：下不了（这一页只说明没有金手指）
        HintRow(stringResource(R.string.drawer_cheats_none))
        return
    }
    // 下载这一行：社区库里按 build 编号放文件（每个 build 一份）
    val downloading = status.download == CheatDownload.DOWNLOADING
    val title = when {
        downloading -> stringResource(R.string.drawer_cheats_downloading)
        status.download == CheatDownload.NO_BUILD -> stringResource(R.string.drawer_cheats_no_build)
        status.download == CheatDownload.NO_USABLE -> stringResource(R.string.drawer_cheats_no_usable)
        status.download == CheatDownload.FAILED -> stringResource(R.string.drawer_cheats_retry)
        status.downloaded -> stringResource(R.string.drawer_cheats_redownload)
        else -> stringResource(R.string.drawer_cheats_download)
    }
    val hint = when {
        status.download == CheatDownload.NO_BUILD -> stringResource(R.string.drawer_cheats_no_build_hint)
        status.download == CheatDownload.NO_USABLE -> stringResource(R.string.drawer_cheats_no_usable_hint)
        status.download == CheatDownload.FAILED -> stringResource(R.string.drawer_cheats_failed_hint)
        else -> stringResource(R.string.drawer_cheats_download_hint)
    }
    ActionRow(Icons.Filled.Download, title, hint, enabled = !downloading) { onDownload() }
    if (cheats.isEmpty()) {
        // 文件在，但没有条目（或者还没下）：下好了才有东西列
        if (status.downloaded) HintRow(stringResource(R.string.drawer_cheats_none))
        return
    }
    for ((i, c) in cheats.withIndex()) {
        ToggleRow(Icons.Filled.Tune, c.name, if (c.broken) c.why else null, c.on, enabled = !c.broken) {
            onToggle(i, it)
        }
    }
    if (status.credit.isNotEmpty()) {
        HintRow(stringResource(R.string.drawer_cheats_credit, status.credit))
    }
}

/**
 * 音频页：游戏的声音走哪个设备（蓝牙耳机、USB 声卡……）。
 * 宿主那边换过去即刻出声（共享的音频后端把在播的流停掉、在新设备上重启），不用重启游戏。
 * 老宿主没有这个入口（老包），这一页给一句话说明，别留一个空页。
 */
@Composable
private fun AudioRows(supported: Boolean, current: Int, devices: List<AudioOutput>, onPick: (Int) -> Unit) {
    if (!supported) {
        HintRow(stringResource(R.string.drawer_audio_unsupported))
        return
    }
    GroupLabel(stringResource(R.string.drawer_group_audio))
    AudioRow(current, devices, onPick)
}

/**
 * 声音输出这一行：第一个是「跟随系统」，后面是系统现在有的设备（蓝牙用自己的产品名）。
 * 下拉比别的行宽一点：设备的名字有长有短（蓝牙耳机的名字是系统给的）。
 */
@Composable
private fun AudioRow(current: Int, devices: List<AudioOutput>, onPick: (Int) -> Unit) {
    val labels = audioLabels(devices)
    val ids = listOf(AUDIO_FOLLOW_SYSTEM) + devices.map { it.id }
    val index = ids.indexOf(current).let { if (it < 0) 0 else it }
    OptionRow(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.drawer_audio_output), labels, labels[index], width = 220.dp) { name ->
        val i = labels.indexOf(name)
        if (i >= 0) onPick(ids[i])
    }
}

/** 设备的词：跟随系统 + 每个设备的说法（外接设备带自己的名字） */
@Composable
private fun audioLabels(devices: List<AudioOutput>): List<String> {
    val follow = stringResource(R.string.drawer_audio_follow)
    val speaker = stringResource(R.string.drawer_audio_speaker)
    val wired = stringResource(R.string.drawer_audio_wired)
    val bluetooth = stringResource(R.string.drawer_audio_bluetooth)
    val external = stringResource(R.string.drawer_audio_external)
    return listOf(follow) + devices.map { d ->
        when (d.kind) {
            AudioOutputKind.SPEAKER -> speaker
            AudioOutputKind.WIRED -> wired
            AudioOutputKind.BLUETOOTH -> d.productName ?: bluetooth
            AudioOutputKind.EXTERNAL -> d.productName?.let { "$external · $it" } ?: external
        }
    }
}

/** 手柄浓淡：标题行带当前值，滑杆占一整行（与上面那些行一样从文字列开始） */
@Composable
private fun OpacityRow(opacity: Int, onChange: (Int) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Opacity, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.drawer_pad_opacity), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text("$opacity%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = opacity.toFloat(), valueRange = 10f..100f,
               onValueChange = { onChange(it.toInt()) },
               modifier = Modifier.padding(start = 30.dp))
    }
}

@Composable
private fun CameraSensitivityRow(sensitivity: Int, onChange: (Int) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Tune, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.drawer_camera_sensitivity), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text("$sensitivity%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = sensitivity.toFloat(), valueRange = 50f..300f,
               onValueChange = { onChange(it.toInt()) },
               modifier = Modifier.padding(start = 30.dp))
    }
}

private val STICK_COLOR_PRESETS = intArrayOf(
    0xFFF2D16B.toInt(), // Gold
    0xFFFFFFFF.toInt(), // White
    0xFF4DD0E1.toInt(), // Cyan
    0xFFFFB300.toInt(), // Amber
    0xFFEF5350.toInt(), // Crimson
    0xFF66BB6A.toInt(), // Emerald
    0xFFAB47BC.toInt(), // Violet
)

@Composable
private fun StickColorRow(color: Int, onChange: (Int) -> Unit) {
    val initHsv = remember(color) {
        FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
    }
    var hue by remember { mutableFloatStateOf(initHsv[0]) }
    var sat by remember { mutableFloatStateOf(initHsv[1]) }
    var valBri by remember { mutableFloatStateOf(initHsv[2]) }
    val hueBrush = remember {
        Brush.horizontalGradient(
            listOf(
                Color(0xFFFF0000),
                Color(0xFFFFFF00),
                Color(0xFF00FF00),
                Color(0xFF00FFFF),
                Color(0xFF0000FF),
                Color(0xFFFF00FF),
                Color(0xFFFF0000),
            )
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Palette, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.drawer_stick_color), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(color))
                    .border(1.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), CircleShape),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 30.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (preset in STICK_COLOR_PRESETS) {
                val selected = (preset or (0xFF shl 24)) == (color or (0xFF shl 24))
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color(preset))
                        .border(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.onSurface else Color.White.copy(alpha = 0.35f),
                            shape = CircleShape,
                        )
                        .clickable {
                            val hsv = FloatArray(3)
                            android.graphics.Color.colorToHSV(preset, hsv)
                            hue = hsv[0]; sat = hsv[1]; valBri = hsv[2]
                            onChange(preset)
                        },
                )
            }
        }
        Column(Modifier.padding(start = 30.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.drawer_stick_hue), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text("${hue.toInt()}°", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(hueBrush))
            Slider(
                value = hue,
                valueRange = 0f..360f,
                onValueChange = {
                    hue = it
                    onChange(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, valBri)))
                },
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.drawer_stick_sat), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text("${(sat * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Slider(
                value = sat,
                valueRange = 0f..1f,
                onValueChange = {
                    sat = it
                    onChange(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, valBri)))
                },
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.drawer_stick_val), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text("${(valBri * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Slider(
                value = valBri,
                valueRange = 0.15f..1f,
                onValueChange = {
                    valBri = it
                    onChange(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, valBri)))
                },
            )
        }
    }
}

private fun pushGen(settings: FrameGenSettings, knobs: FrameGenKnobs) {
    settings.save(knobs)
    // Both ways go down to the host: the off has to reach it too, or the generation keeps running and the HUD
    // keeps counting the generated frames
    Native.frameGenSet(knobs.on, knobs.mult, knobs.target, knobs.flow)
}

/** 帧生成组：开关、状态、倍率、目标帧率、光流质量（即改即生效） */
@Composable
private fun FrameGenRows(settings: FrameGenSettings, status: String) {
    var knobs by remember { mutableStateOf(settings.load()) }
    val state = status.substringBefore(' ').toIntOrNull() ?: -1
    val reason = status.substringAfter(' ', "")
    val ctx = LocalContext.current
    // 没有 Lossless.dll 就根本跑不起来：别让玩家对着一个用不了的开关和一堆用不上的选项发呆
    val dllReady = remember { LosslessDll.ensure(ctx) != null }

    GroupLabel(stringResource(R.string.drawer_tab_framegen))
    ToggleRow(Icons.Filled.Bolt, stringResource(R.string.drawer_tab_framegen), null, knobs.on, enabled = dllReady) {
        knobs = knobs.copy(on = it); pushGen(settings, knobs)
    }
    if (!dllReady) {
        Text(stringResource(R.string.drawer_no_dll), style = MaterialTheme.typography.bodySmall, color = NxPalette.Danger)
        return
    }
    // 状态行：宿主的判定是唯一真源（设备能力、DLL、显示节奏都在它那边）
    Text(
        when (state) {
            1 -> stringResource(R.string.drawer_generating)
            2 -> reason.ifEmpty { stringResource(R.string.drawer_waiting_stable) }
            0 -> stringResource(R.string.drawer_off)
            -1 -> reason.ifEmpty { stringResource(R.string.drawer_device_unsupported) }
            else -> stringResource(R.string.drawer_build_without_fg)
        } + if (state == -1 && reason.contains("Lossless.dll")) stringResource(R.string.drawer_choose_dll_hint) else "",
        style = MaterialTheme.typography.bodySmall,
        color = when (state) { 1 -> NxPalette.Ready; 2 -> NxPalette.Building; -1 -> NxPalette.Danger; else -> MaterialTheme.colorScheme.onSurfaceVariant },
    )
    if (state >= 0) {
        // 选项的词先取好：回调里不能取词
        val targets = targetLabels()
        val auto = stringResource(R.string.drawer_auto)
        OptionRow(Icons.Filled.Layers, stringResource(R.string.drawer_multiplier), listOf("2x", "3x", "4x"), "${knobs.mult}x") { name ->
            knobs = knobs.copy(mult = name.removeSuffix("x").toIntOrNull() ?: 2); pushGen(settings, knobs)
        }
        OptionRow(Icons.Filled.Speed, stringResource(R.string.drawer_target_fps), targets, targetLabel(knobs.target)) { name ->
            knobs = knobs.copy(target = targets.indexOf(name).let { if (it >= 0) FrameGenKnobs.TARGETS[it] else 0 }); pushGen(settings, knobs)
        }
        OptionRow(Icons.Filled.Waves, stringResource(R.string.drawer_flow_quality), listOf(auto, "25%", "50%", "75%", "100%"), flowLabel(knobs.flow)) { name ->
            knobs = knobs.copy(flow = if (name == auto) 0 else name.removeSuffix("%").toIntOrNull() ?: 0); pushGen(settings, knobs)
        }
        Hint(stringResource(R.string.drawer_fg_hint))
    }
}

/** 性能 HUD 的字段：chips 的两行（每行四个） */
private val HUD_FIELD_ROWS = listOf(
    listOf(
        HudField.FPS to R.string.hud_field_fps,
        HudField.FRAME_TIME to R.string.hud_field_ft,
        HudField.CPU to R.string.hud_field_cpu,
        HudField.GPU to R.string.hud_field_gpu,
    ),
    listOf(
        HudField.APP_RAM to R.string.hud_field_ram,
        HudField.SYS_RAM to R.string.hud_field_mem,
        HudField.TEMP to R.string.hud_field_temp,
        HudField.POWER to R.string.hud_field_power,
    ),
)

@Composable
private fun targetLabels() = listOf(stringResource(R.string.drawer_follow_game)) + TARGET_LABELS

@Composable
private fun targetLabel(t: Int) =
    targetLabels().getOrNull(FrameGenKnobs.TARGETS.indexOf(t)) ?: stringResource(R.string.drawer_follow_game)

@Composable
private fun flowLabel(f: Int) = if (f == 0) stringResource(R.string.drawer_auto) else "$f%"

@Composable
internal fun OptionRow(icon: ImageVector, label: String, options: List<String>, current: String,
                      width: Dp = 140.dp, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    DrawerRow(icon, label) {
        Box {
            // 与库页的字段同一做法：按钮定宽，箭头钉在右端，几行的箭头排成一列
            QuietButton(current, onClick = { open = !open },
                modifier = Modifier.width(width),
                trailing = { Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(18.dp)) })
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                modifier = Modifier.width(width),
            ) {
                for (o in options.distinct()) {
                    DropdownMenuItem(
                        text = { Text(o, fontWeight = if (o == current) FontWeight.Bold else FontWeight.Normal) },
                        onClick = { open = false; onPick(o) },
                    )
                }
            }
        }
    }
}

private val TARGET_LABELS = listOf("60", "90", "120")
