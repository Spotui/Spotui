package com.music.spotui.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.music.spotui.R
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.SpotifyBlack
import com.music.spotui.ui.theme.SpotifyGreen
import com.music.spotui.ui.viewmodel.ScanResult
import com.music.spotui.ui.viewmodel.ScannerViewModel
import java.util.concurrent.Executors

private const val TAG = "ScannerScreen"

@Composable
fun ScannerScreen(
    navController: NavController,
    viewModel: ScannerViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            Toast.makeText(context, "Camera permission needed to scan Spotify codes", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var isFlashOn by remember { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Point your camera at a Spotify Code") }

    // Observe resolution events from ViewModel
    LaunchedEffect(Unit) {
        viewModel.scanResult.collect { result ->
            when (result) {
                is ScanResult.Playlist -> {
                    Toast.makeText(context, "Found playlist: ${result.title}", Toast.LENGTH_SHORT).show()
                    navController.navigate(playlistRoute(result.id))
                }
                is ScanResult.Album -> {
                    Toast.makeText(context, "Found album: ${result.title}", Toast.LENGTH_SHORT).show()
                    navController.navigate(albumRoute(result.name))
                }
                is ScanResult.Artist -> {
                    Toast.makeText(context, "Found artist: ${result.title}", Toast.LENGTH_SHORT).show()
                    navController.navigate(artistRoute(result.name))
                }
                is ScanResult.Show -> {
                    Toast.makeText(context, "Found podcast: ${result.title}", Toast.LENGTH_SHORT).show()
                    navController.navigate(showRoute(result.id))
                }
                is ScanResult.Track -> {
                    Toast.makeText(context, "Found track: ${result.song.title}", Toast.LENGTH_SHORT).show()
                    navController.navigate(playlistRoute(result.song.spotifyTrackId.ifBlank { result.song.id.toString() }))
                }
                is ScanResult.Error -> {
                    statusText = result.message
                }
            }
        }
    }

    // Gallery photo picker fallback
    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { photoUri: Uri? ->
        if (photoUri == null) return@rememberLauncherForActivityResult
        runCatching {
            val inputImage = InputImage.fromFilePath(context, photoUri)
            val barcodeScanner = BarcodeScanning.getClient()
            val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

            // 1. Try Barcodes first
            barcodeScanner.process(inputImage)
                .addOnSuccessListener { barcodes ->
                    val raw = barcodes.firstOrNull()?.rawValue
                    if (raw != null) {
                        viewModel.processBarcodePayload(raw)
                    } else {
                        // 2. Try Text Recognition (for Spotify album/playlist cover cards)
                        textRecognizer.process(inputImage)
                            .addOnSuccessListener { visionText ->
                                val lines = visionText.textBlocks.flatMap { it.lines }.map { it.text }
                                if (lines.isNotEmpty()) {
                                    viewModel.processRecognizedText(lines)
                                } else {
                                    // 3. Try direct soundwave bar decoding on bitmap
                                    val stream = context.contentResolver.openInputStream(photoUri)
                                    val bitmap = BitmapFactory.decodeStream(stream)
                                    if (bitmap != null) {
                                        viewModel.processBitmap(bitmap)
                                    } else {
                                        Toast.makeText(context, "No Spotify Code found in image", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                            .addOnFailureListener {
                                Toast.makeText(context, "Could not analyze image", Toast.LENGTH_SHORT).show()
                            }
                    }
                }
                .addOnFailureListener {
                    Toast.makeText(context, "Couldn't read photo", Toast.LENGTH_SHORT).show()
                }
        }
    }

    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose { cameraExecutor.shutdown() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SpotifyBlack)
    ) {
        if (hasCameraPermission) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener({
                        val cameraProvider = cameraProviderFuture.get()
                        val preview = Preview.Builder().build().also {
                            it.setSurfaceProvider(previewView.surfaceProvider)
                        }

                        val barcodeScanner = BarcodeScanning.getClient(
                            BarcodeScannerOptions.Builder()
                                .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                                .build()
                        )
                        val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

                        var frameCounter = 0

                        val imageAnalysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                            .also { analysis ->
                                analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                    @androidx.camera.core.ExperimentalGetImage
                                    val mediaImage = imageProxy.image
                                    if (mediaImage != null) {
                                        val image = InputImage.fromMediaImage(
                                            mediaImage,
                                            imageProxy.imageInfo.rotationDegrees
                                        )

                                        frameCounter++
                                        // Alternate frame processing between Barcode scan and Text/Card recognition
                                        if (frameCounter % 2 == 0) {
                                            barcodeScanner.process(image)
                                                .addOnSuccessListener { barcodes ->
                                                    for (barcode in barcodes) {
                                                        val raw = barcode.rawValue
                                                        if (raw != null) {
                                                            viewModel.processBarcodePayload(raw)
                                                            break
                                                        }
                                                    }
                                                }
                                                .addOnCompleteListener { imageProxy.close() }
                                        } else {
                                            textRecognizer.process(image)
                                                .addOnSuccessListener { visionText ->
                                                    val lines = visionText.textBlocks.flatMap { it.lines }.map { it.text }
                                                    if (lines.isNotEmpty()) {
                                                        viewModel.processRecognizedText(lines)
                                                    }
                                                }
                                                .addOnCompleteListener { imageProxy.close() }
                                        }
                                    } else {
                                        imageProxy.close()
                                    }
                                }
                            }

                        val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
                        try {
                            cameraProvider.unbindAll()
                            val cam = cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                cameraSelector,
                                preview,
                                imageAnalysis
                            )
                            camera = cam
                            hasFlash = cam.cameraInfo.hasFlashUnit()
                        } catch (e: Exception) {
                            Log.e(TAG, "Camera binding error", e)
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }
            )
        }

        // Overlay with scanning frame cutout & animated laser
        val infiniteTransition = rememberInfiniteTransition(label = "scannerLaser")
        val laserProgress by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(2200, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "laserMove"
        )

        Canvas(modifier = Modifier.fillMaxSize()) {
            val canvasW = size.width
            val canvasH = size.height
            val frameW = (canvasW * 0.78f).coerceAtMost(320.dp.toPx())
            val frameH = frameW * 0.85f
            val left = (canvasW - frameW) / 2f
            val top = (canvasH - frameH) / 2.3f
            val right = left + frameW
            val bottom = top + frameH

            // 1. Dim background cutout
            drawRect(
                color = Color.Black.copy(alpha = 0.58f),
                size = size
            )
            // Cutout transparent viewing window
            drawRoundRect(
                color = Color.Transparent,
                topLeft = Offset(left, top),
                size = Size(frameW, frameH),
                cornerRadius = CornerRadius(20.dp.toPx(), 20.dp.toPx()),
                blendMode = BlendMode.Clear
            )

            // 2. Outer rounded border
            drawRoundRect(
                color = Color.White.copy(alpha = 0.18f),
                topLeft = Offset(left, top),
                size = Size(frameW, frameH),
                cornerRadius = CornerRadius(20.dp.toPx(), 20.dp.toPx()),
                style = Stroke(width = 1.5.dp.toPx())
            )

            // 3. Spotify green corner brackets
            val bracketLen = 32.dp.toPx()
            val bracketStroke = 4.dp.toPx()
            val bracketColor = SpotifyGreen

            // Top-left
            drawLine(bracketColor, Offset(left - 2, top + 16.dp.toPx()), Offset(left - 2, top + 16.dp.toPx() + bracketLen), bracketStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(left + 16.dp.toPx(), top - 2), Offset(left + 16.dp.toPx() + bracketLen, top - 2), bracketStroke, StrokeCap.Round)

            // Top-right
            drawLine(bracketColor, Offset(right + 2, top + 16.dp.toPx()), Offset(right + 2, top + 16.dp.toPx() + bracketLen), bracketStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(right - 16.dp.toPx(), top - 2), Offset(right - 16.dp.toPx() - bracketLen, top - 2), bracketStroke, StrokeCap.Round)

            // Bottom-left
            drawLine(bracketColor, Offset(left - 2, bottom - 16.dp.toPx()), Offset(left - 2, bottom - 16.dp.toPx() - bracketLen), bracketStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(left + 16.dp.toPx(), bottom + 2), Offset(left + 16.dp.toPx() + bracketLen, bottom + 2), bracketStroke, StrokeCap.Round)

            // Bottom-right
            drawLine(bracketColor, Offset(right + 2, bottom - 16.dp.toPx()), Offset(right + 2, bottom - 16.dp.toPx() - bracketLen), bracketStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(right - 16.dp.toPx(), bottom + 2), Offset(right - 16.dp.toPx() - bracketLen, bottom + 2), bracketStroke, StrokeCap.Round)

            // 4. Animated Spotify-green laser line
            val laserY = top + (bottom - top) * laserProgress
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        SpotifyGreen.copy(alpha = 0.85f),
                        Color.White,
                        SpotifyGreen.copy(alpha = 0.85f),
                        Color.Transparent
                    ),
                    startX = left,
                    endX = right
                ),
                start = Offset(left + 8.dp.toPx(), laserY),
                end = Offset(right - 8.dp.toPx(), laserY),
                strokeWidth = 2.5.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        // Top bar: back button, title, torch toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { navController.popBackStack() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White
                )
            }

            Text(
                text = "Scan",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )

            // Flash / torch toggle
            if (hasFlash) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(
                            if (isFlashOn) SpotifyGreen else Color.Black.copy(alpha = 0.45f)
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            camera?.let { cam ->
                                val newState = !isFlashOn
                                cam.cameraControl.enableTorch(newState)
                                isFlashOn = newState
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_flash),
                        contentDescription = "Torch",
                        tint = if (isFlashOn) Color.Black else Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(42.dp))
            }
        }

        // Instructions and photo gallery button below viewfinder
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 44.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = statusText,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Point camera at a Spotify Code, playlist card, or QR",
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(24.dp))

            // "Select from photos" button
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(24.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { galleryLauncher.launch("image/*") }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_photo),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Select from photos",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
