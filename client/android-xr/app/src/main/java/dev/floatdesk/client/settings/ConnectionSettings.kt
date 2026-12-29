package dev.floatdesk.client.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.floatdesk.client.net.normalizeWakeMac
import dev.floatdesk.client.workspace.WorkspaceFile

/** Wake-on-LAN address editing and validation. */
@Composable
internal fun ConnectionSettings(quality: WorkspaceFile, onQuality: (WorkspaceFile) -> Unit) {
    var address by remember(quality.wakeMac) { mutableStateOf(quality.wakeMac) }
    androidx.compose.material3.OutlinedTextField(
        address,
        { address = it },
        Modifier.fillMaxWidth(),
        label = { Text("Wake on LAN MAC address") },
        singleLine = true,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val mac = normalizeWakeMac(address)
        Button(
            enabled = mac != null && mac != quality.wakeMac,
            onClick = { mac?.let { onQuality(quality.copy(wakeMac = it)) } },
        ) {
            Text("Save")
        }
        Button(
            enabled = quality.wakeMac.isNotEmpty(),
            onClick = { onQuality(quality.copy(wakeMac = "")) },
        ) {
            Text("Disable")
        }
    }
}

@Composable
internal fun VirtualScreenSetupSettings() {
    Text("Virtual screen setup", color = Color.White, fontSize = 18.sp)
    Text(
        "On the computer, run: python3 scripts/virtual-display-setup.py --check\nIf no pool is available, use --write-bundle to prepare installation files. A compatible VKMS configfs kernel, administrator setup and a graphical-session restart are required. Existing pools are reused; Floatdesk never rebuilds kernel topology during use.",
        color = Color(0xFFB8D9EA),
        fontSize = 13.sp,
    )
}
