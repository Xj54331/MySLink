package com.sonnyapp.monitor

import android.graphics.*
import android.view.*
import android.content.Context
import kotlin.math.*

internal val ratios = listOf("原幅","16:9","1.85","2.39","4:3","1:1","4:5","9:16")
internal val factors = floatArrayOf(0f,16f/9,1.85f,2.39f,4f/3,1f,0.8f,9f/16)
internal val stretches = floatArrayOf(1f,1.25f,1.33f,1.5f,1.8f,2f)
internal class Finder(ctx:Context):View(ctx) {
    private val dp=resources.displayMetrics.density
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect=RectF()
    var pic:Bitmap?=null
    var graph:Bitmap?=null
    var scopeMode=0
    var dockScope=false
    private fun floatingScope() = !dockScope && show(Keep.SCOPE)
    var reference:Bitmap?=null
    var mix=0
    var config=Assist()
    var grid=0
    var aspect=0
    var safe=0
    var center=false
    var stretch=0
    var flip=0
    var mask=65
    private val guide=RectF()
    private val graphArea=RectF()
    private val scopeNames=arrayOf("","Y HIST","Y","RGB PARADE","VECTOR","RGB HIST")
    private val scaleLabels=arrayOf("100","75","50","25","0")
    private val falseLabels=Array(levels.size) { "${levels[it]}%" }
    private var bottomSpace=0
    private var reservedTop=0
    private var reservedBottom=0
    private val bounds=ScopeBounds()
    var layoutState=MonitorLayout()
        set(value) {
            if(field==value) return
            field=value
            fitScope()
            invalidate()
        }
    var onLayoutEdited:(Boolean)->Unit={}
    fun reserve(top:Int,bottom:Int,strip:Int) {
        if(reservedTop==top && reservedBottom==bottom && bottomSpace==strip) return
        reservedTop=top
        reservedBottom=bottom
        bottomSpace=strip
        fitScope()
        invalidate()
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        fitScope()
    }
    private fun fitScope() {
        bounds.fit(width,height,reservedTop,reservedBottom,6*dp,layoutState.size)
        val x=bounds.leftOf(layoutState)
        val y=bounds.topOf(layoutState)
        scopeBox.set(x,y,x+bounds.width,y+bounds.height)
    }
    var onFrameDrawn: () -> Unit = {}
    private var lastDrawn:Bitmap?=null
    var onZoom:()->Unit={}
    fun resetZoomStep() {
        val z=when { zoom<2f -> 2f; zoom<4f -> 4f; else -> 1f }
        reset(z)
    }
    var zoom=1f
        private set
    var dx=0f
    var dy=0f

    var probe=false
    var px=0.5f
    var py=0.5f
    var clean=false
    var keep=defaultKeep
    private fun show(item:Keep)=!clean || item in keep
    var toggle:()->Unit={}
    var hint="正在等待相机画面"
    var interrupted=false
    var frozen=false
    var source:Bitmap?=null
    private val scopeBox=RectF()
    private var dragging=false
    private var moved=false
    fun reset(z:Float=1f) { zoom=z; onZoom(); dx=0f; dy=0f; invalidate() }
    private fun magnify(z:Float,x:Float,y:Float) {
        val new=z.coerceIn(1f,8f)
        if(new==zoom) return
        val f=new/zoom
        dx=dx*f+(x-width/2)*(1-f)
        dy=dy*f+(y-height/2)*(1-f)
        zoom=new
        onZoom()
        invalidate()
    }
    private val pinch=ScaleGestureDetector(ctx,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(d:ScaleGestureDetector):Boolean {
            magnify(zoom*d.scaleFactor,d.focusX,d.focusY)
            return true
        }
    }).apply { isQuickScaleEnabled=false }
    private val gesture=GestureDetector(ctx,object:GestureDetector.SimpleOnGestureListener(){
        override fun onDown(e:MotionEvent):Boolean {
            dragging=graph!=null && floatingScope() && scopeBox.contains(e.x,e.y)
            return true
        }
        override fun onSingleTapConfirmed(e:MotionEvent):Boolean {
            if(graph!=null && floatingScope() && scopeBox.contains(e.x,e.y)) {
                layoutState=layoutState.toggleSize()
                onLayoutEdited(true)
            }
            else if(probe && !clean && rect.contains(e.x,e.y)) {
                px=(e.x-rect.left)/rect.width()
                py=(e.y-rect.top)/rect.height()
                invalidate()
            } else toggle()
            return true
        }
        override fun onDoubleTap(e:MotionEvent):Boolean {
            if(zoom>1f) reset() else magnify(2f,e.x,e.y)
            return true
        }
        override fun onScroll(e:MotionEvent?,current:MotionEvent,x:Float,y:Float):Boolean {
            if(dragging && !pinch.isInProgress) {
                val position=bounds.move(layoutState,-x,-y)
                if(position!=layoutState) {
                    layoutState=position
                    moved=true
                }
                return true
            }
            if(!pinch.isInProgress && zoom>1) { dx-=x; dy-=y; invalidate() }
            return true
        }
    })
    override fun onTouchEvent(e:MotionEvent):Boolean {
        if(e.actionMasked==MotionEvent.ACTION_POINTER_DOWN) dragging=false
        pinch.onTouchEvent(e)
        gesture.onTouchEvent(e)
        if(e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_CANCEL) {
            dragging=false
            if(moved) { moved=false; onLayoutEdited(false) }
        }
        return true
    }
    private fun badge(c:Canvas,s:String,x:Float,y:Float) {
        brush.textSize=11*dp
        brush.typeface=Typeface.DEFAULT_BOLD
        brush.color=0xc0000000.toInt()
        c.drawRoundRect(x,y,x+brush.measureText(s)+14*dp,y+21*dp,5*dp,5*dp,brush)
        brush.color=Color.WHITE
        c.drawText(s,x+7*dp,y+14*dp,brush)
    }
    override fun onDraw(c:Canvas) {
        val b=pic
        if(b==null) {
            c.drawColor(Color.BLACK)
            brush.color=0xff8a949e.toInt()
            brush.textSize=14*dp
            c.drawText(hint,(width-brush.measureText(hint))/2,height/2f,brush)
            return
        }
        if(source!==lastDrawn) { onFrameDrawn(); lastDrawn=source }
        val ratio=b.width*stretches[stretch]/b.height
        val w=min(width.toFloat(),height*ratio)*zoom
        val h=w/ratio
        val mx=max(0f,(w-width)/2)
        val my=max(0f,(h-height)/2)
        dx=dx.coerceIn(-mx,mx); dy=dy.coerceIn(-my,my)
        val x=width/2f+dx
        val y=height/2f+dy
        rect.set(x-w/2,y-h/2,x+w/2,y+h/2)
        val fx=flip==1 || flip==3
        val fy=flip==2 || flip==3
        if(w<width || h<height || b.hasAlpha()) c.drawColor(Color.BLACK)
        if(fx || fy) {
            c.save()
            c.scale(if(fx) -1f else 1f,if(fy) -1f else 1f,x,y)
        }
        brush.alpha=255
        c.drawBitmap(b,null,rect,brush)
        if(mix>0 && show(Keep.REFERENCE)) reference?.let {
            brush.alpha=mix*255/100
            c.drawBitmap(it,null,rect,brush)
        }
        if(fx || fy) c.restore()
        if(!clean && zoom == 1f && safe == 0 && aspect == 0 && grid == 0) {
            val inset = min(w, h) * 0.05f
            val side = min(inset, 14 * dp)
            brush.strokeWidth = dp * 1.5f
            brush.color = 0xc4ffffff.toInt()
            for (i in 0..3) {
                val sx = if (i % 2 == 0) 1f else -1f
                val sy = if (i < 2) 1f else -1f
                val edgeX = x - sx * (w / 2 - inset)
                val edgeY = y - sy * (h / 2 - inset)
                c.drawLine(edgeX, edgeY, edgeX + sx * side, edgeY, brush)
                c.drawLine(edgeX, edgeY, edgeX, edgeY + sy * side, brush)
            }
        }
        val frame=if(aspect!=0 && show(Keep.FRAME)) aspect else 0
        val drawSafe=safe!=0 && show(Keep.SAFE)
        val drawGrid=grid>0 && show(Keep.GRID)
        val drawCenter=center && show(Keep.CENTER)
        if(frame!=0 || drawSafe || drawGrid || drawCenter) {
            c.save()
            c.clipRect(rect)
            val r=if(frame==0) ratio else factors[frame]
            val a=min(w,h*r)/2
            val d=a/r
            guide.set(x-a,y-d,x+a,y+d)
            if(frame!=0 && mask!=0) {
                brush.color=Color.argb(mask*255/100,0,0,0)
                c.save()
                c.clipOutRect(guide)
                c.drawRect(rect,brush)
                c.restore()
            }
            brush.style=Paint.Style.STROKE
            brush.strokeWidth=dp*0.8f
            brush.color=0xbbe8f1ff.toInt()
            if(frame!=0) c.drawRect(guide,brush)
            if(drawSafe) {
                val t=safe/100f
                c.drawRect(x-a*t,y-d*t,x+a*t,y+d*t,brush)
            }
            brush.color=0x99ffffff.toInt()
            if(drawGrid) for(k in 1 until grid) {
                val u=x-a+2*a*k/grid
                val v=y-d+2*d*k/grid
                c.drawLine(u,y-d,u,y+d,brush)
                c.drawLine(x-a,v,x+a,v,brush)
            }
            if(drawCenter) {
                brush.color=Color.WHITE
                c.drawLine(x-10*dp,y,x+10*dp,y,brush)
                c.drawLine(x,y-10*dp,x,y+10*dp,brush)
            }
            brush.style=Paint.Style.FILL
            c.restore()
        }
        if(config.mode==1) {
            val sw=min(width/levels.size.toFloat(),39*dp)
            val left=(width-sw*levels.size)/2
            brush.textSize=10*dp
            for(i in levels.indices) {
                val l=left+i*sw
                brush.color=palette[i] or (255 shl 24)
                c.drawRect(l,height-bottomSpace-18*dp,l+sw,height.toFloat()-bottomSpace,brush)
                brush.color=if(i<3) Color.WHITE else Color.BLACK
                c.drawText(falseLabels[i],l+4*dp,height-bottomSpace-5*dp,brush)
            }
        }
        if(probe && show(Keep.PROBE)) source?.let {
            val u=((if(fx) 1-px else px)*it.width).toInt().coerceIn(0,it.width-1)
            val v=((if(fy) 1-py else py)*it.height).toInt().coerceIn(0,it.height-1)
            val p=it.getPixel(u,v)
            brush.style=Paint.Style.STROKE
            brush.color=Color.WHITE
            c.drawCircle(rect.left+w*px,rect.top+h*py,7*dp,brush)
            brush.style=Paint.Style.FILL
            badge(c,"Y ${luma(p)*100/255}%   RGB ${Color.red(p)}  ${Color.green(p)}  ${Color.blue(p)}",8*dp,reservedTop+28*dp)
        }
        if(floatingScope()) graph?.let { drawScope(c,it) }
        val zoomTenths=if(!clean && zoom>1.01f) (zoom*10).roundToInt() else 0
        val mixPercent=if(!clean) mix else 0
        val flags=(if(interrupted) 1 else 0) or (if(frozen) 4 else 0)
        if(flags!=lastFlags || zoomTenths!=lastZoom || mixPercent!=lastMix) {
            lastFlags=flags
            lastZoom=zoomTenths
            lastMix=mixPercent
            badgeText=listOfNotNull(if(interrupted) "取景中断" else null,
                if(frozen) "已冻结" else null,if(zoomTenths>0) "${zoomTenths/10}.${zoomTenths%10}×" else null,
                if(mixPercent>0) "叠图 $mixPercent%" else null).joinToString("  ")
        }
        if(badgeText.isNotEmpty()) badge(c,badgeText,8*dp,reservedTop+4*dp)
    }
    private var lastFlags=0
    private var lastZoom=0
    private var lastMix=0
    private var badgeText=""
    private fun drawScope(c:Canvas,b:Bitmap) {
        if(scopeBox.isEmpty) return
        val x=scopeBox.left
        val y=scopeBox.top
        val w=scopeBox.width()
        val h=scopeBox.height()
        val opacity=layoutState.opacity
        brush.color=0xcc070c10.toInt()
        brush.alpha=204*opacity/100
        c.drawRoundRect(scopeBox,6*dp,6*dp,brush)
        brush.style=Paint.Style.STROKE
        brush.color=0x60cbd9e1
        brush.alpha=96*opacity/100
        brush.strokeWidth=dp*0.45f
        c.drawRoundRect(scopeBox,6*dp,6*dp,brush)
        val font=min(10*dp,w/16)
        brush.textSize=font
        graphArea.set(x+font*2.6f,y+font*1.6f,x+w-font*0.8f,y+h-font*0.9f)
        val a=graphArea
        brush.style=Paint.Style.FILL
        brush.color=Color.WHITE
        brush.alpha=255*opacity/100
        c.drawText(scopeNames[scopeMode],a.left,y+font*1.2f,brush)
        val ex=x+w-font*1.15f
        val ey=y+font
        brush.strokeWidth=dp*0.9f
        c.drawLine(ex-font*0.48f,ey+font*0.48f,ex+font*0.42f,ey-font*0.42f,brush)
        c.drawLine(ex+font*0.42f,ey-font*0.42f,ex,ey-font*0.42f,brush)
        c.drawLine(ex+font*0.42f,ey-font*0.42f,ex+font*0.42f,ey,brush)
        brush.strokeWidth=1f
        for(i in 0..4) {
            val level=a.top+a.height()*i/4
            brush.color=0x74ffffff
            brush.alpha=116*opacity/100
            c.drawLine(a.left,level,a.right,level,brush)
            if(scopeMode==2 || scopeMode==3) {
                brush.color=0xffeeeeee.toInt()
                brush.alpha=255*opacity/100
                brush.textAlign=Paint.Align.RIGHT
                c.drawText(scaleLabels[i],a.left-0.42f*font,level+font*0.3f,brush)
                brush.textAlign=Paint.Align.LEFT
            }
        }
        brush.color=0x40ffffff
        brush.alpha=64*opacity/100
        val div=if(scopeMode==3) 6 else 8
        for(i in 0..div) {
            val u=a.left+a.width()*i/div
            c.drawLine(u,a.top,u,a.bottom,brush)
        }
        if(scopeMode==4) {
            brush.style=Paint.Style.STROKE
            c.drawCircle(a.centerX(),a.centerY(),a.height()*0.46f,brush)
            brush.style=Paint.Style.FILL
        }
        brush.alpha=255*opacity/100
        c.drawBitmap(b,null,a,brush)
    }
}
