package com.sonnyapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.sonnyapp.theme.Appearance
import com.sonnyapp.theme.SonnyAppTheme
import com.sonnyapp.ui.AppRoot

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 边到边，但系统栏**图标明暗**交给主题决定（SonnyAppTheme 里按明暗同步），
        // 这里只负责把两个栏都设成透明。
        enableEdgeToEdge()

        // 刻意**不在启动时**申请任何权限：
        //  - 看「已导入」不该被相机网络权限的弹窗打断
        //  - 权限在相机页第一次真正需要时申请，并说明用途
        setContent {
            // 读的是 Appearance 的 Compose 状态：切主题会直接重组，无需重建 Activity
            SonnyAppTheme(mode = Appearance.mode, accent = Appearance.accent) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AppRoot()
                }
            }
        }
    }
}
