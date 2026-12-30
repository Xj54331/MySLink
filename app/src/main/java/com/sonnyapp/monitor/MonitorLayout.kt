package com.sonnyapp.monitor

internal enum class ScopeSize(val title:String, val widthFraction:Float, val heightLimit:Float) {
    SMALL("小",0.28f,0.50f), NORMAL("中",0.36f,0.68f), LARGE("大",0.80f,1.12f)
}

// Position is a fraction of the remaining travel, so edges stay anchored on rotation.
internal data class MonitorLayout(
    val corner:Int=0,
    val x:Float=1f, val y:Float=1f,
    val size:ScopeSize=ScopeSize.NORMAL,
    val opacity:Int=100,
    val toolsLeft:Boolean=false
) {
    fun nextCorner():MonitorLayout {
        val next=(corner+1)%4
        return copy(corner=next,x=cornerX(next),y=cornerY(next))
    }
    fun nextSize()=copy(size=when(size) {
        ScopeSize.SMALL -> ScopeSize.NORMAL
        ScopeSize.NORMAL -> ScopeSize.LARGE
        ScopeSize.LARGE -> ScopeSize.SMALL
    })
    fun toggleSize()=copy(size=if(size==ScopeSize.LARGE) ScopeSize.NORMAL else ScopeSize.LARGE)
    fun nextOpacity()=copy(opacity=if(opacity==40) 100 else opacity-20)

    companion object {
        private fun cornerX(c:Int)=if(c%2==0) 1f else 0f
        private fun cornerY(c:Int)=if(c<2) 1f else 0f

        // Old installations only saved the corner.
        fun restore(corner:Int,x:Float,y:Float,size:String?,opacity:Int,toolsLeft:Boolean):MonitorLayout {
            val c=corner.takeIf { it in 0..3 } ?: 0
            val placed=x in 0f..1f && y in 0f..1f
            return MonitorLayout(c,if(placed) x else cornerX(c),if(placed) y else cornerY(c),
                ScopeSize.values().firstOrNull { it.name==size } ?: ScopeSize.NORMAL,
                if(opacity in 40..100 && opacity%20==0) opacity else 100,toolsLeft)
        }
    }
}

internal class ScopeBounds {
    var width=0f
        private set
    var height=0f
        private set
    private var left=0f
    private var top=0f
    private var travelX=0f
    private var travelY=0f

    fun fit(w:Int,h:Int,topInset:Int,bottomInset:Int,margin:Float,size:ScopeSize) {
        left=margin
        top=topInset+margin
        val availableW=(w-2*margin).coerceAtLeast(0f)
        val availableH=(h-bottomInset-margin-top).coerceAtLeast(0f)
        width=minOf(w*size.widthFraction,h*size.heightLimit,availableW,availableH/0.55f)
        height=width*0.55f
        travelX=(availableW-width).coerceAtLeast(0f)
        travelY=(availableH-height).coerceAtLeast(0f)
    }
    fun leftOf(layout:MonitorLayout)=left+layout.x*travelX
    fun topOf(layout:MonitorLayout)=top+layout.y*travelY
    fun move(layout:MonitorLayout,dx:Float,dy:Float)=layout.copy(
        x=if(travelX>0.5f) (layout.x+dx/travelX).coerceIn(0f,1f) else layout.x,
        y=if(travelY>0.5f) (layout.y+dy/travelY).coerceIn(0f,1f) else layout.y
    )
}
