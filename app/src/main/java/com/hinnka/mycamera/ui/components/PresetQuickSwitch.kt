package com.hinnka.mycamera.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.PRESET_QUICK_SLOT_COUNT
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.ui.theme.AccentColor

/**
 * 主界面预设快切：一排固定槽位，点按应用预设，长按换绑。
 *
 * 槽位只保存预设 id，不复制预设对象，因此预设内容被修改后槽位自动跟随最新版本。
 * 没有绑定预设的槽位显示为加号，点按即可选择要绑定的预设。
 */
@Composable
internal fun PresetQuickSwitch(
    presets: List<CameraPreset>,
    slotPresetIds: List<String?>?,
    activePresetId: String?,
    activePresetModified: Boolean,
    onApplyPreset: (CameraPreset) -> Unit,
    onBindSlot: (slotIndex: Int, presetId: String?) -> Unit,
    onManagePresets: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val presetsById = remember(presets) { presets.associateBy { it.id } }
    val slots = remember(slotPresetIds) {
        List(PRESET_QUICK_SLOT_COUNT) { index -> slotPresetIds.orEmpty().getOrNull(index) }
    }
    Row(
        modifier = modifier.padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        slots.forEachIndexed { index, presetId ->
            val preset = presetId?.let(presetsById::get)
            // weight 必须在 RowScope 上创建，key 会丢失作用域接收者。
            val slotModifier = Modifier.weight(1f)
            key(index) {
                PresetQuickSlot(
                    slotIndex = index,
                    preset = preset,
                    presets = presets,
                    selected = preset != null && preset.id == activePresetId,
                    modified = preset != null && preset.id == activePresetId && activePresetModified,
                    enabled = enabled,
                    onApplyPreset = onApplyPreset,
                    onBindSlot = onBindSlot,
                    onManagePresets = onManagePresets,
                    modifier = slotModifier,
                )
            }
        }
    }
}

@Composable
private fun PresetQuickSlot(
    slotIndex: Int,
    preset: CameraPreset?,
    presets: List<CameraPreset>,
    selected: Boolean,
    modified: Boolean,
    enabled: Boolean,
    onApplyPreset: (CameraPreset) -> Unit,
    onBindSlot: (slotIndex: Int, presetId: String?) -> Unit,
    onManagePresets: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(10.dp)
    val displayName = preset?.let { presetDisplayName(it) }
    val emptyLabel = stringResource(R.string.preset_quick_slot_empty)
    val contentColor = if (selected) AccentColor else Color.White.copy(alpha = 0.88f)
    val backgroundColor by animateColorAsState(
        if (selected) AccentColor.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.32f),
        label = "presetQuickSlotBackground",
    )
    val borderColor by animateColorAsState(
        if (selected) AccentColor.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.14f),
        label = "presetQuickSlotBorder",
    )
    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .clip(shape)
                .background(backgroundColor)
                .border(1.dp, borderColor, shape)
                .combinedClickable(
                    enabled = enabled,
                    onClick = {
                        if (preset != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onApplyPreset(preset)
                        } else {
                            menuExpanded = true
                        }
                    },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuExpanded = true
                    },
                )
                .semantics { contentDescription = displayName ?: emptyLabel }
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (displayName == null) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = 0.7f),
                    modifier = Modifier.size(14.dp),
                )
            } else {
                Text(
                    text = if (modified) "$displayName*" else displayName,
                    color = contentColor,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
            presets.forEach { candidate ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = presetDisplayName(candidate),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onBindSlot(slotIndex, candidate.id)
                    },
                )
            }
            if (preset != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.preset_quick_slot_clear)) },
                    onClick = {
                        menuExpanded = false
                        onBindSlot(slotIndex, null)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.preset_quick_slot_manage)) },
                onClick = {
                    menuExpanded = false
                    onManagePresets()
                },
            )
        }
    }
}
