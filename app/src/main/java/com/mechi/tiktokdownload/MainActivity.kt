package com.mechi.tiktokdownload

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Best-effort runtime permissions */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val neededPermissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            neededPermissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            neededPermissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (neededPermissions.isNotEmpty()) {
            permissionLauncher.launch(neededPermissions.toTypedArray())
        }

        handleShareIntent(intent)

        setContent {
            val colors = darkColorScheme(
                primary = Color(0xFF25F4EE),
                onPrimary = Color(0xFF0B0D12),
                secondary = Color(0xFFFE2C55),
                background = Color(0xFF0B0D12),
                surface = Color(0xFF141821),
                onBackground = Color(0xFFF3F5F8),
                onSurface = Color(0xFFF3F5F8),
                error = Color(0xFFFF5C77)
            )
            MaterialTheme(colorScheme = colors) {
                val state by viewModel.uiState.collectAsState()
                var showSplash by remember { mutableStateOf(true) }

                Box(modifier = Modifier.fillMaxSize()) {
                    MeChiScreen(
                        state = state,
                        onTextChanged = viewModel::onTextChanged,
                        onPasteClick = {
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString().orEmpty()
                            if (clipText.isNotBlank()) {
                                viewModel.onPasteText(clipText)
                            }
                        },
                        onClearClick = { viewModel.onTextChanged("") },
                        onAllowPlaylistChange = viewModel::setAllowPlaylist,
                        onToggleFormatMenu = viewModel::toggleFormatMenu,
                        onSelectVideoQuality = viewModel::downloadVideo,
                        onSelectAudioQuality = viewModel::downloadAudio,
                        onSelectImage = viewModel::downloadImage,
                        onCancelDownload = viewModel::cancelActiveDownload,
                        onClearQueue = viewModel::clearQueue,
                        onDeleteItem = viewModel::deleteDownloadedItem,
                        onUpdateEngineClick = viewModel::updateEngine
                    )

                    AnimatedVisibility(
                        visible = showSplash,
                        exit = fadeOut(animationSpec = tween(450))
                    ) {
                        SplashOverlay(
                            isEngineUpdating = state.isUpdatingEngine,
                            onFinished = { showSplash = false }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                viewModel.onSharedText(sharedText)
            }
        }
    }
}

@Composable
private fun SplashOverlay(
    isEngineUpdating: Boolean,
    onFinished: () -> Unit
) {
    var videoCompleted by remember { mutableStateOf(false) }
    var canSkip by remember { mutableStateOf(false) }
    val titleAlpha = remember { Animatable(0f) }
    val titleOffsetY = remember { Animatable(24f) }

    LaunchedEffect(Unit) {
        delay(500)
        titleAlpha.animateTo(1f, animationSpec = tween(700, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(Unit) {
        delay(500)
        titleOffsetY.animateTo(0f, animationSpec = tween(700, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(Unit) {
        delay(1500)
        canSkip = true
    }
    LaunchedEffect(videoCompleted, isEngineUpdating) {
        if (videoCompleted && !isEngineUpdating) {
            delay(200)
            onFinished()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0D12))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (canSkip && !isEngineUpdating) {
                    onFinished()
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        val videoUri = Uri.parse("android.resource://${ctx.packageName}/${R.raw.splash_cats}")
                        setVideoURI(videoUri)
                        setOnPreparedListener { mp ->
                            mp.setVolume(0f, 0f)
                            mp.isLooping = false
                            mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT)
                            start()
                        }
                        setOnCompletionListener {
                            videoCompleted = true
                        }
                        setOnErrorListener { _, _, _ ->
                            videoCompleted = true
                            true
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(720f / 510f)
            )

            Spacer(modifier = Modifier.height(12.dp))

            val brandText = buildAnnotatedString {
                withStyle(
                    SpanStyle(
                        color = Color(0xFFF3F5F8),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 34.sp,
                        letterSpacing = 0.8.sp
                    )
                ) {
                    append("MeChi ")
                }
                withStyle(
                    SpanStyle(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0xFF25F4EE),
                                Color(0xFF8C7BFF),
                                Color(0xFFFE2C55)
                            )
                        ),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 34.sp,
                        letterSpacing = 0.8.sp
                    )
                ) {
                    append("Save")
                }
            }

            Text(
                text = brandText,
                modifier = Modifier
                    .alpha(titleAlpha.value)
                    .graphicsLayer { translationY = titleOffsetY.value }
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = if (isEngineUpdating) "Motor hazırlanıyor..." else "Video · Ses · Görsel İndirici",
                color = Color(0xFF9EA7B8),
                fontSize = 13.sp,
                modifier = Modifier.alpha(titleAlpha.value)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeChiScreen(
    state: MainUiState,
    onTextChanged: (String) -> Unit,
    onPasteClick: () -> Unit,
    onClearClick: () -> Unit,
    onAllowPlaylistChange: (Boolean) -> Unit,
    onToggleFormatMenu: (DownloadFormat) -> Unit,
    onSelectVideoQuality: (VideoQuality) -> Unit,
    onSelectAudioQuality: (AudioQuality) -> Unit,
    onSelectImage: () -> Unit,
    onCancelDownload: () -> Unit,
    onClearQueue: () -> Unit,
    onDeleteItem: (DownloadedItem) -> Unit,
    onUpdateEngineClick: () -> Unit
) {
    val context = LocalContext.current
    val detected = state.detectedUrl

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "MeChi Save",
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    IconButton(
                        onClick = onUpdateEngineClick,
                        enabled = !state.isDownloading && !state.isUpdatingEngine
                    ) {
                        if (state.isUpdatingEngine) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Motoru Güncelle"
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = state.inputText,
                        onValueChange = onTextChanged,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Video veya ücretsiz görsel linkini yapıştır...") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color(0xFF2A3142)
                        ),
                        trailingIcon = {
                            if (state.inputText.isNotEmpty()) {
                                IconButton(onClick = onClearClick) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Temizle")
                                }
                            }
                        }
                    )

                    Button(
                        onClick = onPasteClick,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentPaste,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (state.isDownloading) "Sıraya Yapıştır" else "Yapıştır",
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (state.detectedUrls.size == 1 && (state.isLoadingPreview || state.preview != null)) {
                        Surface(
                            color = Color(0xFF0E1118),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, Color(0xFF262D3D)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (state.previewBitmap != null) {
                                    Image(
                                        bitmap = state.previewBitmap.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(56.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(56.dp)
                                            .background(Color(0xFF1A2030), RoundedCornerShape(8.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (state.isLoadingPreview) {
                                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                        } else {
                                            Icon(Icons.Rounded.VideoFile, contentDescription = null, tint = Color(0xFF9EA7B8))
                                        }
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = state.preview?.title ?: "Önizleme yükleniyor...",
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFF3F5F8)
                                    )
                                    val durText = formatDuration(state.preview?.durationSeconds)
                                    val meta = listOfNotNull(detected?.platformName, durText).joinToString(" • ")
                                    if (meta.isNotBlank()) {
                                        Text(
                                            text = meta,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF9EA7B8)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (detected != null) {
                        if (state.detectedUrls.size == 1 && TikTokUrlParser.isPlaylistUrl(detected.url)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onAllowPlaylistChange(!state.allowPlaylist) }
                            ) {
                                Checkbox(
                                    checked = state.allowPlaylist,
                                    onCheckedChange = onAllowPlaylistChange
                                )
                                Text(
                                    text = "Oynatma listesini de indir (tüm liste)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFB8C0D0)
                                )
                            }
                        }

                        if (detected.kind == MediaKind.FREE_IMAGE && state.detectedUrls.size == 1) {
                            OutlinedButton(
                                onClick = onSelectImage,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Image,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (state.isDownloading) "Görseli Sıraya Ekle (HD)" else "Görseli İndir (HD)",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                val mp4Open = state.expandedFormat == DownloadFormat.MPEG4
                                OutlinedButton(
                                    onClick = { onToggleFormatMenu(DownloadFormat.MPEG4) },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (mp4Open) MaterialTheme.colorScheme.primary else Color(0xFF2A3142)
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.VideoFile,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("MPEG4", fontWeight = FontWeight.SemiBold)
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        imageVector = if (mp4Open) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                val mp3Open = state.expandedFormat == DownloadFormat.MP3
                                Button(
                                    onClick = { onToggleFormatMenu(DownloadFormat.MP3) },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.secondary,
                                        contentColor = Color.White
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.AudioFile,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("MP3", fontWeight = FontWeight.SemiBold)
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        imageVector = if (mp3Open) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            AnimatedVisibility(visible = state.expandedFormat != null) {
                                Surface(
                                    color = Color(0xFF0E1118),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, Color(0xFF262D3D)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column {
                                        if (state.expandedFormat == DownloadFormat.MPEG4) {
                                            VideoQuality.entries.forEachIndexed { idx, q ->
                                                QualityOptionRow(
                                                    label = q.label,
                                                    accentColor = MaterialTheme.colorScheme.primary,
                                                    onClick = { onSelectVideoQuality(q) }
                                                )
                                                if (idx < VideoQuality.entries.lastIndex) {
                                                    HorizontalDivider(color = Color(0xFF1F2533))
                                                }
                                            }
                                        } else if (state.expandedFormat == DownloadFormat.MP3) {
                                            AudioQuality.entries.forEachIndexed { idx, q ->
                                                QualityOptionRow(
                                                    label = q.label,
                                                    accentColor = MaterialTheme.colorScheme.secondary,
                                                    onClick = { onSelectAudioQuality(q) }
                                                )
                                                if (idx < AudioQuality.entries.lastIndex) {
                                                    HorizontalDivider(color = Color(0xFF1F2533))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.isDownloading) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LinearProgressIndicator(
                                progress = { state.progress },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(6.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = Color(0xFF232938)
                            )
                            IconButton(
                                onClick = onCancelDownload,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Cancel,
                                    contentDescription = "İptal Et",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }

                    if (state.queue.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Sırada bekleyen: ${state.queue.size} indirme",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Temizle",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF9EA7B8),
                                modifier = Modifier.clickable(onClick = onClearQueue)
                            )
                        }
                    }

                    Text(
                        text = state.statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF9EA7B8)
                    )

                    if (!state.errorMessage.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    color = Color(0x22FF5C77),
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .padding(10.dp)
                        ) {
                            Text(
                                text = state.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            if (state.recentDownloads.isNotEmpty()) {
                Text(
                    text = "İndirilenler (${state.recentDownloads.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color(0xFF9EA7B8),
                    modifier = Modifier.padding(top = 2.dp)
                )
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(state.recentDownloads) { item ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.fileName,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    val mb = item.sizeBytes / (1024.0 * 1024.0)
                                    val tag = when {
                                        item.mimeType.startsWith("audio/") -> "MP3"
                                        item.mimeType.startsWith("image/") -> "IMG"
                                        else -> "MP4"
                                    }
                                    Text(
                                        text = String.format(Locale.US, "%s • %.2f MB", tag, mb),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF9EA7B8)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(item.uri, item.mimeType)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        val title = when {
                                            item.mimeType.startsWith("audio/") -> "Sesi Aç"
                                            item.mimeType.startsWith("image/") -> "Görseli Aç"
                                            else -> "Videoyu Aç"
                                        }
                                        context.startActivity(Intent.createChooser(viewIntent, title))
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = "Aç",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = item.mimeType
                                            putExtra(Intent.EXTRA_STREAM, item.uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "Paylaş"))
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Share,
                                        contentDescription = "Paylaş",
                                        tint = Color(0xFF9EA7B8),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteItem(item) },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Sil",
                                        tint = Color(0xFFFF5C77),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QualityOptionRow(
    label: String,
    accentColor: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFF3F5F8),
            fontWeight = FontWeight.Medium
        )
        Icon(
            imageVector = Icons.Rounded.Download,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(18.dp)
        )
    }
}

private fun formatDuration(seconds: Long?): String? {
    if (seconds == null || seconds <= 0) return null
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
