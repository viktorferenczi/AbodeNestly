package com.abodenestly.core.auth

import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.abodenestly.ui.LocalTokens

/** The bottom tab bar (DESIGN A6, X7): a module tab shows only while its flag is on, Home always. Tags are `tab.<key>`. */
@Composable
fun TabBar(household: LandingHousehold?, selected: AppTab, onSelect: (AppTab) -> Unit, modifier: Modifier = Modifier) {
    NavigationBar(modifier = modifier, containerColor = LocalTokens.current.surface) {
        Landing.visibleTabs(household).forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = {},
                label = { Text(tab.key.replaceFirstChar { it.uppercase() }) },
                modifier = Modifier.testTag("tab.${tab.key}"),
            )
        }
    }
}
