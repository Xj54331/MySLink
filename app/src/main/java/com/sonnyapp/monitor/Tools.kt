package com.sonnyapp.monitor

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

internal const val GOLD=0xffffb538.toInt()
internal class Tool(ctx:Context,val key:Int,val caption:String,val lit:Boolean,val labels:Boolean=false,private val accent:Int=GOLD):View(ctx) {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply {strokeCap=Paint.Cap.ROUND; strokeJoin=Paint.Join.ROUND}
    init { contentDescription=caption; isFocusable=true }
    override fun onDraw(c:Canvas) {
        val dp=resources.displayMetrics.density
        val color=if(lit) accent else Color.WHITE
        val w=width.toFloat()
        val h=height.toFloat()
        if((lit && key!=10) || isPressed) {
            p.style=Paint.Style.FILL
            p.color=if(isPressed) 0x44ffffff else ((accent and 0x00ffffff) or 0x33000000)
            c.drawRoundRect(5*dp,4*dp,w-5*dp,h-4*dp,8*dp,8*dp,p)
        }
        val text=labels && height>43*dp
        p.color=color
        if(text) {
            p.textAlign=Paint.Align.CENTER
            p.textSize=min(11.5f*dp,h*0.205f)
            c.drawText(caption,w/2,h*0.81f,p)
        }
        c.save()
        c.translate(w/2,if(text) h*0.37f else h/2)
        val unit=minOf(w/42f,h/(if(text) 55f else 39f),1.11f*dp)
        c.scale(unit,unit)
        p.style=Paint.Style.STROKE
        p.strokeWidth=1.65f
        fun line(x:Int,y:Int,u:Int,v:Int)=c.drawLine(x.toFloat(),y.toFloat(),u.toFloat(),v.toFloat(),p)
        fun ring(r:Float)=c.drawCircle(0f,0f,r,p)
        fun box(r:Float)=c.drawRoundRect(-r,-r,r,r,1.6f,1.6f,p)
        when(key) {
            0,9 -> {
                repeat(4) {
                    line(-10,-5,-10,-10); line(-10,-10,-5,-10); c.rotate(90f)
                }
                if(key==0) { p.style=Paint.Style.FILL; ring(2.2f) }
            }
            1 -> {
                box(9f)
                for(i in 0..3) { line(-9,6-i*4,6-i*4,-9); line(9,-6+i*4,-6+i*4,9) }
            }
            2 -> {
                val path=Path()
                path.moveTo(-12f,0f)
                for((x,y) in listOf(-8 to 0,-6 to -4,-3 to 3,0 to -10,5 to 9,8 to 0,12 to 0)) path.lineTo(x.toFloat(),y.toFloat())
                c.drawPath(path,p)
            }
            3 -> { box(9f); for(k in listOf(-3,3)) { line(k,-9,k,9);line(-9,k,9,k) } }
            4 -> repeat(3) { c.drawCircle(0f,-5f,6f,p);c.rotate(120f) }
            5 -> {
                ring(3.5f)
                val path=Path()
                repeat(32) {
                    val a=it*PI/16
                    val r=if(it%4 in 1..2) 11 else 8
                    if(it==0) path.moveTo(8f,0f) else path.lineTo((cos(a)*r).toFloat(),(sin(a)*r).toFloat())
                }
                path.close(); c.drawPath(path,p)
            }
            6 -> { c.drawCircle(-2f,-2f,7.5f,p); line(4,4,10,10); line(-5,-2,1,-2);line(-2,-5,-2,1) }
            7 -> {
                ring(16f);p.strokeWidth=0.9f; ring(13.5f);p.strokeWidth=1.3f
                c.drawRoundRect(-7f,-5.5f,7f,5.5f,1.3f,1.3f,p)
                line(-6,4,-2,0); line(-2,0,2,4); line(1,3,4,0); line(4,0,7,3)
                c.drawCircle(2f,-2.6f,0.9f,p)
            }
            8 -> { ring(10f);line(-2,-4,-2,4);line(2,-4,2,4) }
            10 -> {
                p.style=Paint.Style.FILL
                p.color=if(lit) accent else 0xff464c51.toInt()
                c.drawRoundRect(-14f,-7f,14f,7f,7f,7f,p)
                p.color=Color.WHITE
                c.drawCircle(if(lit) 7f else -7f,0f,5.5f,p)
            }
        }
        c.restore()
    }
}
