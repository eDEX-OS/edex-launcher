package de.mm20.launcher2.ui.component.preferences

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import de.mm20.launcher2.ui.R

@Composable
fun SwitchPreference(
    title: String,
    @DrawableRes icon: Int? = null,
    iconPadding: Boolean = icon != null,
    summary: String? = null,
    value: Boolean,
    onValueChanged: (Boolean) -> Unit,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceBright,
) {
    // One focus stop: the whole row is the switch (role + on/off state announced); the Switch is visual only.
    PreferenceLayout(
        title = { Text(text = title) },
        summary = summary?.let { { Text(text = it) } },
        icon = if (iconPadding) {
            {
                if (icon != null) {
                    Icon(
                        painter = painterResource(icon),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        } else null,
        interaction = Modifier.toggleable(
            value = value,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onValueChanged,
        ),
        enabled = enabled,
        controls = {
            Switch(
                enabled = enabled, checked = value, onCheckedChange = null,
                thumbContent = {
                    Icon(
                        painterResource(if (value) R.drawable.check_20px else R.drawable.close_20px),
                        modifier = Modifier.size(SwitchDefaults.IconSize),
                        contentDescription = null,
                    )
                }
            )
        },
        containerColor = containerColor,
    )
}