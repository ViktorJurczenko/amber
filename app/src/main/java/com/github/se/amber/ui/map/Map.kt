// Written by MeiliV, with assistance from OpenAI Codex.
// Modified by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.
// Modified by MeiliV, with assistance from OpenAI Codex.
// Modified by Yuhan YANG, with assistance from Cursor.
// Modified by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.map

import android.Manifest
import android.content.Context
import android.content.res.Resources
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.github.se.amber.R
import com.github.se.amber.model.location.pointOrNull
import com.github.se.amber.ui.navigation.BottomNavigationMenu
import com.github.se.amber.ui.navigation.BottomNavigationMenuTestTags
import com.github.se.amber.ui.navigation.PatientTab
import com.github.se.amber.ui.navigation.Tab
import com.github.se.amber.ui.patient.DisplayPatientTitle
import com.github.se.amber.ui.theme.AmberAppTheme
import com.github.se.amber.ui.theme.PATIENT_PADDING_MINI
import com.github.se.amber.ui.theme.PATIENT_PADDING_SMALL
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.CameraPositionState
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.GoogleMapComposable
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.rememberCameraPositionState
import com.google.maps.android.compose.rememberUpdatedMarkerState
import kotlinx.coroutines.launch

/** Stable tag used by UI tests to locate the Google Maps view. */
object MapScreenTestTags {
  const val GOOGLE_MAP = "map_google_map"
}

private const val INITIAL_LATITUDE = 46.5197
private const val INITIAL_LONGITUDE = 6.6323
private const val INITIAL_ZOOM = 14f
private const val SEARCH_ZOOM = 16f

/**
 * Patient map centered on the first available device position.
 *
 * The ViewModel supplies location and place search state. This composable handles Android's
 * permission launcher and Google Maps camera.
 *
 * @param modifier modifier applied to the screen
 * @param onTabSelected Called when the user selects a patient navigation tab.
 * @param onGoSomewhere Called when the user wants to be guided somewhere.
 * @param viewModel Handles location, place search, and recenter actions.
 * @param cameraPositionState Camera state shared with the map; callers can observe camera moves.
 * @param mediaPin Draws one place-group pin and forwards taps to its selection callback.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    modifier: Modifier = Modifier,
    onTabSelected: (Tab) -> Unit = {},
    onGoSomewhere: () -> Unit = {},
    viewModel: MediaMapViewModel = viewModel(),
    // Lausanne is the fallback while GPS is searching or location access is unavailable.
    cameraPositionState: CameraPositionState = rememberCameraPositionState {
      position =
          CameraPosition.fromLatLngZoom(
              LatLng(INITIAL_LATITUDE, INITIAL_LONGITUDE),
              INITIAL_ZOOM,
          )
    },
    mediaPin: @Composable @GoogleMapComposable (LatLng, String?, () -> Unit) -> Unit =
        { position, title, select ->
          Marker(
              state = rememberUpdatedMarkerState(position = position),
              title = title,
              onClick = { selectMapMarker(select) },
          )
        },
) {
  val mediaState by viewModel.uiState.collectAsStateWithLifecycle()
  val careCircle by viewModel.careCircle.collectAsStateWithLifecycle()
  val playbackStates by viewModel.playbackStates.collectAsStateWithLifecycle()
  val content = mediaState as? MediaMapUIState.Content
  val placeSearchState by viewModel.placeSearchState.collectAsStateWithLifecycle()
  val locationState by viewModel.locationState.collectAsStateWithLifecycle()
  val positionAddress by viewModel.positionAddress.collectAsStateWithLifecycle()
  val userPosition = (locationState as? MediaMapLocationState.Located)?.position
  var centeredOnFreshPosition by rememberSaveable { mutableStateOf(false) }
  val cameraScope = rememberCoroutineScope()
  val focusManager = LocalFocusManager.current
  val context = LocalContext.current
  val resources = LocalResources.current

  // Create an Android permission launcher (this does not show the dialog yet)
  // RequestMultiplePermission() lets the screen ask for both precise and approximate user location
  val permissionLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // After the permission dialog closes, ViewModel checks what the user granted and
        // updates locationState
        viewModel.refreshPermission()
      }

  // Check permissions when this screen enters composition, not on every recomposition.
  LaunchedEffect(Unit) {
    viewModel.refreshPermission()
    if (viewModel.locationState.value == MediaMapLocationState.NoPermission) {
      // Launch the permission dialog
      permissionLauncher.launch(
          arrayOf(
              Manifest.permission.ACCESS_FINE_LOCATION, // Precise location
              Manifest.permission.ACCESS_COARSE_LOCATION, // Approximate location
          )
      )
    }
  }

  // When a fresh GPS position arrives, map centers it again to correct it
  // A last-known fix can center the map immediately; a fresh fix replaces it once. After that,
  // automatic camera moves stop so location updates do not override the user's map gestures
  LaunchedEffect(userPosition) { // Runs when the reported position changes
    // If there is a position and the user has not centered on a fresh one yet
    val step = autoCenterStep(userPosition, centeredOnFreshPosition)
    step.moveTo?.let { position ->
      cameraPositionState.position =
          CameraPosition.fromLatLngZoom(
              LatLng(position.lat, position.lng),
              INITIAL_ZOOM,
          )
    }
    // Marks the job done only when the position is fresh
    centeredOnFreshPosition = step.centeredOnFresh
  }

  // A chosen suggestion takes priority over the initial GPS centering
  // Marking the initial centering complete keeps later GPS updates from moving the selected place
  LaunchedEffect(placeSearchState.cameraTarget) {
    val (lat, lng) = placeSearchState.cameraTarget?.pointOrNull() ?: return@LaunchedEffect
    centeredOnFreshPosition = true
    // Launched outside this effect: clearing the target restarts the effect,
    // which would otherwise cancel the animation.
    cameraScope.launch {
      cameraPositionState.animate(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lng), SEARCH_ZOOM))
    }
    viewModel.onCameraTargetHandled()
  }

  Scaffold(
      modifier = modifier,
      topBar = {
        CenterAlignedTopAppBar(
            title = { DisplayPatientTitle(title = stringResource(R.string.screenTitlePatientMap)) }
        )
      },
      bottomBar = {
        BottomNavigationMenu(
            modifier = Modifier.testTag(BottomNavigationMenuTestTags.BOTTOM_NAVIGATION_MENU),
            selectedTab = PatientTab.Map,
            onTabSelected = onTabSelected,
            tabs = PatientTab.patientTabs,
        )
      },
  ) { paddingValues ->
    Box(Modifier.fillMaxSize().padding(paddingValues)) {
      // Extract card height to adapt the position card size
      val density = LocalDensity.current
      var cardHeight by remember { mutableStateOf<Dp>(0.dp) }
      // Measured, so the zoom controls stay above the recenter button whatever its size
      var recenterButtonHeight by remember { mutableStateOf<Dp>(0.dp) }

      GoogleMap(
          modifier = Modifier.fillMaxSize().testTag(MapScreenTestTags.GOOGLE_MAP),
          cameraPositionState = cameraPositionState,
          onMapClick = { focusManager.clearFocus() },
          properties = MapProperties(isMyLocationEnabled = userPosition != null),
          // Google's own location button is off: MapRecenterButton replaces it, and can also ask
          // for the permission
          uiSettings = MapUiSettings(zoomControlsEnabled = true, myLocationButtonEnabled = false),
          // Reserve space for the position card and the recenter button, so Google's zoom
          // controls sit above them
          contentPadding =
              PaddingValues(
                  end = PATIENT_PADDING_MINI,
                  bottom = cardHeight + recenterButtonHeight + PATIENT_PADDING_SMALL,
              ),
      ) {
        // Each place group has one pin and one selection, even when its media have nearby points.
        for (marker in content?.markers.orEmpty()) {
          key(marker.id) {
            mediaPin(LatLng(marker.lat, marker.lng), marker.placeName) {
              focusManager.clearFocus()
              viewModel.selectMarker(marker.id)
            }
          }
        }
      }
      // The ViewModel loads the circle before its pins, so media files have storage details here.
      val selectedMarker = content?.selectedMarker
      val selectedCircle = careCircle
      if (selectedMarker != null && selectedCircle != null) {
        MapMediaPopup(
            marker = selectedMarker,
            circle = selectedCircle,
            playbackStates = playbackStates,
            onPlayPause = viewModel::onPlayPause,
            onRestart = viewModel::onRestart,
            onDismiss = viewModel::dismissMarker,
        )
      }
      MapSearchField(
          modifier = Modifier.align(Alignment.TopCenter).padding(PATIENT_PADDING_SMALL),
          state = placeSearchState,
          onQueryChange = viewModel::updateSearchQuery,

          // User clicks on a suggestion in the location propositions
          onSuggestionClick = { place ->
            focusManager.clearFocus() // Clear focus when user taps the map
            viewModel.selectPlace(place)
          },
          onRetrySearch = viewModel::retryPlaceSearch,

          // User presses Search on the keyboard: takes the first currently displayed suggestion
          onSearch = {
            placeSearchState.suggestions.firstOrNull()?.let { place ->
              focusManager.clearFocus() // Clear focus to dismiss the keyboard
              viewModel.selectPlace(place.location)
            }
          },
      )
      MapPositionCard(
          modifier =
              Modifier.align(Alignment.BottomCenter)
                  // Measured height includes the card's outer padding
                  .onSizeChanged { cardHeight = with(density) { it.height.toDp() } }
                  .padding(PATIENT_PADDING_SMALL),
          locationState = locationState,
          onGoSomewhere = onGoSomewhere,
          address = positionAddress,
      )
      MapRecenterButton(
          // On the right side, just above the position card
          modifier =
              Modifier.align(Alignment.BottomEnd)
                  .padding(end = PATIENT_PADDING_SMALL, bottom = cardHeight)
                  // After the padding, so only the button itself is measured
                  .onSizeChanged { recenterButtonHeight = with(density) { it.height.toDp() } },
          onRecenter = {
            focusManager.clearFocus()
            // The ViewModel chooses an action; the UI performs the permission or camera API call
            when (val action = viewModel.recenter()) {
              // Ask for permission
              MapRecenterAction.RequestPermission ->
                  permissionLauncher.launch(
                      arrayOf(
                          Manifest.permission.ACCESS_FINE_LOCATION,
                          Manifest.permission.ACCESS_COARSE_LOCATION,
                      )
                  )
              is MapRecenterAction.MoveTo ->
                  cameraScope.launch {
                    cameraPositionState.animate(
                        CameraUpdateFactory.newLatLng(
                            LatLng(action.position.lat, action.position.lng)
                        )
                    )
                  }
              is MapRecenterAction.ShowMessage ->
                  showMapRecenterMessage(context, resources, action.messageRes)
            }
          },
      )
    }
  }
}

/**
 * Shows the map's translated recenter feedback.
 *
 * These arguments have no defaults: the caller supplies the current UI context and locale-aware
 * resources, while the recenter action determines which message to display.
 *
 * @param context Context used to create the Toast.
 * @param resources Resources for resolving the message in the current app language.
 * @param messageRes String resource selected by the recenter action.
 */
internal fun showMapRecenterMessage(
    context: Context,
    resources: Resources,
    @StringRes messageRes: Int,
) {
  Toast.makeText(context, resources.getString(messageRes), Toast.LENGTH_SHORT).show()
}

/** Selects a map pin and consumes the Google Maps click event. */
internal fun selectMapMarker(select: () -> Unit): Boolean {
  select()
  return true
}

/** Preview of the patient map; [viewModel] can be supplied by tests to avoid live repositories. */
@Preview(showBackground = true, showSystemUi = true)
@NonRestartableComposable
@Composable
internal fun MapScreenPreview(viewModel: MediaMapViewModel = viewModel()) {
  AmberAppTheme { MapScreen(viewModel = viewModel) }
}
