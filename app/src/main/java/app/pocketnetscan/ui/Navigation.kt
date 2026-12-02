package app.pocketnetscan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One entry of the main navigation. */
class NavEntry(val label: String, val icon: ImageVector)

/**
 * Bottom navigation for portrait. Unlike the Material NavigationBar, every item gets exactly its
 * share of the width and the selection pill never gets wider than the item, so six tabs fit even
 * on 320 dp screens. Labels shrink to fit instead of being cut off ("Werkzeuge").
 */
@Composable
fun BottomNav(entries: List<NavEntry>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().background(C.card).padding(horizontal = 4.dp, vertical = 6.dp)) {
        entries.forEachIndexed { i, e ->
            NavItem(e, i == selected, { onSelect(i) }, Modifier.weight(1f))
        }
    }
}

/** Navigation rail for landscape: a scrollable column, so all tabs stay reachable on low screens. */
@Composable
fun SideNav(entries: List<NavEntry>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxHeight().width(84.dp).background(C.card).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        entries.forEachIndexed { i, e -> NavItem(e, i == selected, { onSelect(i) }, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun NavItem(e: NavEntry, active: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val color = if (active) C.accent else C.dim
    BoxWithConstraints(modifier
        .clip(RoundedCornerShape(12.dp))
        .selectable(active, onClick = onClick, role = Role.Tab)
        .padding(horizontal = 2.dp, vertical = 2.dp), contentAlignment = Alignment.Center) {
        // pill behind the icon: 56 dp like Material, narrower when the item is narrow
        val width = maxWidth
        val pill = (width - 4.dp).coerceIn(32.dp, 56.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier
                .width(pill).height(30.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(if (active) C.accent.copy(alpha = 0.15f) else C.card), contentAlignment = Alignment.Center) {
                Icon(e.icon, null, tint = color, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.height(2.dp))
            FitText(e.label, Modifier.widthIn(max = width), color = color, fontSize = 11.sp, minScale = 0.6f)
        }
    }
}
