package com.example.ui.screens

import android.os.Build
import android.util.Log
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import com.example.model.Channel
import com.example.ui.viewmodel.EpgUiState
import kotlinx.coroutines.delay
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

@UnstableApi
private fun disableSSLCertificateChecking() {
    try {
        val trustAllCerts = arrayOf<TrustManager>(object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            override fun checkClientTrusted(certs: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(certs: Array<X509Certificate>, authType: String) {}
        })

        val sc = SSLContext.getInstance("SSL")
        sc.init(null, trustAllCerts, SecureRandom())
        HttpsURLConnection.setDefaultSSLSocketFactory(sc.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier { _, _ -> true }
    } catch (e: Exception) {
        Log.e("IPTV_PLAYER", "Error bypassing SSL certificate check", e)
    }
}

@UnstableApi
private fun buildMediaItem(url: String, liveConfiguration: MediaItem.LiveConfiguration): MediaItem {
    return MediaItem.Builder()
        .setUri(url)
        .setLiveConfiguration(liveConfiguration)
        .build()
}

// Function to get current and next program from the EPG Argentina source
fun getProgramsForChannelLocal(channel: Channel, epgMap: Map<String, List<com.example.ui.viewmodel.EpgProgram>>): List<com.example.ui.viewmodel.EpgProgram> {
    val cleanName = channel.name.lowercase(Locale.getDefault()).trim()
    val exactMatch = epgMap[cleanName]
    if (exactMatch != null) return exactMatch
    for (entry in epgMap) {
        val epgKey = entry.key
        val progs = entry.value
        if (cleanName.contains(epgKey) || epgKey.contains(cleanName)) return progs
    }
    return java.util.ArrayList<com.example.ui.viewmodel.EpgProgram>()
}

fun getCurrentAndNextProgramLocal(programs: List<com.example.ui.viewmodel.EpgProgram>): Pair<com.example.ui.viewmodel.EpgProgram?, com.example.ui.viewmodel.EpgProgram?> {
    val now = Date()
    var current: com.example.ui.viewmodel.EpgProgram? = null
    var next: com.example.ui.viewmodel.EpgProgram? = null
    for (i in programs.indices) {
        val prog = programs[i]
        val start = prog.startDateRaw ?: continue
        val stop = prog.stopDateRaw ?: continue
        if (now.time >= start.time && now.time <= stop.time) {
            current = prog
            if (i + 1 < programs.size) next = programs[i + 1]
            break
        }
    }
    return Pair(current, next)
}

@OptIn(UnstableApi::class)
@Composable
fun TvPlayerScreen(
    channel: Channel,
    allChannels: List<Channel>,
    epgState: EpgUiState,
    onChannelSelected: (Channel) -> Unit,
    onClosePlayer: () -> Unit
) {
    val context = LocalContext.current

    // GIF Decoder configuration for Coil
    val imageLoader = remember {
        ImageLoader.Builder(context)
            .components {
                if (Build.VERSION.SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .build()
    }

    val scope = rememberCoroutineScope()
    var isBuffering by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showOverlay by remember { mutableStateOf(true) }

    // Remote keypad number tuner states
    val focusRequester = remember { FocusRequester() }
    var digitBuffer by remember { mutableStateOf("") }
    var tempMessage by remember { mutableStateOf<String?>(null) }

    val channelIndex = allChannels.indexOfFirst { it.id == channel.id }
    val channelNumber = if (channelIndex != -1) channelIndex + 1 else 1

    // Fetch active & upcoming scheduling details
    val currentAndNext = remember(channel, epgState) {
        if (epgState is EpgUiState.Success) {
            val programs = getProgramsForChannelLocal(channel, epgState.channelPrograms)
            getCurrentAndNextProgramLocal(programs)
        } else {
            Pair(null, null)
        }
    }
    val currentProg = currentAndNext.first
    val nextProg = currentAndNext.second

    // Capture standard remote Back key to navigate back to channel listings
    BackHandler {
        onClosePlayer()
    }

    // Auto-focus container when player opens & bypass SSL verification errors
    LaunchedEffect(Unit) {
        disableSSLCertificateChecking()
        focusRequester.requestFocus()
    }

    // Auto-hide cinematic overlay HUD info after 3.5 seconds
    LaunchedEffect(channel.id) {
        showOverlay = true
        delay(3500)
        showOverlay = false
    }

    // Debounced channel sintonización by numeric remote typing
    LaunchedEffect(digitBuffer) {
        if (digitBuffer.isNotEmpty()) {
            tempMessage = null
            delay(1500) // 1.5 seconds wait interval
            val typedNum = digitBuffer.toIntOrNull()
            if (typedNum != null) {
                val targetIdx = typedNum - 1
                if (targetIdx in allChannels.indices) {
                    onChannelSelected(allChannels[targetIdx])
                } else {
                    tempMessage = "Canal $typedNum no válido (Total: ${allChannels.size})"
                    delay(2000)
                    tempMessage = null
                }
            }
            digitBuffer = ""
        }
    }

    val liveConfiguration = remember {
        MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(5000) 
            .setMinPlaybackSpeed(0.95f)
            .setMaxPlaybackSpeed(1.05f)
            .build()
    }

    // Configura un factory de red personalizado
    val httpDataSourceFactory = remember {
        DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/119.0.0.0 Safari/537.36")
    }

    val mediaSourceFactory = remember {
        DefaultMediaSourceFactory(context)
            .setDataSourceFactory(httpDataSourceFactory)
    }

    // Control de carga estándar para IPTV
    val exoPlayer = remember {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        10000, // minBufferMs
                        30000, // maxBufferMs
                        2500,  // bufferForPlaybackMs
                        5000   // bufferForPlaybackAfterRebufferMs
                    )
                    .build()
            )
            .build().apply {
                playWhenReady = true
            }
    }

    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    // Bind life cycle logic and error observers to stream
    DisposableEffect(channel.streamUrl) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e("IPTV_PLAYER", "ExoPlayer error occurred: ${error.message}", error)
                isBuffering = false
                errorMessage = "Canal no disponible (Error en la transmisión: ${error.errorCodeName})."
            }
        }
        
        exoPlayer.addListener(listener)
        
        // Reset state values for a pristine channel change
        isBuffering = true
        errorMessage = null
        
        val mediaItem = buildMediaItem(channel.streamUrl, liveConfiguration)
        exoPlayer.setMediaItem(mediaItem)
        exoPlayer.prepare()
        exoPlayer.play()

        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            playerViewRef?.player = null
            playerViewRef = null
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            exoPlayer.release()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type == KeyEventType.KeyDown) {
                    val keyCode = keyEvent.nativeKeyEvent.keyCode
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                            val currentIndex = allChannels.indexOfFirst { it.id == channel.id }
                            if (currentIndex != -1 && allChannels.size > 1) {
                                val nextIndex = (currentIndex + 1) % allChannels.size
                                onChannelSelected(allChannels[nextIndex])
                                true
                            } else {
                                false
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                            val currentIndex = allChannels.indexOfFirst { it.id == channel.id }
                            if (currentIndex != -1 && allChannels.size > 1) {
                                val prevIndex = if (currentIndex - 1 < 0) allChannels.size - 1 else currentIndex - 1
                                onChannelSelected(allChannels[prevIndex])
                                true
                            } else {
                                false
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            // Show overlay on side arrows too
                            showOverlay = true
                            true
                        }
                        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                            if (errorMessage != null) {
                                // Manual retry with Remote OK/ENTER
                                errorMessage = null
                                isBuffering = true
                                val mediaItem = buildMediaItem(channel.streamUrl, liveConfiguration)
                                exoPlayer.setMediaItem(mediaItem)
                                exoPlayer.prepare()
                                exoPlayer.play()
                                true
                            } else {
                                // Toggle overlay visibility
                                showOverlay = !showOverlay
                                true
                            }
                        }
                        KeyEvent.KEYCODE_0 -> { digitBuffer += "0"; true }
                        KeyEvent.KEYCODE_1 -> { digitBuffer += "1"; true }
                        KeyEvent.KEYCODE_2 -> { digitBuffer += "2"; true }
                        KeyEvent.KEYCODE_3 -> { digitBuffer += "3"; true }
                        KeyEvent.KEYCODE_4 -> { digitBuffer += "4"; true }
                        KeyEvent.KEYCODE_5 -> { digitBuffer += "5"; true }
                        KeyEvent.KEYCODE_6 -> { digitBuffer += "6"; true }
                        KeyEvent.KEYCODE_7 -> { digitBuffer += "7"; true }
                        KeyEvent.KEYCODE_8 -> { digitBuffer += "8"; true }
                        KeyEvent.KEYCODE_9 -> { digitBuffer += "9"; true }
                        else -> false
                    }
                } else {
                    false
                }
            }
    ) {
        // Native PlayerView rendered using Jetpack view-interop
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false 
                    keepScreenOn = true 
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    playerViewRef = this
                }
            },
            update = { playerView ->
                playerView.player = exoPlayer
            },
            onRelease = { playerView ->
                playerView.player = null
                playerViewRef = null
            },
            modifier = Modifier.fillMaxSize()
        )

        // Simulated Logo for "Eventos Especiales" (stays behind the HUD, always visible)
        val isEventChannel = remember(channel) {
            channel.groupTitle.trim().lowercase().startsWith("evento")
        }
        if (isEventChannel) {
            AsyncImage(
                model = "https://raw.githubusercontent.com/Zzprog-arg/m3u/refs/heads/main/download.gif",
                contentDescription = "Logo de Evento Especial",
                imageLoader = imageLoader,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 24.dp, top = 24.dp) 
                    .size(width = 120.dp, height = 80.dp)
            )
        }

        // Loading stream loader Overlay
        if (isBuffering && errorMessage == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
            ) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.85f), shape = RoundedCornerShape(12.dp))
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Sintonizando...",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Canal $channelNumber: ${channel.name}",
                        color = Color.LightGray,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Custom stream parsing Error Dialog UI
        if (errorMessage != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        text = "📡",
                        style = MaterialTheme.typography.displayMedium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        text = "Canal no disponible",
                        color = Color.Red,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "$errorMessage",
                        color = Color.LightGray,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 32.dp)
                    )
                    Spacer(modifier = Modifier.height(28.dp))
                    
                    Row {
                        Button(
                            onClick = onClosePlayer,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.DarkGray
                            ),
                            modifier = Modifier.padding(end = 12.dp)
                        ) {
                            Text("Regresar (Back)", color = Color.White, fontWeight = FontWeight.Bold)
                        }

                        Button(
                            onClick = {
                                // Manual retry click
                                errorMessage = null
                                isBuffering = true
                                val mediaItem = buildMediaItem(channel.streamUrl, liveConfiguration)
                                exoPlayer.setMediaItem(mediaItem)
                                exoPlayer.prepare()
                                exoPlayer.play()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Text("Reintentar (OK)", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Custom details HUD overlay
        AnimatedVisibility(
            visible = showOverlay,
            enter = fadeIn() + slideInVertically(initialOffsetY = { -it }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { -it })
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.85f))
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "CH $channelNumber",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Black
                    )
                }

                Spacer(modifier = Modifier.size(16.dp))

                if (channel.logoUrl.isNotEmpty()) {
                    AsyncImage(
                        model = channel.logoUrl,
                        contentDescription = channel.name,
                        modifier = Modifier
                            .size(56.dp)
                            .padding(end = 12.dp)
                    )
                }
                Column {
                    Text(
                        text = channel.name,
                        color = Color.White,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "EN VIVO • ${channel.category}",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                Column(
                    modifier = Modifier
                        .widthIn(max = 450.dp)
                        .padding(start = 16.dp),
                    horizontalAlignment = Alignment.End
                ) {
                    if (currentProg != null) {
                        Text(
                            text = "En reproducción: [${currentProg.displayStart} - ${currentProg.displayEnd}]",
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.End
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = currentProg.title,
                            color = Color.White,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Black,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (currentProg.description.isNotEmpty()) {
                            Text(
                                text = currentProg.description,
                                color = Color.Gray,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (nextProg != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Siguiente [${nextProg.displayStart}]: ${nextProg.title}",
                                color = Color.LightGray,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Text(
                            text = "Programación en Vivo",
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.End
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Sintonizando en Directo",
                            color = Color.White,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.End
                        )
                        Text(
                            text = "Sin información de guía disponible",
                            color = Color.Gray,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.End
                        )
                    }
                }
            }
        }

        // Remote numeric tuning UI overlay
        if (digitBuffer.isNotEmpty() || tempMessage != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.90f), shape = RoundedCornerShape(12.dp))
                    .border(2.dp, MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(12.dp))
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (tempMessage != null) "❌" else "🔢",
                        style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        text = tempMessage ?: "Sintonizando canal...",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.LightGray,
                        textAlign = TextAlign.Center
                    )
                    if (tempMessage == null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = digitBuffer,
                            style = MaterialTheme.typography.displayMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // Navigation visual helper
        AnimatedVisibility(
            visible = showOverlay,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it }),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Text(
                text = "Flechas ARRIBA/ABAJO o CH+/CH- para pasar canales • Marcar número para sintonizar",
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 24.dp)
                    .background(Color.Black.copy(alpha = 0.75f), shape = MaterialTheme.shapes.medium)
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            )
        }
    }
}
