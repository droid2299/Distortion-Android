package com.music.spotui.ui.screens

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.extensions.API_VERSION
import app.myspoti.extensions.Catalog
import app.myspoti.extensions.Ranking
import app.myspoti.extensions.Rating
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.Registry
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppMuted

internal fun installedRoute(id: String) = "${Routes.Extension.route}/${Uri.encode(id)}"
internal fun storeRoute(id: String) = "${Routes.ExtensionEntry.route}/${Uri.encode(id)}"

/** A store row's page: the installed extension's own page when that id is installed (whatever its source), else the store's page. */
internal fun rowRoute(id: String, installed: Boolean) = if (installed) installedRoute(id) else storeRoute(id)

/** "★ 4.2 · 35 votes" (a Bayesian score: see [Ranking]); greyed when hidden behind "Show all". */
@Composable
internal fun RatingLine(rating: Rating?, hidden: Boolean = false) {
    val text = if (rating == null || rating.votes == 0) stringResource(R.string.extension_rating_none)
        else stringResource(R.string.extension_rating, "%.1f".format(Ranking.stars(rating)), rating.votes)
    Text(text, color = if (hidden) Warning else AppMuted, fontSize = 11.sp, maxLines = 1)
}

@Composable
internal fun incompatibleLine(e: Catalog.Entry): String =
    if (e.apiVersion > API_VERSION) stringResource(R.string.extensions_requires_api, e.apiVersion)
    else stringResource(R.string.extensions_requires, e.minAppVersion.orEmpty())

/** "Incompatible with X (installed)": the entry, or an installed extension, lists the other in conflictsWith or replaces. */
@Composable
internal fun incompatibleWith(e: Catalog.Entry, registry: Registry): String? {
    val other = registry.extensions.firstOrNull { i ->
        i.id != e.id && (i.id in e.conflictsWith || i.id in e.replaces || Extensions.manifest(i.id)?.conflictsWith?.contains(e.id) == true)
    } ?: return null
    return stringResource(if (other.id in e.replaces) R.string.ext_clash_replaces else R.string.ext_clash_conflict, other.name)
}

/** The user guide to extensions (kinds, installing, troubleshooting), in the browser. */
@Composable
internal fun GuideLink(modifier: Modifier = Modifier, label: @Composable (String) -> Unit) {
    val uriHandler = LocalUriHandler.current
    Box(modifier.clip(RoundedCornerShape(8.dp)).clickable { runCatching { uriHandler.openUri("https://github.com/droid2299/Distortion-Android/blob/main/docs/extensions/GUIDE.md") } }.padding(vertical = 6.dp)) {
        label(stringResource(R.string.extensions_guide))
    }
}
