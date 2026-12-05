// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.
// Modified by MeiliV, with assistance from OpenAI Codex.
// Modified by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.map

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.se.amber.R
import com.github.se.amber.data.circle.ActiveCircleRepository
import com.github.se.amber.data.circle.ActiveCircleRepositoryProvider
import com.github.se.amber.data.circle.CareCircleRepository
import com.github.se.amber.data.circle.CareCircleRepositoryProvider
import com.github.se.amber.data.connectivity.ConnectivityMonitor
import com.github.se.amber.data.connectivity.ConnectivityMonitorProvider
import com.github.se.amber.data.location.AddressLookupRepository
import com.github.se.amber.data.location.AddressLookupRepositoryProvider
import com.github.se.amber.data.location.LocationUpdate
import com.github.se.amber.data.location.LocationUpdatesRepository
import com.github.se.amber.data.location.LocationUpdatesRepositoryProvider
import com.github.se.amber.data.location.MediaLocationRepository
import com.github.se.amber.data.location.MediaLocationRepositoryProvider
import com.github.se.amber.data.location.PlaceSearchRepository
import com.github.se.amber.data.location.PlaceSearchRepositoryProvider
import com.github.se.amber.data.media.audio.AudioPlayer
import com.github.se.amber.data.media.audio.AudioPlayerProvider
import com.github.se.amber.data.profile.ProfileRepository
import com.github.se.amber.data.profile.ProfileRepositoryProvider
import com.github.se.amber.model.circle.CareCircle
import com.github.se.amber.model.location.DevicePosition
import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation
import com.github.se.amber.model.location.MediaMarker
import com.github.se.amber.model.location.NEARBY_EXIT_MARGIN_METERS
import com.github.se.amber.model.location.NEARBY_MAX_ACCURACY_METERS
import com.github.se.amber.model.location.distanceMeters
import com.github.se.amber.model.location.isPreciseWithin
import com.github.se.amber.model.location.nearby
import com.github.se.amber.model.location.pointOrNull
import com.github.se.amber.model.media.MediaItem
import com.github.se.amber.model.media.MediaRepository
import com.github.se.amber.model.media.MediaRepositoryProvider
import com.github.se.amber.model.validation.InputValidation
import com.github.se.amber.ui.media.audio.AudioPlaybackState
import com.github.se.amber.ui.patient.seeMedias.audios.AudioPlaybackController
import com.github.se.amber.ui.theme.MIN_PLACE_QUERY_LENGTH
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * UI state of the memories map, the same for the patient and the caregiver. The errors are string
 * resources, which the screen resolves in the app language.
 */
sealed interface MediaMapUIState {
  data object Loading : MediaMapUIState

  /** Nothing can be shown: [errorMsgRes] replaces the screen, with a Retry button. */
  data class BlockingError(@param:StringRes val errorMsgRes: Int) : MediaMapUIState

  /**
   * No media of the circle has a place on the map. When [isOffline], the media may just not be
   * loaded yet: the screen can ask to connect once.
   */
  data class Empty(val isOffline: Boolean = false) : MediaMapUIState

  /**
   * The pins to show. [selectedMarker] is the pin whose media are open, if any; it follows the
   * media as they change. When [isOffline], the pins are those of the media already loaded.
   */
  data class Content(
      val markers: List<MediaMarker>,
      val selectedMarker: MediaMarker? = null,
      val isOffline: Boolean = false,
      @param:StringRes val errorMsgRes: Int? = null,
  ) : MediaMapUIState
}

/**
 * Where the user is on the memories map, kept apart from [MediaMapUIState] so the GPS runs only
 * while the screen shows the map. The map works the same in every state, only without the dot.
 */
sealed interface MediaMapLocationState {

  /** The user didn't let the app read the location: the screen can explain why and ask. */
  data object NoPermission : MediaMapLocationState

  /** The location is turned off in the phone's settings: the screen can ask to turn it on. */
  data object LocationOff : MediaMapLocationState

  /** Looking for the position. Not an error: without internet, the first one can take a while. */
  data object Searching : MediaMapLocationState

  /**
   * The phone can't give its position (e.g. no Google Play services). It is tried again the next
   * time the map is shown, after being closed for [MAP_LOCATION_STOP_DELAY_MILLIS], or when the
   * permission changes.
   */
  data object Unavailable : MediaMapLocationState

  /**
   * The user is at [position]. [nearbyMarkers] are the pins near it, nearest first (see [nearby]):
   * empty if none is, or if the position isn't [isPrecise]. A pin that became near stays near up to
   * [NEARBY_EXIT_MARGIN_METERS] further, so it doesn't blink. The margin is forgotten once the GPS
   * stops: the user may have moved far by the time the map is shown again.
   *
   * When the map is shown again, the last position stays, as last known, until a new one comes.
   *
   * @param position Most recent device position, which may be marked as last known.
   * @param nearbyMarkers Pins considered nearby for a sufficiently precise fresh position.
   */
  data class Located(
      val position: DevicePosition,
      val nearbyMarkers: List<MediaMarker> = emptyList(),
  ) : MediaMapLocationState {

    /**
     * Whether the position is known well enough to say which pins are near: false with the
     * approximate location (the screen can ask for the precise one), and for the last known
     * position shown while waiting for a new one.
     */
    val isPrecise: Boolean
      get() = !position.isLastKnown && position.isPreciseWithin(NEARBY_MAX_ACCURACY_METERS)
  }
}

/** What the screen should do when the patient taps the Recenter button. */
sealed interface MapRecenterAction {
  /** Ask Android for location access before trying to move the camera. */
  data object RequestPermission : MapRecenterAction

  /**
   * Move the camera to the current or last-known [position].
   *
   * @param position Position the screen should center on.
   */
  data class MoveTo(val position: DevicePosition) : MapRecenterAction

  /**
   * Keep the camera in place and show why recentering cannot proceed.
   *
   * @param messageRes Translated message for the current GPS state.
   */
  data class ShowMessage(@param:StringRes val messageRes: Int) : MapRecenterAction
}

/**
 * Search field state, including the floating suggestions before a place is selected.
 *
 * [hasSearched] distinguishes an empty result from a query that has not been sent yet. Selecting
 * [selectedPlace] closes the suggestion popup while keeping its name in [query].
 *
 * @param query Current text shown in the search field.
 * @param suggestions Places returned for the current query, each with its address.
 * @param selectedPlace Place chosen by the user, if any.
 * @param isSearching Whether a place lookup is in progress.
 * @param searchFailed Whether the latest lookup failed and can be retried.
 * @param hasSearched Whether a lookup completed, allowing an empty result to be shown.
 * @param cameraTarget Selected place the camera still has to move to; null once handled.
 */
data class MapPlaceSearchState(
    val query: String = "",
    val suggestions: List<FoundPlace> = emptyList(),
    val selectedPlace: GeoLocation? = null,
    val isSearching: Boolean = false,
    val searchFailed: Boolean = false,
    val hasSearched: Boolean = false,
    val cameraTarget: GeoLocation? = null,
)

/**
 * How long the GPS keeps running after the map stops being shown: long enough for a screen
 * rotation, short enough not to run in the background.
 */
internal const val MAP_LOCATION_STOP_DELAY_MILLIS = 5_000L

/**
 * How far the patient must move before the address is looked up again: a few GPS meters rarely
 * change the street.
 */
internal const val ADDRESS_LOOKUP_MIN_DISTANCE_METERS = 15.0

internal const val MAP_PLACE_SEARCH_DELAY_MILLIS = 300L

/**
 * Loads the pins of the signed-in user's active care circle, patient or caregiver, and keeps them
 * live. Switching the active circle reloads the pins of the new one. While the map is shown, it
 * also follows the user's live position and finds the pin near them ([locationState]).
 *
 * @param mediaLocationRepository gives the pins of a circle.
 * @param profileRepository gives the signed-in user's profile and circles.
 * @param activeCircleRepository picks which of their circles to show.
 * @param connectivityMonitor tells whether the phone is offline, so the screen can say so.
 * @param locationUpdatesRepository gives the user's live position, and whether they allowed it.
 * @param placeSearchRepository looks up place suggestions for the search field.
 * @param addressLookupRepository resolves the user's coordinates to a short address.
 * @param circleRepository loads the circle needed to render its media files.
 * @param mediaRepository downloads audio files for playback.
 * @param audioPlayer plays audio selected in the popup.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaMapViewModel(
    private val mediaLocationRepository: MediaLocationRepository =
        MediaLocationRepositoryProvider.default.repository,
    private val profileRepository: ProfileRepository = ProfileRepositoryProvider.default.repository,
    private val activeCircleRepository: ActiveCircleRepository =
        ActiveCircleRepositoryProvider.default.repository,
    connectivityMonitor: ConnectivityMonitor = ConnectivityMonitorProvider.monitor,
    private val locationUpdatesRepository: LocationUpdatesRepository =
        LocationUpdatesRepositoryProvider.default.repository,
    private val placeSearchRepository: PlaceSearchRepository =
        PlaceSearchRepositoryProvider.default.repository,
    private val circleRepository: CareCircleRepository =
        CareCircleRepositoryProvider.default.repository,
    mediaRepository: MediaRepository = MediaRepositoryProvider.repository,
    audioPlayer: AudioPlayer = AudioPlayerProvider.player,
    private val addressLookupRepository: AddressLookupRepository =
        AddressLookupRepositoryProvider.default.repository,
) : ViewModel() {

  /** The pins, or why there are none yet; the open pin and the offline flag are kept apart. */
  private sealed interface Loaded {
    data object Loading : Loaded

    data class Failed(@param:StringRes val errorMsgRes: Int) : Loaded

    data class Markers(val markers: List<MediaMarker>) : Loaded
  }

  private val loaded = MutableStateFlow<Loaded>(Loaded.Loading)
  private val _careCircle = MutableStateFlow<CareCircle?>(null)

  /** Circle containing the selected pin's media; null while it is loading. */
  val careCircle: StateFlow<CareCircle?> = _careCircle.asStateFlow()
  private val playback =
      AudioPlaybackController(audioPlayer, mediaRepository, viewModelScope) { _careCircle.value }

  /** Playback state of each audio in the open place popup. */
  val playbackStates: StateFlow<Map<String, AudioPlaybackState>> = playback.playbackStates

  // The media of the open pin, not its id: the id changes when the pin's oldest media is removed
  // or an older one is added, and the pin must stay open then
  private val selectedMediaIds = MutableStateFlow<Set<String>>(emptySet())
  private val errorMsgRes = MutableStateFlow<Int?>(null)
  private val _placeSearchState = MutableStateFlow(MapPlaceSearchState())

  /** Search state exposed read-only so the screen sends edits through ViewModel actions. */
  val placeSearchState: StateFlow<MapPlaceSearchState> = _placeSearchState.asStateFlow()
  // Cancel the previous delayed lookup when the query changes or a place is selected.
  private var placeSearchJob: Job? = null

  /** Screen content derived from loaded pins, the selected pin, errors, and connectivity. */
  val uiState: StateFlow<MediaMapUIState> =
      combine(loaded, selectedMediaIds, errorMsgRes, connectivityMonitor.isOnline) {
              loaded,
              selectedIds,
              errorMsgRes,
              isOnline ->
            when (loaded) {
              Loaded.Loading -> MediaMapUIState.Loading
              is Loaded.Failed -> MediaMapUIState.BlockingError(loaded.errorMsgRes)
              is Loaded.Markers ->
                  if (loaded.markers.isEmpty()) {
                    MediaMapUIState.Empty(isOffline = !isOnline)
                  } else {
                    MediaMapUIState.Content(
                        markers = loaded.markers,
                        selectedMarker = loaded.markers.openPin(selectedIds),
                        isOffline = !isOnline,
                        errorMsgRes = errorMsgRes,
                    )
                  }
            }
          }
          .stateIn(viewModelScope, SharingStarted.Eagerly, MediaMapUIState.Loading)

  private val hasLocationPermission = MutableStateFlow(locationUpdatesRepository.hasPermission())

  // The real first state, so the screen doesn't show "searching" before the location is off
  private val initialLocationState =
      when {
        !hasLocationPermission.value -> MediaMapLocationState.NoPermission
        !locationUpdatesRepository.isLocationEnabled() -> MediaMapLocationState.LocationOff
        else -> MediaMapLocationState.Searching
      }

  /**
   * The user's position and the pin near them. The GPS runs only while this is collected, and stops
   * [MAP_LOCATION_STOP_DELAY_MILLIS] after the last collector leaves: collect it with
   * `collectAsStateWithLifecycle()`, so it stops when the app goes to the background.
   */
  val locationState: StateFlow<MediaMapLocationState> =
      hasLocationPermission
          .flatMapLatest { granted ->
            if (granted) positions() else flowOf(MediaMapLocationState.NoPermission)
          }
          .combine(shownMarkers()) { location, markers -> location to markers }
          // The pins near before are kept up to the exit margin, so they don't blink. The fold
          // starts from null, which isn't emitted: the first state is the repository's
          .runningFold<_, MediaMapLocationState?>(null) { previous, (location, markers) ->
            if (location !is MediaMapLocationState.Located || !location.isPrecise) {
              return@runningFold location
            }
            val nearBefore = (previous as? MediaMapLocationState.Located)?.nearbyMarkers.orEmpty()
            location.copy(
                nearbyMarkers = markers.nearby(location.position, nearBefore.map { it.id }.toSet())
            )
          }
          .filterNotNull()
          .distinctUntilChanged()
          .stateIn(
              viewModelScope,
              SharingStarted.WhileSubscribed(MAP_LOCATION_STOP_DELAY_MILLIS),
              initialLocationState,
          )

  /**
   * Street address for the position shown on the map. The repository handles reverse geocoding;
   * this flow looks up a new address after a move of at least [ADDRESS_LOOKUP_MIN_DISTANCE_METERS]
   * and keeps the previous address during the lookup.
   */
  val positionAddress: StateFlow<String?> =
      locationState
          // Ignore accuracy and last-known changes, plus GPS movement too small to change streets.
          .map { (it as? MediaMapLocationState.Located)?.position?.let { p -> p.lat to p.lng } }
          .distinctUntilChanged { old, new ->
            old != null &&
                new != null &&
                distanceMeters(old.first, old.second, new.first, new.second) <
                    ADDRESS_LOOKUP_MIN_DISTANCE_METERS
          }
          .flatMapLatest { coordinates ->
            // No location means the old address must disappear. A new point cancels the prior call.
            if (coordinates == null) flowOf<String?>(null)
            else
                flow<String?> {
                      emit(
                          addressLookupRepository
                              .addressOf(coordinates.first, coordinates.second)
                              .getOrNull()
                      )
                    }
                    .catch { e ->
                      // A failed lookup leaves the card's translated title in place.
                      Log.e(TAG, "Error looking up the position address", e)
                      emit(null)
                    }
          }
          .stateIn(
              viewModelScope,
              SharingStarted.WhileSubscribed(MAP_LOCATION_STOP_DELAY_MILLIS),
              null,
          )

  private var loadJob: Job? = null

  init {
    load()
  }

  /** Reloads everything and shows the loading state. */
  fun retry() = load()

  /**
   * Opens the media of the pin [markerId]. Does nothing if no pin has this id.
   *
   * @param markerId Identifier of the pin to open.
   */
  fun selectMarker(markerId: String) {
    val markers = (loaded.value as? Loaded.Markers)?.markers ?: return
    markers.find { it.id == markerId }?.let { selectedMediaIds.value = it.mediaIds() }
  }

  /** Closes the media of the selected pin. */
  fun dismissMarker() {
    selectedMediaIds.value = emptySet()
    playback.onItemsChanged(emptyList())
  }

  /**
   * Starts, pauses, or retries playback of [audio] shown in the open place popup.
   *
   * @param audio the audio whose playback control was pressed.
   */
  fun onPlayPause(audio: MediaItem.Audio) = playback.onPlayPause(audio)

  /**
   * Restarts [audio] when it is the currently loaded audio in the popup.
   *
   * @param audio the audio whose restart control was pressed.
   */
  fun onRestart(audio: MediaItem.Audio) = playback.onRestart(audio)

  /**
   * Reads again whether the user allows the location. The screen calls it once the permission
   * dialog closes, and when it comes back to the foreground, in case it changed in the settings.
   */
  fun refreshPermission() {
    hasLocationPermission.value = locationUpdatesRepository.hasPermission()
  }

  /**
   * Chooses the recenter action from the current location state; camera motion stays in the UI. A
   * last-known position can still be used while the device looks for a fresh fix.
   *
   * @return The action the screen should perform for the current location state.
   */
  fun recenter(): MapRecenterAction =
      when (val location = locationState.value) {
        MediaMapLocationState.NoPermission -> MapRecenterAction.RequestPermission
        is MediaMapLocationState.Located -> MapRecenterAction.MoveTo(location.position)
        MediaMapLocationState.Searching ->
            MapRecenterAction.ShowMessage(R.string.patientMapSearching)
        MediaMapLocationState.LocationOff ->
            MapRecenterAction.ShowMessage(R.string.patientMapLocationOff)
        MediaMapLocationState.Unavailable ->
            MapRecenterAction.ShowMessage(R.string.patientMapLocationUnavailable)
      }

  /**
   * Updates the field and cancels results for text the patient has already changed. Input is
   * cleaned with [InputValidation.PLACE_QUERY]; short queries do not reach the repository.
   *
   * @param query Text entered in the search field.
   */
  fun updateSearchQuery(query: String) {
    val cleaned = InputValidation.PLACE_QUERY.clean(query)
    if (cleaned == _placeSearchState.value.query && _placeSearchState.value.selectedPlace == null) {
      return
    }
    placeSearchJob?.cancel()
    val shouldSearch = cleaned.trim().length >= MIN_PLACE_QUERY_LENGTH
    _placeSearchState.value = MapPlaceSearchState(query = cleaned, isSearching = shouldSearch)
    if (shouldSearch) searchPlaces(cleaned)
  }

  /** Repeats a failed lookup without changing the query. */
  fun retryPlaceSearch() {
    val state = _placeSearchState.value
    if (!state.searchFailed) return
    _placeSearchState.value = state.copy(isSearching = true, searchFailed = false)
    searchPlaces(state.query)
  }

  /**
   * Picks a suggested point; the screen moves the camera after observing [placeSearchState].
   *
   * @param place The location of a currently shown suggestion with valid coordinates; other places
   *   are ignored.
   */
  fun selectPlace(place: GeoLocation) {
    val isShown = _placeSearchState.value.suggestions.any { it.location == place }
    if (!isShown || place.pointOrNull() == null) return
    _placeSearchState.value =
        MapPlaceSearchState(
            query = place.placeName.orEmpty(),
            selectedPlace = place,
            cameraTarget = place,
        )
  }

  /**
   * Runs only the latest lookup after the patient pauses typing, around their position when it is
   * known. The query check also discards a response if the user edited or selected a place in the
   * meantime.
   *
   * @param query Cleaned search text sent to the place repository.
   */
  private fun searchPlaces(query: String) {
    placeSearchJob?.cancel()
    placeSearchJob = viewModelScope.launch {
      delay(MAP_PLACE_SEARCH_DELAY_MILLIS.milliseconds)
      val result = placeSearchRepository.searchNear(query, near = devicePositionOrNull())
      val current = _placeSearchState.value
      if (current.query != query || current.selectedPlace != null) return@launch
      _placeSearchState.value =
          result.fold(
              onSuccess = { places ->
                current.copy(suggestions = places, isSearching = false, hasSearched = true)
              },
              onFailure = {
                current.copy(
                    suggestions = emptyList(),
                    isSearching = false,
                    searchFailed = true,
                )
              },
          )
    }
  }

  /** Where the patient is, or was last, to search around it; null before any position. */
  private fun devicePositionOrNull(): GeoLocation? =
      (locationState.value as? MediaMapLocationState.Located)?.position?.let {
        GeoLocation(lat = it.lat, lng = it.lng)
      }

  /** Marks the camera move to the selected place as handled, so it isn't replayed. */
  fun onCameraTargetHandled() {
    _placeSearchState.value = _placeSearchState.value.copy(cameraTarget = null)
  }

  /** Clears the non-blocking error message. */
  fun clearErrorMsg() {
    errorMsgRes.value = null
  }

  /** Loads the profile, then follows the active circle and its pins. */
  private fun load() {
    loadJob?.cancel()
    loaded.value = Loaded.Loading
    selectedMediaIds.value = emptySet()
    _careCircle.value = null
    playback.onItemsChanged(emptyList())
    errorMsgRes.value = null

    loadJob = viewModelScope.launch {
      val profile =
          profileRepository.getCurrentProfile().getOrElse { e ->
            Log.e(TAG, "Error fetching profile", e)
            loaded.value = Loaded.Failed(R.string.mediaMapErrorLoadProfile)
            return@launch
          }
              ?: run {
                loaded.value = Loaded.Failed(R.string.mediaMapErrorNoProfile)
                return@launch
              }

      activeCircleRepository
          .activeCircleId(profile.uid, profile.circleIds)
          .distinctUntilChanged()
          .flatMapLatest { circleId ->
            _careCircle.value = null
            playback.onItemsChanged(emptyList())
            if (circleId == null) flowOf(Loaded.Failed(R.string.mediaMapErrorNoCircle))
            else
                flow<Loaded> {
                  // Photos and audio files need the circle's storage details. Load it before
                  // exposing
                  // this circle's pins, so an opened popup can render its media immediately.
                  val circle = circleRepository.getCircle(circleId).getOrNull()
                  if (circle == null) {
                    emit(Loaded.Failed(R.string.mediaMapErrorLoadCircle))
                  } else {
                    _careCircle.value = circle
                    emitAll(markersOf(circleId))
                  }
                }
          }
          .collect { next ->
            val open = (next as? Loaded.Markers)?.markers?.openPin(selectedMediaIds.value)
            playback.onItemsChanged(open?.media.orEmpty().filterIsInstance<MediaItem.Audio>())
            loaded.value = next
            // Keep the open pin's current media, so it stays open while they change one at a time.
            // Forget it once it is gone (another circle, or all its media removed), so it doesn't
            // open again by itself if its media come back
            selectedMediaIds.value = open?.mediaIds().orEmpty()
          }
    }
  }

  /**
   * The pins of [circleId], starting with [Loaded.Loading]. If they stop with an error, the pins
   * already shown stay with a message; with none shown yet, the error replaces the screen.
   *
   * @param circleId Active circle whose pins are observed.
   */
  private fun markersOf(circleId: String): Flow<Loaded> {
    // Whether this circle's pins were shown; loaded may still hold the previous circle's
    var shown = false
    return mediaLocationRepository
        .observeMarkers(circleId)
        .map<List<MediaMarker>, Loaded> { Loaded.Markers(it) }
        .onEach { shown = true }
        .onStart { emit(Loaded.Loading) }
        .catch { e ->
          Log.e(TAG, "Error observing the pins", e)
          if (shown) {
            errorMsgRes.value = R.string.mediaMapErrorLoadMedia
          } else {
            emit(Loaded.Failed(R.string.mediaMapErrorLoadMedia))
          }
        }
  }

  /**
   * The pins the position is compared with. While they reload, the last ones are kept, so a pin
   * near you doesn't lose its exit margin on a reload of the same pins.
   */
  private fun shownMarkers(): Flow<List<MediaMarker>> =
      loaded.scan(emptyList()) { previous, next ->
        when (next) {
          Loaded.Loading -> previous
          is Loaded.Failed -> emptyList()
          is Loaded.Markers -> next.markers
        }
      }

  /**
   * The live position; the repository first says whether the location is on. When the GPS starts
   * again, the position shown before stays as last known while searching, so it isn't said precise
   * nor near a pin until a new one comes.
   */
  private fun positions(): Flow<MediaMapLocationState> =
      locationUpdatesRepository
          .observeLocation()
          .map { update ->
            when (update) {
              LocationUpdate.LocationOff -> MediaMapLocationState.LocationOff
              LocationUpdate.Searching ->
                  (locationState.value as? MediaMapLocationState.Located)?.let {
                    MediaMapLocationState.Located(it.position.copy(isLastKnown = true))
                  } ?: MediaMapLocationState.Searching
              is LocationUpdate.Position -> MediaMapLocationState.Located(update.position)
            }
          }
          .catch { e ->
            if (e is SecurityException) {
              // Missing when the GPS started: the flow above switches to NoPermission
              hasLocationPermission.value = false
            } else {
              Log.e(TAG, "Error reading the location", e)
              emit(MediaMapLocationState.Unavailable)
            }
          }

  /**
   * The pin that has one of [mediaIds], the media of the open pin; null if none has.
   *
   * @param mediaIds Media identifiers used to find the open pin after the pin list changes.
   * @return The matching pin, or null when none remains.
   */
  private fun List<MediaMarker>.openPin(mediaIds: Set<String>): MediaMarker? = find { pin ->
    pin.media.any { it.id in mediaIds }
  }

  /** Identifiers of this pin's media, used to preserve the open pin across updates. */
  private fun MediaMarker.mediaIds(): Set<String> = media.mapTo(mutableSetOf()) { it.id }

  private companion object {
    const val TAG = "MediaMapViewModel"
  }

  override fun onCleared() {
    playback.release()
    super.onCleared()
  }
}
