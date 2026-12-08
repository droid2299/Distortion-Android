package com.music.spotui.ui.immersive.pages

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.GuestSession
import com.music.spotui.data.ai.ListeningPersona
import com.music.spotui.data.ai.WrappedEngine
import com.music.spotui.data.ai.WrappedPeriod
import com.music.spotui.data.ai.WrappedRankItem
import com.music.spotui.data.ai.WrappedReport
import com.music.spotui.data.api.SpotifyPlaylistDraft
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.GuestListening
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.ui.components.WrappedShareCard
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.look.MeshGradientBackground
import com.music.spotui.ui.look.MeshPalette
import com.music.spotui.ui.navigation.localPlaylistRoute
import com.music.spotui.ui.navigation.playlistRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.TextStyle
import java.util.Locale

private const val WRAPPED_SLIDE_COUNT = 7

@Composable
internal fun ImmersiveWrappedScreen(
    navController: NavController,
    isGuest: Boolean = GuestSession.active,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var period by rememberSaveable { mutableStateOf(WrappedPeriod.MONTH) }
    var busy by remember { mutableStateOf(false) }

    val report by produceState<WrappedReport?>(null, period, isGuest) {
        value = null
        value = withContext(Dispatchers.Default) {
            WrappedEngine.computeForContext(context, period, isGuest)
        }
    }

    ImmersiveWrappedContent(
        report = report,
        period = period,
        busy = busy,
        onSelectPeriod = { period = it },
        onClose = { navController.popBackStack() },
        onPlayTrack = { track ->
            scope.launch {
                val ok = playWrappedTrack(context, track, isGuest)
                if (!ok) {
                    Toast.makeText(context, R.string.wrapped_save_failed, Toast.LENGTH_SHORT).show()
                }
            }
        },
        onShare = { r ->
            if (busy) return@ImmersiveWrappedContent
            busy = true
            scope.launch {
                try {
                    val ok = WrappedShareCard.share(context, r, context.getString(R.string.wrapped_title))
                    if (!ok) Toast.makeText(context, R.string.wrapped_share_failed, Toast.LENGTH_SHORT).show()
                } finally {
                    busy = false
                }
            }
        },
        onSavePlaylist = { r ->
            if (busy) return@ImmersiveWrappedContent
            busy = true
            scope.launch {
                try {
                    val title = "Distortion Wrapped · ${r.period.displayLabel}"
                    if (!isGuest) {
                        val ids = r.topTracks.map { it.spotifyTrackId }.filter { it.isNotBlank() }.distinct()
                        val uri = if (ids.isNotEmpty()) runCatching { SpotifyPlaylistDraft().save(title, ids, makePrivate = true) }.getOrNull() else null
                        if (uri != null) {
                            navController.navigate(playlistRoute(uri.substringAfterLast(':'), title))
                            return@launch
                        }
                    }
                    val localId = saveWrappedAsLocalPlaylist(context, title, r.topTracks)
                    if (localId != null) {
                        Toast.makeText(context, R.string.wrapped_saved_local, Toast.LENGTH_SHORT).show()
                        navController.navigate(localPlaylistRoute(localId))
                    } else {
                        Toast.makeText(context, R.string.wrapped_save_failed, Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    busy = false
                }
            }
        },
    )
}

@Composable
internal fun ImmersiveWrappedContent(
    report: WrappedReport?,
    period: WrappedPeriod,
    busy: Boolean,
    onSelectPeriod: (WrappedPeriod) -> Unit,
    onClose: () -> Unit,
    onPlayTrack: (WrappedRankItem) -> Unit,
    onShare: (WrappedReport) -> Unit,
    onSavePlaylist: (WrappedReport) -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { WRAPPED_SLIDE_COUNT })
    val scope = rememberCoroutineScope()
    val slidePalette = remember(report?.aura, pagerState.currentPage) {
        val base = report?.aura?.colors?.map { Color(it) } ?: listOf(
            Color(0xFF3A1C71), Color(0xFFD76D77), Color(0xFF2B5876), Color(0xFFFFAF7B),
        )
        // Gently rotate palette per slide so every swipe feels fresh while staying cohesive.
        val shift = pagerState.currentPage % base.size
        MeshPalette(base.drop(shift) + base.take(shift))
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0E0E13))) {
        MeshGradientBackground(
            palette = slidePalette,
            trackKey = "${period.name}:${pagerState.currentPage}",
            modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.36f)))

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Segmented story progress bars + period switcher + close button.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                repeat(WRAPPED_SLIDE_COUNT) { idx ->
                    val fill by animateFloatAsState(
                        targetValue = when {
                            report == null || report.totalListens == 0 -> if (idx == 0) 1f else 0f
                            idx <= pagerState.currentPage -> 1f
                            else -> 0f
                        },
                        animationSpec = tween(250),
                        label = "storyBar",
                    )
                    Box(
                        Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.25f)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(fill)
                                .background(Color.White),
                        )
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                    WrappedPeriod.entries.forEach { candidate ->
                        val selected = candidate == period
                        Surface(
                            onClick = {
                                onSelectPeriod(candidate)
                                scope.launch { pagerState.scrollToPage(0) }
                            },
                            shape = CircleShape,
                            color = if (selected) Color.White else Color.White.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = candidate.shortLabel,
                                color = if (selected) Color.Black else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.bottom_actions_close), tint = Color.White)
                }
            }

            when {
                report == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White)
                }
                report.totalListens == 0 -> WrappedEmptySlide(Modifier.fillMaxSize())
                else -> {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    ) { page ->
                        when (page) {
                            0 -> WrappedIntroSlide(report)
                            1 -> WrappedTopArtistSlide(report)
                            2 -> WrappedTopTracksSlide(report, onPlayTrack)
                            3 -> WrappedClockSlide(report)
                            4 -> WrappedAuraSlide(report)
                            5 -> WrappedPersonaSlide(report)
                            else -> WrappedSummarySlide(report, busy, { onShare(report) }, { onSavePlaylist(report) })
                        }
                    }

                    // Bottom tap controls + privacy footer.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.wrapped_private_footer),
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 12.sp,
                        )
                        if (pagerState.currentPage < WRAPPED_SLIDE_COUNT - 1) {
                            Surface(
                                onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } },
                                shape = CircleShape,
                                color = Color.White.copy(alpha = 0.2f),
                            ) {
                                Text(
                                    text = "${pagerState.currentPage + 1} / $WRAPPED_SLIDE_COUNT →",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WrappedEmptySlide(modifier: Modifier = Modifier) {
    Column(
        modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.wrapped_empty_title),
            color = Color.White,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.wrapped_empty_body),
            color = Color.White.copy(alpha = 0.82f),
            fontSize = 16.sp,
            lineHeight = 23.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun WrappedIntroSlide(report: WrappedReport) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker("${stringResource(R.string.wrapped_slide_intro_kicker)} · ${report.period.displayLabel.uppercase()}")
        Spacer(Modifier.height(14.dp))
        Text(
            text = "${report.totalMinutes}",
            color = Color.White,
            fontSize = 72.sp,
            lineHeight = 76.sp,
            fontWeight = FontWeight.ExtraBold,
        )
        Text(
            text = stringResource(R.string.wrapped_slide_minutes_label),
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(28.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            StatPill("${report.totalListens}", "Plays", Modifier.weight(1f))
            StatPill("${report.uniqueArtists}", "Artists", Modifier.weight(1f))
            StatPill("${report.activeDays}", "Days", Modifier.weight(1f))
        }
        if (report.longestDayStreak >= 2) {
            Spacer(Modifier.height(16.dp))
            GlassInfoChip(Icons.Rounded.LocalFireDepartment, "${report.longestDayStreak}-day listening streak")
        }
    }
}

@Composable
private fun WrappedTopArtistSlide(report: WrappedReport) {
    val artist = report.topArtists.firstOrNull()
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_top_artist_kicker))
        Spacer(Modifier.height(22.dp))
        ImmersiveCover(
            url = artist?.coverUri.orEmpty(),
            modifier = Modifier.size(220.dp),
            shape = CircleShape,
            border = false,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            text = artist?.name ?: "—",
            color = Color.White,
            fontSize = 36.sp,
            lineHeight = 42.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))
        if (artist != null) {
            Text(
                text = "${artist.count} plays · ${report.topArtistSharePercent}% of your listening",
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
            )
        }
        report.topArtistBestTrack?.let { best ->
            Spacer(Modifier.height(18.dp))
            GlassInfoChip(Icons.Rounded.Favorite, "Top track: $best")
        }
    }
}

@Composable
private fun WrappedTopTracksSlide(report: WrappedReport, onPlayTrack: (WrappedRankItem) -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_top_tracks_kicker))
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.wrapped_slide_top_tracks_title),
            color = Color.White,
            fontSize = 32.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(20.dp))
        report.topTracks.forEachIndexed { idx, track ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White.copy(alpha = 0.13f))
                    .immersiveClickable(onClick = { onPlayTrack(track) }, pressedScale = 0.98f)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${idx + 1}",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(28.dp),
                    textAlign = TextAlign.Center,
                )
                ImmersiveCover(track.coverUri, Modifier.size(48.dp), shape = Immersive.CoverSmall, border = false)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(track.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${track.subtitle} · ${track.count} plays",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.immersive_shell_play), tint = Color.White)
            }
        }
    }
}

@Composable
private fun WrappedClockSlide(report: WrappedReport) {
    val maxHour = report.hourlyMinutes.maxOrNull()?.coerceAtLeast(1L) ?: 1L
    val dayLabel = report.peakDayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_clock_kicker))
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.wrapped_slide_clock_title),
            color = Color.White,
            fontSize = 32.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Peak hour: ${WrappedEngine.formatHour(report.peakHour)} · Favorite day: $dayLabel",
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 16.sp,
        )
        Spacer(Modifier.height(28.dp))
        // 24-hour distribution chart.
        Row(
            Modifier
                .fillMaxWidth()
                .height(150.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color.White.copy(alpha = 0.12f))
                .padding(horizontal = 12.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            report.hourlyMinutes.forEachIndexed { hour, mins ->
                val frac = (mins.toFloat() / maxHour.toFloat()).coerceIn(0.06f, 1f)
                val isPeak = hour == report.peakHour
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(frac)
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(if (isPeak) Color.White else Color.White.copy(alpha = 0.42f)),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, start = 12.dp, end = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("12a", "6a", "12p", "6p", "11p").forEach { tick ->
                Text(tick, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(22.dp))
        val dayLetters = listOf("M", "T", "W", "T", "F", "S", "S")
        val maxDay = report.weekdayMinutes.maxOrNull()?.coerceAtLeast(1L) ?: 1L
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            report.weekdayMinutes.forEachIndexed { idx, mins ->
                val isPeakDay = idx == report.peakDayOfWeek.value - 1
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isPeakDay) Color.White else Color.White.copy(alpha = 0.14f))
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(dayLetters[idx], color = if (isPeakDay) Color.Black else Color.White, fontWeight = FontWeight.Bold)
                    Text(
                        "${mins}m",
                        color = if (isPeakDay) Color.Black.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.75f),
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun WrappedAuraSlide(report: WrappedReport) {
    val aura = report.aura
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_aura_kicker))
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier
                .size(180.dp)
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            MeshGradientBackground(
                palette = MeshPalette(aura.colors.map { Color(it) }),
                trackKey = aura.label,
                blurRadius = 32.dp,
                modifier = Modifier.fillMaxSize(),
            )
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
        }
        Spacer(Modifier.height(24.dp))
        Text(
            text = aura.label,
            color = Color.White,
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = aura.description,
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 16.sp,
            lineHeight = 23.sp,
            textAlign = TextAlign.Center,
        )
        if (aura.medianBpm != null || aura.avgEnergyPercent != null) {
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                aura.medianBpm?.let { StatPill("$it", "Median BPM", Modifier.weight(1f)) }
                aura.avgEnergyPercent?.let { StatPill("$it%", "Energy", Modifier.weight(1f)) }
                aura.majorSharePercent?.let { StatPill("$it%", "Major Key", Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun WrappedPersonaSlide(report: WrappedReport) {
    val icon: ImageVector = when (report.persona) {
        ListeningPersona.NIGHT_OWL -> Icons.Rounded.NightsStay
        ListeningPersona.EARLY_BIRD -> Icons.Rounded.WbSunny
        ListeningPersona.LOYAL_DEVOTEE -> Icons.Rounded.Favorite
        ListeningPersona.EXPLORER -> Icons.Rounded.Explore
        ListeningPersona.MARATHONER -> Icons.Rounded.Timer
        ListeningPersona.RHYTHM_ARCHITECT -> Icons.Rounded.Schedule
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_persona_kicker))
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = report.persona.title,
            color = Color.White,
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = report.personaSummary,
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 17.sp,
            lineHeight = 24.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        val streakArtist = report.longestArtistStreakName
        if (!streakArtist.isNullOrBlank() && report.longestArtistStreakCount >= 2) {
            GlassInfoChip(
                Icons.Rounded.LocalFireDepartment,
                "Longest streak: ${report.longestArtistStreakCount}× in a row of $streakArtist",
            )
            Spacer(Modifier.height(10.dp))
        }
        GlassInfoChip(Icons.Rounded.Timer, "Avg session: ${report.avgSessionMinutes} min")
    }
}

@Composable
private fun WrappedSummarySlide(
    report: WrappedReport,
    busy: Boolean,
    onShare: () -> Unit,
    onSavePlaylist: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        SlideKicker(stringResource(R.string.wrapped_slide_summary_kicker))
        Spacer(Modifier.height(12.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(Color.White.copy(alpha = 0.14f))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ImmersiveCover(
                    url = report.topArtists.firstOrNull()?.coverUri.orEmpty(),
                    modifier = Modifier.size(64.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = false,
                )
                Column(Modifier.weight(1f)) {
                    Text("${report.totalMinutes} minutes", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("${report.persona.title} · ${report.aura.label}", color = Color.White.copy(alpha = 0.82f), fontSize = 14.sp)
                }
            }
            if (report.topArtists.isNotEmpty()) {
                Text("TOP ARTISTS", color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(
                    report.topArtists.take(3).mapIndexed { i, a -> "${i + 1}. ${a.name}" }.joinToString("  ·  "),
                    color = Color.White,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (report.topTracks.isNotEmpty()) {
                Text("TOP TRACKS", color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                report.topTracks.take(3).forEachIndexed { i, t ->
                    Text("${i + 1}. ${t.name} — ${t.subtitle}", color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onShare,
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
            shape = CircleShape,
            contentPadding = PaddingValues(vertical = 14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.Share, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.wrapped_share_card), fontWeight = FontWeight.SemiBold)
        }
        if (report.topTracks.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onSavePlaylist,
                enabled = !busy,
                shape = CircleShape,
                contentPadding = PaddingValues(vertical = 14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.PlaylistAdd, contentDescription = null, tint = Color.White)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.wrapped_save_playlist), color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SlideKicker(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.72f),
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.4.sp,
    )
}

@Composable
private fun StatPill(value: String, label: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.14f))
            .padding(vertical = 14.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Color.White.copy(alpha = 0.78f), fontSize = 12.sp)
    }
}

@Composable
private fun GlassInfoChip(icon: ImageVector, text: String) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.16f))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

private suspend fun playWrappedTrack(
    context: android.content.Context,
    track: WrappedRankItem,
    isGuest: Boolean,
): Boolean {
    if (track.key.startsWith("local:")) {
        val id = track.key.removePrefix("local:").toLongOrNull()
        val found = withContext(Dispatchers.IO) {
            GuestListening.recent.value.firstOrNull { it.id == id }
                ?: if (LocalMusic.hasPermission(context)) runCatching { LocalMusic.tracks(context).firstOrNull { it.id == id } }.getOrNull() else null
        }
        if (found != null && found.uri.scheme != ExtensionAudio.SCHEME) {
            withContext(Dispatchers.Main) { LocalPlayer.play(listOf(found), 0, context = track.name) }
            return true
        }
    }
    if (track.spotifyTrackId.isNotBlank()) {
        val song = SongsModel(
            id = track.key.hashCode(),
            title = track.name,
            album = "",
            singer = track.subtitle,
            coverUri = track.coverUri,
            url = "spotify:track:${track.spotifyTrackId}",
            spotifyTrackId = track.spotifyTrackId,
        )
        return if (!isGuest) {
            withContext(Dispatchers.Main) { SongPlayer.playSong(song.url, context, songs = listOf(song), alone = true) }
            true
        } else {
            ExtensionAudio.playList(listOf(song), song, track.name, false)
        }
    }
    return false
}

private suspend fun saveWrappedAsLocalPlaylist(
    context: android.content.Context,
    title: String,
    tracks: List<WrappedRankItem>,
): String? {
    val locals = withContext(Dispatchers.IO) {
        val byId = LinkedHashMap<Long, com.music.spotui.data.local.LocalTrack>()
        GuestListening.recent.value.forEach { byId[it.id] = it }
        runCatching { OfflineStore.list().map(OfflineStore::toLocalTrack) }.getOrDefault(emptyList()).forEach { byId[it.id] = it }
        if (LocalMusic.hasPermission(context)) {
            runCatching { LocalMusic.tracks(context) }.getOrDefault(emptyList()).forEach { byId[it.id] = it }
        }
        tracks.mapNotNull { t ->
            val fromId = if (t.key.startsWith("local:")) t.key.removePrefix("local:").toLongOrNull()?.let { byId[it] } else null
            fromId ?: t.spotifyTrackId.takeIf { it.isNotBlank() }?.let { id ->
                ExtensionAudio.localTrack(
                    SongsModel(0, t.name, "", t.subtitle, t.coverUri, "spotify:track:$id", id),
                )
            }
        }
    }
    if (locals.isEmpty()) return null
    return withContext(Dispatchers.Main) {
        val created = LocalPlaylists.create(title)
        locals.forEach { LocalPlaylists.add(created.id, it) }
        created.id
    }
}
