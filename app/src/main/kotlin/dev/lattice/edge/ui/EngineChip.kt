package dev.lattice.edge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.lattice.edge.ui.theme.ChipShape
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.Halo
import dev.lattice.edge.ui.theme.bevel
import dev.lattice.edge.ui.theme.color
import dev.lattice.edge.ui.theme.halo

/** Engine badge / status chip: JetBrains Mono label on a bevelled pill with the engine's halo. */
@Composable
fun EngineChip(label: String, halo: Halo, modifier: Modifier = Modifier) {
    Text(
        label,
        style = CodeStyle,
        color = halo.color(),
        modifier = modifier
            .padding(start = 6.dp, top = 4.dp, bottom = 2.dp)
            .halo(halo, ChipShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, ChipShape)
            .bevel()
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
