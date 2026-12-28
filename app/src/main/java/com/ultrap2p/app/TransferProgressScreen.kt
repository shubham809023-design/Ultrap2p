package com.ultrap2p.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class TransferMode { SEND, RECEIVE }
enum class TransferUiStatus { PREPARING, TRANSFERRING, VERIFYING, COMPLETED, FAILED, CANCELLED }

data class TransferUiState(
    val mode: TransferMode,
    val status: TransferUiStatus,
    val fileName: String,
    val transferredBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSecond: Long = 0L,
    val fileIndex: Int = 1,
    val fileCount: Int = 1,
    val detail: String = ""
)

@Composable
fun TransferProgressScreen(
    state: TransferUiState,
    onCancel: () -> Unit,
    onClose: () -> Unit,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val bg = Color(0xFF081421)
    val panel = Color(0xFF12283A)
    val edge = Color(0xFF2D536D)
    val cyan = Color(0xFF55DDE0)
    val primary = Color(0xFFF4F8FC)
    val muted = Color(0xFFB5C8D9)
    val isSend = state.mode == TransferMode.SEND
    val active = state.status == TransferUiStatus.PREPARING ||
        state.status == TransferUiStatus.TRANSFERRING ||
        state.status == TransferUiStatus.VERIFYING
    val progress = if (state.totalBytes > 0L) {
        (state.transferredBytes.toDouble() / state.totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    } else if (state.status == TransferUiStatus.COMPLETED) 1f else 0f
    val heading = when (state.status) {
        TransferUiStatus.PREPARING -> if (isSend) "Preparing to send" else "Preparing to receive"
        TransferUiStatus.TRANSFERRING -> if (isSend) "File Sending" else "File Receiving"
        TransferUiStatus.VERIFYING -> "Verifying SHA-256"
        TransferUiStatus.COMPLETED -> if (isSend) "File Sent Successfully" else "File Received Successfully"
        TransferUiStatus.FAILED -> if (isSend) "Sending Failed" else "Receiving Failed"
        TransferUiStatus.CANCELLED -> "Transfer Cancelled"
    }
    val statusText = when (state.status) {
        TransferUiStatus.PREPARING -> "Preparing secure transfer…"
        TransferUiStatus.TRANSFERRING -> if (isSend) "Sending file…" else "Receiving file…"
        TransferUiStatus.VERIFYING -> "Checking file integrity…"
        TransferUiStatus.COMPLETED -> "SHA-256 verified"
        TransferUiStatus.FAILED -> state.detail.ifBlank { "Transfer failed" }
        TransferUiStatus.CANCELLED -> "Transfer stopped"
    }
    val icon = if (isSend) AppIcons.Send else AppIcons.Download
    val speed = formatTransferRate(state.speedBytesPerSecond)
    val transferred = formatTransferSize(state.transferredBytes)
    val total = if (state.totalBytes >= 0L) formatTransferSize(state.totalBytes) else "Unknown"
    val remaining = if (state.totalBytes > state.transferredBytes && state.speedBytesPerSecond > 0L) {
        formatTransferDuration((state.totalBytes - state.transferredBytes) / state.speedBytesPerSecond)
    } else if (state.status == TransferUiStatus.COMPLETED) "0 sec" else "Calculating…"
    val percent = (progress * 100).toInt()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(54.dp).clip(RoundedCornerShape(17.dp)).background(panel)
                    .border(1.dp, edge, RoundedCornerShape(17.dp)),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.material3.Icon(icon, contentDescription = null, tint = cyan, modifier = Modifier.size(27.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("UltraP2P 2.0", color = primary, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
                Text("Device-to-device transfer", color = muted, fontSize = 12.sp)
            }
            Box(
                Modifier.clip(CircleShape).background(if (state.status == TransferUiStatus.COMPLETED) Color(0xFF153F37) else panel)
                    .padding(horizontal = 11.dp, vertical = 7.dp)
            ) {
                Text(
                    when (state.status) {
                        TransferUiStatus.COMPLETED -> "Completed"
                        TransferUiStatus.FAILED -> "Failed"
                        TransferUiStatus.CANCELLED -> "Cancelled"
                        else -> if (isSend) "Sending" else "Receiving"
                    },
                    color = if (state.status == TransferUiStatus.COMPLETED) Color(0xFF6BE4B5) else cyan,
                    fontSize = 11.sp, fontWeight = FontWeight.Bold
                )
            }
        }

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(panel)
                .border(1.dp, edge, RoundedCornerShape(22.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                androidx.compose.material3.Icon(icon, contentDescription = null, tint = cyan, modifier = Modifier.size(25.dp))
                Column(Modifier.weight(1f)) {
                    Text(heading, color = primary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(statusText, color = muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text("$percent%", color = primary, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.weight(1f))
                Text("${state.fileIndex.coerceAtLeast(1)} / ${state.fileCount.coerceAtLeast(1)} files", color = muted, fontSize = 12.sp)
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(9.dp).clip(CircleShape),
                color = cyan,
                trackColor = Color(0xFF26394C)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$transferred / $total", color = muted, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                Text(if (state.status == TransferUiStatus.COMPLETED) "100%" else "$percent%", color = cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(panel)
                .border(1.dp, edge, RoundedCornerShape(22.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("TRANSFER DETAILS", color = muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.3.sp)
            Text(state.fileName.ifBlank { "Waiting for file…" }, color = primary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCell(AppIcons.Speed, "SPEED", speed, Modifier.weight(1f), panel, edge, cyan, primary, muted)
                MetricCell(AppIcons.Timer, "ETA", remaining, Modifier.weight(1f), panel, edge, cyan, primary, muted)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Icon(AppIcons.Shield, contentDescription = null, tint = cyan, modifier = Modifier.size(19.dp))
                Text(
                    when (state.status) {
                        TransferUiStatus.VERIFYING -> "Verifying SHA-256 integrity"
                        TransferUiStatus.COMPLETED -> "Integrity verified · SHA-256"
                        TransferUiStatus.FAILED -> "Integrity not confirmed"
                        else -> "SHA-256 integrity check after transfer"
                    },
                    color = muted, fontSize = 12.sp
                )
            }
        }

        Spacer(Modifier.weight(1f))
        if (active) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFFA4B5))
            ) {
                androidx.compose.material3.Icon(AppIcons.Cancel, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Cancel Transfer", fontWeight = FontWeight.Bold)
            }
        } else if (state.status == TransferUiStatus.FAILED && onRetry != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cyan)
                ) {
                    Text("Retry", fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = onClose,
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = bg)
                ) {
                    Text("Done", fontWeight = FontWeight.Bold)
                }
            }
        } else {
            Button(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = bg)
            ) {
                Text("Done", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun MetricCell(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier,
    panel: Color,
    edge: Color,
    cyan: Color,
    primary: Color,
    muted: Color
) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xFF0D2030))
            .border(1.dp, edge, RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.material3.Icon(icon, contentDescription = null, tint = cyan, modifier = Modifier.size(17.dp))
            Text(label, color = muted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
        }
        Text(value, color = primary, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

