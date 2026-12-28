package com.example.auto

import androidx.car.app.connection.CarConnection
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.HudCard
import com.example.R
import com.example.StatusPill
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextSecondary

/**
 * Displays live Android Auto / Automotive OS projection status observed from the real
 * Jetpack [CarConnection] API with zero simulated states.
 */
@Composable
fun AndroidAutoStatusCard(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var connectionType by remember { mutableIntStateOf(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }

    DisposableEffect(context, lifecycleOwner) {
        val observer = Observer<Int> { type ->
            connectionType = type
        }
        val liveData = runCatching { CarConnection(context).type }.getOrNull()
        liveData?.observe(lifecycleOwner, observer)
        onDispose {
            liveData?.removeObserver(observer)
        }
    }

    val ui = AndroidAutoConnectionMapper.map(connectionType)
    val accent = if (ui.isConnected) SignalEmerald else ElectricCyan

    HudCard(
        title = stringResource(R.string.auto_card_title),
        icon = Icons.Default.DirectionsCar,
        iconContentDescription = stringResource(R.string.auto_card_icon_cd),
        accentColor = accent,
        modifier = modifier.testTag("android_auto_status_card"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(ui.descriptionResId),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            StatusPill(
                label = ui.badgeLabel,
                color = accent,
            )
        }
        Text(
            text = stringResource(R.string.auto_category_note),
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
    }
}
