package com.sonnyapp.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sonnyapp.device.DeviceViewModel

/**
 * 顶层只做一件事：把两个一级入口常驻起来。
 *
 * 不再用「未连接 -> 整页连接引导」的二选一 —— 那样相机一断，本机照片也不可达。
 * 相机页内部自己决定显示连接引导、正在读卡、照片网格还是断线提示；
 * 「已导入」永远点得到，且不需要任何相机网络权限。
 */
@Composable
fun AppRoot() {
    val vm: DeviceViewModel = viewModel()
    MainTabs(deviceVm = vm)
}
