package jp.solutus.skydiveremote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.solutus.skydiveremote.network.ConnectionProfile
import jp.solutus.skydiveremote.network.ConnectionStatus

@Composable
internal fun ConnectionSettingsOverlay(
    endpointText: String,
    tokenText: String,
    status: ConnectionStatus,
    isAutoReconnecting: Boolean,
    savedProfiles: List<ConnectionProfile>,
    discoveredHosts: List<Pair<String, String>>,
    onEndpointChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onSaveProfile: (String) -> Unit,
    onSelectProfile: (ConnectionProfile) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onConnect: (String?) -> Unit,
    onDisconnect: () -> Unit
) {
    var showTokenField by remember { mutableStateOf(tokenText.isNotEmpty()) }
    var revealToken by remember { mutableStateOf(false) }
    var showSaveNameRow by remember { mutableStateOf(false) }
    var profileNameInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xF0111827))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 1. Saved LAN / Tailscale Profiles
        if (savedProfiles.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("保存済:", color = TextMuted, fontSize = 11.sp)
                savedProfiles.forEach { profile ->
                    val isCurrent = profile.endpoint.equals(endpointText.trim(), ignoreCase = true)
                    Surface(
                        color = if (isCurrent) Color(0xFF1E3A8A) else CardDark,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Text(
                                text = profile.name,
                                fontSize = 11.sp,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrent) Color(0xFF93C5FD) else TextPrimary,
                                modifier = Modifier.clickable { onSelectProfile(profile) }
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "プロファイル削除",
                                tint = TextMuted,
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { onDeleteProfile(profile.id) }
                            )
                        }
                    }
                }
            }
        }

        // 2. Bonjour Auto-Discovered LAN Hosts
        if (discoveredHosts.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("自動検出:", color = TextMuted, fontSize = 11.sp)
                discoveredHosts.forEach { (label, endpoint) ->
                    AssistChip(
                        onClick = { onConnect(endpoint) },
                        label = { Text(label, fontSize = 11.sp, color = TextPrimary) },
                        colors = AssistChipDefaults.assistChipColors(containerColor = CardDark)
                    )
                }
            }
        }

        // 3. Endpoint input + Token toggle + Profile Save + Connect/Disconnect
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = endpointText,
                onValueChange = onEndpointChange,
                label = { Text("Mac IP:Port (LAN / Tailscale)", fontSize = 11.sp) },
                singleLine = true,
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { showSaveNameRow = !showSaveNameRow },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.BookmarkAdd,
                                contentDescription = "接続プロファイル保存",
                                tint = if (showSaveNameRow) ActiveGreen else TextMuted,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        IconButton(
                            onClick = { showTokenField = !showTokenField },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Key,
                                contentDescription = "認証トークン設定",
                                tint = if (tokenText.isNotEmpty() || showTokenField) AccentBlue else TextMuted,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = AccentBlue,
                    unfocusedBorderColor = Color(0xFF374151),
                    focusedLabelColor = AccentBlue,
                    unfocusedLabelColor = TextMuted
                ),
                modifier = Modifier.weight(1f)
            )

            if (status == ConnectionStatus.CONNECTED ||
                status == ConnectionStatus.CONNECTING ||
                isAutoReconnecting
            ) {
                Button(
                    onClick = onDisconnect,
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(52.dp)
                ) {
                    Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isAutoReconnecting) "停止" else "切断", fontSize = 13.sp)
                }
            } else {
                Button(
                    onClick = { onConnect(null) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(52.dp)
                ) {
                    Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("接続", fontSize = 13.sp)
                }
            }
        }

        // 4. Optional Profile Save Row
        androidx.compose.animation.AnimatedVisibility(visible = showSaveNameRow) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = profileNameInput,
                    onValueChange = { profileNameInput = it },
                    label = { Text("プロファイル名 (例: 自宅LAN / Tailscale)", fontSize = 11.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = ActiveGreen,
                        unfocusedBorderColor = Color(0xFF374151),
                        focusedLabelColor = ActiveGreen,
                        unfocusedLabelColor = TextMuted
                    ),
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        onSaveProfile(profileNameInput)
                        profileNameInput = ""
                        showSaveNameRow = false
                    },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Color(0xFF064E3B),
                        contentColor = Color(0xFFA7F3D0)
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("保存", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // 5. Optional Token Input Row
        androidx.compose.animation.AnimatedVisibility(visible = showTokenField || tokenText.isNotEmpty()) {
            OutlinedTextField(
                value = tokenText,
                onValueChange = onTokenChange,
                label = { Text("認証トークン (Mac側 --token 指定時)", fontSize = 11.sp) },
                singleLine = true,
                visualTransformation = if (revealToken) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(onClick = { revealToken = !revealToken }) {
                        Icon(
                            imageVector = if (revealToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "トークン表示切替",
                            tint = TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    focusedBorderColor = AccentBlue,
                    unfocusedBorderColor = Color(0xFF374151),
                    focusedLabelColor = AccentBlue,
                    unfocusedLabelColor = TextMuted
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
