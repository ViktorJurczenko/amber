// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.
// Modified by Yuhan YANG, with assistance from Cursor.
// Modified by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.caregiver.parameters.savedPlaces

import com.github.se.amber.R
import com.github.se.amber.data.circle.ActiveCircleRepository
import com.github.se.amber.data.circle.ActiveCircleRepositoryProvider
import com.github.se.amber.data.circle.CareCircleError
import com.github.se.amber.data.circle.FakePlacesRepository
import com.github.se.amber.data.circle.PlaceWrite
import com.github.se.amber.data.circle.PlaceWriteFailure
import com.github.se.amber.data.circle.SavedPlacesRepositoryProvider
import com.github.se.amber.data.location.FakeLocationUpdatesRepository
import com.github.se.amber.data.location.LocationUpdate
import com.github.se.amber.data.location.LocationUpdatesRepositoryProvider
import com.github.se.amber.data.location.PlaceSearchRepository
import com.github.se.amber.data.location.PlaceSearchRepositoryProvider
import com.github.se.amber.data.profile.ProfileRepository
import com.github.se.amber.data.profile.ProfileRepositoryProvider
import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation
import com.github.se.amber.model.location.LAUSANNE_ADDRESS
import com.github.se.amber.model.location.Place
import com.github.se.amber.model.location.TestPlaces.GENEVA
import com.github.se.amber.model.location.TestPlaces.LAUSANNE
import com.github.se.amber.model.location.TestPositions.APPROXIMATE_ACCURACY_METERS
import com.github.se.amber.model.location.TestPositions.GPS_ACCURACY_METERS
import com.github.se.amber.model.location.TestPositions.LAUSANNE_FLON
import com.github.se.amber.model.location.centerOrNull
import com.github.se.amber.model.location.found
import com.github.se.amber.model.user.Role
import com.github.se.amber.model.user.UserProfile
import com.github.se.amber.model.validation.InputValidation
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SavedPlacesViewModelTest {

  /** The active circle, which the test switches through [activeId]. */
  private class FakeActiveCircleRepository(initial: String?) : ActiveCircleRepository {
    val activeId = MutableSharedFlow<String?>(replay = 1).apply { tryEmit(initial) }

    override fun activeCircleId(uid: String, circleIds: List<String>): Flow<String?> = activeId

    override suspend fun setActiveCircle(uid: String, id: String) = activeId.emit(id)

    override suspend fun clear(uid: String) = activeId.emit(null)
  }

  /** An address search that answers each query when the test completes [answers] for it. */
  private class FakePlaceSearch : PlaceSearchRepository {
    val answers = mutableMapOf<String, CompletableDeferred<Result<List<FoundPlace>>>>()
    /** Where each query was searched around, by query. */
    val near = mutableMapOf<String, GeoLocation?>()

    // Saved places searches with searchNear, for the names and addresses apart
    override suspend fun search(query: String) = error("saved places searches with searchNear")

    override suspend fun searchNear(query: String, near: GeoLocation?): Result<List<FoundPlace>> {
      this.near[query] = near
      return answers.getOrPut(query) { CompletableDeferred() }.await()
    }
  }

  private val dispatcher = UnconfinedTestDispatcher()

  /** A zero-width space: invisible, so a user can only paste it, and the rules remove it. */
  private val invisible = "\u200B"
  private val circles = FakePlacesRepository()
  private val profiles = mockk<ProfileRepository>()
  private val activeCircle = FakeActiveCircleRepository("circle1")
  private val search = FakePlaceSearch()
  private val location = FakeLocationUpdatesRepository(permission = true)

  private val caregiver =
      UserProfile(uid = "care", role = Role.CAREGIVER, circleIds = listOf("circle1", "circle2"))
  /** Not capitalized, unlike [home], so a list by name must ignore case to show it first. */
  private val bakery = Place(id = "bakery", name = "bakery", location = GENEVA)
  private val home = Place(id = "home", name = "Home", location = LAUSANNE)
  private val preciseHere = LAUSANNE_FLON.copy(accuracyMeters = GPS_ACCURACY_METERS)

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
    coEvery { profiles.getCurrentProfile() } returns Result.success(caregiver)
    circles.places.value = mapOf("circle1" to listOf(bakery, home))
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun createViewModel(
      placeSearchDebounce: Duration = Duration.ZERO,
      placeSearchRepository: PlaceSearchRepository = search,
  ) =
      SavedPlacesViewModel(
          placesRepository = circles,
          profileRepository = profiles,
          activeCircleRepository = activeCircle,
          placeSearchRepository = placeSearchRepository,
          locationUpdatesRepository = location,
          placeSearchDebounce = placeSearchDebounce,
      )

  private val SavedPlacesViewModel.content
    get() = uiState.value as SavedPlacesUIState.Content

  @Test
  fun initialState_skipsLoad_andRetryLeavesItUnchanged() =
      runTest(dispatcher) {
        val initial = SavedPlacesUIState.BlockingError(R.string.savedPlacesErrorLoad)
        val viewModel =
            SavedPlacesViewModel(
                initialState = initial,
                placesRepository = circles,
                profileRepository = profiles,
                activeCircleRepository = activeCircle,
                placeSearchRepository = search,
                locationUpdatesRepository = location,
            )

        assertEquals(initial, viewModel.uiState.value)
        viewModel.retry()
        assertEquals(initial, viewModel.uiState.value)
      }

  @Test
  fun constructorWithoutRepositories_loadsTheActiveCirclePlaces() =
      runTest(dispatcher) {
        mockkObject(SavedPlacesRepositoryProvider.Companion)
        mockkObject(ProfileRepositoryProvider.Companion)
        mockkObject(ActiveCircleRepositoryProvider.Companion)
        mockkObject(PlaceSearchRepositoryProvider.Companion)
        mockkObject(LocationUpdatesRepositoryProvider.Companion)
        every { SavedPlacesRepositoryProvider.default } returns
            SavedPlacesRepositoryProvider { circles }
        every { ProfileRepositoryProvider.default } returns ProfileRepositoryProvider { profiles }
        every { ActiveCircleRepositoryProvider.default } returns
            ActiveCircleRepositoryProvider { activeCircle }
        every { PlaceSearchRepositoryProvider.default } returns
            PlaceSearchRepositoryProvider { search }
        every { LocationUpdatesRepositoryProvider.default } returns
            LocationUpdatesRepositoryProvider { location }
        try {
          assertEquals(
              setOf("bakery", "Home"),
              SavedPlacesViewModel().content.places.map { it.name }.toSet(),
          )
        } finally {
          unmockkObject(SavedPlacesRepositoryProvider.Companion)
          unmockkObject(ProfileRepositoryProvider.Companion)
          unmockkObject(ActiveCircleRepositoryProvider.Companion)
          unmockkObject(PlaceSearchRepositoryProvider.Companion)
          unmockkObject(LocationUpdatesRepositoryProvider.Companion)
        }
      }

  @Test
  fun activeCirclePlaces_areSortedByNameIgnoringCase() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        assertEquals(listOf(bakery, home), viewModel.content.places)
      }

  @Test
  fun switchingTheActiveCircle_showsThatCircleAndWritesThere() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        activeCircle.activeId.emit("circle2")
        assertEquals(emptyList<Place>(), viewModel.content.places)

        viewModel.addPlace("Café", GENEVA)
        assertEquals(listOf("Café"), circles.places.value["circle2"].orEmpty().map { it.name })
      }

  @Test
  fun initialState_clearErrorMsg_onlyClearsContentErrors() =
      runTest(dispatcher) {
        val loading =
            SavedPlacesViewModel(
                initialState = SavedPlacesUIState.Loading,
                placesRepository = circles,
                profileRepository = profiles,
                activeCircleRepository = activeCircle,
                placeSearchRepository = search,
                locationUpdatesRepository = location,
            )
        loading.clearErrorMsg()
        assertEquals(SavedPlacesUIState.Loading, loading.uiState.value)

        val content =
            SavedPlacesViewModel(
                initialState =
                    SavedPlacesUIState.Content(
                        places = listOf(home),
                        errorMsgRes = R.string.savedPlacesErrorSave,
                    ),
                placesRepository = circles,
                profileRepository = profiles,
                activeCircleRepository = activeCircle,
                placeSearchRepository = search,
                locationUpdatesRepository = location,
            )
        content.clearErrorMsg()
        assertNull(content.content.errorMsgRes)
      }

  @Test
  fun missingProfileOrCircleReplacesTheScreen() =
      runTest(dispatcher) {
        coEvery { profiles.getCurrentProfile() } returns Result.failure(IllegalStateException())
        assertEquals(
            SavedPlacesUIState.BlockingError(R.string.savedPlacesErrorLoadProfile),
            createViewModel().uiState.value,
        )

        coEvery { profiles.getCurrentProfile() } returns Result.success(null)
        assertEquals(
            SavedPlacesUIState.BlockingError(R.string.savedPlacesErrorNoProfile),
            createViewModel().uiState.value,
        )

        coEvery { profiles.getCurrentProfile() } returns Result.success(caregiver)
        activeCircle.activeId.emit(null)
        val noCircle = createViewModel()
        assertEquals(
            SavedPlacesUIState.BlockingError(R.string.savedPlacesErrorNoCircle),
            noCircle.uiState.value,
        )
        // With no circle there is nowhere to save: nothing is written
        val before = circles.places.value
        noCircle.addPlace("Café", GENEVA)
        assertEquals(before, circles.places.value)
      }

  @Test
  fun feedFailingBeforeAnyPlacesReplacesTheScreenUntilRetry() =
      runTest(dispatcher) {
        circles.feedFailure.value = CareCircleError.PermissionDenied
        val viewModel = createViewModel()
        assertEquals(
            SavedPlacesUIState.BlockingError(R.string.savedPlacesErrorLoad),
            viewModel.uiState.value,
        )

        circles.feedFailure.value = null
        viewModel.retry()
        assertEquals(listOf(bakery, home), viewModel.content.places)
      }

  @Test
  fun feedFailingAfterPlacesKeepsThemRefusesChangesAndOnlyRetryBringsItBack() =
      runTest(dispatcher) {
        val viewModel = createViewModel()

        // Twice, so a failure after a retry is handled the same way
        repeat(2) { round ->
          val before = viewModel.content.places
          circles.feedFailure.value = CareCircleError.Network
          assertEquals(before, viewModel.content.places)
          assertTrue(viewModel.content.feedLost)

          // Dismissing a message doesn't make the list live again
          viewModel.clearErrorMsg()
          assertTrue(viewModel.content.feedLost)
          // A change now would never show in the list: refused, and nothing is written
          viewModel.addPlace("Café $round", GENEVA)
          assertEquals(R.string.savedPlacesErrorStopped, viewModel.content.errorMsgRes)
          assertEquals(
              before,
              circles.places.value.getValue("circle1").sortedBy { it.name.lowercase() },
          )

          circles.feedFailure.value = null
          viewModel.retry()
          assertFalse(viewModel.content.feedLost)
          // Live again: a place added now shows up
          viewModel.addPlace("Café $round", GENEVA)
          assertTrue(viewModel.content.places.any { it.name == "Café $round" })
        }
      }

  @Test
  fun aWriteTheServerRefusesLaterSaysSoEveryTime() =
      runTest(dispatcher) {
        val viewModel = createViewModel()

        // The same refusal twice in a row is said twice
        repeat(2) {
          circles.refusals.emit(
              PlaceWriteFailure("id1", PlaceWrite.ADD, CareCircleError.PermissionDenied)
          )
          assertEquals(R.string.savedPlacesErrorSave, viewModel.content.errorMsgRes)
          viewModel.clearErrorMsg()
        }
        circles.refusals.emit(
            PlaceWriteFailure(home.id, PlaceWrite.UPDATE, CareCircleError.PermissionDenied)
        )
        assertEquals(R.string.savedPlacesErrorSave, viewModel.content.errorMsgRes)
        circles.refusals.emit(
            PlaceWriteFailure(home.id, PlaceWrite.DELETE, CareCircleError.NotFound)
        )
        assertEquals(R.string.savedPlacesErrorDelete, viewModel.content.errorMsgRes)
      }

  @Test
  fun addRenameAndDeleteShowInTheList() =
      runTest(dispatcher) {
        val viewModel = createViewModel()

        viewModel.addPlace("Café", GENEVA)
        val cafe = viewModel.content.places.first { it.name == "Café" }
        assertEquals(GENEVA, cafe.location)

        viewModel.renamePlace(home, "My home")
        assertEquals(LAUSANNE, viewModel.content.places.first { it.id == home.id }.location)

        viewModel.deletePlace(bakery.id)
        assertEquals(listOf("Café", "My home"), viewModel.content.places.map { it.name })
      }

  @Test
  fun addressSearch_cleansWhatIsTyped_andSearchesTheCleanedText() =
      runTest(dispatcher) {
        val viewModel = createViewModel()

        // An invisible character a user can only paste goes, and the cleaned text is searched
        viewModel.setAddressQuery("Rue$invisible du Midi")
        assertEquals("Rue du Midi", viewModel.content.addQuery)
        assertTrue(search.answers.containsKey("Rue du Midi"))
        // Typing stops at the rule's limit
        viewModel.setAddressQuery("R".repeat(InputValidation.PLACE_QUERY_MAX_LENGTH + 1))
        assertEquals(InputValidation.PLACE_QUERY_MAX_LENGTH, viewModel.content.addQuery.length)

        // Picking a place found shows its name and drops the list; closing the form forgets it
        viewModel.setAddressQuery("Lausanne")
        search.answers.getValue("Lausanne").complete(Result.success(listOf(LAUSANNE).found()))
        viewModel.pickSuggestion(FoundPlace(LAUSANNE, LAUSANNE_ADDRESS))
        assertEquals(LAUSANNE.placeName, viewModel.content.addQuery)
        assertTrue(viewModel.content.searchResults.isEmpty())
        viewModel.closeForm()
        assertEquals("", viewModel.content.addQuery)
      }

  @Test
  fun failedWritesChangeNothingAndSaySoEveryTime() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        circles.failWith = CareCircleError.InvalidPlace

        // The same failure twice in a row is said twice
        repeat(2) {
          viewModel.addPlace(" ", GENEVA)
          assertEquals(R.string.savedPlacesErrorSave, viewModel.content.errorMsgRes)
          viewModel.clearErrorMsg()
        }
        viewModel.renamePlace(home, " ")
        assertEquals(R.string.savedPlacesErrorSave, viewModel.content.errorMsgRes)
        viewModel.deletePlace(home.id)
        assertEquals(R.string.savedPlacesErrorDelete, viewModel.content.errorMsgRes)
        assertEquals(listOf(bakery, home), viewModel.content.places)
      }

  @Test
  fun addressSearch_successShowsResultsAndClearsTheBusyFlag() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        viewModel.searchAddress("Lausanne")
        assertTrue(viewModel.content.isSearching)
        search.answers.getValue("Lausanne").complete(Result.success(listOf(LAUSANNE).found()))
        assertFalse(viewModel.content.isSearching)
        assertEquals(listOf(LAUSANNE).found(), viewModel.content.searchResults)
      }

  @Test
  fun addressSearch_looksAroundTheCirclesSavedPlaces_orAroundNothingWithoutAnyOrBeforeTheyLoad() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        viewModel.searchAddress("Lausanne")
        assertEquals(
            listOf(bakery, home).map { it.location }.centerOrNull(),
            search.near["Lausanne"],
        )

        circles.places.value = mapOf("circle1" to emptyList())
        viewModel.searchAddress("Geneva")
        assertTrue(search.near.containsKey("Geneva"))
        assertNull(search.near["Geneva"])

        // No active circle: no places loaded to look around
        activeCircle.activeId.emit(null)
        viewModel.searchAddress("Zurich")
        assertTrue(search.near.containsKey("Zurich"))
        assertNull(search.near["Zurich"])
      }

  @Test
  fun addressSearch_failureClearsResultsAndSaysSo() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        viewModel.searchAddress("Geneva")
        search.answers.getValue("Geneva").complete(Result.failure(IllegalStateException()))
        assertFalse(viewModel.content.isSearching)
        assertEquals(emptyList<FoundPlace>(), viewModel.content.searchResults)
        assertEquals(R.string.savedPlacesErrorSearch, viewModel.content.errorMsgRes)
      }

  @Test
  fun addressSearch_newerQueryIgnoresTheOlderAnswer() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        viewModel.searchAddress("Lau")
        viewModel.searchAddress("Lausanne Flon")
        search.answers["Lau"]?.complete(Result.success(listOf(GENEVA).found()))
        assertTrue(viewModel.content.isSearching)
        search.answers.getValue("Lausanne Flon").complete(Result.success(listOf(LAUSANNE).found()))
        assertEquals(listOf(LAUSANNE).found(), viewModel.content.searchResults)
      }

  @Test
  fun addressSearch_staleFailureDoesNotReplaceTheNewerResult() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        viewModel.searchAddress("Zurich")
        val stale = search.answers.getValue("Zurich")
        viewModel.searchAddress("Bern")
        stale.complete(Result.failure(IllegalStateException("stale")))
        assertNull(viewModel.content.errorMsgRes)
        assertTrue(viewModel.content.isSearching)
        search.answers.getValue("Bern").complete(Result.success(listOf(GENEVA).found()))
        assertEquals(listOf(GENEVA).found(), viewModel.content.searchResults)
      }

  @Test
  fun addressSearch_answerAfterCancellationDoesNotReplaceTheNewerResult() =
      runTest(dispatcher) {
        val swallowing =
            object : PlaceSearchRepository {
              val gates = mutableMapOf<String, CompletableDeferred<Result<List<FoundPlace>>>>()

              override suspend fun search(query: String) =
                  error("saved places searches with searchNear")

              override suspend fun searchNear(
                  query: String,
                  near: GeoLocation?,
              ): Result<List<FoundPlace>> =
                  try {
                    gates.getOrPut(query) { CompletableDeferred() }.await()
                  } catch (_: CancellationException) {
                    Result.success(listOf(GENEVA).found())
                  }
            }
        val viewModel = createViewModel(placeSearchRepository = swallowing)

        viewModel.searchAddress("Zurich")
        viewModel.searchAddress("Bern")

        assertTrue(viewModel.content.isSearching)
        assertEquals(emptyList<FoundPlace>(), viewModel.content.searchResults)
        swallowing.gates.getValue("Bern").complete(Result.success(listOf(LAUSANNE).found()))
        assertEquals(listOf(LAUSANNE).found(), viewModel.content.searchResults)
      }

  @Test
  fun addressSearch_tooShortOrBlankQueryClearsResultsAtOnce() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        viewModel.searchAddress("Lausanne")
        search.answers.getValue("Lausanne").complete(Result.success(listOf(LAUSANNE).found()))
        assertEquals(listOf(LAUSANNE).found(), viewModel.content.searchResults)

        viewModel.searchAddress("La")
        assertEquals(emptyList<FoundPlace>(), viewModel.content.searchResults)
        assertFalse(viewModel.content.isSearching)

        // Same completed answer is reused; only the clear-on-blank path matters here.
        viewModel.searchAddress("Lausanne")
        assertEquals(listOf(LAUSANNE).found(), viewModel.content.searchResults)
        viewModel.searchAddress(" ")
        assertEquals(emptyList<FoundPlace>(), viewModel.content.searchResults)
        assertFalse(viewModel.content.isSearching)
      }

  @Test
  fun addressSearch_closingTheFormStopsTheSearch() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        viewModel.searchAddress("Bern")
        assertTrue(viewModel.content.isSearching)
        viewModel.closeForm()
        assertFalse(viewModel.content.isSearching)
      }

  @Test
  fun addressSearch_waitsForTypingPauseBeforeSending() = runTest {
    val testDispatcher = StandardTestDispatcher(testScheduler)
    Dispatchers.setMain(testDispatcher)
    try {
      val viewModel = createViewModel(placeSearchDebounce = 300.milliseconds)
      advanceUntilIdle()
      assertTrue(viewModel.uiState.value is SavedPlacesUIState.Content)

      viewModel.searchAddress("Lausanne")
      runCurrent()
      assertTrue(viewModel.content.isSearching)
      assertTrue(search.answers.isEmpty())

      advanceTimeBy(299)
      runCurrent()
      assertTrue(search.answers.isEmpty())

      advanceTimeBy(1)
      runCurrent()
      assertTrue(search.answers.containsKey("Lausanne"))
      search.answers.getValue("Lausanne").complete(Result.success(listOf(LAUSANNE).found()))
      advanceUntilIdle()
      assertEquals(listOf(LAUSANNE).found(), viewModel.content.searchResults)

      // A newer keystroke restarts the pause
      search.answers.clear()
      viewModel.searchAddress("Lau")
      runCurrent()
      advanceTimeBy(200)
      viewModel.searchAddress("Lausanne Flon")
      runCurrent()
      advanceTimeBy(299)
      runCurrent()
      assertTrue(search.answers.isEmpty())
      advanceTimeBy(1)
      runCurrent()
      assertTrue(search.answers.containsKey("Lausanne Flon"))
      assertFalse(search.answers.containsKey("Lau"))
    } finally {
      Dispatchers.setMain(dispatcher)
    }
  }

  @Test
  fun hereFindsTheFirstPrecisePositionAndStopsTheGps() =
      runTest(dispatcher) {
        val viewModel = createViewModel()

        viewModel.locateHere()
        assertEquals(HereState.Locating, viewModel.content.here)
        // Not precise enough to walk someone to, nor a position from before
        location.updates.value =
            LocationUpdate.Position(
                LAUSANNE_FLON.copy(accuracyMeters = APPROXIMATE_ACCURACY_METERS)
            )
        location.updates.value = LocationUpdate.Position(preciseHere.copy(isLastKnown = true))
        assertEquals(HereState.Locating, viewModel.content.here)

        location.updates.value = LocationUpdate.Position(preciseHere)
        assertEquals(
            HereState.Found(GeoLocation(lat = preciseHere.lat, lng = preciseHere.lng)),
            viewModel.content.here,
        )
        assertFalse(location.isRunning)
      }

  @Test
  fun locateHere_withoutPermission_saysNoPermission() =
      runTest(dispatcher) {
        location.permission = false
        val viewModel = createViewModel()
        viewModel.locateHere()
        assertEquals(HereState.NoPermission, viewModel.content.here)
        assertFalse(location.isRunning)
      }

  @Test
  fun locateHere_whenLocationIsOff_saysSo() =
      runTest(dispatcher) {
        location.updates.value = LocationUpdate.LocationOff
        val viewModel = createViewModel()
        viewModel.locateHere()
        assertEquals(HereState.LocationOff, viewModel.content.here)
      }

  @Test
  fun locateHere_securityException_saysNoPermission() =
      runTest(dispatcher) {
        location.failure.value = SecurityException()
        val viewModel = createViewModel()
        viewModel.locateHere()
        assertEquals(HereState.NoPermission, viewModel.content.here)
      }

  @Test
  fun locateHere_withoutALocationService_saysNotFound() =
      runTest(dispatcher) {
        location.failure.value = IllegalStateException("no Play services")
        val viewModel = createViewModel()
        viewModel.locateHere()
        assertEquals(HereState.NotFound, viewModel.content.here)
      }

  @Test
  fun locateHere_timesOutWithoutAPreciseFix() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        viewModel.locateHere()
        advanceTimeBy(HERE_TIMEOUT_MILLIS + 1)
        assertEquals(HereState.NotFound, viewModel.content.here)
        assertFalse(location.isRunning)
      }

  @Test
  fun locateHere_closeFormStopsTheGpsAndIgnoresALateResult() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        viewModel.locateHere()
        viewModel.closeForm()
        assertEquals(HereState.Idle, viewModel.content.here)
        assertFalse(location.isRunning)
        advanceTimeBy(HERE_TIMEOUT_MILLIS + 1)
        assertEquals(HereState.Idle, viewModel.content.here)
      }

  @Test
  fun clearHere_dropsAFoundResultAndStopsLocating() =
      runTest(dispatcher) {
        val viewModel = createViewModel()
        location.updates.value = LocationUpdate.Searching

        viewModel.locateHere()
        assertEquals(HereState.Locating, viewModel.content.here)
        viewModel.clearHere()
        assertEquals(HereState.Idle, viewModel.content.here)
        assertFalse(location.isRunning)

        viewModel.locateHere()
        location.updates.value = LocationUpdate.Position(preciseHere)
        assertTrue(viewModel.content.here is HereState.Found)
        viewModel.clearHere()
        assertEquals(HereState.Idle, viewModel.content.here)
        location.updates.value =
            LocationUpdate.Position(preciseHere.copy(accuracyMeters = GPS_ACCURACY_METERS + 1f))
        assertEquals(HereState.Idle, viewModel.content.here)
      }

  @Test
  fun selectedLocationToSave_prefersPickedSuggestionThenHereThenNull() {
    val picked = GeoLocation(lat = 1.0, lng = 2.0, placeName = "Picked")
    val here = GeoLocation(lat = 3.0, lng = 4.0, placeName = "Here")

    assertEquals(picked, selectedLocationToSave(picked, HereState.Found(here)))
    assertEquals(here, selectedLocationToSave(null, HereState.Found(here)))
    assertNull(selectedLocationToSave())
    assertNull(selectedLocationToSave(null, HereState.Idle))
    assertNull(selectedLocationToSave(null, HereState.Locating))
    assertNull(selectedLocationToSave(null, HereState.NotFound))
  }
}
