package com.sonnyapp.monitor

import kotlin.math.*

internal fun rgb(r:Int,g:Int,b:Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b
internal fun luma(p:Int) = (((p shr 16 and 255)*54 + (p shr 8 and 255)*183 + (p and 255)*19 + 128) shr 8)
internal val levels = intArrayOf(0,4,12,38,46,56,65,90,96)
internal val palette = intArrayOf(0x7338cb,0x265ffe,0x364658,0x31bb69,0x858585,0xf58bb7,0xbababa,0xffcf35,0xf73632)
internal fun falseColor(y:Int):Int {
    var i = levels.lastIndex
    while (i>0 && y*100 < levels[i]*255) i--
    return palette[i] or (255 shl 24)
}

internal fun interface Look { fun apply(p:Int):Int }

internal class Cube(private val n:Int,private val v:FloatArray):Look {
    private val lo = IntArray(256) { min(n-2,it*(n-1)/255) }
    private val f = FloatArray(256) { it*(n-1)/255f - lo[it] }
    private val row = 3*n
    private val plane = row*n
    private fun channel(i:Int,x:Float,y:Float,z:Float):Int {
        val j=i+plane
        val a=v[i]+x*(v[i+3]-v[i])
        val b=v[i+row]+x*(v[i+row+3]-v[i+row])
        val c=v[j]+x*(v[j+3]-v[j])
        val d=v[j+row]+x*(v[j+row+3]-v[j+row])
        return (((a+y*(b-a))*(1-z)+(c+y*(d-c))*z)*255+0.5f).toInt().coerceIn(0,255)
    }
    override fun apply(p:Int):Int {
        val r=p shr 16 and 255
        val g=p shr 8 and 255
        val b=p and 255
        val i=lo[r]*3+lo[g]*row+lo[b]*plane
        return rgb(channel(i,f[r],f[g],f[b]),channel(i+1,f[r],f[g],f[b]),channel(i+2,f[r],f[g],f[b]))
    }
    companion object {
        fun read(lines:Sequence<String>):Cube {
            var n=0
            var i=0
            var data=FloatArray(0)
            val ws=Regex("\\s+")
            for (line in lines) {
                val s=line.substringBefore('#').trim().removePrefix("\uFEFF")
                if (s.isEmpty()) continue
                val a=s.split(ws)
                when(a[0]) {
                    "TITLE" -> continue
                    "DOMAIN_MIN","DOMAIN_MAX" -> require(a.size==4 && a.drop(1).all { it.toFloat()==(if(a[0]=="DOMAIN_MIN") 0f else 1f) })
                    "LUT_3D_SIZE" -> {
                        require(n==0)
                        n=a[1].toInt()
                        require(n in 2..65)
                        data=FloatArray(3*n*n*n)
                    }
                    else -> {
                        require(a.size==3 && i+3<=data.size)
                        for(t in a) data[i++]=t.toFloat().also { require(it.isFinite()) }
                    }
                }
            }
            require(n>0 && i==data.size)
            return Cube(n,data)
        }
    }
}

internal data class Assist(val peak:Int=0,val threshold:Int=45,val zebra:Int=0,val mode:Int=0,
    val scope:Int=0,val cube:Look?=null,val strength:Int=100) {
    val change get() = peak!=0 || zebra!=0 || mode!=0 || cube!=null
}
internal fun blend(a:Int,b:Int,k:Int):Int {
    if(k==100) return b
    val m=100-k
    return rgb(((a shr 16 and 255)*m+(b shr 16 and 255)*k)/100,
        ((a shr 8 and 255)*m+(b shr 8 and 255)*k)/100,((a and 255)*m+(b and 255)*k)/100)
}
internal const val SW=640
internal const val SH=256
private val falseColors = IntArray(256, ::falseColor)
private val scopeIntensity = IntArray(82) { min(255, 54 + sqrt(it.toFloat()).toInt() * 25) }

internal class Signal {
    private var y=IntArray(0)
    private var columns=IntArray(0)
    private val histogram=IntArray(256)
    private val channels=IntArray(3 * 256)

    // A single shared scale preserves relative channel strength. Square root
    // scaling keeps smaller peaks readable alongside clipped highlights.
    private fun drawRgbHistogram(target: IntArray) {
        val maxCount = max(1, channels.maxOrNull() ?: 1)
        fun height(i:Int) = (sqrt(channels[i].toFloat() / maxCount) * (SH-1)).roundToInt()
        for (x in 0 until SW) {
            val k = x * 256 / SW
            val r = height(k)
            val g = height(k + 256)
            val b = height(k + 512)
            for (level in 1..maxOf(r,g,b)) {
                val red = if(level == r) 255 else if(level < r) 182 else 31
                val green = if(level == g) 255 else if(level < g) 196 else 48
                val blue = if(level == b) 255 else if(level < b) 241 else 56
                target[(SH-1-level)*SW+x] = rgb(red,green,blue)
            }
        }
    }

    // Each worker owns its scratch buffers. The bitmap takes a copy before the next sample.
    fun process(p:IntArray,w:Int,h:Int,c:Assist,scratch:IntArray?=null):IntArray? {
        val change=c.change
        if (!change && c.scope==0) return null
        val scope=if(c.scope==0) null else scratch?.also {
            require(it.size==SW*SH)
            it.fill(0)
        } ?: IntArray(SW*SH)
        val hist=if(c.scope==1) histogram.also { it.fill(0) } else null
        if (c.scope == 5) channels.fill(0)
        if (scope!=null && columns.size!=w) columns=IntArray(w) { it*SW/w }
        if(c.peak!=0) {
            if(y.size<w*h) y=IntArray(w*h)
            for(i in 0 until w*h) y[i]=luma(p[i])
        }
        val needLuma=c.zebra>0 || c.mode in 1..2 || (scope!=null && c.scope!=3)

        for(row in 0 until h) for(x in 0 until w) {
            val i=row*w+x
            val src=p[i]
            val a=when {
                c.peak!=0 -> y[i]
                needLuma -> luma(src)
                else -> 0
            }
            if(scope!=null) {
                val r=src shr 16 and 255
                val g=src shr 8 and 255
                val b=src and 255
                val col=columns[x]
                when(c.scope) {
                    1 -> hist!![a]++
                    5 -> { channels[r]++; channels[g+256]++; channels[b+512]++ }
                    2 -> scope[(255-a)*SW+col]++
                    3 -> {
                        scope[(255-r)*SW+col/3]++
                        scope[(255-g)*SW+213+col/3]++
                        scope[(255-b)*SW+426+col/3]++
                    }
                    4 -> scope[(128-(r-a)*126/201).coerceIn(0,255)*SW+320+(b-a)*126/237]++
                }
            }
            if(!change) continue
            val color=when(c.mode) {
                1 -> falseColors[a]
                2 -> rgb(a,a,a)
                3 -> rgb(src and 255,src and 255,src and 255)
                else -> if(c.cube!=null) blend(src,c.cube.apply(src),c.strength) else src
            }
            p[i]=when {
                c.peak!=0 && x in 1 until w-1 && row in 1 until h-1 &&
                    abs(4*a-y[i-1]-y[i+1]-y[i-w]-y[i+w])>=c.threshold -> c.peak
                c.zebra>0 && 100*a>=c.zebra*255 && (x+row)%12<5 -> rgb(15,15,15)
                else -> color
            }
        }
        if(scope!=null) {
            if(c.scope == 5) drawRgbHistogram(scope)
            else if(hist!=null) {
                val top=max(1,hist.maxOrNull()!!)
                for(x in 0 until SW) for(k in 0 until (hist[x*256/SW]*255.0/top).toInt())
                    scope[(255-k)*SW+x]=rgb(218,235,246)
            } else for(i in scope.indices) if(scope[i]>0) {
                val v=scopeIntensity[min(81,scope[i])]
                scope[i]=when {
                    c.scope!=3 -> rgb(v*4/5,v,v)
                    i%SW<213 -> rgb(v,v/3,v/3)
                    i%SW<426 -> rgb(v/4,v,v/3)
                    else -> rgb(v/3,v/2,v)
                }
            }
        }
        return scope
    }
}
