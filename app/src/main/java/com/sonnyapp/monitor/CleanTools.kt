package com.sonnyapp.monitor

/** Visibility policy only. A checked tool is never switched on implicitly. */
internal enum class Keep(val title:String) {
    SCOPE("示波图（波形、直方图等）"), GRID("网格"), CENTER("中心十字"),
    SAFE("安全框"), FRAME("画幅线与遮幅"), PEAK("峰值对焦"), ZEBRA("斑马纹"),
    FALSE_COLOR("伪色与刻度"), PROBE("点测读数"), REFERENCE("参考图叠加")
}
internal val defaultKeep=setOf(Keep.SCOPE,Keep.GRID,Keep.CENTER,Keep.SAFE,Keep.FRAME)
internal fun Assist.forClean(keep:Set<Keep>)=copy(
    scope=if(Keep.SCOPE in keep) scope else 0,
    peak=if(Keep.PEAK in keep) peak else 0,
    zebra=if(Keep.ZEBRA in keep) zebra else 0,
    mode=if(mode==1 && Keep.FALSE_COLOR !in keep) 0 else mode
)
