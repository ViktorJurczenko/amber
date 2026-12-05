// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.patient.guidance

import com.github.se.amber.R
import com.github.se.amber.data.appointment.FakeAppointmentRepository
import com.github.se.amber.data.circle.ActiveCircleRepository
import com.github.se.amber.data.circle.SavedPlacesRepository
import com.github.se.amber.data.directions.FakeRouteRepository
import com.github.se.amber.data.directions.RouteError
import com.github.se.amber.data.location.FakeLocationUpdatesRepository
import com.github.se.amber.data.location.FakeMediaLocationRepository
import com.github.se.amber.data.location.LocationUpdate
import com.github.se.amber.data.profile.ProfileRepository
import com.github.se.amber.model.appointment.Appointment
import com.github.se.amber.model.calendar.DEFAULT_DURATION_MINUTES
import com.github.se.amber.model.circle.CareCircle
import com.github.se.amber.model.directions.Maneuver
import com.github.se.amber.model.directions.OFF_ROUTE_METERS
import com.github.se.amber.model.directions.Route
import com.github.se.amber.model.directions.RoutePoint
import com.github.se.amber.model.directions.RouteStep
import com.github.se.amber.model.directions.TestRoutes.AT_END
import com.github.se.amber.model.directions.TestRoutes.END
import com.github.se.amber.model.directions.TestRoutes.FLAT_MAP_TOLERANCE_METERS
import com.github.se.amber.model.directions.TestRoutes.JITTER_METERS
import com.github.se.amber.model.directions.TestRoutes.LEG_METERS
import com.github.se.amber.model.directions.TestRoutes.L_ROUTE
import com.github.se.amber.model.directions.TestRoutes.OFF_FIRST_LEG
import com.github.se.amber.model.directions.TestRoutes.ON_FIRST_LEG
import com.github.se.amber.model.directions.TestRoutes.ON_SECOND_LEG
import com.github.se.amber.model.directions.TestRoutes.START
import com.github.se.amber.model.directions.TestRoutes.moved
import com.github.se.amber.model.directions.metersTo
import com.github.se.amber.model.directions.progressAt
import com.github.se.amber.model.location.DevicePosition
import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation
import com.github.se.amber.model.location.MediaMarker
import com.github.se.amber.model.location.Place
import com.github.se.amber.model.location.SAME_PLACE_RADIUS_METERS
import com.github.se.amber.model.location.TestPlaces
import com.github.se.amber.model.location.TestPlaces.JUST_INSIDE_SAME_PLACE_RADIUS
import com.github.se.amber.model.location.TestPlaces.latitude
import com.github.se.amber.model.location.TestPlaces.longitude
import com.github.se.amber.model.location.TestPlaces.movedNorth
import com.github.se.amber.model.location.centerOrNull
import com.github.se.amber.model.location.placeSearchNear
import com.github.se.amber.model.user.Person
import com.github.se.amber.model.user.Role
import com.github.se.amber.model.user.UserProfile
import com.github.se.amber.model.validation.InputValidation
import com.github.se.amber.ui.theme.MIN_PLACE_QUERY_LENGTH
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GuidanceViewModelTest {

  private val circle = CareCircle(id = "circle1", patientId = "patient")
  private val patient =
      UserProfile(
          uid = "patient",
          role = Role.PATIENT,
          person = Person(),
          circleIds = listOf("circle1"),
      )
  // Any day works: noon leaves room for appointments before and after
  private val today = LocalDate.now(ZoneOffset.UTC)
  private val now = today.atTime(LocalTime.NOON).toInstant(ZoneOffset.UTC).toEpochMilli()
  private val hour = 1.hours.inWholeMilliseconds

  private val routes = FakeRouteRepository()
  private val location = FakeLocationUpdatesRepository(permission = true)
  private val appointments = FakeAppointmentRepository(ZoneOffset.UTC)
  private val pins = FakeMediaLocationRepository()
  private val savedPlaces = mockk<SavedPlacesRepository>()
  private val profiles = mockk<ProfileRepository>()
  private val activeCircle = mockk<ActiveCircleRepository>()
  private var placeSearch = placeSearchNear { _, _ -> Result.success(emptyList()) }

  // Places to choose from, and what the search finds
  private val bakery = TestPlaces.LAUSANNE
  private val aunt = TestPlaces.GENEVA
  private val lake = bakery.nextDoor()
  private val doctor = aunt.nextDoor()

  private val endPlace =
      GuidanceDestination("end", "Pharmacy", END, GuidanceDestinationKind.SAVED_PLACE)
  // Precise enough to move the guidance on
  private val accuracy = (GUIDANCE_MAX_ACCURACY_METERS / 2).toFloat()

  private val dispatcher = UnconfinedTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
    coEvery { profiles.getCurrentProfile() } returns Result.success(patient)
    every { activeCircle.activeCircleId(any(), any()) } returns flowOf("circle1")
    every { savedPlaces.observePlaces(any()) } returns flowOf(emptyList())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun createViewModel() =
      GuidanceViewModel(
          routeRepository = routes,
          locationUpdatesRepository = location,
          placeSearchRepository =
              placeSearchNear { query, near -> placeSearch.searchNear(query, near) },
          savedPlacesRepository = savedPlaces,
          mediaLocationRepository = pins,
          appointmentRepository = appointments,
          profileRepository = profiles,
          activeCircleRepository = activeCircle,
          nowMillis = { now },
      )

  private fun moveTo(
      point: RoutePoint,
      isLastKnown: Boolean = false,
      accuracy: Float? = this.accuracy,
  ) {
    location.updates.value =
        LocationUpdate.Position(DevicePosition(point.lat, point.lng, accuracy, isLastKnown))
  }

  private val GuidanceViewModel.phase
    get() = uiState.value.phase

  private val GuidanceViewModel.guiding
    get() = phase as GuidancePhase.Guiding

  /** A view model guiding to [endPlace] on [L_ROUTE], from [START]. */
  private fun guidingViewModel(): GuidanceViewModel {
    moveTo(START)
    return createViewModel().apply {
      chooseDestination(endPlace)
      startGuidance()
    }
  }

  // Off-route positions given so far, so each new one differs: a StateFlow drops a repeated one
  private var offRouteMoves = 0

  /**
   * Moves [times] times beside the first leg, off the route, each time at a new point.
   *
   * @return the points moved to, in order.
   */
  private fun walkOffTheRoute(times: Int = OFF_ROUTE_POSITIONS_BEFORE_NEW_ROUTE): List<RoutePoint> =
      List(times) { OFF_FIRST_LEG.moved(north = ++offRouteMoves * JITTER_METERS).also(::moveTo) }

  /**
   * Gives [ARRIVED_POSITIONS_BEFORE_ARRIVAL] positions in a row at the destination, each at a new
   * point.
   */
  private fun arrive() =
      repeat(ARRIVED_POSITIONS_BEFORE_ARRIVAL) { moveTo(AT_END.moved(east = it * JITTER_METERS)) }

  /** A route from [from] straight to [END], as a new route asked for from there would be. */
  private fun routeFrom(from: RoutePoint): Route {
    val meters = from.metersTo(END).roundToInt()
    return Route(
        destination = END,
        distanceMeters = meters,
        durationSeconds = L_ROUTE.durationSeconds,
        points = listOf(from, END),
        steps = listOf(RouteStep(Maneuver.DEPART, meters, from, END)),
    )
  }

  /** Nearer the second leg than the first, but too far from it to be on the route. */
  private val offSecondLeg = ON_SECOND_LEG.moved(north = 3 * OFF_ROUTE_METERS / 2)

  /** Far enough from this place to be another one: twice the distance of the same place. */
  private fun GeoLocation.nextDoor() = movedNorth(2 * SAME_PLACE_RADIUS_METERS)

  private fun GeoLocation.point() = RoutePoint(latitude, longitude)

  private fun pin(id: String, at: GeoLocation, name: String?) =
      MediaMarker(id, at.latitude, at.longitude, name, emptyList())

  /** The search finds one place for each of [addresses], all at the aunt's. */
  private fun searchFinds(vararg addresses: String) {
    placeSearch = placeSearchNear { _, _ ->
      Result.success(addresses.map { FoundPlace(aunt, address = it) })
    }
  }

  private fun addAppointment(title: String, startAt: Long, at: GeoLocation? = null) {
    runBlocking {
      appointments.addAppointment(
          circle,
          Appointment(id = title, title = title, startAt = startAt, location = at),
      )
    }
  }

  private fun GuidanceViewModel.destinationNames() = uiState.value.destinations.map { it.name }

  @Test
  fun destinations_areTodaysNextAppointment_thenSavedPlaces_thenOtherNamedMemoryPlaces() {
    addAppointment(
        "Passed",
        now - (DEFAULT_DURATION_MINUTES * 2).minutes.inWholeMilliseconds,
        bakery,
    )
    addAppointment("No place", now + hour)
    addAppointment("Doctor", now + 2 * hour, doctor)
    addAppointment("Later", now + 3 * hour, lake)
    every { savedPlaces.observePlaces("circle1") } returns
        flowOf(
            listOf(
                Place("b", "Bakery", bakery),
                Place("a", "Aunt", aunt),
                Place("x", "No point", GeoLocation()),
            )
        )
    val nearAunt = aunt.movedNorth(JUST_INSIDE_SAME_PLACE_RADIUS)
    pins.markers.value =
        mapOf(
            "circle1" to
                listOf(
                    pin("m1", lake, "Lake"),
                    pin("m2", nearAunt, "Aunt's garden"),
                    pin("m3", doctor.nextDoor(), null),
                    pin("m4", lake, " "),
                )
        )

    val destinations = createViewModel().uiState.value.destinations

    // The sooner appointment wins, and a memory at a saved place shows once, as the saved place
    assertEquals(
        listOf(
            "Doctor" to GuidanceDestinationKind.APPOINTMENT,
            "Aunt" to GuidanceDestinationKind.SAVED_PLACE,
            "Bakery" to GuidanceDestinationKind.SAVED_PLACE,
            "Lake" to GuidanceDestinationKind.MEMORY,
        ),
        destinations.map { it.name to it.kind },
    )
    assertEquals(doctor.point(), destinations.first().point)
  }

  @Test
  fun anAppointmentThatHasStarted_andIsNotOver_isListed() {
    addAppointment("Ongoing", now - hour / 2, doctor)

    assertEquals(listOf("Ongoing"), createViewModel().destinationNames())
  }

  @Test
  fun anAppointmentTomorrow_isNotListed() {
    addAppointment("Tomorrow", now + 1.days.inWholeMilliseconds, doctor)

    assertTrue(createViewModel().uiState.value.destinations.isEmpty())
  }

  @Test
  fun anAppointmentAtASavedPlace_isListedOnce_asTheAppointment() {
    addAppointment("Check-up", now + hour, doctor)
    every { savedPlaces.observePlaces("circle1") } returns
        flowOf(listOf(Place("d", "Doctor's office", doctor)))

    val destinations = createViewModel().uiState.value.destinations

    assertEquals(
        listOf("Check-up" to GuidanceDestinationKind.APPOINTMENT),
        destinations.map { it.name to it.kind },
    )
  }

  @Test
  fun twoMemoriesAtTheSamePlace_areListedOnce() {
    pins.markers.value =
        mapOf(
            "circle1" to
                listOf(
                    pin("m1", lake, "Lake"),
                    pin("m2", lake.movedNorth(JUST_INSIDE_SAME_PLACE_RADIUS), "Swim"),
                )
        )

    assertEquals(listOf("Lake"), createViewModel().destinationNames())
  }

  @Test
  fun aSourceThatFails_isLeftOut_theOthersStillShow_andTheScreenIsTold() {
    every { savedPlaces.observePlaces("circle1") } returns
        flow { throw IllegalStateException("denied") }
    pins.markers.value = mapOf("circle1" to listOf(pin("m1", lake, "Lake")))

    val viewModel = createViewModel()

    assertEquals(listOf("Lake"), viewModel.destinationNames())
    assertEquals(R.string.guidanceDestinationsError, viewModel.uiState.value.destinationsErrorRes)
  }

  @Test
  fun aSourceThatNeverAnswers_doesNotHoldBackTheOthers() {
    every { savedPlaces.observePlaces("circle1") } returns flow { awaitCancellation() }
    pins.markers.value = mapOf("circle1" to listOf(pin("m1", lake, "Lake")))

    val viewModel = createViewModel()

    assertEquals(listOf("Lake"), viewModel.destinationNames())
    assertNull(viewModel.uiState.value.destinationsErrorRes)
  }

  @Test
  fun switchingCircle_showsTheNewCirclesPlaces_andDropsTheOldError() {
    val activeId = MutableStateFlow<String?>("circle1")
    every { activeCircle.activeCircleId(any(), any()) } returns activeId
    every { savedPlaces.observePlaces("circle1") } returns
        flow { throw IllegalStateException("denied") }
    pins.markers.value =
        mapOf(
            "circle1" to listOf(pin("m1", lake, "Lake")),
            "circle2" to listOf(pin("m2", bakery, "Bakery")),
        )
    val viewModel = createViewModel()
    assertEquals(listOf("Lake"), viewModel.destinationNames())

    activeId.value = "circle2"

    assertEquals(listOf("Bakery"), viewModel.destinationNames())
    assertNull(viewModel.uiState.value.destinationsErrorRes)
  }

  @Test
  fun withoutPermissionOrLocation_aProblemShows_withoutTheGps_andRetryTriesAgain() {
    location.permission = false
    val viewModel = createViewModel()

    viewModel.chooseDestination(endPlace)
    assertEquals(GuidancePhase.Problem(GuidanceProblem.NO_PERMISSION, endPlace), viewModel.phase)

    location.permission = true
    location.updates.value = LocationUpdate.LocationOff
    viewModel.retry()
    assertEquals(GuidancePhase.Problem(GuidanceProblem.LOCATION_OFF, endPlace), viewModel.phase)
    assertTrue(routes.requests.isEmpty())

    moveTo(START)
    viewModel.retry()
    assertEquals(GuidancePhase.Confirming(endPlace, L_ROUTE), viewModel.phase)
    assertFalse(location.isRunning)
  }

  @Test
  fun withOnlyTheApproximateLocation_aProblemSaysToTurnOnThePreciseOne_withoutARoute() {
    val imprecise = (GUIDANCE_MAX_ACCURACY_METERS * 2).toFloat()
    moveTo(START, accuracy = imprecise)
    val viewModel = createViewModel()

    viewModel.chooseDestination(endPlace)

    assertEquals(
        GuidancePhase.Problem(GuidanceProblem.IMPRECISE_LOCATION, endPlace),
        viewModel.phase,
    )
    assertTrue(routes.requests.isEmpty())
    assertFalse(location.isRunning)
  }

  @Test
  fun anImpreciseLastKnownPosition_isSkipped_forANewPreciseOne() {
    moveTo(START, isLastKnown = true, accuracy = (GUIDANCE_MAX_ACCURACY_METERS * 2).toFloat())
    val viewModel = createViewModel()

    viewModel.chooseDestination(endPlace)
    assertEquals(GuidancePhase.LoadingRoute(endPlace), viewModel.phase)

    moveTo(START)
    assertEquals(GuidancePhase.Confirming(endPlace, L_ROUTE), viewModel.phase)
  }

  @Test
  fun choosing_waitsForThePosition_thenTheRoute_thenAsksToConfirm() {
    val route = CompletableDeferred<Result<Route>>()
    routes.answer = { route.await() }
    val viewModel = createViewModel()

    viewModel.chooseDestination(endPlace)
    assertEquals(GuidancePhase.LoadingRoute(endPlace), viewModel.phase)
    assertTrue(routes.requests.isEmpty())

    moveTo(START)
    assertEquals(listOf(START to END), routes.requests)
    assertFalse(location.isRunning)
    assertEquals(GuidancePhase.LoadingRoute(endPlace), viewModel.phase)

    route.complete(Result.success(L_ROUTE))
    assertEquals(GuidancePhase.Confirming(endPlace, L_ROUTE), viewModel.phase)
  }

  @Test
  fun eachRouteOrGpsFailure_showsItsProblem() {
    val routeErrors =
        mapOf(
            RouteError.Network to GuidanceProblem.OFFLINE,
            RouteError.NoRoute to GuidanceProblem.NO_ROUTE,
            RouteError.DailyLimit to GuidanceProblem.DAILY_LIMIT,
            RouteError.NotAuthenticated to GuidanceProblem.UNKNOWN,
        )
    moveTo(START)
    val viewModel = createViewModel()
    routeErrors.forEach { (error, problem) ->
      routes.answer = { Result.failure(error) }
      viewModel.chooseDestination(endPlace)
      assertEquals(GuidancePhase.Problem(problem, endPlace), viewModel.phase)
    }

    val gpsErrors =
        mapOf(
            SecurityException("permission taken back") to GuidanceProblem.NO_PERMISSION,
            IllegalStateException("no Play services") to GuidanceProblem.NO_POSITION,
        )
    gpsErrors.forEach { (error, problem) ->
      location.failure.value = error
      viewModel.chooseDestination(endPlace)
      assertEquals(GuidancePhase.Problem(problem, endPlace), viewModel.phase)
      location.failure.value = null
    }
  }

  @Test
  fun stoppingWhileTheRouteLoads_goesBackToChoosing_andTheLateRouteIsIgnored() {
    val route = CompletableDeferred<Result<Route>>()
    routes.answer = { route.await() }
    moveTo(START)
    val viewModel = createViewModel()
    viewModel.chooseDestination(endPlace)

    viewModel.stop()
    route.complete(Result.success(L_ROUTE))

    assertEquals(GuidancePhase.Choosing, viewModel.phase)
  }

  @Test
  fun guiding_followsTheSteps_thenArrives_andStopsTheGps() {
    val viewModel = guidingViewModel()
    assertTrue(location.isRunning)
    assertEquals(Maneuver.RIGHT, viewModel.guiding.nextManeuver)
    assertEquals(LEG_METERS.toInt(), viewModel.guiding.metersToNextManeuver)

    moveTo(ON_FIRST_LEG)
    assertEquals(0, viewModel.guiding.stepIndex)
    assertEquals(Maneuver.RIGHT, viewModel.guiding.nextManeuver)
    assertEquals(
        LEG_METERS / 2,
        viewModel.guiding.metersToNextManeuver.toDouble(),
        FLAT_MAP_TOLERANCE_METERS,
    )

    moveTo(ON_SECOND_LEG)
    assertEquals(1, viewModel.guiding.stepIndex)
    assertNull("the destination comes next", viewModel.guiding.nextManeuver)

    arrive()
    assertEquals(GuidancePhase.Arrived(endPlace), viewModel.phase)
    assertFalse(location.isRunning)
  }

  @Test
  fun arriving_takesSeveralPositionsInARow_soOneStrayPositionDoesNotStopTheGps() {
    val viewModel = guidingViewModel()

    repeat(ARRIVED_POSITIONS_BEFORE_ARRIVAL - 1) { moveTo(AT_END.moved(east = it * JITTER_METERS)) }
    assertTrue(location.isRunning)
    assertEquals(1, viewModel.guiding.stepIndex)

    // Back away from the destination starts the count again
    moveTo(ON_SECOND_LEG)
    repeat(ARRIVED_POSITIONS_BEFORE_ARRIVAL) {
      assertTrue(location.isRunning)
      moveTo(AT_END.moved(north = (it + 1) * JITTER_METERS))
    }
    assertEquals(GuidancePhase.Arrived(endPlace), viewModel.phase)
  }

  @Test
  fun lastKnownAndImprecisePositions_doNotMoveTheGuidanceOn_butOneWithoutAnAccuracyDoes() {
    val viewModel = guidingViewModel()

    moveTo(AT_END, isLastKnown = true)
    moveTo(ON_SECOND_LEG, accuracy = (GUIDANCE_MAX_ACCURACY_METERS * 2).toFloat())
    assertEquals(0, viewModel.guiding.stepIndex)

    // Some phones give no accuracy: the position is trusted rather than ignored
    moveTo(ON_SECOND_LEG, accuracy = null)
    assertEquals(1, viewModel.guiding.stepIndex)
  }

  @Test
  fun go_onlyStartsAConfirmedRoute_soALateOrSecondTapDoesNothing() {
    val viewModel = createViewModel()
    viewModel.startGuidance()
    assertEquals(GuidancePhase.Choosing, viewModel.phase)
    assertFalse(location.isRunning)

    // Starting again would make a new guidance, even if the GPS then gave the same step back
    val guiding = guidingViewModel()
    moveTo(ON_SECOND_LEG)
    val before = guiding.phase
    guiding.startGuidance()
    assertSame(before, guiding.phase)
  }

  @Test
  fun aPositionOffTheRoute_doesNotMoveTheStepOn_soTheTurnStillShowsOnceBack() {
    val viewModel = guidingViewModel()
    moveTo(ON_FIRST_LEG)

    // One stray position, nearest the second street's line
    moveTo(offSecondLeg)
    assertTrue(viewModel.guiding.isOffRoute)
    assertEquals(0, viewModel.guiding.stepIndex)

    moveTo(ON_FIRST_LEG.moved(north = JITTER_METERS))
    assertFalse(viewModel.guiding.isOffRoute)
    assertEquals(0, viewModel.guiding.stepIndex)
    assertEquals(Maneuver.RIGHT, viewModel.guiding.nextManeuver)
  }

  @Test
  fun movingTo_changesTheStepOnlyOnTheRoute_andAlwaysThePositionAndLocation() {
    val guiding = GuidancePhase.Guiding(endPlace, L_ROUTE, isLocationOff = true)

    val onSecondLeg = guiding.movedTo(ON_SECOND_LEG, L_ROUTE.progressAt(ON_SECOND_LEG, 0))
    assertEquals(1, onSecondLeg.stepIndex)
    assertNull("the destination comes next", onSecondLeg.nextManeuver)
    assertEquals(
        LEG_METERS / 2,
        onSecondLeg.metersToNextManeuver.toDouble(),
        FLAT_MAP_TOLERANCE_METERS,
    )
    assertFalse(onSecondLeg.isLocationOff)
    assertEquals(ON_SECOND_LEG, onSecondLeg.position)

    val offRoute = guiding.movedTo(offSecondLeg, L_ROUTE.progressAt(offSecondLeg, 0))
    assertEquals(
        guiding.copy(isOffRoute = true, isLocationOff = false, position = offSecondLeg),
        offRoute,
    )
  }

  @Test
  fun aRouteWithoutSteps_goesStraightToTheDestination() {
    routes.answer = { Result.success(L_ROUTE.copy(steps = emptyList())) }
    val viewModel = guidingViewModel()

    assertNull("the destination comes next", viewModel.guiding.nextManeuver)
    arrive()
    assertEquals(GuidancePhase.Arrived(endPlace), viewModel.phase)
  }

  @Test
  fun walkingOffTheRoute_asksForANewRoute_onlyAfterSeveralPositionsInARow_andCountsAgainOnIt() {
    val viewModel = guidingViewModel()
    val pending = CompletableDeferred<Result<Route>>()
    routes.answer = { pending.await() }
    routes.requests.clear()

    walkOffTheRoute(OFF_ROUTE_POSITIONS_BEFORE_NEW_ROUTE - 1)
    assertTrue(viewModel.guiding.isOffRoute)
    assertTrue(routes.requests.isEmpty())

    // Back on the route starts the count again
    moveTo(ON_FIRST_LEG)
    walkOffTheRoute(OFF_ROUTE_POSITIONS_BEFORE_NEW_ROUTE - 1)
    assertTrue(routes.requests.isEmpty())

    val from = walkOffTheRoute(1).single()
    assertEquals(listOf(from to END), routes.requests)
    assertTrue(viewModel.guiding.isFindingNewRoute)

    // Off the old route while the new one loads: these don't count for the new one
    walkOffTheRoute(OFF_ROUTE_POSITIONS_BEFORE_NEW_ROUTE - 1)
    val newRoute = routeFrom(from)
    pending.complete(Result.success(newRoute))
    assertEquals(newRoute, viewModel.guiding.route)
    assertFalse(viewModel.guiding.isFindingNewRoute)

    // START is off the new route: one position, not one more than those while it loaded
    moveTo(START)
    assertTrue(viewModel.guiding.isOffRoute)
    assertEquals(1, routes.requests.size)

    // Where the new route starts, the patient is on it
    moveTo(from.moved(east = JITTER_METERS))
    assertFalse(viewModel.guiding.isOffRoute)
  }

  @Test
  fun theLocationTurnedOffWhileANewRouteLoads_stillShowsOnceItComes() {
    val viewModel = guidingViewModel()
    val pending = CompletableDeferred<Result<Route>>()
    routes.answer = { pending.await() }
    val from = walkOffTheRoute().last()

    location.updates.value = LocationUpdate.LocationOff
    pending.complete(Result.success(routeFrom(from)))

    assertEquals(routeFrom(from), viewModel.guiding.route)
    assertTrue(viewModel.guiding.isLocationOff)
  }

  @Test
  fun newRoutes_stopAtTheLimit() {
    val viewModel = guidingViewModel()
    routes.requests.clear()

    walkOffTheRoute((MAX_NEW_ROUTES + 1) * OFF_ROUTE_POSITIONS_BEFORE_NEW_ROUTE)

    assertEquals(MAX_NEW_ROUTES, routes.requests.size)
    assertTrue(viewModel.guiding.isOffRoute)
  }

  @Test
  fun aNewRouteThatFails_keepsTheOldOne_andStoppingOrArrivingDuringOneEndsIt() {
    val viewModel = guidingViewModel()
    routes.answer = { Result.failure(RouteError.Network) }
    walkOffTheRoute()
    assertEquals(L_ROUTE, viewModel.guiding.route)
    assertFalse(viewModel.guiding.isFindingNewRoute)

    // A new route still loading when the patient arrives, then when they stop
    val pending = CompletableDeferred<Result<Route>>()
    routes.answer = { pending.await() }
    walkOffTheRoute()
    assertTrue(viewModel.guiding.isFindingNewRoute)
    arrive()
    pending.complete(Result.success(L_ROUTE))
    assertEquals(GuidancePhase.Arrived(endPlace), viewModel.phase)

    val stopped = guidingViewModel()
    routes.answer = { CompletableDeferred<Result<Route>>().await() }
    walkOffTheRoute()
    assertTrue(stopped.guiding.isFindingNewRoute)
    stopped.stop()
    assertEquals(GuidancePhase.Choosing, stopped.phase)
    assertFalse(location.isRunning)
  }

  @Test
  fun locationTurnedOffWhileGuiding_isShown_andGuidanceGoesOnOnceBack() {
    val viewModel = guidingViewModel()

    location.updates.value = LocationUpdate.LocationOff
    assertTrue(viewModel.guiding.isLocationOff)

    moveTo(ON_SECOND_LEG)
    assertFalse(viewModel.guiding.isLocationOff)
    assertEquals(1, viewModel.guiding.stepIndex)
  }

  /** Types [query] in the search field, then waits until the patient would have stopped typing. */
  private fun GuidanceViewModel.type(query: String) {
    setSearchQuery(query)
    dispatcher.scheduler.advanceUntilIdle()
  }

  @Test
  fun aSearchLooksAroundThePatient_orTheSavedPlacesWithoutTheirPosition_orNothing() {
    val searchedAround = mutableListOf<GeoLocation?>()
    placeSearch = placeSearchNear { _, near ->
      searchedAround += near
      Result.success(emptyList())
    }
    // No position comes in time, and no saved place: around nothing
    createViewModel().type("Lausanne")
    every { savedPlaces.observePlaces("circle1") } returns
        flowOf(listOf(Place("a", "Aunt", aunt), Place("b", "Bakery", bakery)))
    // An appointment and a memory are destinations too, but must not move the center
    addAppointment("Doctor", now + hour, doctor)
    pins.markers.value = mapOf("circle1" to listOf(pin("m1", lake, "Lake")))
    createViewModel().type("Lausanne")
    // With a position, around the patient, even an old imprecise one: they walk from there
    moveTo(START, isLastKnown = true, accuracy = null)
    val viewModel = createViewModel()
    viewModel.type("Lausanne")
    // Without the permission, or with the location off, the GPS isn't asked
    location.permission = false
    viewModel.type("Lausanne")
    location.permission = true
    location.updates.value = LocationUpdate.LocationOff
    viewModel.type("Lausanne")

    val savedCenter = listOf(aunt, bakery).centerOrNull()
    val patient = GeoLocation(lat = START.lat, lng = START.lng)
    assertEquals(listOf(null, savedCenter, patient, savedCenter, savedCenter), searchedAround)
    assertFalse("the GPS stops once a search has its position", location.isRunning)
  }

  @Test
  fun typing_searchesOnceThePatientStops_keepsPlacesWithAPointAndAnAddress_andShowsFailures() {
    var searches = 0
    placeSearch = placeSearchNear { _, _ ->
      searches++
      Result.success(
          listOf(
              FoundPlace(aunt, address = "Lausanne, Switzerland"),
              FoundPlace(GeoLocation(placeName = "Nowhere"), address = "Nowhere"),
              FoundPlace(bakery, address = ""),
              FoundPlace(doctor, address = null),
          )
      )
    }
    val viewModel = createViewModel()

    viewModel.setSearchQuery("Laus")
    viewModel.setSearchQuery("Lausan")
    assertTrue(viewModel.uiState.value.isSearching)
    assertEquals(0, searches)
    viewModel.type("Lausanne")
    assertEquals(1, searches)
    // Named by what the patient typed, the address kept to tell them apart: those without one,
    // which would look the same, are left out
    assertEquals(
        listOf("Lausanne" to "Lausanne, Switzerland"),
        viewModel.uiState.value.searchResults.map { it.name to it.address },
    )
    assertFalse(viewModel.uiState.value.isSearching)
    assertFalse(viewModel.uiState.value.noSearchResults)

    placeSearch = placeSearchNear { _, _ ->
      Result.success(listOf(FoundPlace(GeoLocation(placeName = "Nowhere"), address = "Nowhere")))
    }
    viewModel.type("Nowhere")
    assertTrue(viewModel.uiState.value.noSearchResults)
    viewModel.setSearchQuery("Nowhere at all")
    assertFalse(viewModel.uiState.value.noSearchResults)

    placeSearch = placeSearchNear { _, _ -> Result.failure(IllegalStateException("offline")) }
    viewModel.type("Renens")
    assertEquals(R.string.guidanceSearchError, viewModel.uiState.value.searchErrorRes)
    assertFalse(viewModel.uiState.value.isSearching)

    searchFinds("Renens")
    viewModel.retryPlaceSearch()
    // Without a position yet, the search first waits SEARCH_POSITION_WAIT for one
    dispatcher.scheduler.advanceUntilIdle()
    assertNull(viewModel.uiState.value.searchErrorRes)
    assertEquals(listOf("Renens"), viewModel.uiState.value.searchResults.map { it.name })
  }

  @Test
  fun aQueryTooShort_isNotSearched_andClearsTheResults() {
    var searches = 0
    placeSearch = placeSearchNear { _, _ ->
      searches++
      Result.success(listOf(FoundPlace(aunt, address = "Lausanne")))
    }
    val viewModel = createViewModel()
    viewModel.type("Lausanne")

    viewModel.type(" " + "L".repeat(MIN_PLACE_QUERY_LENGTH - 1) + " ")
    viewModel.retryPlaceSearch()

    assertEquals(1, searches)
    assertTrue(viewModel.uiState.value.searchResults.isEmpty())
    assertFalse(viewModel.uiState.value.isSearching)
  }

  @Test
  fun aQueryTooLong_isCut_andTheCutQueryIsSearched() {
    val searched = mutableListOf<String>()
    placeSearch = placeSearchNear { query, _ ->
      searched += query
      Result.success(emptyList())
    }
    val viewModel = createViewModel()
    val longest = "L".repeat(InputValidation.PLACE_QUERY_MAX_LENGTH)

    viewModel.type(longest + "ausanne")

    assertEquals(longest, viewModel.uiState.value.searchQuery)
    assertEquals(listOf(longest), searched)
  }

  @Test
  fun anOlderSearchFinishingLate_doesNotReplaceTheNewerOne() {
    val older = CompletableDeferred<Result<List<FoundPlace>>>()
    placeSearch = placeSearchNear { _, _ -> older.await() }
    val viewModel = createViewModel()
    viewModel.type("Lau")
    assertTrue(viewModel.uiState.value.isSearching)

    searchFinds("Lausanne")
    viewModel.type("Lausanne")
    older.complete(Result.success(listOf(FoundPlace(bakery, address = "Laupen"))))

    assertEquals(listOf("Lausanne"), viewModel.uiState.value.searchResults.map { it.name })
    assertFalse(viewModel.uiState.value.isSearching)
  }

  @Test
  fun guiding_givesThePositionForTheMap_andKeepsItOnANewRoute_whileRetryLeavesItAlone() {
    val viewModel = guidingViewModel()
    assertEquals("the GPS gives the start at once", START, viewModel.guiding.position)

    moveTo(ON_FIRST_LEG)
    assertEquals(ON_FIRST_LEG, viewModel.guiding.position)

    // A late answer to the permission dialog must not stop the guidance
    viewModel.retry()
    assertEquals(ON_FIRST_LEG, viewModel.guiding.position)

    val offPoints = walkOffTheRoute()
    assertEquals(offPoints.last(), viewModel.guiding.position)
  }

  @Test
  fun theGpsFailingWhileGuiding_showsWhy_andStopsIt() {
    val failures =
        mapOf(
            SecurityException("permission taken back") to GuidanceProblem.NO_PERMISSION,
            IllegalStateException("no Play services") to GuidanceProblem.NO_POSITION,
        )
    failures.forEach { (error, problem) ->
      routes.answer = { Result.success(L_ROUTE) }
      val viewModel = guidingViewModel()
      // A new route still loading stops too: the guidance it was for is over
      var newRouteStopped = false
      routes.answer = {
        try {
          awaitCancellation()
        } finally {
          newRouteStopped = true
        }
      }
      walkOffTheRoute()
      assertTrue(viewModel.guiding.isFindingNewRoute)

      location.failure.value = error
      assertEquals(GuidancePhase.Problem(problem, endPlace), viewModel.phase)
      assertFalse(location.isRunning)
      assertTrue("the new route stopped", newRouteStopped)
      location.failure.value = null
    }
  }

  @Test
  fun whileWaitingForTheFirstPosition_locationTurnedOffShowsIt_andStopEndsTheWait() {
    location.updates.value = LocationUpdate.Searching
    val viewModel = createViewModel()

    viewModel.chooseDestination(endPlace)
    location.updates.value = LocationUpdate.LocationOff
    assertEquals(GuidancePhase.Problem(GuidanceProblem.LOCATION_OFF, endPlace), viewModel.phase)

    location.updates.value = LocationUpdate.Searching
    viewModel.retry()
    assertTrue(location.isRunning)
    viewModel.stop()
    assertEquals(GuidancePhase.Choosing, viewModel.phase)
    assertFalse(location.isRunning)
    assertTrue(routes.requests.isEmpty())
  }

  @Test
  fun retryingAfterNothingFound_doesNotShowNothingFoundWhileSearching() {
    val retried = CompletableDeferred<Result<List<FoundPlace>>>()
    placeSearch = placeSearchNear { _, _ -> Result.success(emptyList()) }
    val viewModel = createViewModel()
    viewModel.type("Nowhere")
    assertTrue(viewModel.uiState.value.noSearchResults)

    placeSearch = placeSearchNear { _, _ -> retried.await() }
    viewModel.retryPlaceSearch()

    assertTrue(viewModel.uiState.value.isSearching)
    assertFalse(viewModel.uiState.value.noSearchResults)
  }

  @Test
  fun withoutACircle_noPlacesAreListed_butSearchStillWorks() {
    pins.markers.value = mapOf("circle1" to listOf(pin("m1", lake, "Lake")))
    every { activeCircle.activeCircleId(any(), any()) } returns flowOf(null)
    searchFinds("Lausanne")
    val viewModel = createViewModel()

    viewModel.type("Lausanne")

    assertTrue(viewModel.uiState.value.destinations.isEmpty())
    assertNull(viewModel.uiState.value.destinationsErrorRes)
    assertEquals(listOf("Lausanne"), viewModel.uiState.value.searchResults.map { it.name })
  }

  @Test
  fun withoutAProfile_noPlacesAreListed_theScreenIsTold_butSearchStillWorks() {
    pins.markers.value = mapOf("circle1" to listOf(pin("m1", lake, "Lake")))
    searchFinds("Lausanne")
    for (profile in
        listOf(Result.failure(IllegalStateException("offline")), Result.success(null))) {
      coEvery { profiles.getCurrentProfile() } returns profile
      val viewModel = createViewModel()

      viewModel.type("Lausanne")

      assertTrue(viewModel.uiState.value.destinations.isEmpty())
      assertEquals(R.string.guidanceDestinationsError, viewModel.uiState.value.destinationsErrorRes)
      assertEquals(listOf("Lausanne"), viewModel.uiState.value.searchResults.map { it.name })
    }
  }
}
