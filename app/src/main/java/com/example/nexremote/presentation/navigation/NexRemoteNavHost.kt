package com.example.nexremote.presentation.navigation

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DevicesOther
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SettingsRemote
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.presentation.screens.details.DeviceDetailScreen
import com.example.nexremote.presentation.screens.devices.DevicesScreen
import com.example.nexremote.presentation.screens.diagnostics.DeveloperDiagnosticsScreen
import com.example.nexremote.presentation.screens.discovery.DiscoveryScreen
import com.example.nexremote.presentation.screens.home.HomeScreen
import com.example.nexremote.presentation.screens.keyboard.KeyboardScreen
import com.example.nexremote.presentation.screens.pairing.PairingScreen
import com.example.nexremote.presentation.screens.remote.RemoteScreen
import com.example.nexremote.presentation.screens.settings.SettingsScreen
import com.example.nexremote.presentation.screens.touchpad.TouchpadScreen

private data class TopLevelTab(
  val label: String,
  val route: NexRemoteRoute,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val testTag: String,
)

private val TopLevelTabs =
  listOf(
    TopLevelTab(
      label = "Home",
      route = NexRemoteRoute.Home,
      selectedIcon = Icons.Rounded.Home,
      unselectedIcon = Icons.Outlined.Home,
      testTag = "nav_tab_home",
    ),
    TopLevelTab(
      label = "Remote",
      route = NexRemoteRoute.Remote,
      selectedIcon = Icons.Rounded.SettingsRemote,
      unselectedIcon = Icons.Outlined.SettingsRemote,
      testTag = "nav_tab_remote",
    ),
    TopLevelTab(
      label = "Devices",
      route = NexRemoteRoute.Devices,
      selectedIcon = Icons.Rounded.DevicesOther,
      unselectedIcon = Icons.Outlined.DevicesOther,
      testTag = "nav_tab_devices",
    ),
    TopLevelTab(
      label = "Settings",
      route = NexRemoteRoute.Settings,
      selectedIcon = Icons.Rounded.Settings,
      unselectedIcon = Icons.Outlined.Settings,
      testTag = "nav_tab_settings",
    ),
  )

@Composable
fun NexRemoteRootScaffold(
  modifier: Modifier = Modifier,
  navController: NavHostController = rememberNavController(),
) {
  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentDest = backStackEntry?.destination

  val showTopLevelChrome =
    TopLevelTabs.any { tab -> currentDest?.hasRoute(tab.route::class) == true } ||
      currentDest == null

  fun navigateTopLevel(route: NexRemoteRoute) {
    navController.navigate(route) {
      popUpTo(navController.graph.findStartDestination().id) { saveState = true }
      launchSingleTop = true
      restoreState = true
    }
  }

  fun navigateToPairing(device: TvDevice) {
    if (device.protocol == ProtocolType.ADB_NETWORK) {
      navigateTopLevel(NexRemoteRoute.Remote)
      return
    }
    navController.navigate(
      NexRemoteRoute.Pairing(
        deviceId = device.id,
        name = device.name,
        hostAddress = device.ipAddress.orEmpty(),
        port = device.port,
        brand = device.brand.name,
        deviceType = device.deviceType.name,
        protocol = device.protocol.name,
      )
    )
  }

  fun navigateToDiagnostics(
    host: String? = null,
    name: String? = null,
    deviceId: String? = null,
    protocol: ProtocolType? = null,
  ) {
    navController.navigate(
      NexRemoteRoute.Diagnostics(
        hostAddress = host,
        deviceName = name,
        deviceId = deviceId,
        protocol = protocol?.name,
      )
    )
  }

  BoxWithConstraints(modifier = modifier.fillMaxSize()) {
    val useRail = maxWidth >= 680.dp

    Scaffold(
      modifier = Modifier.fillMaxSize(),
      containerColor = MaterialTheme.colorScheme.background,
      contentWindowInsets = WindowInsets.safeDrawing,
      bottomBar = {
        if (showTopLevelChrome && !useRail) {
          NavigationBar(
            containerColor = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
          ) {
            TopLevelTabs.forEach { tab ->
              val selected = currentDest?.hasRoute(tab.route::class) == true
              NavigationBarItem(
                selected = selected,
                onClick = { navigateTopLevel(tab.route) },
                icon = {
                  Icon(
                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                    contentDescription = tab.label,
                  )
                },
                label = { Text(tab.label, style = MaterialTheme.typography.labelMedium) },
                colors =
                  NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                  ),
                modifier = Modifier.testTag(tab.testTag),
              )
            }
          }
        }
      },
    ) { innerPadding ->
      Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
        if (showTopLevelChrome && useRail) {
          NavigationRail(
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxHeight(),
          ) {
            TopLevelTabs.forEach { tab ->
              val selected = currentDest?.hasRoute(tab.route::class) == true
              NavigationRailItem(
                selected = selected,
                onClick = { navigateTopLevel(tab.route) },
                icon = {
                  Icon(
                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                    contentDescription = tab.label,
                  )
                },
                label = { Text(tab.label) },
                modifier = Modifier.testTag(tab.testTag),
              )
            }
          }
        }

        NavHost(
          navController = navController,
          startDestination = NexRemoteRoute.Home,
          modifier = Modifier.weight(1f).fillMaxHeight(),
        ) {
          composable<NexRemoteRoute.Home> {
            HomeScreen(
              onNavigateToDiscovery = { navController.navigate(NexRemoteRoute.Discovery) },
              onNavigateToPairing = { device -> navigateToPairing(device) },
              onNavigateToDeviceDetails = { navigateTopLevel(NexRemoteRoute.Devices) },
              onInspectDiscoveredDevice = { discovered ->
                navController.navigate(
                  NexRemoteRoute.DeviceDetail(
                    deviceId = discovered.id,
                    hostAddress = discovered.hostAddress,
                  )
                )
              },
              onOpenDiagnostics = { host, name ->
                navigateToDiagnostics(host = host, name = name)
              },
              onNavigateToRemote = { navigateTopLevel(NexRemoteRoute.Remote) },
              onOpenDiagnosticsWithProtocol = { host, name, protocol ->
                navigateToDiagnostics(host = host, name = name, protocol = protocol)
              },
            )
          }

          composable<NexRemoteRoute.Remote> {
            RemoteScreen(
              onConnectPromptClick = { navigateTopLevel(NexRemoteRoute.Home) },
              onOpenTouchpad = { navController.navigate(NexRemoteRoute.Touchpad) },
              onOpenKeyboard = { navController.navigate(NexRemoteRoute.Keyboard) },
            )
          }

          composable<NexRemoteRoute.Devices> {
            DevicesScreen(
              onPairDevice = { device -> navigateToPairing(device) },
              onInspectDevice = { device ->
                navController.navigate(
                  NexRemoteRoute.DeviceDetail(
                    deviceId = device.id,
                    hostAddress = device.ipAddress,
                  )
                )
              },
              onOpenDiagnostics = { host, name, id ->
                navigateToDiagnostics(host = host, name = name, deviceId = id)
              },
              onNavigateToRemote = { navigateTopLevel(NexRemoteRoute.Remote) },
              onOpenDiagnosticsWithProtocol = { host, name, id, protocol ->
                navigateToDiagnostics(host = host, name = name, deviceId = id, protocol = protocol)
              },
            )
          }

          composable<NexRemoteRoute.Settings> { SettingsScreen() }

          composable<NexRemoteRoute.Discovery> {
            DiscoveryScreen(
              onBackClick = { navController.popBackStack() },
              onSelectForPairing = { device -> navigateToPairing(device) },
              onInspectDevice = { discovered ->
                navController.navigate(
                  NexRemoteRoute.DeviceDetail(
                    deviceId = discovered.id,
                    hostAddress = discovered.hostAddress,
                  )
                )
              },
              onOpenDiagnostics = { host, name ->
                navigateToDiagnostics(host = host, name = name)
              },
              onNavigateToRemote = { navigateTopLevel(NexRemoteRoute.Remote) },
              onOpenDiagnosticsWithProtocol = { host, name, protocol ->
                navigateToDiagnostics(host = host, name = name, protocol = protocol)
              },
            )
          }

          composable<NexRemoteRoute.DeviceDetail> {
            DeviceDetailScreen(
              onBackClick = { navController.popBackStack() },
              onPairDevice = { device -> navigateToPairing(device) },
              onOpenDiagnostics = { host, name, id ->
                navigateToDiagnostics(host = host, name = name, deviceId = id)
              },
              onNavigateToRemote = { navigateTopLevel(NexRemoteRoute.Remote) },
              onOpenDiagnosticsWithProtocol = { host, name, id, protocol ->
                navigateToDiagnostics(host = host, name = name, deviceId = id, protocol = protocol)
              },
            )
          }

          composable<NexRemoteRoute.Diagnostics> {
            DeveloperDiagnosticsScreen(
              onBackClick = { navController.popBackStack() },
            )
          }

          composable<NexRemoteRoute.Pairing> {
            PairingScreen(
              onBackClick = { navController.popBackStack() },
              onPairingFinished = { navigateTopLevel(NexRemoteRoute.Remote) },
              onOpenDiagnostics = { host, name, id ->
                navigateToDiagnostics(host = host, name = name, deviceId = id)
              },
            )
          }

          composable<NexRemoteRoute.Touchpad> {
            TouchpadScreen(onBackClick = { navController.popBackStack() })
          }

          composable<NexRemoteRoute.Keyboard> {
            KeyboardScreen(onBackClick = { navController.popBackStack() })
          }
        }
      }
    }
  }
}
