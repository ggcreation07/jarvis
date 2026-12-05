package com.jarvis.app.ui.sheets

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.app.R
import com.jarvis.app.platform.SplendorBleConnector
import com.jarvis.app.ui.JarvisViewModel
import com.jarvis.app.ui.components.hudTextFieldColors
import com.jarvis.app.ui.theme.LocalJarvisColors
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun MapNavigationSheet(
    viewModel: JarvisViewModel,
    onClose: () -> Unit
) {
    val hud = LocalJarvisColors.current
    val context = LocalContext.current

    val brainConfig by viewModel.brainConfig.collectAsStateWithLifecycle()
    val bleState by SplendorBleConnector.connectionState.collectAsStateWithLifecycle()
    var bikeMacInput by remember(brainConfig.bikeBluetoothAddress) { mutableStateOf(brainConfig.bikeBluetoothAddress) }

    var destinationInput by remember { mutableStateOf("") }

    var hasLocationPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var currentLocationLat by remember { mutableStateOf<Double?>(null) }
    var currentLocationLon by remember { mutableStateOf<Double?>(null) }
    var speedMps by remember { mutableStateOf(0.0f) }
    var compassBearing by remember { mutableStateOf<Float?>(null) }
    var hasWarnedOverspeed by remember { mutableStateOf(false) }

    val speedKmh = speedMps * 3.6f
    val isOverspeed = speedKmh > 45f

    // Trigger real voice & visual alert when actual GPS speed exceeds 45 km/h
    LaunchedEffect(isOverspeed) {
        if (isOverspeed && !hasWarnedOverspeed) {
            hasWarnedOverspeed = true
            viewModel.voiceController.speak("Bike dheere chalao, speed 45 se zyada hai")
            viewModel.showBanner("⚠️ OVERSPEED ALERT: %.1f km/h! Bike dheere chalao!".format(speedKmh))
        } else if (!isOverspeed) {
            hasWarnedOverspeed = false
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasLocationPermission = granted
    }

    LaunchedEffect(hasLocationPermission) {
        if (!hasLocationPermission) {
            permissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    // Real GPS telemetry listener (1 second interval for real-time speed and tracking)
    DisposableEffect(hasLocationPermission) {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                currentLocationLat = location.latitude
                currentLocationLon = location.longitude
                speedMps = if (location.hasSpeed()) location.speed else 0.0f
                if (location.hasBearing()) {
                    compassBearing = location.bearing
                }
            }
        }
        if (hasLocationPermission) {
            runCatching {
                locationManager?.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1000L,
                    0f,
                    listener
                )
                locationManager?.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    1000L,
                    0f,
                    listener
                )
                val lastKnown = locationManager?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: locationManager?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (lastKnown != null) {
                    currentLocationLat = lastKnown.latitude
                    currentLocationLon = lastKnown.longitude
                    if (lastKnown.hasSpeed()) {
                        speedMps = lastKnown.speed
                    }
                    if (lastKnown.hasBearing()) {
                        compassBearing = lastKnown.bearing
                    }
                }
            }
        }
        onDispose {
            runCatching { locationManager?.removeUpdates(listener) }
        }
    }

    BackHandler(onBack = onClose)

    fun openGoogleMaps(query: String) {
        val trimmed = query.trim()
        val intent = if (trimmed.isNotBlank()) {
            val encoded = Uri.encode(trimmed)
            Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded&mode=two-wheeler")).apply {
                setPackage("com.google.android.apps.maps")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            context.packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ?: Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            val fallbackUri = if (trimmed.isNotBlank()) {
                Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(trimmed)}&travelmode=two-wheeler")
            } else {
                Uri.parse("https://maps.google.com")
            }
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, fallbackUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    Surface(
        color = hud.background,
        modifier = Modifier
            .fillMaxSize()
            .testTag("map_navigation_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(hud.accent.copy(alpha = 0.15f))
                        .border(1.dp, hud.accent.copy(alpha = 0.4f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Bluetooth,
                        contentDescription = null,
                        tint = hud.accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Hero Splendor XTEC 2.0",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = hud.textPrimary
                    )
                    val lat = currentLocationLat
                    val lon = currentLocationLon
                    Text(
                        text = when {
                            lat != null && lon != null -> "Live GPS · %.4f, %.4f".format(lat, lon)
                            hasLocationPermission -> "Waiting for live GPS signal..."
                            else -> "Location permission required for GPS speed"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = hud.textSecondary
                    )
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("map_close_button")
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_close_sheet),
                        tint = hud.textPrimary
                    )
                }
            }

            HorizontalDivider(color = hud.borderSubtle, thickness = 1.dp)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Overspeed Safety Alert Banner (> 45 km/h actual GPS speed)
                if (isOverspeed) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFFEF4444).copy(alpha = 0.18f),
                            border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFFEF4444)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.Warning,
                                    contentDescription = null,
                                    tint = Color(0xFFEF4444),
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "⚠️ OVERSPEED ALERT (%.1f km/h)".format(speedKmh),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFEF4444)
                                    )
                                    Text(
                                        "Bike dheere chalao! Speed 45 km/h safe limit se zyada hai.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = hud.textPrimary
                                    )
                                }
                            }
                        }
                    }
                }

                // Splendor XTEC 2.0 Bluetooth Connection Card
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = hud.surfaceCard,
                        border = androidx.compose.foundation.BorderStroke(1.dp, hud.accent.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Bluetooth, contentDescription = null, tint = hud.accent, modifier = Modifier.size(24.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    "Bike Bluetooth Connection",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = hud.textPrimary
                                )
                            }

                            val statusText = when (bleState) {
                                is SplendorBleConnector.BleConnectionState.Connected -> "🟢 Connected to Splendor XTEC"
                                is SplendorBleConnector.BleConnectionState.Connecting -> "🟡 Connecting via Bluetooth..."
                                is SplendorBleConnector.BleConnectionState.Error -> "🔴 ${(bleState as SplendorBleConnector.BleConnectionState.Error).message}"
                                else -> "⚪ Disconnected"
                            }
                            Text(statusText, style = MaterialTheme.typography.bodyMedium, color = hud.accent)

                            OutlinedTextField(
                                value = bikeMacInput,
                                onValueChange = { bikeMacInput = it },
                                label = { Text("Bike Bluetooth MAC Address") },
                                singleLine = true,
                                colors = hudTextFieldColors(),
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (bleState is SplendorBleConnector.BleConnectionState.Connected) {
                                    Button(
                                        onClick = { SplendorBleConnector.disconnect() },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                                        modifier = Modifier.weight(1.2f)
                                    ) {
                                        Text("Disconnect Bike", color = Color.White)
                                    }
                                } else {
                                    Button(
                                        onClick = {
                                            val mac = bikeMacInput.trim().ifBlank { "88:54:6B:40:CF:F6" }
                                            viewModel.updateBrain { it.copy(bikeBluetoothAddress = mac) }
                                            SplendorBleConnector.connect(context, mac)
                                            viewModel.showBanner("Connecting to Splendor XTEC ($mac)...")
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = hud.accent),
                                        modifier = Modifier.weight(1.2f)
                                    ) {
                                        Text("Connect Bike", color = hud.background, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        runCatching { context.startActivity(intent) }
                                    },
                                    modifier = Modifier.weight(0.8f)
                                ) {
                                    Text("BT Settings")
                                }
                            }
                        }
                    }
                }

                // Live Actual GPS Speedometer
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = hud.surfaceCard,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isOverspeed) Color(0xFFEF4444) else hud.borderSubtle
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Speed,
                                        contentDescription = null,
                                        tint = if (isOverspeed) Color(0xFFEF4444) else hud.accent,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = "LIVE GPS SPEED",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isOverspeed) Color(0xFFEF4444) else hud.accent
                                    )
                                }

                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (isOverspeed) Color(0xFFEF4444) else hud.accent.copy(alpha = 0.15f),
                                    border = androidx.compose.foundation.BorderStroke(
                                        1.dp,
                                        if (isOverspeed) Color(0xFFEF4444) else hud.accent.copy(alpha = 0.4f)
                                    )
                                ) {
                                    Text(
                                        text = if (isOverspeed) "DHEERE CHALAO" else "SAFE LIMIT: 45 KM/H",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isOverspeed) Color.White else hud.accent,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = "%.0f".format(speedKmh),
                                    fontSize = 68.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isOverspeed) Color(0xFFEF4444) else hud.textPrimary,
                                    lineHeight = 68.sp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "km/h",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = hud.textSecondary,
                                    modifier = Modifier.padding(bottom = 10.dp)
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(120.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val width = size.width
                                    val height = size.height
                                    val center = Offset(width / 2f, height - 10f)
                                    val radius = (width * 0.36f).coerceAtMost(height * 1.45f)

                                    val strokeWidth = 14f
                                    drawArc(
                                        color = Color(0xFF2A3142),
                                        startAngle = 180f,
                                        sweepAngle = 180f,
                                        useCenter = false,
                                        topLeft = Offset(center.x - radius, center.y - radius),
                                        size = Size(radius * 2, radius * 2),
                                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                                    )

                                    val fraction = (speedKmh / 100f).coerceIn(0f, 1f)
                                    val sweep = fraction * 180f
                                    val arcColor = if (speedKmh > 45f) Color(0xFFEF4444) else hud.accent
                                    if (sweep > 0f) {
                                        drawArc(
                                            color = arcColor,
                                            startAngle = 180f,
                                            sweepAngle = sweep,
                                            useCenter = false,
                                            topLeft = Offset(center.x - radius, center.y - radius),
                                            size = Size(radius * 2, radius * 2),
                                            style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                                        )
                                    }

                                    // 45 km/h marker
                                    val limitAngleRad = Math.toRadians((180.0 + 0.45 * 180.0)).toFloat()
                                    drawLine(
                                        color = Color(0xFFEF4444),
                                        start = Offset(
                                            center.x + (radius - 16f) * cos(limitAngleRad),
                                            center.y + (radius - 16f) * sin(limitAngleRad)
                                        ),
                                        end = Offset(
                                            center.x + (radius + 16f) * cos(limitAngleRad),
                                            center.y + (radius + 16f) * sin(limitAngleRad)
                                        ),
                                        strokeWidth = 3f
                                    )
                                }

                                val bearing = compassBearing
                                if (bearing != null) {
                                    val bearingLabel = when (((bearing + 22.5f) % 360 / 45).toInt()) {
                                        0 -> "N"
                                        1 -> "NE"
                                        2 -> "E"
                                        3 -> "SE"
                                        4 -> "S"
                                        5 -> "SW"
                                        6 -> "W"
                                        else -> "NW"
                                    }
                                    Text(
                                        text = "Heading: ${bearing.toInt()}° $bearingLabel",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = hud.textSecondary,
                                        modifier = Modifier.align(Alignment.BottomCenter)
                                    )
                                }
                            }
                        }
                    }
                }

                // Direct Google Maps Launch (No saved/preset places)
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = hud.surfaceCard,
                        border = androidx.compose.foundation.BorderStroke(1.dp, hud.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.Directions,
                                    contentDescription = null,
                                    tint = hud.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    "Google Maps",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = hud.textPrimary
                                )
                            }

                            OutlinedTextField(
                                value = destinationInput,
                                onValueChange = { destinationInput = it },
                                placeholder = {
                                    Text("Search in Google Maps (optional)...", color = hud.textSecondary)
                                },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Search, contentDescription = null, tint = hud.accent)
                                },
                                trailingIcon = {
                                    if (destinationInput.isNotBlank()) {
                                        IconButton(onClick = { destinationInput = "" }) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Clear", tint = hud.textSecondary)
                                        }
                                    }
                                },
                                singleLine = true,
                                colors = hudTextFieldColors(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("map_search_input")
                            )

                            Button(
                                onClick = { openGoogleMaps(destinationInput) },
                                colors = ButtonDefaults.buttonColors(containerColor = hud.accent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("start_navigation_button")
                            ) {
                                Icon(
                                    Icons.Rounded.Directions,
                                    contentDescription = null,
                                    tint = hud.background,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (destinationInput.isBlank()) "Open Google Maps" else "Navigate in Google Maps",
                                    color = hud.background,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
