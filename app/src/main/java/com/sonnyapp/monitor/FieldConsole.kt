package com.sonnyapp.monitor

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val fieldInk = Color(0xff101113)
internal val fieldAccent = Color(0xffff8743)
private val lineInk = Color(0xff292b2e)
private val mutedInk = Color(0xffa7abb2)
private val activeInk = Color(0xff69e0ad)

internal enum class MonitorKey(val label: String) {
    BACK("退出"), SETTINGS("工具"), PEAK("峰值"), ZEBRA("斑马"), GRID("网格"), SCOPE("示波"),
    FREEZE("冻结"), RESUME("恢复"), EXPAND("纯净"), SAVE("存帧"), ZOOM("放大"), WIFI("Wi-Fi")
}

@Composable
private fun Glyph(key: MonitorKey, ink: Color, dimension: Dp = 23.dp) {
    Canvas(Modifier.size(dimension)) {
        val unit = size.width / 24f
        withTransform({ scale(unit, unit, Offset.Zero) }) {
            fun stroke(x: Number, y: Number, x1: Number, y1: Number, weight: Float = 1.7f) {
                drawLine(ink, Offset(x.toFloat(), y.toFloat()), Offset(x1.toFloat(), y1.toFloat()), weight, StrokeCap.Round)
            }
            fun ring(r: Float, x: Float = 12f, y: Float = 12f) = drawCircle(ink,r,Offset(x,y),style=Stroke(1.7f))
            fun outline() = drawRoundRect(ink,Offset(3f,3f),Size(18f,18f),CornerRadius(2.5f),style=Stroke(1.7f))
            when(key) {
                MonitorKey.BACK -> { stroke(15,4,7,12,2f); stroke(7,12,15,20,2f) }
                MonitorKey.SETTINGS -> {
                    for (i in 0..2) {
                        val x = when (i) { 0 -> 8; 1 -> 16; else -> 10 }
                        val y = 6 + 6 * i
                        stroke(3,y,x-3,y); stroke(x+3,y,21,y); ring(2.3f,x.toFloat(),y.toFloat())
                    }
                }
                MonitorKey.PEAK, MonitorKey.EXPAND -> {
                    val d = if (key == MonitorKey.PEAK) 4 else 6
                    for (i in 0..3) {
                        val x = if(i % 2 == 0) 3 else 21
                        val y = if(i < 2) 3 else 21
                        stroke(x,y,if (x == 3) x+d else x-d,y)
                        stroke(x,y,x,if (y == 3) y+d else y-d)
                    }
                    if (key == MonitorKey.PEAK) ring(4f)
                }
                MonitorKey.ZEBRA -> {
                    outline(); stroke(3,10,10,3); stroke(3,17,17,3); stroke(7,21,21,7); stroke(14,21,21,14)
                }
                MonitorKey.GRID -> {
                    outline()
                    for (i in 9..15 step 6) { stroke(3,i,21,i,1.35f); stroke(i,3,i,21,1.35f) }
                }
                MonitorKey.SCOPE -> {
                    stroke(2,11,2,15); stroke(6,7,6,18); stroke(10,3,10,21)
                    stroke(14,8,14,16); stroke(18,11,18,19); stroke(22,7,22,13)
                }
                MonitorKey.FREEZE -> { ring(9.7f); stroke(9.5,9,9.5,15,2.3f); stroke(14.5,9,14.5,15,2.3f) }
                MonitorKey.RESUME -> { ring(9.7f); stroke(10,8,16,12); stroke(16,12,10,16); stroke(10,8,10,16) }
                MonitorKey.ZOOM -> { ring(7.25f,10f,10f); stroke(15,15,21,21); stroke(7,10,13,10); stroke(10,7,10,13) }
                MonitorKey.SAVE -> {
                    outline(); ring(1.6f,8f,8f)
                    stroke(4,17,9,13); stroke(9,13,12,16); stroke(12,16,17,11); stroke(17,11,21,15)
                }
                MonitorKey.WIFI -> {
                    for(i in 0..2) {
                        val radius = 6f + 4.6f*i
                        drawArc(ink,229f,82f,false, Offset(12f-radius,20f-radius),Size(2*radius,2*radius),
                            style=Stroke(2.1f,cap=StrokeCap.Round))
                    }
                    drawCircle(ink,1.5f,Offset(12f,19f))
                }
            }
        }
    }
}

@Composable
internal fun FieldButton(key: MonitorKey, modifier: Modifier, active: Boolean = false,
                         label: Boolean = false, onTap: (MonitorKey) -> Unit) {
    val ink = if(active) fieldAccent else Color(0xffe6e7e9)
    Column(
        modifier.clip(RoundedCornerShape(9.dp)).background(if(active) fieldAccent.copy(alpha=.09f) else Color.Transparent)
            .semantics(mergeDescendants = true) { if (!label) contentDescription = key.label }
            .clickable(role=Role.Button) { onTap(key) },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Glyph(key, ink, if(key == MonitorKey.RESUME || key == MonitorKey.FREEZE) 26.dp else 22.dp)
        if(label) Text(key.label, color=ink, fontSize=11.sp, lineHeight=14.sp,
            modifier=Modifier.padding(top=3.dp), maxLines=1)
    }
}

@Composable
internal fun FieldHeader(status: Feed, wide: Boolean, telemetry: Boolean,
                         modifier: Modifier, action: (MonitorKey) -> Unit) {
    Row(modifier.background(fieldInk).padding(end=if(wide) 12.dp else 5.dp),
        verticalAlignment=Alignment.CenterVertically) {
        FieldButton(MonitorKey.BACK,Modifier.width(if(wide) 38.dp else 48.dp).fillMaxHeight(),onTap=action)
        Text(status.name.ifBlank { "监视器" }, Modifier.weight(1f), color=Color.White, fontWeight=FontWeight.SemiBold,
            fontSize=if (wide) 17.sp else 20.sp, maxLines=1, overflow=TextOverflow.Ellipsis)
        if(status.width>0) {
            Glyph(MonitorKey.WIFI,Color.White,18.dp)
            if (!wide && telemetry) status.info["batteryInfo"]?.let {
                Text(it.removePrefix("电量 "), Modifier.padding(horizontal=9.dp), color=Color.White, fontSize=13.sp)
            }
        }
        if(!wide) FieldButton(MonitorKey.SETTINGS,Modifier.size(48.dp),onTap=action)
    }
}

@Composable
internal fun FieldRail(wide: Boolean, o: MonitorOptions, frozen: Boolean, modifier: Modifier, action: (MonitorKey) -> Unit) {
    val keys = remember(wide, frozen) {
        listOfNotNull(MonitorKey.SETTINGS.takeIf { wide }, MonitorKey.PEAK, MonitorKey.ZEBRA,
            MonitorKey.GRID, MonitorKey.SCOPE, if(frozen) MonitorKey.RESUME else MonitorKey.FREEZE)
    }
    val buttons: @Composable (Modifier) -> Unit = { space ->
        for (key in keys) {
            val lit = when(key) {
                MonitorKey.PEAK -> o.assist.peak!=0
                MonitorKey.ZEBRA -> o.assist.zebra!=0
                MonitorKey.GRID -> o.grid!=0
                MonitorKey.SCOPE -> o.assist.scope!=0
                MonitorKey.RESUME -> true
                else -> false
            }
            FieldButton(key,space,lit,key!=MonitorKey.SETTINGS,action)
        }
    }
    if(wide) Column(modifier.background(fieldInk).padding(4.dp),verticalArrangement=Arrangement.spacedBy(2.dp),
        horizontalAlignment=Alignment.CenterHorizontally) { buttons(Modifier.weight(1f).fillMaxWidth()) }
    else Row(modifier.background(fieldInk).padding(6.dp),horizontalArrangement=Arrangement.SpaceEvenly,
        verticalAlignment=Alignment.CenterVertically) { buttons(Modifier.weight(1f).fillMaxHeight()) }
}

@Composable
internal fun QuickKeys(zoomed: Boolean, modifier: Modifier, action: (MonitorKey) -> Unit) {
    Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceEvenly) {
        val tile = Modifier.weight(1f).fillMaxHeight()
        FieldButton(MonitorKey.ZOOM,tile,zoomed,onTap=action)
        FieldButton(MonitorKey.SAVE,tile,onTap=action)
        FieldButton(MonitorKey.EXPAND,tile,onTap=action)
    }
}

@Composable
internal fun PaceSelector(fps: Int, modifier: Modifier, select: (Int)->Unit) {
    Row(modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xff242629)).padding(3.dp),
        horizontalArrangement=Arrangement.spacedBy(3.dp)) {
        for(n in listOf(15,30)) {
            val chosen = n == fps
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(7.dp))
                .background(if(chosen) fieldAccent else Color.Transparent)
                .semantics { contentDescription="均匀 $n 帧"; selected = chosen }
                .clickable(role=Role.RadioButton){select(n)},contentAlignment=Alignment.Center) {
                Text(n.toString(), color=if(chosen) Color(0xff15120f) else mutedInk, fontSize=17.sp,
                    fontWeight=FontWeight.Bold,maxLines=1)
            }
        }
    }
}

@Composable
internal fun Readings(info: Map<String,String>,wide:Boolean,modifier:Modifier) {
    val values = remember(info,wide) {
        val wb = when(val mode = info["whiteBalanceMode"]) {
            "Auto WB","Auto" -> "AWB"
            "Daylight" -> "日光"
            "Shade" -> "阴影"
            "Cloudy" -> "阴天"
            else -> mode
        }
        buildList {
            add("快门" to info["shutterSpeed"])
            add("光圈" to info["fNumber"]?.let { if (it.startsWith("F")) it else "F$it" })
            add("ISO" to info["isoSpeedRate"])
            add("白平衡" to wb)
        }
    }
    if(wide) Column(modifier,verticalArrangement=Arrangement.SpaceEvenly) {
        for((key,value) in values) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(key,color=mutedInk,fontSize=11.sp,maxLines=1)
            Spacer(Modifier.weight(1f))
            Text(value ?: "—",Modifier.widthIn(max=76.dp),color=Color.White,
                fontSize=if((value?.length?:0)>6) 13.sp else 17.sp,fontWeight=FontWeight.Medium,
                maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    } else Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
        for((key,value) in values) Column(Modifier.widthIn(max=78.dp)) {
            Text(key,color=mutedInk,fontSize=11.sp,maxLines=1)
            Text(value ?: "—",color=Color.White,fontWeight=FontWeight.Medium,
                fontSize=if((value?.length?:0)>6) 14.sp else 20.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ActualRate(frozen:Boolean,stats:FrameStats?,modifier:Modifier,open:()->Unit) {
    val tint = when { frozen -> fieldAccent; stats?.drawnFps==0 -> mutedInk; else -> activeInk }
    Row(modifier.clickable(onClickLabel="帧率诊断",onClick=open), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(6.dp).background(tint, CircleShape))
        Text(if(frozen) "已冻结" else if(stats?.drawnFps==0) "等待" else "LIVE",color=tint,fontSize=11.sp,
            maxLines=1,fontWeight=FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(if(frozen) "暂停" else stats?.let { "${it.drawnFps} fps" } ?: "测量中",
            color=Color.White,fontSize=13.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
        Text("›",color=mutedInk,fontSize=16.sp)
    }
}

@Composable
internal fun ConsoleSide(status:Feed,options:MonitorOptions,stats:FrameStats?,frozen:Boolean,zoomed:Boolean,
                         modifier:Modifier,onInfo:()->Unit,onPace:(Int)->Unit,action:(MonitorKey)->Unit) {
    Column(modifier.background(fieldInk)) {
        FieldHeader(status,true,options.telemetry,Modifier.fillMaxWidth().height(48.dp),action)
        Column(Modifier.padding(horizontal=12.dp).weight(1f)) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(lineInk))
            ActualRate(frozen,stats,Modifier.fillMaxWidth().height(39.dp),onInfo)
            Box(Modifier.fillMaxWidth().height(1.dp).background(lineInk))
            if(options.telemetry) Readings(status.info,true,Modifier.fillMaxWidth().weight(1f))
            else Spacer(Modifier.weight(1f))
            Box(Modifier.fillMaxWidth().height(1.dp).background(lineInk))
            Text("显示节奏",color=mutedInk,fontSize=11.sp,modifier=Modifier.padding(vertical=5.dp))
            PaceSelector(options.targetFps,Modifier.fillMaxWidth().height(40.dp),onPace)
        }
        QuickKeys(zoomed,Modifier.fillMaxWidth().padding(horizontal=4.dp).height(48.dp),action)
    }
}

@Composable
internal fun DockGraph(graph:State<Bitmap?>,selected:Int,modifier:Modifier,change:()->Unit) {
    Box(modifier.clip(RoundedCornerShape(5.dp)).background(Color(0xff0b0d10))
        .clickable(role=Role.Button,onClickLabel="切换示波类型",onClick=change)) {
        Canvas(Modifier.fillMaxSize()) {
            for(i in 0..4) {
                val x = size.width*i/4
                val y = size.height*i/4
                drawLine(lineInk,Offset(0f,y),Offset(size.width,y))
                drawLine(lineInk,Offset(x,0f),Offset(x,size.height))
            }
        }
        val current = graph.value
        if(selected>0 && current!=null) {
            Image(remember(current) { current.asImageBitmap() },scopeTitles[selected],
                Modifier.fillMaxSize(),contentScale=if(selected==4) ContentScale.Fit else ContentScale.FillBounds)
        } else Text(if(selected==0) "开启示波器" else "等待信号",color=mutedInk,
            fontSize=13.sp,modifier=Modifier.align(Alignment.Center))
    }
}
