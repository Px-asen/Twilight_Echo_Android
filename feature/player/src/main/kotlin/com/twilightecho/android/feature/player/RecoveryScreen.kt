package com.twilightecho.android.feature.player

import com.twilightecho.android.ui.components.*

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.twilightecho.android.playbackhost.StartupRecovery
import com.twilightecho.android.ui.components.IconTile
import com.twilightecho.android.ui.components.PillButton
import com.twilightecho.android.ui.components.TwilightIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RecoveryScreen(resume: (Boolean) -> Unit) {
    var showReport by remember { mutableStateOf(false) }
    if (showReport) CrashReportDialog { showReport = false }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                IconTile(TwilightIcons.SignalWave, size = 56.dp)
                Text("启动遇到问题", style = MaterialTheme.typography.headlineMedium)
                Text("Twilight Echo 已连续两次在启动时退出。安全启动会备份播放记录、清空当前队列并停用音源插件。",
                    style = MaterialTheme.typography.bodyLarge)
                Text("歌单、下载和账号会保留。你可以在设置中逐个启用插件。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(4.dp))
                PillButton("安全启动", { resume(true) }, Modifier.fillMaxWidth())
                PillButton("按原设置重试", { resume(false) }, Modifier.fillMaxWidth(), tonal = true)
                EchoTextButton({ showReport = true }, Modifier.align(Alignment.CenterHorizontally)) { Text("查看崩溃记录") }
            }
        }
    }
}

@Composable
internal fun CrashReportDialog(close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val report = remember { StartupRecovery.lastReport() }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null || report == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(report.encodeToByteArray()) } }.isSuccess
            }
            Toast.makeText(context, if (saved) "崩溃记录已导出" else "无法写入，请选择其他位置", Toast.LENGTH_SHORT).show()
        }
    }
    EchoDialog(onDismissRequest = close, title = { Text("最近一次崩溃") }, text = {
        Text(report ?: "本机暂无崩溃记录。", Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium)
    }, confirmButton = {
        if (report != null) EchoTextButton({ export.launch("TwilightEcho-crash.txt") }) { Text("导出记录") }
    }, dismissButton = { EchoTextButton(close) { Text("关闭") } })
}
