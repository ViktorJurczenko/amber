// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.patient.guidance

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.se.amber.R
import com.github.se.amber.data.appointment.AppointmentRepository
import com.github.se.amber.data.appointment.AppointmentRepositoryProvider
import com.github.se.amber.data.circle.ActiveCircleRepository
import com.github.se.amber.data.circle.ActiveCircleRepositoryProvider
import com.github.se.amber.data.circle.SavedPlacesRepository
import com.github.se.amber.data.circle.SavedPlacesRepositoryProvider
import com.github.se.amber.data.directions.RouteError
import com.github.se.amber.data.directions.RouteRepository
import com.github.se.amber.data.directions.RouteRepositoryProvider
import com.github.se.amber.data.location.LocationUpdate
import com.github.se.amber.data.location.LocationUpdatesRepository
import com.github.se.amber.data.location.LocationUpdatesRepositoryProvider
import com.github.se.amber.data.location.MediaLocationRepository
import com.github.se.amber.data.location.MediaLocationRepositoryProvider
import com.github.se.amber.data.location.PlaceSearchRepository
import com.github.se.amber.data.location.PlaceSearchRepositoryProvider
import com.github.se.amber.data.profile.ProfileRepository
import com.github.se.amber.data.profile.ProfileRepositoryProvider
import com.github.se.amber.model.appointment.Appointment
import com.github.se.amber.model.calendar.CalendarStatus
import com.github.se.amber.model.calendar.statusAt
import com.github.se.amber.model.directions.Maneuver
import com.github.se.amber.model.directions.OFF_ROUTE_METERS
import com.github.se.amber.model.directions.Route
import com.github.se.amber.model.directions.RoutePoint
import com.github.se.amber.model.directions.RouteProgress
import com.github.se.amber.model.directions.isSamePlaceAs
import com.github.se.amber.model.directions.maneuverAfter
import com.github.se.amber.model.directions.progressAt
import com.github.se.amber.model.directions.toRoutePointOrNull
import com.github.se.amber.model.location.DevicePosition
import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation
import com.github.se.amber.model.location.MediaMarker
import com.github.se.amber.model.location.Place
import com.github.se.amber.model.location.centerOrNull
import com.github.se.amber.model.location.pointOrNull
import com.github.se.amber.model.validation.InputValidation
import com.github.se.amber.ui.theme.isPlaceQueryLongEnough
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How many positions in a row must be off the route before a new route is asked for. One alone may
 * be the GPS jumping.
 */
internal const val OFF_ROUTE_POSITIONS_BEFORE_NEW_ROUTE = 3

/**
 * How many new routes one guidance can ask for. Each counts toward the daily route limit, so a
 * patient walking the wrong way for long doesn't use them all.
 */
internal const val MAX_NEW_ROUTES = 3

/**
 * How many positions in a row must be at the destination before the guidance ends. One alone may be
 * the GPS jumping, and arriving stops the GPS, so the patient would be left across the street.
 */
internal const val ARRIVED_POSITIONS_BEFORE_ARRIVAL = 2

/**
 * The worst accuracy, in meters, at which a position still moves the guidance on. A worse one is
 * too far off to tell which street the patient is in. The phone is within its accuracy only about
 * two times out of three, so a position this precise can still read more than [OFF_ROUTE_METERS]
 * off; what keeps one such position from using up the new routes is that going off the route takes
 * [OFF_ROUTE_POSITIONS_BEFORE_NEW_ROUTE] positions in a row.
 */
internal const val GUIDANCE_MAX_ACCURACY_METERS = OFF_ROUTE_METERS

/** How many days, from today, the next appointment is looked for in. Today only. */
internal const val GUIDANCE_APPOINTMENT_DAYS = 1

/** How long the patient must stop typing before their search is sent. */
private val SEARCH_DEBOUNCE = 300.milliseconds

/**
 * How long a search waits for the patient's position, to look around where they are. Past it, the
 * search looks around their saved places instead, rather than keep the patient waiting.
 */
internal val SEARCH_POSITION_WAIT = 1.seconds

private const val TAG = "GuidanceViewModel"

/** Where a destination comes from, so the screen can show it with its own icon. */
enum class GuidanceDestinationKind {
  APPOINTMENT,
  SAVED_PLACE,
  MEMORY,
  SEARCH,
}

/**
 * A place the patient can be guided to.
 *
 * @param id the id of what it comes from (appointment, saved place or pin), or its index in the
 *   search results.
 * @param name what the patient sees: the appointment title, the place name as the user typed it,
 *   or, for a search result, what the patient searched for.
 * @param point where to go.
 * @param kind where it comes from.
 * @param address the full address of a search result, to tell results apart and check the place.
 */
data class GuidanceDestination(
    val id: String,
    val name: String,
    val point: RoutePoint,
    val kind: GuidanceDestinationKind,
    val address: String? = null,
)

/**
 * Why the patient can't be guided, with the message the screen shows.
 *
 * @property messageRes the message, as a string resource.
 */
enum class GuidanceProblem(@param:StringRes val messageRes: Int) {
  NO_PERMISSION(R.string.guidanceProblemNoPermission),
  LOCATION_OFF(R.string.guidanceProblemLocationOff),
  NO_POSITION(R.string.guidanceProblemNoPosition),
  IMPRECISE_LOCATION(R.string.guidanceProblemImpreciseLocation),
  OFFLINE(R.string.guidanceProblemOffline),
  NO_ROUTE(R.string.guidanceProblemNoRoute),
  DAILY_LIMIT(R.string.guidanceProblemDailyLimit),
  UNKNOWN(R.string.guidanceProblemUnknown),
}

/** Where the patient is in the guidance, from choosing where to go to arriving. */
sealed interface GuidancePhase {

  /** The patient picks where to go. */
  data object Choosing : GuidancePhase

  /** Finding the patient's position, then the route to [destination]. */
  data class LoadingRoute(val destination: GuidanceDestination) : GuidancePhase

  /** The route is found: the screen asks the patient to start, with its walk time. */
  data class Confirming(val destination: GuidanceDestination, val route: Route) : GuidancePhase

  /**
   * The patient walks [route] to [destination].
   *
   * @param stepIndex the step they are walking, an index of [Route.steps].
   * @param nextManeuver what to do at the end of that step; null when the destination comes next.
   *   Kept as a parameter, not computed from [stepIndex], so the screen's tests and previews can
   *   show each arrow; the guidance always sets it with [Route.maneuverAfter].
   * @param metersToNextManeuver how far the end of that step is.
   * @param isOffRoute whether they are away from the route line.
   * @param isLocationOff whether the location was turned off; guidance goes on once it is back on.
   * @param isFindingNewRoute whether a new route is being asked for, after they went off the route.
   * @param position where the patient last was, so the map can follow them; null until a position
   *   precise enough comes.
   */
  data class Guiding(
      val destination: GuidanceDestination,
      val route: Route,
      val stepIndex: Int = 0,
      val nextManeuver: Maneuver? = route.maneuverAfter(0),
      val metersToNextManeuver: Int =
          route.steps.firstOrNull()?.distanceMeters ?: route.distanceMeters,
      val isOffRoute: Boolean = false,
      val isLocationOff: Boolean = false,
      val isFindingNewRoute: Boolean = false,
      val position: RoutePoint? = null,
  ) : GuidancePhase

  /** The patient is at [destination]. */
  data class Arrived(val destination: GuidanceDestination) : GuidancePhase

  /**
   * The patient can't be guided to [destination]. No default destination: a problem always comes
   * from trying to go to one.
   */
  data class Problem(val problem: GuidanceProblem, val destination: GuidanceDestination) :
      GuidancePhase
}

/**
 * UI state of the guidance screen.
 *
 * @param phase where the patient is in the guidance.
 * @param destinations the places to choose from: today's next appointment with a place, then the
 *   saved places, then the memory places, each by name. A place listed earlier hides a later one at
 *   the same spot.
 * @param destinationsErrorRes why some places are missing (the profile, or one of the places, could
 *   not be read), as a string resource, or null.
 * @param searchQuery the address typed in the search field.
 * @param searchResults the places found for the typed address.
 * @param isSearching whether a search is waiting for the patient to stop typing, or running.
 * @param searchErrorRes why the last search failed, as a string resource, or null.
 * @param noSearchResults whether the search for the typed address found no place.
 */
data class GuidanceUIState(
    val phase: GuidancePhase = GuidancePhase.Choosing,
    val destinations: List<GuidanceDestination> = emptyList(),
    @param:StringRes val destinationsErrorRes: Int? = null,
    val searchQuery: String = "",
    val searchResults: List<GuidanceDestination> = emptyList(),
    val isSearching: Boolean = false,
    @param:StringRes val searchErrorRes: Int? = null,
    val noSearchResults: Boolean = false,
)

/**
 * Guides the patient step by step to a place that matters to them.
 *
 * The patient chooses a destination, the route is found from their position, and once they start,
 * each new position moves the guidance on: the next step, a new route when they keep walking the
 * wrong way, and arrival. The GPS only runs while finding the first position and while guiding, and
 * stops on arrival, on a problem, and when the patient stops. Locking the phone doesn't stop it, so
 * the guidance is still there when the patient unlocks it. A search also reads one position, for at
 * most [SEARCH_POSITION_WAIT], to look around where the patient is.
 *
 * @param routeRepository finds the walking routes.
 * @param locationUpdatesRepository gives the patient's position, and whether they allowed it.
 * @param placeSearchRepository finds places from a typed address.
 * @param savedPlacesRepository gives the saved places of the circle.
 * @param mediaLocationRepository gives the memory places of the circle.
 * @param appointmentRepository gives today's appointments of the circle.
 * @param profileRepository gives the signed-in patient's circles.
 * @param activeCircleRepository picks which of their circles to use.
 * @param nowMillis gives the current time, so tests can choose it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GuidanceViewModel(
    private val routeRepository: RouteRepository = RouteRepositoryProvider.default.repository,
    private val locationUpdatesRepository: LocationUpdatesRepository =
        LocationUpdatesRepositoryProvider.default.repository,
    private val placeSearchRepository: PlaceSearchRepository =
        PlaceSearchRepositoryProvider.default.repository,
    private val savedPlacesRepository: SavedPlacesRepository =
        SavedPlacesRepositoryProvider.default.repository,
    private val mediaLocationRepository: MediaLocationRepository =
        MediaLocationRepositoryProvider.default.repository,
    private val appointmentRepository: AppointmentRepository =
        AppointmentRepositoryProvider.default.repository,
    private val profileRepository: ProfileRepository = ProfileRepositoryProvider.default.repository,
    private val activeCircleRepository: ActiveCircleRepository =
        ActiveCircleRepositoryProvider.default.repository,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ViewModel() {

  private val _uiState = MutableStateFlow(GuidanceUIState())
  val uiState: StateFlow<GuidanceUIState> = _uiState.asStateFlow()

  private var phase: GuidancePhase
    get() = _uiState.value.phase
    set(value) = _uiState.update { it.copy(phase = value) }

  // Finds the route, then follows the position while guiding
  private var guidanceJob: Job? = null
  private var newRouteJob: Job? = null
  private var offRoutePositions = 0
  private var arrivedPositions = 0
  private var newRoutes = 0
  // Waits for the patient to stop typing, then searches
  private var searchJob: Job? = null

  init {
    loadDestinations()
  }

  /**
   * Stores [query] as the address to search for, and searches it once the patient stops typing, as
   * the media upload does: the search goes over the network, so not on every key. Too short a query
   * clears the results.
   *
   * @param query the text typed in the search field, cut at
   *   [InputValidation.PLACE_QUERY_MAX_LENGTH] as in the media upload.
   */
  fun setSearchQuery(query: String) {
    searchJob?.cancel()
    val cleaned = InputValidation.PLACE_QUERY.clean(query)
    val willSearch = isPlaceQueryLongEnough(cleaned)
    _uiState.update {
      it.copy(
          searchQuery = cleaned,
          searchResults = emptyList(),
          isSearching = willSearch,
          searchErrorRes = null,
          noSearchResults = false,
      )
    }
    if (willSearch) {
      searchJob = viewModelScope.launch {
        delay(SEARCH_DEBOUNCE)
        searchPlaces(cleaned)
      }
    }
  }

  /**
   * Searches the typed address now, without waiting for the patient to stop typing. The screen
   * calls it for "Try again" after a failed search and for the keyboard's search key; typing goes
   * through [setSearchQuery].
   */
  fun retryPlaceSearch() {
    val query = _uiState.value.searchQuery
    if (!isPlaceQueryLongEnough(query)) return
    searchJob?.cancel()
    _uiState.update { it.copy(isSearching = true, searchErrorRes = null, noSearchResults = false) }
    searchJob = viewModelScope.launch { searchPlaces(query) }
  }

  /**
   * Shows the places found for [query], looking first around where the patient is: they walk from
   * there. Without their position, it looks around the circle's saved places. A newer search
   * cancels this one before it shows.
   */
  private suspend fun searchPlaces(query: String) {
    placeSearchRepository
        .searchNear(query, near = patientPositionOrNull() ?: savedPlacesCenter())
        .onSuccess { places ->
          val found = places.mapIndexedNotNull { index, place ->
            place.toSearchResult(index, query)
          }
          _uiState.update {
            it.copy(searchResults = found, isSearching = false, noSearchResults = found.isEmpty())
          }
        }
        .onFailure { e ->
          Log.e(TAG, "Error searching for a place", e)
          _uiState.update {
            it.copy(isSearching = false, searchErrorRes = R.string.guidanceSearchError)
          }
        }
  }

  /**
   * Where the patient is, to search around: the first position the phone gives within
   * [SEARCH_POSITION_WAIT], however imprecise, as the search only looks around it first. Null
   * without the permission, with the location off, or when no position comes in time. The GPS stops
   * as soon as a position comes.
   */
  private suspend fun patientPositionOrNull(): GeoLocation? {
    if (
        !locationUpdatesRepository.hasPermission() || !locationUpdatesRepository.isLocationEnabled()
    ) {
      return null
    }
    return try {
      withTimeoutOrNull(SEARCH_POSITION_WAIT) {
            locationUpdatesRepository
                .observeLocation()
                .filterIsInstance<LocationUpdate.Position>()
                .first()
                .position
          }
          ?.let { GeoLocation(lat = it.lat, lng = it.lng) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // The search still works without it, around the saved places
      Log.w(TAG, "No position to search around", e)
      null
    }
  }

  /**
   * The middle of the circle's saved places, to search around when the patient's position isn't
   * known.
   */
  private fun savedPlacesCenter(): GeoLocation? =
      _uiState.value.destinations
          .filter { it.kind == GuidanceDestinationKind.SAVED_PLACE }
          .map { GeoLocation(lat = it.point.lat, lng = it.point.lng) }
          .centerOrNull()

  /**
   * Finds the route to [destination] from the patient's position, to confirm before starting. Stops
   * whatever was going on first. Shows a problem instead without the permission or the location, or
   * when the position or the route can't be found.
   *
   * @param destination where the patient chose to go.
   */
  fun chooseDestination(destination: GuidanceDestination) {
    stopJobs()
    val problem =
        when {
          !locationUpdatesRepository.hasPermission() -> GuidanceProblem.NO_PERMISSION
          !locationUpdatesRepository.isLocationEnabled() -> GuidanceProblem.LOCATION_OFF
          else -> null
        }
    if (problem != null) {
      showProblem(problem, destination)
      return
    }
    phase = GuidancePhase.LoadingRoute(destination)
    guidanceJob = viewModelScope.launch {
      val from =
          when (val first = firstPosition()) {
            is FirstPosition.Found -> first.point
            is FirstPosition.Missing -> {
              showProblem(first.problem, destination)
              return@launch
            }
          }
      routeRepository
          .walkingRoute(from, destination.point)
          .onSuccess { phase = GuidancePhase.Confirming(destination, it) }
          .onFailure {
            Log.e(TAG, "Error finding the route", it)
            showProblem(problemFor(it), destination)
          }
    }
  }

  /**
   * Starts guiding on the confirmed route, and follows the position until the patient arrives,
   * stops, or the GPS fails, which shows a problem. Does nothing unless a route is being confirmed,
   * so a late or second tap on Go doesn't start again.
   */
  fun startGuidance() {
    val confirming = phase as? GuidancePhase.Confirming ?: return
    offRoutePositions = 0
    arrivedPositions = 0
    newRoutes = 0
    phase = GuidancePhase.Guiding(confirming.destination, confirming.route)
    guidanceJob = viewModelScope.launch {
      try {
        locationUpdatesRepository.observeLocation().collect(::onLocationUpdate)
      } catch (e: CancellationException) {
        throw e
      } catch (e: SecurityException) {
        Log.e(TAG, "No permission to follow the position", e)
        showProblem(GuidanceProblem.NO_PERMISSION, confirming.destination)
      } catch (e: Exception) {
        Log.e(TAG, "Error following the position", e)
        showProblem(GuidanceProblem.NO_POSITION, confirming.destination)
      }
    }
  }

  /** Stops whatever is going on, the GPS included, and goes back to choosing where to go. */
  fun stop() {
    stopJobs()
    phase = GuidancePhase.Choosing
  }

  /**
   * Tries the destination of the current problem again, for example once the location is turned on.
   * Does nothing without a problem, so a late answer to the permission dialog can't stop a guidance
   * going on.
   */
  fun retry() {
    val problem = phase as? GuidancePhase.Problem ?: return
    chooseDestination(problem.destination)
  }

  /** The first position the GPS gives, or why there is none. */
  private sealed interface FirstPosition {
    data class Found(val point: RoutePoint) : FirstPosition

    data class Missing(val problem: GuidanceProblem) : FirstPosition
  }

  /**
   * Waits for the patient's first position. Doesn't change the phase: the caller shows the problem.
   * An imprecise last known position is skipped for a new one, which may be precise. A new one too
   * imprecise to guide with is refused: with only the approximate location allowed, every position
   * is, so the guidance would never move on, without telling the patient why.
   *
   * @return the position, or the problem: the location turned off, only the approximate location,
   *   no permission, or the GPS failing.
   */
  private suspend fun firstPosition(): FirstPosition =
      try {
        val update =
            locationUpdatesRepository.observeLocation().first {
              it != LocationUpdate.Searching &&
                  !(it is LocationUpdate.Position &&
                      it.position.isLastKnown &&
                      !it.position.isPreciseForGuidance())
            }
        when {
          update !is LocationUpdate.Position -> FirstPosition.Missing(GuidanceProblem.LOCATION_OFF)
          !update.position.isPreciseForGuidance() ->
              FirstPosition.Missing(GuidanceProblem.IMPRECISE_LOCATION)
          else -> FirstPosition.Found(update.position.toRoutePoint())
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: SecurityException) {
        Log.e(TAG, "No permission to read the position", e)
        FirstPosition.Missing(GuidanceProblem.NO_PERMISSION)
      } catch (e: Exception) {
        Log.e(TAG, "Error reading the position", e)
        FirstPosition.Missing(GuidanceProblem.NO_POSITION)
      }

  /**
   * Stops the GPS and any route loading, then shows [problem]. Every problem goes through here, so
   * none can leave a new route loading for a guidance that is over.
   *
   * @param problem why the patient can't be guided.
   * @param destination where they were going, to try again.
   */
  private fun showProblem(problem: GuidanceProblem, destination: GuidanceDestination) {
    stopJobs()
    phase = GuidancePhase.Problem(problem, destination)
  }

  /**
   * Moves the guidance on with [update]. A position not precise enough, or none, only says whether
   * the location is off. A usable one ends the guidance after [ARRIVED_POSITIONS_BEFORE_ARRIVAL]
   * positions in a row at the destination, or moves it on with [movedTo], and asks for a new route
   * after [OFF_ROUTE_POSITIONS_BEFORE_NEW_ROUTE] positions off the route in a row, at most
   * [MAX_NEW_ROUTES] times.
   *
   * @param update what the GPS sent.
   */
  private fun onLocationUpdate(update: LocationUpdate) {
    val guiding = phase as? GuidancePhase.Guiding ?: return
    val position = (update as? LocationUpdate.Position)?.position
    if (position == null || !position.isUsableForGuidance()) {
      phase = guiding.copy(isLocationOff = update == LocationUpdate.LocationOff)
      return
    }
    val point = position.toRoutePoint()
    val progress = guiding.route.progressAt(point, guiding.stepIndex)
    arrivedPositions = if (progress.hasArrived) arrivedPositions + 1 else 0
    if (arrivedPositions >= ARRIVED_POSITIONS_BEFORE_ARRIVAL) {
      stopJobs()
      phase = GuidancePhase.Arrived(guiding.destination)
      return
    }
    offRoutePositions = if (progress.isOffRoute) offRoutePositions + 1 else 0
    val needsNewRoute =
        offRoutePositions >= OFF_ROUTE_POSITIONS_BEFORE_NEW_ROUTE &&
            !guiding.isFindingNewRoute &&
            newRoutes < MAX_NEW_ROUTES
    val moved = guiding.movedTo(point, progress)
    phase = if (needsNewRoute) moved.copy(isFindingNewRoute = true) else moved
    if (needsNewRoute) findNewRoute(point, guiding.destination)
  }

  /**
   * Asks for a new route from [from], where the patient went off the route, and counts it toward
   * [MAX_NEW_ROUTES]. The guidance goes on with the old route while it loads, and keeps it if none
   * comes. The new one keeps the position and whether the location is off: the GPS only sends the
   * location's setting again when it changes.
   *
   * @param from the patient's position, off the route.
   * @param destination where they are going.
   */
  private fun findNewRoute(from: RoutePoint, destination: GuidanceDestination) {
    newRoutes++
    offRoutePositions = 0
    newRouteJob = viewModelScope.launch {
      val result = routeRepository.walkingRoute(from, destination.point)
      val current = phase as? GuidancePhase.Guiding ?: return@launch
      phase =
          result.fold(
              onSuccess = {
                // Positions off the old route, received while waiting, say nothing about the new
                // one
                offRoutePositions = 0
                GuidancePhase.Guiding(
                    current.destination,
                    it,
                    isLocationOff = current.isLocationOff,
                    position = current.position,
                )
              },
              onFailure = {
                Log.e(TAG, "Error finding a new route", it)
                current.copy(isFindingNewRoute = false)
              },
          )
    }
  }

  /** Stops the GPS and any route loading, without changing the phase. */
  private fun stopJobs() {
    guidanceJob?.cancel()
    newRouteJob?.cancel()
    guidanceJob = null
    newRouteJob = null
  }

  /**
   * Follows the active circle and keeps [GuidanceUIState.destinations] up to date. Without a
   * profile, no place is listed and [GuidanceUIState.destinationsErrorRes] says so.
   */
  private fun loadDestinations() {
    viewModelScope.launch {
      val profile =
          profileRepository
              .getCurrentProfile()
              .onFailure { e -> Log.e(TAG, "Error fetching profile", e) }
              .getOrNull()
      if (profile == null) {
        showDestinationsError()
        return@launch
      }
      activeCircleRepository
          .activeCircleId(profile.uid, profile.circleIds)
          .distinctUntilChanged()
          .flatMapLatest { circleId ->
            // A new circle loads its own places: an error of the previous one no longer applies
            _uiState.update { it.copy(destinationsErrorRes = null) }
            if (circleId == null) flowOf(emptyList()) else destinationsOf(circleId)
          }
          .collect { destinations -> _uiState.update { it.copy(destinations = destinations) } }
    }
  }

  /**
   * The destinations of [circleId], in the order of [GuidanceUIState.destinations]. Each source
   * shows as soon as it loads. One that fails is left out without stopping the others, and sets
   * [GuidanceUIState.destinationsErrorRes].
   */
  private fun destinationsOf(circleId: String): Flow<List<GuidanceDestination>> =
      combine(
          nextAppointment(circleId).orOnError(null, "appointments"),
          savedPlacesRepository.observePlaces(circleId).orOnError(emptyList(), "saved places"),
          mediaLocationRepository.observeMarkers(circleId).orOnError(emptyList(), "memory places"),
      ) { appointment, places, pins ->
        val saved = places.mapNotNull { it.toDestination() }.sortedBy { it.name }
        val memories = pins.mapNotNull { it.toDestination() }.sortedBy { it.name }
        (listOfNotNull(appointment?.toDestination()) + saved + memories).withoutSamePlaces()
      }

  /**
   * Today's next appointment that isn't over and has a place. It follows the appointments as they
   * change. Today is read once, when the list starts (when the screen opens or the circle changes),
   * in the repository's zone. The time is read on each change, not on a timer, so one that ends
   * while the screen stays open is listed until the next change.
   */
  private fun nextAppointment(circleId: String): Flow<Appointment?> {
    val today = Instant.ofEpochMilli(nowMillis()).atZone(appointmentRepository.zone()).toLocalDate()
    return appointmentRepository
        .observeOccurrences(circleId, today, GUIDANCE_APPOINTMENT_DAYS)
        .map { occurrences ->
          val now = nowMillis()
          occurrences
              .map { it.value }
              .firstOrNull {
                it.statusAt(now) != CalendarStatus.PASSED && it.location?.pointOrNull() != null
              }
        }
  }

  /**
   * Starts with [fallback], so the other sources show without waiting for this one. If the flow
   * fails, it goes on with [fallback], logged, and the screen is told some places are missing.
   */
  private fun <T> Flow<T>.orOnError(fallback: T, what: String): Flow<T> = onStart {
    emit(fallback)
  }
      .catch { e ->
        Log.e(TAG, "Error loading the $what", e)
        showDestinationsError()
        emit(fallback)
      }

  private fun showDestinationsError() {
    _uiState.update { it.copy(destinationsErrorRes = R.string.guidanceDestinationsError) }
  }
}

/** The route error's message for the patient. */
private fun problemFor(error: Throwable): GuidanceProblem =
    when (error) {
      RouteError.Network -> GuidanceProblem.OFFLINE
      RouteError.NoRoute -> GuidanceProblem.NO_ROUTE
      RouteError.DailyLimit -> GuidanceProblem.DAILY_LIMIT
      else -> GuidanceProblem.UNKNOWN
    }

/**
 * Whether this position is fresh and precise enough to move the guidance on. Unlike the map and the
 * saved places, which use isPreciseWithin, an unknown accuracy is trusted: some phones never give
 * one, and ignoring their positions would stop the guidance altogether, while the map only loses a
 * nice-to-have.
 */
private fun DevicePosition.isUsableForGuidance(): Boolean = !isLastKnown && isPreciseForGuidance()

/** Whether this position's accuracy is unknown or within [GUIDANCE_MAX_ACCURACY_METERS]. */
private fun DevicePosition.isPreciseForGuidance(): Boolean =
    accuracyMeters == null || accuracyMeters <= GUIDANCE_MAX_ACCURACY_METERS

private fun DevicePosition.toRoutePoint() = RoutePoint(lat, lng)

/**
 * This guidance at [point], where [progress] says the patient is on its route. Only a position on
 * the route changes the step: one off it would pick the nearest step, which is never gone back, so
 * a single stray position could skip a turn for good.
 *
 * @param point the patient's position.
 * @param progress where [point] is along the route, from [progressAt].
 * @return the guidance with the position, the location back on, and, on the route, the step, its
 *   maneuver and the distance to it; off the route, the same step marked off the route.
 */
internal fun GuidancePhase.Guiding.movedTo(
    point: RoutePoint,
    progress: RouteProgress,
): GuidancePhase.Guiding =
    if (progress.isOffRoute) {
      copy(isOffRoute = true, isLocationOff = false, position = point)
    } else {
      copy(
          stepIndex = progress.stepIndex,
          nextManeuver = route.maneuverAfter(progress.stepIndex),
          metersToNextManeuver = progress.metersToStepEnd,
          isOffRoute = false,
          isLocationOff = false,
          position = point,
      )
    }

/** Keeps the first destination at each place, in the order of the list. */
private fun List<GuidanceDestination>.withoutSamePlaces(): List<GuidanceDestination> =
    fold(emptyList()) { kept, next ->
      if (kept.any { it.point.isSamePlaceAs(next.point) }) kept else kept + next
    }

private fun Appointment.toDestination(): GuidanceDestination? =
    location?.toRoutePointOrNull()?.let {
      GuidanceDestination(id, title, it, GuidanceDestinationKind.APPOINTMENT)
    }

private fun Place.toDestination(): GuidanceDestination? =
    location.toRoutePointOrNull()?.let {
      GuidanceDestination(id, name, it, GuidanceDestinationKind.SAVED_PLACE)
    }

/** A pin without a place name is left out: the patient couldn't tell where it is. */
private fun MediaMarker.toDestination(): GuidanceDestination? =
    placeName
        ?.takeIf { it.isNotBlank() }
        ?.let { GuidanceDestination(id, it, RoutePoint(lat, lng), GuidanceDestinationKind.MEMORY) }

/**
 * A search result, named by what the patient searched for: "EPFL" means more to them than the
 * place's own name ("EPFL - Swiss Federal Technology Institute of Lausanne"), and its address is
 * kept to tell results apart. So one without an address is left out: it would look the same as the
 * others.
 */
private fun FoundPlace.toSearchResult(index: Int, query: String): GuidanceDestination? {
  val point = location.toRoutePointOrNull()
  val address = address?.takeIf { it.isNotBlank() }
  if (point == null || address == null) return null
  return GuidanceDestination(
      index.toString(),
      query.trim(),
      point,
      GuidanceDestinationKind.SEARCH,
      address = address,
  )
}
