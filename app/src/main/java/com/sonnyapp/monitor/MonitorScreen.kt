package com.sonnyapp.monitor

import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.SystemClock
import androidx.compose.foundation.clickable
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.BufferedInputStream

private val faint = Color(0xffc6cacf)

private data class Preview(val source: Bitmap, val image: Bitmap, val graph: Bitmap?, val assist: Assist)

/** All expensive per-pixel work runs on a single collector, never on the UI thread. */
private class Renderer {
    private val signal = Signal()
    private var pixels = IntArray(0)
    private val chart = IntArray(SW * SH)
    private var lastScope = 0
    private var lastGraphMs = 0L
    private var savedGraph: Bitmap? = null

    fun render(src: Bitmap, assist: Assist, mode: LiveMode, held: Boolean): Preview {
        val now = SystemClock.elapsedRealtime()
        val refresh = assist.scope != 0 && (held || lastScope != assist.scope || savedGraph == null ||
            now - lastGraphMs >= mode.graphPeriodMs)
        lastScope = assist.scope
        if (assist.scope == 0) savedGraph = null
        if (!assist.change && !refresh) return Preview(src, src, savedGraph, assist)
        val w = src.width
        val h = src.height
        if (pixels.size < w * h) pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val work = if (assist.scope == 0 || refresh) assist else assist.copy(scope = 0)
        signal.process(pixels, w, h, work, chart)?.let {
            lastGraphMs = now
            savedGraph = Bitmap.createBitmap(it, SW, SH, Bitmap.Config.ARGB_8888)
        }
        val image = if (!assist.change) src else Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        return Preview(src, image, savedGraph, assist)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun MonitorScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val root = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val prefs = remember { ctx.getSharedPreferences("sony_monitor", Context.MODE_PRIVATE) }
    var options by remember { mutableStateOf(MonitorOptions.load(prefs)) }
    val visible = remember { MutableStateFlow(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    val feed = remember { MutableStateFlow(Feed()) }
    val meter = remember { FrameMeter() }
    val targetFps = remember { MutableStateFlow(options.targetFps) }
    val mutableGraph = remember { mutableStateOf<Bitmap?>(null) }
    val telemetry = remember { MutableStateFlow(false) }
    val finder = remember(ctx) { Finder(ctx).apply { onFrameDrawn = meter::drawn } }
    var stats by remember { mutableStateOf<FrameStats?>(null) }
    var qualityPage by remember { mutableStateOf(false) }
    var wifiPriority by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var clean by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var frozen by remember { mutableStateOf<Bitmap?>(null) }
    var reference by remember { mutableStateOf<Bitmap?>(null) }
    var exporting by remember { mutableStateOf<Bitmap?>(null) }
    var zoomed by remember { mutableStateOf(false) }
    val status by remember {
        feed.map { if (it.frame == null) it else it.copy(frame = null) }.distinctUntilChanged()
    }.collectAsState(initial = Feed())
    val live = status.width > 0 && status.height > 0
    val active by visible.collectAsState()

    DisposableEffect(lifecycle, root) {
        val keepScreenOn = root.keepScreenOn
        root.keepScreenOn = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) visible.value = false
            if (event == Lifecycle.Event.ON_START) visible.value = true
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            root.keepScreenOn = keepScreenOn
        }
    }

    LaunchedEffect(options) { options.save(prefs) }
    LaunchedEffect(active, options.telemetry, clean) {
        telemetry.value = active && options.telemetry && !clean
    }
    LaunchedEffect(live, active, frozen != null, options.targetFps) {
        targetFps.value = if (frozen != null) 0 else options.targetFps
        meter.reset(SystemClock.elapsedRealtime())
        stats = null
        if (live && active && frozen == null) {
            while (isActive) {
                delay(1050)
                meter.sample(SystemClock.elapsedRealtime())?.let { stats = it }
            }
        }
    }
    // Scope Wi-Fi latency priority to visible, live monitoring. It can cost battery.
    DisposableEffect(live, active, options.liveMode) {
        val lock = if (active && live && options.liveMode == LiveMode.SMOOTH) runCatching {
            ctx.applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "SonnyLink:Live")
                .apply { setReferenceCounted(false); acquire() }
        }.getOrNull() else null
        wifiPriority = lock?.isHeld == true
        onDispose { if (lock?.isHeld == true) runCatching { lock.release() } }
    }
    LaunchedEffect(attempt, options.liveMode) {
        // A short app switch drains the stream. Longer absences release it until return.
        visible.transformLatest { foreground ->
            if (!foreground) delay(60_000L)
            emit(foreground)
        }.distinctUntilChanged().collectLatest { foreground ->
            if (foreground) streamSony(ctx.applicationContext, visible, feed, options.liveMode, meter, telemetry, targetFps)
            else feed.value = Feed("取景已暂停")
        }
    }
    LaunchedEffect(live, active, options.liveMode) {
        if (!live || !active) {
            if (!live) {
                clean = false
                frozen = null
                finder.source = null
                finder.pic = null
                finder.graph = null
                mutableGraph.value = null
                finder.reset()
            }
            finder.invalidate()
            return@LaunchedEffect
        }
        val renderer = Renderer()
        combine(feed.map { it.frame }, snapshotFlow {
            val effects = if (clean) options.assist.forClean(options.keep) else options.assist
            frozen to effects
        }) { frame, (held, effects) -> Triple(held ?: frame, effects, held != null) }
            .distinctUntilChanged().conflate().collect { (frame, effects, held) ->
                if (frame == null) return@collect
                val preview = if (!effects.change && effects.scope == 0) {
                    Preview(frame, frame, null, effects)
                } else withContext(Dispatchers.Default) {
                    renderer.render(frame, effects, options.liveMode, held)
                }
                finder.source = preview.source
                finder.pic = preview.image
                finder.graph = preview.graph
                mutableGraph.value = preview.graph
                finder.config = preview.assist
                finder.scopeMode = preview.assist.scope
                finder.invalidate()
            }
    }
    BackHandler {
        when {
            menu -> menu = false
            clean -> clean = false
            else -> onClose()
        }
    }

    fun notice(text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()
    val wifiSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (feed.value.frame == null) attempt++
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        val image = exporting
        exporting = null
        if (uri != null && image != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { image.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                }.getOrNull() == true
            }
            notice(if (ok) "已保存取景帧" else "取景帧保存失败")
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { decoder, info, _ ->
                        val size = maxOf(info.size.width, info.size.height)
                        if (size > 1600) decoder.setTargetSampleSize((size + 1599) / 1600)
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                }.getOrNull()
            }
            if (result != null) reference = result else notice("参考图读取失败")
        }
    }
    val lut = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val cube = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = requireNotNull(ctx.contentResolver.openInputStream(uri))
                    BufferedInputStream(stream).bufferedReader().useLines { lines ->
                        var total = 0
                        Cube.read(lines.onEach {
                            total += it.length + 1
                            require(it.length < 2048 && total < 20 * 1024 * 1024)
                        })
                    }
                }.getOrNull()
            }
            if (cube != null) options = options.copy(assist = options.assist.copy(cube = cube, mode = 0))
            else notice("无法读取 LUT，请选标准 2–65 阶 3D .cube 文件")
        }
    }

    var lastPeak by remember { mutableIntStateOf(peakColors[1]) }
    var lastZebra by remember { mutableIntStateOf(95) }
    var lastGrid by remember { mutableIntStateOf(3) }
    var lastScope by remember { mutableIntStateOf(5) }
    LaunchedEffect(options.assist, options.grid) {
        options.assist.peak.takeIf { it != 0 }?.let { lastPeak = it }
        options.assist.zebra.takeIf { it != 0 }?.let { lastZebra = it }
        options.assist.scope.takeIf { it != 0 }?.let { lastScope = it }
        options.grid.takeIf { it != 0 }?.let { lastGrid = it }
    }
    val cadence: (Int)->Unit = { requested ->
        if(requested!=options.targetFps) options = options.copy(targetFps=requested)
    }
    val info = { qualityPage = true; menu = true }
    val onTool: (MonitorKey)->Unit = { key ->
        val a = options.assist
        when(key) {
            MonitorKey.BACK -> onClose()
            MonitorKey.SETTINGS -> { qualityPage = false; menu = true }
            MonitorKey.PEAK -> options = options.copy(assist = a.copy(peak = if(a.peak == 0) lastPeak else 0))
            MonitorKey.ZEBRA -> options = options.copy(assist = a.copy(zebra = if(a.zebra == 0) lastZebra else 0))
            MonitorKey.GRID -> options = options.copy(grid = if(options.grid == 0) lastGrid else 0)
            MonitorKey.SCOPE -> options = options.copy(assist = a.copy(scope = if(a.scope == 0) lastScope else 0))
            MonitorKey.ZOOM -> finder.resetZoomStep()
            MonitorKey.FREEZE -> frozen = finder.source
            MonitorKey.RESUME -> frozen = null
            MonitorKey.EXPAND -> clean = true
            MonitorKey.SAVE -> {
                exporting = finder.source
                if (exporting != null) save.launch("SonnyLink-" + System.currentTimeMillis() + ".jpg")
            }
            MonitorKey.WIFI -> runCatching { wifiSettings.launch(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                .onFailure { notice("请在系统设置中切换 Wi-Fi") }.let { Unit }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val wide = maxWidth > maxHeight
        val side = wide && !clean && live
        val toLeft = options.layout.toolsLeft
        val header = if (clean || side) 0.dp else 56.dp
        val rail = (maxWidth * .085f).coerceIn(54.dp, 84.dp)
        val console = (maxWidth - maxHeight * 1.5f - rail).coerceIn(132.dp, 176.dp)
        val bottom = if (live && !clean && !wide) 68.dp else 0.dp
        val readings = if (options.telemetry) 62.dp else 0.dp
        val dockSpace = maxHeight - header - bottom - readings
        val fit = maxWidth * (status.height.coerceAtLeast(1).toFloat() /
            status.width.coerceAtLeast(1) / stretches[options.stretch])
        val dock = !wide && live && !clean && dockSpace >= 416.dp
        val imageHeight = if(dock) minOf(fit,dockSpace-175.dp) else
            (dockSpace - 64.dp).coerceAtLeast(32.dp)
        val below = if (!live || clean || wide) 0.dp else (maxHeight-header-imageHeight).coerceAtLeast(0.dp)

        AndroidView(factory = { finder }, modifier = Modifier.fillMaxSize().padding(
            start = if (!side) 0.dp else if (toLeft) rail else console,
            top = header, bottom = below, end = if (!side) 0.dp else if (toLeft) console else rail
        )) { view ->
            view.hint = ""
            view.toggle = { if (live) clean = !clean }
            view.onZoom = { zoomed = view.zoom > 1f }
            view.layoutState = options.layout
            view.onLayoutEdited = { options = options.copy(layout = view.layoutState) }
            view.frozen = frozen != null
            view.reference = reference
            view.mix = if (reference == null) 0 else options.mix
            view.grid = options.grid
            view.center = options.center
            view.safe = options.safe
            view.aspect = options.aspect
            view.mask = options.mask
            view.stretch = options.stretch
            view.flip = options.flip
            view.probe = options.probe
            view.clean = clean
            view.dockScope = dock
            view.keep = options.keep
            view.invalidate()
        }
        if(!clean) {
            if(!side) FieldHeader(status,false,options.telemetry,Modifier.fillMaxWidth().height(header),onTool)
            if(!live) {
                Column(Modifier.align(Alignment.Center).padding(top=header).verticalScroll(rememberScrollState())
                    .widthIn(max=448.dp).padding(26.dp), horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    if(!status.failed) CircularProgressIndicator(Modifier.size(30.dp),color=fieldAccent,strokeWidth=2.dp)
                    Text(status.stage,fontWeight=FontWeight.SemiBold,color=Color.White,fontSize=21.sp,textAlign=TextAlign.Center)
                    Text("在相机上打开「应用程序 → 智能遥控」，让手机连接相机显示的 Wi-Fi。「发送到智能手机」仅用于导入照片。",
                        color=faint,textAlign=TextAlign.Center,fontSize=14.sp,lineHeight=23.sp)
                    Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick={onTool(MonitorKey.WIFI)}) { Text("切换 Wi-Fi",color=Color.White) }
                        if(status.failed) Button(onClick={attempt++},colors=ButtonDefaults.buttonColors(containerColor=fieldAccent)) {
                            Text("重新连接",color=Color.Black)
                        }
                    }
                }
            } else if(side) {
                ConsoleSide(status,options,stats,frozen!=null,zoomed,
                    Modifier.align(if(toLeft) Alignment.CenterEnd else Alignment.CenterStart).width(console)
                        .fillMaxHeight().verticalScroll(rememberScrollState()).height(maxOf(312.dp,maxHeight)),
                    info,cadence,onTool)
                FieldRail(true,options,frozen!=null,Modifier.align(if(toLeft) Alignment.CenterStart else Alignment.CenterEnd)
                    .width(rail).fillMaxHeight().verticalScroll(rememberScrollState()).height(maxOf(312.dp,maxHeight)),onTool)
            } else {
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(below).background(fieldInk)) {
                    Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal=16.dp)) {
                        if(options.telemetry) Readings(status.info,false,Modifier.fillMaxWidth().height(readings))
                        HorizontalDivider(color=Color(0xff2b2c2f))
                        Row(Modifier.fillMaxWidth().height(60.dp),verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            ActualRate(frozen!=null,stats,Modifier.weight(1f).height(48.dp),info)
                            if(!dock) QuickKeys(zoomed,Modifier.width(108.dp).height(48.dp),onTool)
                            else Text("显示节奏",fontSize=11.sp,color=faint)
                            PaceSelector(options.targetFps,Modifier.width(if(dock) 126.dp else 96.dp).height(43.dp),cadence)
                        }
                        if(dock) {
                            val nextScope = {
                                options = options.copy(assist=options.assist.copy(
                                    scope=if (options.assist.scope==0) lastScope else options.assist.scope % (scopeTitles.size-1) + 1))
                            }
                            HorizontalDivider(color=Color(0xff2b2c2f))
                            Row(Modifier.height(46.dp),verticalAlignment=Alignment.CenterVertically) {
                                Text(if(options.assist.scope>0) scopeTitles[options.assist.scope]+"  ›" else "示波器  ›",
                                    Modifier.clickable(onClick=nextScope).padding(vertical=9.dp),color=Color.White,fontSize=13.sp)
                                Spacer(Modifier.weight(1f))
                                QuickKeys(zoomed,Modifier.width(148.dp).fillMaxHeight(),onTool)
                            }
                            DockGraph(mutableGraph,options.assist.scope,Modifier.fillMaxWidth().weight(1f)
                                .padding(bottom=8.dp),nextScope)
                        }
                    }
                    FieldRail(false,options,frozen!=null,Modifier.fillMaxWidth().height(bottom),onTool)
                }
            }
        }
    }
    if (menu) MonitorSettings(
        options, onChange = { options = it }, onClose = { menu = false },
        initialPerformance = qualityPage, stats = stats, streamSize = status.streamSize,
        wifiPriority = wifiPriority, frozen = frozen != null, signal = status,
        hasReference = reference != null, chooseReference = { pick.launch("image/*") },
        holdReference = if (live) ({ reference = finder.source }) else null,
        clearReference = { reference = null }, chooseLut = { lut.launch("*/*") }
    )
}
