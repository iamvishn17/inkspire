package com.inkspire.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

@Composable
fun ProfileHubDialog(
    onDismiss: () -> Unit,
    onPreferences: () -> Unit,
    onDiagnostics: () -> Unit,
    onCrashLogs: () -> Unit,
    onExportDiagnostics: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Inkspire Profile") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Preferences", modifier = Modifier.fillMaxWidth().clickable { onPreferences() }.padding(vertical = 12.dp))
                HorizontalDivider()
                Text("Diagnostics & Sentinel", modifier = Modifier.fillMaxWidth().clickable { onDiagnostics() }.padding(vertical = 12.dp))
                HorizontalDivider()
                Text("Crash logs", modifier = Modifier.fillMaxWidth().clickable { onCrashLogs() }.padding(vertical = 12.dp))
                HorizontalDivider()
                Text("Export diagnostics ZIP", modifier = Modifier.fillMaxWidth().clickable { onExportDiagnostics() }.padding(vertical = 12.dp))
                HorizontalDivider()
                Text("Diagnostic data is stored in Inkspire's private app storage.")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun SentinelDashboardDialog(onDismiss: () -> Unit) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    val snapshot = remember(tick) { Sentinel.snapshot() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sentinel diagnostics") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("Live process memory")
                MetricRow("Process PSS", "${snapshot.pssKb / 1024} MB")
                MetricRow("Private dirty", "${snapshot.privateDirtyKb / 1024} MB")
                MetricRow("Java heap used", "${snapshot.javaHeapUsedBytes / (1024 * 1024)} MB")
                MetricRow("Java heap maximum", "${snapshot.javaHeapMaxBytes / (1024 * 1024)} MB")
                MetricRow("Native heap allocated", "${snapshot.nativeHeapBytes / (1024 * 1024)} MB")
                HorizontalDivider()
                Text("System memory")
                MetricRow("Available system RAM", "${snapshot.systemAvailableKb / 1024} MB")
                MetricRow("Low-memory state", if (snapshot.systemLowMemory) "Yes" else "No")
                MetricRow("Process CPU time", "${snapshot.cpuTimeMs} ms")
                HorizontalDivider()
                Text("Sampling interval: 2 seconds")
                Text("PSS includes proportional resident memory reported by Android. GPU memory is not fully measurable through public Android APIs.")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun SentinelCrashLogsDialog(onDismiss: () -> Unit) {
    val files = remember { Sentinel.reportFiles() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Crash logs") },
        text = {
            Column {
                Text("Private storage: files/sentinel/reports")
                Spacer(Modifier.height(8.dp))
                if (files.isEmpty()) {
                    Text("No fatal crash reports have been recorded yet.")
                } else {
                    LazyColumn {
                        items(files) { file ->
                            Column(Modifier.padding(vertical = 6.dp)) {
                                Text(file.name, style = MaterialTheme.typography.bodyMedium)
                                Text(DateFormat.getDateTimeInstance().format(Date(file.lastModified())), style = MaterialTheme.typography.bodySmall)
                            }
                            HorizontalDivider()
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("RAM samples and diagnostic events are stored in the Sentinel session journal.")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
