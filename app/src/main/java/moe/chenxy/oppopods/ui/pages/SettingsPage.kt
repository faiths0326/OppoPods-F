package moe.chenxy.oppopods.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.chenxy.oppopods.R
import moe.chenxy.oppopods.config.ConfigManager
import moe.chenxy.oppopods.ui.AppLocale
import moe.chenxy.oppopods.ui.components.AppearanceCard
import moe.chenxy.oppopods.ui.components.AppearanceAction
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.SwitchPreference
import moe.chenxy.oppopods.ui.components.AppearanceDropdown

@Composable
fun SettingsPage(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    appLanguage: MutableState<Int> = mutableStateOf(AppLocale.SYSTEM),
    onAppLanguageChange: (Int) -> Unit = {},
    onOpenConnectionPopup: () -> Unit = {},
    onOpenFocusNotification: () -> Unit = {},
    showConnectionBatteryIsland: Boolean = true,
    onShowConnectionBatteryIslandChange: (Boolean) -> Unit = {},
    temporaryBatteryIslandDurationSeconds: Int = ConfigManager.DEFAULT_TEMPORARY_BATTERY_ISLAND_DURATION_SECONDS,
    onTemporaryBatteryIslandDurationChange: (Int) -> Unit = {},
    onOpenTheme: () -> Unit = {},
    onOpenDeviceInterconnection: () -> Unit = {},
    onOpenBehavior: () -> Unit = {},
    onOpenMiscellaneous: () -> Unit = {},
    onOpenLeAudio: () -> Unit = {},
    onOpenAbout: () -> Unit = {}
) {
    val languageOptions = listOf(
        stringResource(R.string.language_system),
        stringResource(R.string.language_chinese),
        stringResource(R.string.language_english),
    )
    val durationOptions = ConfigManager.TEMPORARY_BATTERY_ISLAND_DURATION_OPTIONS
    val durationLabels = durationOptions.map {
        stringResource(R.string.temporary_battery_island_duration_seconds, it)
    }
    val selectedDurationIndex = durationOptions.indexOf(
        ConfigManager.normalizeTemporaryBatteryIslandDuration(temporaryBatteryIslandDurationSeconds),
    )
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 12.dp,
            start = 16.dp,
            end = 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SmallTitle(text = stringResource(R.string.earphones))
            AppearanceCard {
                AppearanceAction(title = stringResource(R.string.connection_popup_settings), onClick = onOpenConnectionPopup)
                AppearanceAction(title = stringResource(R.string.focus_notification), onClick = onOpenFocusNotification)
                SwitchPreference(
                    title = stringResource(R.string.show_connection_battery_island),
                    summary = stringResource(R.string.show_connection_battery_island_summary),
                    checked = showConnectionBatteryIsland,
                    onCheckedChange = onShowConnectionBatteryIslandChange,
                )
                AppearanceDropdown(
                    title = stringResource(R.string.temporary_battery_island_duration),
                    items = durationLabels,
                    selectedIndex = selectedDurationIndex,
                    onSelectedIndexChange = { onTemporaryBatteryIslandDurationChange(durationOptions[it]) },
                    enabled = showConnectionBatteryIsland,
                )
                AppearanceAction(
                    title = stringResource(R.string.le_audio_title),
                    onClick = onOpenLeAudio,
                )
                AppearanceAction(
                    title = stringResource(R.string.settings_device_interconnection),
                    onClick = onOpenDeviceInterconnection,
                )
                AppearanceAction(title = stringResource(R.string.settings_behavior), onClick = onOpenBehavior)
            }
        }
        item {
            SmallTitle(text = stringResource(R.string.module))
            AppearanceCard {
                AppearanceAction(title = stringResource(R.string.settings_miscellaneous), onClick = onOpenMiscellaneous)
                AppearanceAction(
                    title = stringResource(R.string.theme_title),
                    onClick = onOpenTheme,
                )
                AppearanceDropdown(
                    title = stringResource(R.string.language),
                    items = languageOptions,
                    selectedIndex = appLanguage.value.coerceIn(languageOptions.indices),
                    onSelectedIndexChange = onAppLanguageChange,
                )
                AppearanceAction(title = stringResource(R.string.about), onClick = onOpenAbout)
            }
        }
    }
}
