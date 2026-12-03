package com.jarvis.app.ui.sheets

import android.Manifest
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.jarvis.app.R
import com.jarvis.app.platform.SplendorBleConnector
import com.jarvis.app.ui.JarvisViewModel
import com.jarvis.app.ui.components.hudTextFieldColors
import com.jarvis.app.ui.theme.LocalJarvisColors

data class NavDestination(
    val title: String,
    val subtitle: String,
    val lat: Double,
    val lon: Double,
    val distanceKm: Double,
    val etaMinutes: Int,
    val steps: List<String>
)

val POPULAR_DESTINATIONS = listOf(
    NavDestination(
        "Stark Tower / HQ",
        "10880 Wilshire Blvd, Tech District",
        37.7749, -122.4194,
        2.4, 8,
        listOf(
            "Head north on Broadway toward Tech Boulevard for 300m",
            "Turn right onto Innovation Avenue and continue for 1.2 km",
            "Turn left onto Stark Way; destination is on the right"
        )
    ),
    NavDestination(
        "San Francisco International Airport (SFO)",
        "International Terminal, Gate B22",
        37.6213, -122.3790,
        18.5, 22,
        listOf(
            "Merge onto US-101 South via the ramp to San Jose for 14 km",
            "Take exit 423 for SFO Airport Access Road",
            "Follow signs for Departures / Terminal 1 & 2"
        )
    ),
    NavDestination(
        "General Hospital & Medical Center",
        "2201 Potrero Ave, Emergency Unit",
        37.7562, -122.4056,
        4.1, 12,
        listOf(
            "Head south on Mission St for 2.5 km",
            "Turn right onto 22nd St",
            "Hospital emergency entrance is on your left"
        )
    ),
    NavDestination(
        "Downtown Coffee & Lounge",
        "450 Market Street, Suite 100",
        37.7900, -122.4000,
        1.2, 5,
        listOf(
            "Walk east on Market St for 800m",
            "Destination is located inside the glass atrium building"
        )
    )
)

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

    var searchQuery by remember { mutableStateOf("") }
    var selectedDestination by remember { mutableStateOf(POPULAR_DESTINATIONS[0]) }
    var isNavigating by remember { mutableStateOf(false) }
    var currentStepIndex by remember { mutableStateOf(0) }
    var hasLocationPermission by remember { mutableStateOf(false) }
    var currentLocationLat by remember { mutableStateOf(37.7739) }
    var currentLocationLon by remember { mutableStateOf(-122.4312) }
    var speedMps by remember { mutableStateOf(0.0f) }
    var compassBearing by remember { mutableStateOf(0f) }
    var simulatedSpeedOverride by remember { mutableStateOf<Float?>(null) }

    val effectiveSpeedMps = simulatedSpeedOverride ?: speedMps
    val speedKmh = effectiveSpeedMps * 3.6f
    val isOverspeed = speedKmh > 45f

    // Trigger alert if overspeed occurs
    LaunchedEffect(isOverspeed) {
        if (isOverspeed) {
            viewModel.showBanner("⚠️ OVERSPEED ALERT: %.1f km/h! Speed limit is 45. Bike dheere chalao!".format(speedKmh))
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasLocationPermission = granted
    }

    LaunchedEffect(Unit) {
        permissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    // Location manager listener setup
    DisposableEffect(hasLocationPermission) {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                currentLocationLat = location.latitude
                currentLocationLon = location.longitude
                if (simulatedSpeedOverride == null) {
                    speedMps = location.speed
                }
                if (location.hasBearing()) {
                    compassBearing = location.bearing
                }
            }
        }
        if (hasLocationPermission) {
            runCatching {
                locationManager?.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    2000L,
                    2f,
                    listener
                )
                val lastKnown = locationManager?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: locationManager?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (lastKnown != null) {
                    currentLocationLat = lastKnown.latitude
                    currentLocationLon = lastKnown.longitude
                }
            }
        }
        onDispose {
            runCatching { locationManager?.removeUpdates(listener) }
        }
    }

    BackHandler(onBack = onClose)

    Surface(
        color = hud.background.copy(alpha = 0.98f),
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
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Rounded.Explore,
                    contentDescription = null,
                    tint = hud.accent,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Tactical Map & Speed Safety",
                        style = MaterialTheme.typography.titleLarge,
                        color = hud.textPrimary
                    )
                    Text(
                        if (hasLocationPermission) "GPS Active · Lat: %.4f, Lon: %.4f".format(currentLocationLat, currentLocationLon)
                        else "Simulation Mode (Location permission required for live GPS)",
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

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Overspeed Safety Alert Banner if speed > 45 km/h
                if (isOverspeed) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFFEF4444).copy(alpha = 0.2f),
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
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "OVERSPEED HEALTH ALERT (%.1f km/h)".format(speedKmh),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = Color(0xFFEF4444)
                                    )
                                    Text(
                                        "Speed exceeds 45 km/h limit! Bike dheere chalao, stay safe.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = hud.textPrimary
                                    )
                                }
                            }
                        }
                    }
                }

                // Interactive Vector Canvas Map & Speedometer
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = hud.surfaceCard,
                        border = androidx.compose.foundation.BorderStroke(1.dp, if (isOverspeed) Color(0xFFEF4444) else hud.accent.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val width = size.width
                                val height = size.height
                                val center = Offset(width / 2f, height / 2f)

                                val gridColor = hud.accent.copy(alpha = 0.15f)
                                val stepX = width / 6f
                                val stepY = height / 6f
                                for (i in 1..5) {
                                    drawLine(gridColor, Offset(i * stepX, 0f), Offset(i * stepX, height), 1f)
                                    drawLine(gridColor, Offset(0f, i * stepY), Offset(width, i * stepY), 1f)
                                }

                                drawCircle(
                                    color = (if (isOverspeed) Color(0xFFEF4444) else hud.accent).copy(alpha = 0.08f),
                                    radius = width * 0.4f,
                                    center = center,
                                    style = Stroke(width = 1.5f)
                                )

                                val destOffset = Offset(width * 0.75f, height * 0.3f)
                                val routePath = Path().apply {
                                    moveTo(center.x, center.y)
                                    cubicTo(center.x + 40f, center.y - 40f, destOffset.x - 40f, destOffset.y + 40f, destOffset.x, destOffset.y)
                                }
                                drawPath(
                                    path = routePath,
                                    color = if (isOverspeed) Color(0xFFEF4444) else hud.accent,
                                    style = Stroke(width = 4f)
                                )

                                drawCircle(
                                    color = if (isOverspeed) Color(0xFFEF4444) else hud.accent,
                                    radius = 8f,
                                    center = center
                                )
                                drawCircle(
                                    color = (if (isOverspeed) Color(0xFFEF4444) else hud.accent).copy(alpha = 0.3f),
                                    radius = 18f,
                                    center = center,
                                    style = Stroke(width = 2f)
                                )

                                drawCircle(
                                    color = Color(0xFF10B981),
                                    radius = 10f,
                                    center = destOffset
                                )
                            }

                            // Overlay Target Info
                            Column(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(12.dp)
                            ) {
                                Surface(
                                    color = hud.background.copy(alpha = 0.85f),
                                    shape = RoundedCornerShape(8.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, hud.accent.copy(alpha = 0.3f))
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text("Target: ${selectedDestination.title}", style = MaterialTheme.typography.labelMedium, color = hud.accent)
                                        Text("Distance: ~${selectedDestination.distanceKm} km · ETA: ${selectedDestination.etaMinutes} min", style = MaterialTheme.typography.bodySmall, color = hud.textPrimary)
                                    }
                                }
                            }

                            // Speedometer Badge
                            Surface(
                                color = (if (isOverspeed) Color(0xFFEF4444) else hud.background).copy(alpha = 0.9f),
                                shape = RoundedCornerShape(8.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (isOverspeed) Color(0xFFEF4444) else hud.accent),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(12.dp)
                            ) {
                                Text(
                                    "Speed: %.1f km/h".format(speedKmh),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isOverspeed) Color.White else hud.textPrimary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                // Speed Simulation / Testing Bar for stationary testing
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = hud.surfaceCard,
                        border = androidx.compose.foundation.BorderStroke(1.dp, hud.accent.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("Speed Simulation (For Testing 45+ km/h Alert)", style = MaterialTheme.typography.titleSmall, color = hud.accent)
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { simulatedSpeedOverride = 5.0f }, // ~18 km/h (Safe)
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Safe (20 km/h)")
                                }
                                OutlinedButton(
                                    onClick = { simulatedSpeedOverride = 14.0f }, // ~50 km/h (Overspeed!)
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF4444)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Overspeed (50 km/h)")
                                }
                                if (simulatedSpeedOverride != null) {
                                    OutlinedButton(
                                        onClick = { simulatedSpeedOverride = null },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Reset GPS")
                                    }
                                }
                            }
                        }
                    }
                }

                // Bike Bluetooth Link Card (Splendor XTEC 2.0)
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = hud.surfaceCard,
                        border = androidx.compose.foundation.BorderStroke(1.dp, hud.accent.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Bluetooth, contentDescription = null, tint = hud.accent, modifier = Modifier.size(24.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Bike Bluetooth Link (Splendor XTEC)", style = MaterialTheme.typography.titleSmall, color = hud.textPrimary)
                            }
                            val statusText = when (bleState) {
                                is SplendorBleConnector.BleConnectionState.Connected -> "🟢 Connected to Splendor XTEC"
                                is SplendorBleConnector.BleConnectionState.Connecting -> "🟡 Connecting via BLE..."
                                is SplendorBleConnector.BleConnectionState.Error -> "🔴 Connection Error"
                                else -> "⚪ Disconnected (Ready to connect)"
                            }
                            Text(statusText, style = MaterialTheme.typography.bodyMedium, color = hud.accent)
                            Text(
                                "Apni bike ka MAC address enter karke direct BLE connect karein—Hero app ki zaroorat nahi!",
                                style = MaterialTheme.typography.bodySmall,
                                color = hud.textSecondary
                            )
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
                                OutlinedButton(
                                    onClick = { bikeMacInput = "88:54:6B:40:CF:F6" },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Set Splendor MAC")
                                }
                                Button(
                                    onClick = {
                                        viewModel.updateBrain { it.copy(bikeBluetoothAddress = bikeMacInput.trim()) }
                                        viewModel.showBanner("Saved Bike Bluetooth: ${bikeMacInput.trim()}")
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = hud.surfaceCard),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Save", color = hud.textPrimary)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (bleState is SplendorBleConnector.BleConnectionState.Connected) {
                                    Button(
                                        onClick = { SplendorBleConnector.disconnect() },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Disconnect Bike", color = Color.White)
                                    }
                                } else {
                                    Button(
                                        onClick = {
                                            viewModel.updateBrain { it.copy(bikeBluetoothAddress = bikeMacInput.trim()) }
                                            SplendorBleConnector.connect(context, bikeMacInput.trim().ifBlank { "88:54:6B:40:CF:F6" })
                                            viewModel.showBanner("Connecting directly to Splendor XTEC...")
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = hud.accent),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Connect Direct BLE", color = hud.background)
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        runCatching { context.startActivity(intent) }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("BT Settings")
                                }
                            }
                        }
                    }
                }

                // Search & Destination Selection
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Select Destination or Search", style = MaterialTheme.typography.titleMedium, color = hud.textPrimary)
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search location, landmark, or address...", color = hud.textSecondary) },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = hud.accent) },
                            singleLine = true,
                            colors = hudTextFieldColors(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("map_search_input")
                        )
                    }
                }

                // Popular Destinations List
                item {
                    Text("Saved & Popular Locations", style = MaterialTheme.typography.labelLarge, color = hud.accent)
                }

                itemsIndexed(POPULAR_DESTINATIONS.filter {
                    searchQuery.isBlank() || it.title.contains(searchQuery, true) || it.subtitle.contains(searchQuery, true)
                }) { _, dest ->
                    val isSelected = selectedDestination == dest
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) hud.accent.copy(alpha = 0.15f) else hud.surfaceCard,
                        border = androidx.compose.foundation.BorderStroke(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) hud.accent else hud.accent.copy(alpha = 0.2f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedDestination = dest
                                isNavigating = false
                                currentStepIndex = 0
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Place,
                                contentDescription = null,
                                tint = if (isSelected) hud.accent else hud.textSecondary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(dest.title, style = MaterialTheme.typography.bodyLarge, color = hud.textPrimary)
                                Text(dest.subtitle, style = MaterialTheme.typography.bodySmall, color = hud.textSecondary)
                                Text("${dest.distanceKm} km away · ~${dest.etaMinutes} mins", style = MaterialTheme.typography.labelSmall, color = hud.accent)
                            }
                        }
                    }
                }

                // Turn-by-Turn Guidance Panel if Navigating
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = hud.surfaceCard,
                        border = androidx.compose.foundation.BorderStroke(1.dp, hud.accent.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Navigation, contentDescription = null, tint = hud.accent)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    if (isNavigating) "Turn-by-Turn Guidance Active" else "Ready to Navigate",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = hud.textPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isNavigating) {
                                    OutlinedButton(
                                        onClick = { isNavigating = false },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF4444))
                                    ) {
                                        Text("Stop")
                                    }
                                } else {
                                    Button(
                                        onClick = {
                                            isNavigating = true
                                            currentStepIndex = 0
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = hud.accent),
                                        modifier = Modifier.testTag("start_navigation_button")
                                    ) {
                                        Icon(Icons.Rounded.Directions, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Start Nav", color = hud.background)
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            val steps = selectedDestination.steps
                            if (isNavigating) {
                                val currentStepText = steps.getOrElse(currentStepIndex) { "Arrived at ${selectedDestination.title}!" }
                                Surface(
                                    color = hud.accent.copy(alpha = 0.1f),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(14.dp)) {
                                        Text("Step ${currentStepIndex + 1} of ${steps.size}", style = MaterialTheme.typography.labelSmall, color = hud.accent)
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(currentStepText, style = MaterialTheme.typography.bodyLarge, color = hud.textPrimary)
                                    }
                                }

                                Spacer(modifier = Modifier.height(12.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    OutlinedButton(
                                        onClick = { if (currentStepIndex > 0) currentStepIndex-- },
                                        enabled = currentStepIndex > 0
                                    ) {
                                        Text("Previous Step")
                                    }
                                    Button(
                                        onClick = {
                                            if (currentStepIndex < steps.size - 1) {
                                                currentStepIndex++
                                            } else {
                                                isNavigating = false
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = hud.accent)
                                    ) {
                                        Text(if (currentStepIndex < steps.size - 1) "Next Step" else "Finish Route", color = hud.background)
                                    }
                                }
                            } else {
                                Text(
                                    "Tap 'Start Nav' to begin real-time turn-by-turn routing voice & visual guidance to ${selectedDestination.title}.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = hud.textSecondary
                                )
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            OutlinedButton(
                                onClick = {
                                    val uri = Uri.parse("google.navigation:q=${selectedDestination.lat},${selectedDestination.lon}&mode=d")
                                    val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    runCatching { context.startActivity(intent) }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Open in Google Maps / External Nav App", color = hud.textPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}
