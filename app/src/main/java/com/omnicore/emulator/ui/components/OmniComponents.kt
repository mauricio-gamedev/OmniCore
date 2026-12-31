package com.omnicore.emulator.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omnicore.emulator.ui.theme.OmniBlack
import com.omnicore.emulator.ui.theme.OmniSurface
import com.omnicore.emulator.ui.theme.OmniTextFaint
import com.omnicore.emulator.ui.theme.OmniTextSoft

/**
 * Shared Alpha 10 building blocks: every core gets a full-screen
 * settings page (never a squeezed dialog) with the same section
 * order — Preset, Gráficos, Sistema/Áudio, Controles touch,
 * Analógico, Extras — and the same controls.
 */
/** Shared tab labels for the four system settings screens. */
val SystemSettingsTabs = listOf("Visão geral", "Imagem", "Sistema", "Controles")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPage(
    title: String,
    subtitle: String,
    accent: Color,
    badge: String,
    onBack: () -> Unit,
    userScrollEnabled: Boolean = true,
    tabs: List<String>? = null,
    selectedTab: Int = 0,
    onTabSelected: ((Int) -> Unit)? = null,
    content: LazyListScope.() -> Unit
) {
    BackHandler(onBack = onBack)
    Scaffold(
        containerColor = OmniBlack,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = OmniBlack),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Text("←", style = MaterialTheme.typography.titleLarge, color = accent)
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(15.dp))
                                .background(accent.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                badge,
                                color = accent,
                                fontWeight = FontWeight.Black,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                        Column {
                            Text(title, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
                            Text(subtitle, color = OmniTextSoft, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (!tabs.isNullOrEmpty() && onTabSelected != null) {
                SettingsTabBar(
                    tabs = tabs,
                    selectedIndex = selectedTab.coerceIn(0, tabs.lastIndex),
                    accent = accent,
                    onSelect = onTabSelected
                )
            }
            key(selectedTab) {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    userScrollEnabled = userScrollEnabled,
                    content = content
                )
            }
        }
    }
}

/**
 * Material 3 Expressive AMOLED tab selector using the system's accent color.
 * Selection stays in local remembered state (no persistence key).
 */
@Composable
fun SettingsTabBar(
    tabs: List<String>,
    selectedIndex: Int,
    accent: Color,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(OmniSurface)
            .horizontalScroll(rememberScrollState())
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Surface(
                onClick = { onSelect(index) },
                shape = RoundedCornerShape(18.dp),
                color = if (selected) accent.copy(alpha = 0.22f) else Color.Transparent
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (selected) accent else OmniTextSoft,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Black else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** One settings section card with an expressive accent title. */
@Composable
fun SettingsSection(
    title: String,
    accent: Color,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = OmniSurface),
        shape = RoundedCornerShape(26.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(width = 5.dp, height = 22.dp).clip(RoundedCornerShape(3.dp)).background(accent))
                Text(title, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
            }
            if (subtitle != null) {
                Text(subtitle, color = OmniTextSoft, style = MaterialTheme.typography.bodySmall)
            }
            content()
        }
    }
}

/**
 * Expandable settings section card using local remembered state only
 * (no persistence key).
 */
@Composable
fun CollapsibleSettingsSection(
    title: String,
    accent: Color,
    subtitle: String? = null,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = OmniSurface),
        shape = RoundedCornerShape(26.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(Modifier.size(width = 5.dp, height = 22.dp).clip(RoundedCornerShape(3.dp)).background(accent))
                    Column {
                        Text(title, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
                        if (subtitle != null && !expanded) {
                            Text(subtitle, color = OmniTextSoft, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text(
                    if (expanded) "▴" else "▾",
                    color = accent,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            if (expanded) {
                if (subtitle != null) {
                    Text(subtitle, color = OmniTextSoft, style = MaterialTheme.typography.bodySmall)
                }
                content()
            }
        }
    }
}

@Composable
fun SectionNote(text: String) {
    Text(text, color = OmniTextSoft, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun ChoiceRow(
    title: String,
    options: List<String>,
    selected: Int,
    accent: Color,
    enabled: List<Boolean>? = null,
    onSelect: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(options.indices.toList()) { index ->
                FilterChip(
                    selected = selected == index,
                    enabled = enabled?.getOrNull(index) ?: true,
                    onClick = { onSelect(index) },
                    label = { Text(options[index]) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = accent.copy(alpha = 0.24f),
                        selectedLabelColor = accent
                    )
                )
            }
        }
    }
}

@Composable
fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    accent: Color,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = OmniTextSoft, style = MaterialTheme.typography.bodySmall)
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = accent.copy(alpha = 0.45f),
                checkedThumbColor = accent,
                checkedBorderColor = accent
            )
        )
    }
}

/** Single percent control for every core: slider instead of −/+ chips. */
@Composable
fun PercentSlider(
    title: String,
    value: Int,
    min: Int,
    max: Int,
    step: Int,
    accent: Color,
    onChange: (Int) -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text("$value%", color = accent, fontWeight = FontWeight.Black)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { raw ->
                val snapped = (Math.round(raw / step) * step).coerceIn(min, max)
                if (snapped != value) onChange(snapped)
            },
            valueRange = min.toFloat()..max.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = OmniTextFaint.copy(alpha = 0.35f)
            )
        )
    }
}
