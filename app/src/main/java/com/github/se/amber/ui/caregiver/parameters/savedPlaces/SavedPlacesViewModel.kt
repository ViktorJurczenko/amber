// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.
// Modified by Yuhan YANG, with assistance from Cursor.
// Modified by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.caregiver.parameters.savedPlaces

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.se.amber.R
import com.github.se.amber.data.circle.ActiveCircleRepository
import com.github.se.amber.data.circle.ActiveCircleRepositoryProvider
import com.github.se.amber.data.circle.PlaceWrite
import com.github.se.amber.data.circle.SavedPlacesRepository
import com.github.se.amber.data.circle.SavedPlacesRepositoryProvider
import com.github.se.amber.data.location.LocationUpdate
import com.github.se.amber.data.location.LocationUpdatesRepository
import com.github.se.amber.data.location.LocationUpdatesRepositoryProvider
import com.github.se.amber.data.location.PlaceSearchRepository
import com.github.se.amber.data.location.PlaceSearchRepositoryProvider
import com.github.se.amber.data.profile.ProfileRepository
import com.github.se.amber.data.profile.ProfileRepositoryProvider
import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation
import com.github.se.amber.model.location.Place
import com.github.se.amber.model.location.centerOrNull
import com.github.se.amber.model.location.isPreciseWithin
import com.github.se.amber.model.validation.InputValidation
import com.github.se.amber.ui.theme.isPlaceQueryLongEnough
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * UI state of the caregiver's Saved places screen. The errors are string resources, which the
 * screen resolves in the app language.
 */
sealed interface SavedPlacesUIState {
  data object Loading : SavedPlacesUIState

  /** Nothing can be shown: [errorMsgRes] replaces the screen, with a Retry button. */
  data class BlockingError(@param:StringRes val errorMsgRes: Int) : SavedPlacesUIState

  /**
   * The saved [places], by name. While a place is being added: the address search's text
   * [addQuery], cleaned as it is typed, [searchResults] of the search, [isSearching] while it runs,
   * and [here] for "I'm here now". [errorMsgRes] is a message to show once, then clear with
   * [SavedPlacesViewModel.clearErrorMsg].
   *
   * [feedLost] means the list stopped updating after an error: [places] are the last ones known.
   * The screen shows it with a Retry button calling [SavedPlacesViewModel.retry], the only way to
   * get a live list again; [SavedPlacesViewModel.clearErrorMsg] doesn't end it. Meanwhile adding,
   * renaming and deleting are refused, since the change would never show in the list.
   */
  data class Content(
      val places: List<Place>,
      val addQuery: String = "",
      val searchResults: List<FoundPlace> = emptyList(),
      val isSearching: Boolean = false,
      val here: HereState = HereState.Idle,
      @param:StringRes val errorMsgRes: Int? = null,
      val feedLost: Boolean = false,
  ) : SavedPlacesUIState
}

/** Where "I'm here now" is at. Every way it can end leaves [Locating]. */
sealed interface HereState {
  data object Idle : HereState

  /** Waiting for a precise position, at most [HERE_TIMEOUT_MILLIS]. */
  data object Locating : HereState

  /** The caregiver is at [location]: the screen can save it with a name. */
  data class Found(val location: GeoLocation) : HereState

  /** The user didn't let the app read the location: the screen can ask, then try again. */
  data object NoPermission : HereState

  /** The location is turned off in the phone's settings. */
  data object LocationOff : HereState

  /**
   * No position precise to [HERE_MAX_ACCURACY_METERS] came in time, for example indoors or with
   * only the approximate location allowed. The screen can suggest the address search instead.
   */
  data object NotFound : HereState
}

/**
 * Single place chosen in the add dialog: a search suggestion if one was tapped, otherwise the GPS
 * point from "I'm here now". Null when neither is set, so Save must stay disabled.
 */
internal fun selectedLocationToSave(
    pickedLocation: GeoLocation? = null,
    here: HereState = HereState.Idle,
): GeoLocation? = pickedLocation ?: (here as? HereState.Found)?.location

/** How precise "I'm here now" must be: the patient is walked to this point. */
internal const val HERE_MAX_ACCURACY_METERS = 50.0

/** How long "I'm here now" waits for a precise position. */
internal const val HERE_TIMEOUT_MILLIS = 30_000L

/** How long the caregiver must pause typing before an address search is sent. */
internal val PLACE_SEARCH_DEBOUNCE = 300.milliseconds

/**
 * Lets a caregiver keep the saved places of their active care circle: the live list, adding a place
 * found by address or where they stand, renaming and deleting one. Switching the active circle
 * shows the places of the new one.
 *
 * Writes don't wait for the server (see [SavedPlacesRepository.addPlace]), so there is no saving
 * state: a place shows up in the list at once. If the server refuses one later, the place goes away
 * again and the save or delete message is shown (see [SavedPlacesRepository.writeFailures]).
 *
 * A supplied [initialState] is used only by previews and screen tests and skips automatic loading.
 *
 * @param initialState Optional preview / test state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedPlacesViewModel(
    initialState: SavedPlacesUIState? = null,
    placesRepository: SavedPlacesRepository? = null,
    profileRepository: ProfileRepository? = null,
    activeCircleRepository: ActiveCircleRepository? = null,
    placeSearchRepository: PlaceSearchRepository? = null,
    locationUpdatesRepository: LocationUpdatesRepository? = null,
    private val placeSearchDebounce: Duration = PLACE_SEARCH_DEBOUNCE,
) : ViewModel() {

  /**
   * No-argument constructor for [androidx.lifecycle.viewmodel.compose.viewModel]. The debounce
   * parameter is a value class, so Java reflection cannot see a generated empty constructor.
   */
  constructor() : this(initialState = null)

  // Capture constructor args so lazy defaults can fall back without shadowing.
  private val placesRepositoryOverride = placesRepository
  private val profileRepositoryOverride = profileRepository
  private val activeCircleRepositoryOverride = activeCircleRepository
  private val placeSearchRepositoryOverride = placeSearchRepository
  private val locationUpdatesRepositoryOverride = locationUpdatesRepository

  // Resolved lazily so preview/test ViewModels with only [initialState] never touch Firebase.
  private val placesRepository: SavedPlacesRepository by lazy {
    placesRepositoryOverride ?: SavedPlacesRepositoryProvider.default.repository
  }
  private val profileRepository: ProfileRepository by lazy {
    profileRepositoryOverride ?: ProfileRepositoryProvider.default.repository
  }
  private val activeCircleRepository: ActiveCircleRepository by lazy {
    activeCircleRepositoryOverride ?: ActiveCircleRepositoryProvider.default.repository
  }
  private val placeSearchRepository: PlaceSearchRepository by lazy {
    placeSearchRepositoryOverride ?: PlaceSearchRepositoryProvider.default.repository
  }
  private val locationUpdatesRepository: LocationUpdatesRepository by lazy {
    locationUpdatesRepositoryOverride ?: LocationUpdatesRepositoryProvider.default.repository
  }

  /** The places, or why there are none yet. */
  private sealed interface Loaded {
    data object Loading : Loaded

    data class Failed(@param:StringRes val errorMsgRes: Int) : Loaded

    data class Places(
        val circleId: String,
        val places: List<Place>,
        val feedLost: Boolean = false,
    ) : Loaded
  }

  private data class Form(
      val addQuery: String = "",
      val searchResults: List<FoundPlace> = emptyList(),
      val isSearching: Boolean = false,
      val here: HereState = HereState.Idle,
  )

  private val loaded = MutableStateFlow<Loaded>(Loaded.Loading)
  private val form = MutableStateFlow(Form())
  private val errorMsgRes = MutableStateFlow<Int?>(null)

  /** Fixed state for previews and screen tests when [initialState] was passed. */
  private val previewUiState: MutableStateFlow<SavedPlacesUIState>? = initialState?.let {
    MutableStateFlow(it)
  }

  val uiState: StateFlow<SavedPlacesUIState> =
      previewUiState?.asStateFlow()
          ?: combine(loaded, form, errorMsgRes) { loaded, form, errorMsgRes ->
                when (loaded) {
                  Loaded.Loading -> SavedPlacesUIState.Loading
                  is Loaded.Failed -> SavedPlacesUIState.BlockingError(loaded.errorMsgRes)
                  is Loaded.Places ->
                      SavedPlacesUIState.Content(
                          places = loaded.places,
                          addQuery = form.addQuery,
                          searchResults = form.searchResults,
                          isSearching = form.isSearching,
                          here = form.here,
                          errorMsgRes = errorMsgRes,
                          feedLost = loaded.feedLost,
                      )
                }
              }
              .stateIn(viewModelScope, SharingStarted.Eagerly, SavedPlacesUIState.Loading)

  private var loadJob: Job? = null
  private var searchJob: Job? = null
  private var hereJob: Job? = null

  /** Latest address field text; a search result is kept only if it still matches this. */
  private var addressQuery: String = ""

  init {
    if (initialState == null) {
      load()
      viewModelScope.launch {
        // Qualify with this so we use the lazy property, not the nullable constructor param.
        this@SavedPlacesViewModel.placesRepository.writeFailures.collect { failure ->
          Log.e(TAG, "The server refused a place write", failure.error)
          errorMsgRes.value =
              if (failure.write == PlaceWrite.DELETE) R.string.savedPlacesErrorDelete
              else R.string.savedPlacesErrorSave
        }
      }
    }
  }

  /**
   * Loads everything again and shows the loading state. Also ends
   * [SavedPlacesUIState.Content.feedLost]. No-op when the ViewModel was created with
   * [initialState].
   */
  fun retry() {
    if (previewUiState != null) return
    load()
  }

  /** Clears the message shown once. */
  fun clearErrorMsg() {
    val preview = previewUiState
    if (preview != null) {
      val current = preview.value
      if (current is SavedPlacesUIState.Content) {
        preview.value = current.copy(errorMsgRes = null)
      }
      return
    }
    errorMsgRes.value = null
  }

  /**
   * Sets the address search's text, cleaned by [InputValidation.PLACE_QUERY] as it is typed, and
   * searches it.
   */
  fun setAddressQuery(query: String) {
    val cleaned = InputValidation.PLACE_QUERY.clean(query)
    form.value = form.value.copy(addQuery = cleaned)
    searchAddress(cleaned)
  }

  /**
   * Shows [place], picked from the places found, by its name in the address field, and drops the
   * list. Typing means "I'm here now" is no longer the place to save.
   */
  fun pickSuggestion(place: FoundPlace) {
    clearHere()
    form.value = form.value.copy(addQuery = place.location.placeName.orEmpty())
    searchAddress("")
  }

  /**
   * Looks up [query] as an address once typing pauses for [PLACE_SEARCH_DEBOUNCE]. A newer query
   * cancels the previous wait/search. A short or blank query clears the results at once. A result
   * (or its error toast) is applied only if [query] is still the text in the field, so a slow older
   * search cannot replace a newer one. It looks around the circle's saved places first.
   */
  fun searchAddress(query: String) {
    searchJob?.cancel()
    addressQuery = query
    if (!isPlaceQueryLongEnough(query)) {
      form.value = form.value.copy(searchResults = emptyList(), isSearching = false)
      return
    }
    form.value = form.value.copy(isSearching = true)
    // Cancelled by a newer search or by closeForm
    searchJob = viewModelScope.launch {
      delay(placeSearchDebounce)
      if (!isActive || addressQuery != query) return@launch
      val near = (loaded.value as? Loaded.Places)?.places?.map { it.location }?.centerOrNull()
      val result = placeSearchRepository.searchNear(query, near)
      if (!isActive || addressQuery != query) return@launch
      form.value =
          form.value.copy(searchResults = result.getOrDefault(emptyList()), isSearching = false)
      result.onFailure { e ->
        Log.e(TAG, "Error searching an address", e)
        errorMsgRes.value = R.string.savedPlacesErrorSearch
      }
    }
  }

  /**
   * Finds where the caregiver stands, for "I'm here now". Ends in [HereState.Found], or says why
   * not. Without the permission, it ends at once in [HereState.NoPermission]: call it again once
   * the user allowed it.
   */
  fun locateHere() {
    hereJob?.cancel()
    if (!locationUpdatesRepository.hasPermission()) {
      setHere(HereState.NoPermission)
      return
    }
    setHere(HereState.Locating)
    // Cancelled by a new call or by closeForm, which set the state themselves
    hereJob = viewModelScope.launch {
      val result =
          try {
            withTimeoutOrNull(HERE_TIMEOUT_MILLIS) { firstPreciseUpdate() } ?: HereState.NotFound
          } catch (e: CancellationException) {
            throw e
          } catch (_: SecurityException) {
            HereState.NoPermission
          } catch (e: Exception) {
            // No position at all, e.g. without Google Play services
            Log.e(TAG, "Error reading the location", e)
            HereState.NotFound
          }
      setHere(result)
    }
  }

  /**
   * Drops a finished or in-progress "I'm here now" result. Used when the caregiver types an address
   * or picks a suggestion, so only one selected location stays active.
   */
  fun clearHere() {
    hereJob?.cancel()
    setHere(HereState.Idle)
  }

  /** Forgets the address search and "I'm here now", when the add form closes. */
  fun closeForm() {
    searchJob?.cancel()
    hereJob?.cancel()
    addressQuery = ""
    form.value = Form()
  }

  /** Saves a new place named [name] at [location], found by the search or by "I'm here now". */
  fun addPlace(name: String, location: GeoLocation) =
      write(R.string.savedPlacesErrorSave) { circleId ->
        placesRepository.addPlace(circleId, Place(name = name, location = location))
      }

  /** Gives [place] the new name [name]. Its location stays. */
  fun renamePlace(place: Place, name: String) =
      write(R.string.savedPlacesErrorSave) { circleId ->
        placesRepository.updatePlace(circleId, place.copy(name = name))
      }

  /** Deletes the place [placeId]. The screen asks "Are you sure?" before calling it. */
  fun deletePlace(placeId: String) =
      write(R.string.savedPlacesErrorDelete) { circleId ->
        placesRepository.deletePlace(circleId, placeId)
      }

  /**
   * Runs [save] (an add, rename or delete) on the loaded circle, and shows [failureMsgRes] if it
   * fails. Does nothing while the places aren't loaded: there is no circle to write to yet. Refused
   * with a message once the list stopped updating, since the change would never show.
   */
  private fun write(@StringRes failureMsgRes: Int, save: suspend (String) -> Result<*>) {
    val loadedPlaces = loaded.value as? Loaded.Places ?: return
    if (loadedPlaces.feedLost) {
      errorMsgRes.value = R.string.savedPlacesErrorStopped
      return
    }
    val circleId = loadedPlaces.circleId
    viewModelScope.launch {
      save(circleId).onFailure { e ->
        Log.e(TAG, "Error saving a place", e)
        errorMsgRes.value = failureMsgRes
      }
    }
  }

  private fun setHere(here: HereState) {
    form.value = form.value.copy(here = here)
  }

  /** The first position precise enough, or why there is none. Never a last known position. */
  private suspend fun firstPreciseUpdate(): HereState =
      locationUpdatesRepository
          .observeLocation()
          .map { update ->
            when (update) {
              LocationUpdate.LocationOff -> HereState.LocationOff
              LocationUpdate.Searching -> null
              is LocationUpdate.Position ->
                  update.position
                      .takeIf { !it.isLastKnown && it.isPreciseWithin(HERE_MAX_ACCURACY_METERS) }
                      ?.let { HereState.Found(GeoLocation(lat = it.lat, lng = it.lng)) }
            }
          }
          .filterNotNull()
          .firstOrNull() ?: HereState.NotFound

  /** Loads the profile, then follows the active circle and its places. */
  private fun load() {
    loadJob?.cancel()
    loaded.value = Loaded.Loading
    errorMsgRes.value = null
    loadJob = viewModelScope.launch {
      val profile =
          profileRepository.getCurrentProfile().getOrElse { e ->
            Log.e(TAG, "Error fetching profile", e)
            loaded.value = Loaded.Failed(R.string.savedPlacesErrorLoadProfile)
            return@launch
          }
              ?: run {
                loaded.value = Loaded.Failed(R.string.savedPlacesErrorNoProfile)
                return@launch
              }

      activeCircleRepository
          .activeCircleId(profile.uid, profile.circleIds)
          .distinctUntilChanged()
          .flatMapLatest { circleId ->
            if (circleId == null) flowOf(Loaded.Failed(R.string.savedPlacesErrorNoCircle))
            else placesOf(circleId)
          }
          .collect { loaded.value = it }
    }
  }

  /**
   * The places of [circleId] by name, starting with [Loaded.Loading]. If they stop with an error,
   * the places already shown stay, marked [Loaded.Places.feedLost] until [retry]: the listener is
   * gone, so nothing would update them. With none shown yet, the error replaces the screen.
   */
  private fun placesOf(circleId: String): Flow<Loaded> {
    var shown: Loaded.Places? = null
    return placesRepository
        .observePlaces(circleId)
        .map<List<Place>, Loaded> { places ->
          Loaded.Places(circleId, places.sortedBy { it.name.lowercase() }).also { shown = it }
        }
        .onStart { emit(Loaded.Loading) }
        .catch { e ->
          Log.e(TAG, "Error observing the places", e)
          emit(shown?.copy(feedLost = true) ?: Loaded.Failed(R.string.savedPlacesErrorLoad))
        }
  }

  private companion object {
    const val TAG = "SavedPlacesViewModel"
  }
}
