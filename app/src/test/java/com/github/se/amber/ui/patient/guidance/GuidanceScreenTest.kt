// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.patient.guidance

import android.content.Context
import android.content.res.Configuration
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import com.github.se.amber.R
import com.github.se.amber.data.appointment.AppointmentRepositoryProvider
import com.github.se.amber.data.appointment.FakeAppointmentRepository
import com.github.se.amber.data.circle.ActiveCircleRepository
import com.github.se.amber.data.circle.ActiveCircleRepositoryProvider
import com.github.se.amber.data.circle.SavedPlacesRepository
import com.github.se.amber.data.circle.SavedPlacesRepositoryProvider
import com.github.se.amber.data.directions.FakeRouteRepository
import com.github.se.amber.data.directions.RouteError
import com.github.se.amber.data.directions.RouteRepositoryProvider
import com.github.se.amber.data.location.FakeLocationUpdatesRepository
import com.github.se.amber.data.location.FakeMediaLocationRepository
import com.github.se.amber.data.location.LocationUpdate
import com.github.se.amber.data.location.LocationUpdatesRepositoryProvider
import com.github.se.amber.data.location.MediaLocationRepositoryProvider
import com.github.se.amber.data.location.PlaceSearchRepositoryProvider
import com.github.se.amber.data.profile.ProfileRepository
import com.github.se.amber.data.profile.ProfileRepositoryProvider
import com.github.se.amber.model.directions.Route
import com.github.se.amber.model.directions.RoutePoint
import com.github.se.amber.model.directions.TestRoutes.AT_END
import com.github.se.amber.model.directions.TestRoutes.END
import com.github.se.amber.model.directions.TestRoutes.JITTER_METERS
import com.github.se.amber.model.directions.TestRoutes.LEG_METERS
import com.github.se.amber.model.directions.TestRoutes.L_ROUTE
import com.github.se.amber.model.directions.TestRoutes.OFF_FIRST_LEG
import com.github.se.amber.model.directions.TestRoutes.START
import com.github.se.amber.model.directions.TestRoutes.moved
import com.github.se.amber.model.location.DevicePosition
import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation
import com.github.se.amber.model.location.MediaMarker
import com.github.se.amber.model.location.Place
import com.github.se.amber.model.location.placeSearchNear
import com.github.se.amber.model.user.Person
import com.github.se.amber.model.user.Role
import com.github.se.amber.model.user.UserProfile
import com.github.se.amber.ui.navigation.BottomNavigationMenuTestTags
import com.github.se.amber.ui.navigation.PatientScreen
import com.github.se.amber.ui.navigation.PatientTab
import com.github.se.amber.ui.navigation.Tab
import com.github.se.amber.ui.navigation.TopNavigationMenuTestTags
import com.github.se.amber.ui.patient.PatientUtilsTestTags
import com.github.se.amber.ui.theme.AmberAppTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class GuidanceScreenTest {

  @get:Rule val composeTestRule = createComposeRule()

  /** Records the permission requests, and answers each one at once. */
  private class FakePermissionRegistryOwner : ActivityResultRegistryOwner {
    var requests = 0

    override val activityResultRegistry =
        object : ActivityResultRegistry() {
          override fun <I, O> onLaunch(
              requestCode: Int,
              contract: ActivityResultContract<I, O>,
              input: I,
              options: ActivityOptionsCompat?,
          ) {
            requests++
            @Suppress("UNCHECKED_CAST")
            dispatchResult(requestCode, emptyMap<String, Boolean>() as O)
          }
        }
  }

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val routes = FakeRouteRepository()
  private val location = FakeLocationUpdatesRepository(permission = true)
  private val savedPlaces = mockk<SavedPlacesRepository>()
  private val profiles = mockk<ProfileRepository>()
  private val activeCircle = mockk<ActiveCircleRepository>()
  private val pins = FakeMediaLocationRepository()
  private val permissions = FakePermissionRegistryOwner()
  private var search = placeSearchNear { _, _ -> Result.success(emptyList()) }
  private val pharmacy = Place("pharmacy", "Pharmacy", GeoLocation(END.lat, END.lng))
  private val lake = MediaMarker("lake", START.lat, START.lng, "The lake", emptyList())
  private val foundAddress = FoundPlace(GeoLocation(END.lat, END.lng), address = "Rue de Bourg")
  private val accuracy = (GUIDANCE_MAX_ACCURACY_METERS / 2).toFloat()
  private var backs = 0

  private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

  @Before
  fun setUp() {
    val patient = UserProfile("patient", Role.PATIENT, Person(), listOf("circle1"))
    coEvery { profiles.getCurrentProfile() } returns Result.success(patient)
    every { activeCircle.activeCircleId(any(), any()) } returns flowOf("circle1")
    every { savedPlaces.observePlaces("circle1") } returns flowOf(listOf(pharmacy))
    pins.markers.value = mapOf("circle1" to listOf(lake))
    moveTo(START)
  }

  private fun moveTo(point: RoutePoint) {
    location.updates.value = LocationUpdate.Position(DevicePosition(point.lat, point.lng, accuracy))
  }

  private fun createViewModel() =
      GuidanceViewModel(
          routeRepository = routes,
          locationUpdatesRepository = location,
          placeSearchRepository = placeSearchNear { query, near -> search.searchNear(query, near) },
          savedPlacesRepository = savedPlaces,
          mediaLocationRepository = pins,
          appointmentRepository = FakeAppointmentRepository(ZoneOffset.UTC),
          profileRepository = profiles,
          activeCircleRepository = activeCircle,
      )

  private fun setScreen(onTabSelected: (Tab) -> Unit = {}) {
    val viewModel = createViewModel()
    composeTestRule.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides permissions) {
        AmberAppTheme {
          GuidanceScreen(
              viewModel = viewModel,
              onBack = { backs++ },
              onTabSelected = onTabSelected,
              // The real map needs Google Play services
              routeMap = { modifier, _, _ -> Box(modifier.testTag(ROUTE_MAP)) },
          )
        }
      }
    }
  }

  private fun choosePharmacy() = composeTestRule.onNodeWithText(pharmacy.name).performClick()

  private fun choosePharmacyAndGo() {
    choosePharmacy()
    composeTestRule.onNodeWithTag(PatientUtilsTestTags.DIALOG_CONFIRM).performClick()
  }

  @Test
  fun theScreenAsTheAppOpensIt_buildsItsViewModelFromTheAppsRepositories() {
    // MainActivity passes no ViewModel: the default one reads each app-wide provider
    val providers =
        arrayOf(
            RouteRepositoryProvider.Companion,
            LocationUpdatesRepositoryProvider.Companion,
            PlaceSearchRepositoryProvider.Companion,
            SavedPlacesRepositoryProvider.Companion,
            MediaLocationRepositoryProvider.Companion,
            AppointmentRepositoryProvider.Companion,
            ProfileRepositoryProvider.Companion,
            ActiveCircleRepositoryProvider.Companion,
        )
    mockkObject(*providers)
    every { RouteRepositoryProvider.default } returns RouteRepositoryProvider { routes }
    every { LocationUpdatesRepositoryProvider.default } returns
        LocationUpdatesRepositoryProvider { location }
    every { PlaceSearchRepositoryProvider.default } returns
        PlaceSearchRepositoryProvider {
          placeSearchNear { query, near -> search.searchNear(query, near) }
        }
    every { SavedPlacesRepositoryProvider.default } returns
        SavedPlacesRepositoryProvider { savedPlaces }
    every { MediaLocationRepositoryProvider.default } returns
        MediaLocationRepositoryProvider { pins }
    every { AppointmentRepositoryProvider.default } returns
        AppointmentRepositoryProvider { FakeAppointmentRepository(ZoneOffset.UTC) }
    every { ProfileRepositoryProvider.default } returns ProfileRepositoryProvider { profiles }
    every { ActiveCircleRepositoryProvider.default } returns
        ActiveCircleRepositoryProvider { activeCircle }
    try {
      composeTestRule.setContent { AmberAppTheme { GuidanceScreen() } }

      composeTestRule.onNodeWithText(pharmacy.name).assertIsDisplayed()
      composeTestRule.onNodeWithText(checkNotNull(lake.placeName)).assertIsDisplayed()
    } finally {
      unmockkObject(*providers)
    }
  }

  @Test
  fun theBackArrow_leavesAtOnce_whenNotGuiding() {
    setScreen()
    composeTestRule.onNodeWithTag(TopNavigationMenuTestTags.BACK_BUTTON).performClick()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP_DIALOG).assertDoesNotExist()
    assertEquals(1, backs)
  }

  @Test
  fun guidingOverTheRealMap_showsTheStepAndStopOverIt() {
    val viewModel = createViewModel()
    composeTestRule.setContent { AmberAppTheme { GuidanceScreen(viewModel = viewModel) } }

    choosePharmacyAndGo()
    composeTestRule
        .onNodeWithText(string(R.string.guidanceStepRight, LEG_METERS.toInt()))
        .assertIsDisplayed()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP).assertIsDisplayed()
  }

  @Test
  fun choosingAPlace_asksToConfirmWithTheWalkTime_cancelOrGo_thenStopAsksFirst() {
    setScreen()
    // Each place says what kind it is under its name
    composeTestRule.onNodeWithText(string(R.string.guidanceKindSavedPlace)).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.guidanceKindMemory)).assertIsDisplayed()

    choosePharmacy()
    composeTestRule.onNodeWithTag(PatientUtilsTestTags.DIALOG_DISMISS).performClick()
    composeTestRule.onNodeWithTag(GuidanceTestTags.CONFIRM_DIALOG).assertDoesNotExist()

    choosePharmacy()
    composeTestRule
        .onNodeWithText(string(R.string.guidanceConfirmTitle, pharmacy.name))
        .assertIsDisplayed()
    val minutes = L_ROUTE.durationSeconds / SECONDS_PER_MINUTE
    composeTestRule
        .onNodeWithText(
            context.resources.getQuantityString(R.plurals.guidanceWalkMinutes, minutes, minutes)
        )
        .assertIsDisplayed()
    composeTestRule.onNodeWithTag(PatientUtilsTestTags.DIALOG_CONFIRM).performClick()
    composeTestRule
        .onNodeWithText(string(R.string.guidanceStepRight, LEG_METERS.toInt()))
        .assertIsDisplayed()
    composeTestRule.onNodeWithTag(ROUTE_MAP).assertIsDisplayed()
    // Only the cancel bar stays over the map
    composeTestRule.onNodeWithText(string(R.string.guidanceGoSomewhere)).assertDoesNotExist()

    // Keep going leaves the guidance on, Stop goes back to the places
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP).performClick()
    composeTestRule.onNodeWithTag(PatientUtilsTestTags.DIALOG_DISMISS).performClick()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STEP).assertIsDisplayed()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP).performClick()
    composeTestRule.onNodeWithTag(PatientUtilsTestTags.DIALOG_CONFIRM).performClick()
    composeTestRule.onNodeWithText(pharmacy.name).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.guidanceGoSomewhere)).assertIsDisplayed()
    assertEquals(0, backs)
  }

  @Test
  fun aTabWhileGuiding_asksFirst_keepGoingStays_andStopOpensThatTab() {
    val selectedTabs = mutableListOf<Tab>()
    setScreen(onTabSelected = { selectedTabs += it })
    choosePharmacyAndGo()
    val homeTab =
        composeTestRule.onNodeWithTag(BottomNavigationMenuTestTags.tabTag(PatientTab.Home))

    homeTab.performClick()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP_DIALOG).assertIsDisplayed()
    assertTrue(selectedTabs.isEmpty())

    // Keep going forgets the tab
    composeTestRule.onNodeWithTag(PatientUtilsTestTags.DIALOG_DISMISS).performClick()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP_DIALOG).assertDoesNotExist()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STEP).assertIsDisplayed()
    assertTrue(selectedTabs.isEmpty())

    homeTab.performClick()
    composeTestRule.onNodeWithTag(PatientUtilsTestTags.DIALOG_CONFIRM).performClick()
    assertEquals(listOf(PatientTab.Home), selectedTabs)
    composeTestRule.onNodeWithTag(GuidanceTestTags.STEP).assertDoesNotExist()
    composeTestRule.onNodeWithText(pharmacy.name).assertIsDisplayed()
  }

  @Test
  fun whileTheRouteLoads_itSaysSo_andStopGoesBackToThePlaces() {
    val route = CompletableDeferred<Result<Route>>()
    routes.answer = { route.await() }
    setScreen()

    choosePharmacy()
    composeTestRule
        .onNodeWithText(string(R.string.guidanceLoading, pharmacy.name))
        .assertIsDisplayed()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP).performClick()
    route.complete(Result.success(L_ROUTE))

    composeTestRule.onNodeWithText(pharmacy.name).assertIsDisplayed()
    composeTestRule.onNodeWithTag(GuidanceTestTags.CONFIRM_DIALOG).assertDoesNotExist()
  }

  @Test
  fun offTheRoute_theStepSaysSo_backAsksFirst_andArrivalClosesTheDialog_thenDoneLeaves() {
    setScreen()
    choosePharmacyAndGo()

    moveTo(OFF_FIRST_LEG)
    composeTestRule
        .onNodeWithTag(GuidanceTestTags.STEP_STATUS)
        .assertTextEquals(string(R.string.guidanceOffRoute))

    // The phone's back button asks too
    Espresso.pressBack()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP_DIALOG).assertIsDisplayed()
    composeTestRule.onNodeWithTag(PatientUtilsTestTags.DIALOG_DISMISS).performClick()
    composeTestRule.onNodeWithTag(TopNavigationMenuTestTags.BACK_BUTTON).performClick()
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP_DIALOG).assertIsDisplayed()
    assertEquals(0, backs)

    repeat(ARRIVED_POSITIONS_BEFORE_ARRIVAL) { moveTo(AT_END.moved(east = it * JITTER_METERS)) }
    composeTestRule.onNodeWithTag(GuidanceTestTags.STOP_DIALOG).assertDoesNotExist()
    composeTestRule.onNodeWithText(string(R.string.guidanceArrivedTitle)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(GuidanceTestTags.DONE).performClick()
    assertEquals(1, backs)
  }

  @Test
  fun aProblem_showsItsMessage_tryAgainOrAllowLocationTriesAgain_orAnotherPlace() {
    routes.answer = { Result.failure(RouteError.Network) }
    setScreen()

    choosePharmacy()
    composeTestRule.onNodeWithText(string(R.string.guidanceProblemOffline)).assertIsDisplayed()
    val requestsBefore = routes.requests.size
    composeTestRule
        .onNodeWithTag(GuidanceTestTags.PROBLEM_ACTION)
        .assertTextEquals(string(R.string.guidanceTryAgain))
        .performClick()
    assertEquals(requestsBefore + 1, routes.requests.size)

    composeTestRule.onNodeWithTag(GuidanceTestTags.CHOOSE_ANOTHER).performClick()
    composeTestRule.onNodeWithText(pharmacy.name).assertIsDisplayed()

    // Without the permission, the button asks Android for it, then tries again
    location.permission = false
    choosePharmacy()
    location.permission = true
    composeTestRule
        .onNodeWithTag(GuidanceTestTags.PROBLEM_ACTION)
        .assertTextEquals(string(R.string.guidanceAllowLocation))
        .performClick()
    assertEquals(1, permissions.requests)
    assertEquals(requestsBefore + 2, routes.requests.size)
  }

  /** Waits for the search the patient's typing starts, once they stop typing. */
  private fun waitFor(matcher: SemanticsMatcher) = composeTestRule.waitUntil {
    composeTestRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
  }

  @Test
  fun typing_showsItIsSearching_thenTheFoundPlaces_orWhyItFailed_orThatNoneWasFound() {
    every { savedPlaces.observePlaces("circle1") } returns flowOf(emptyList())
    pins.markers.value = emptyMap()
    val found = CompletableDeferred<Result<List<FoundPlace>>>()
    search = placeSearchNear { _, _ -> found.await() }
    setScreen()
    composeTestRule.onNodeWithTag(GuidanceTestTags.NO_DESTINATIONS).assertIsDisplayed()

    val typed = "Bourg"
    val address = checkNotNull(foundAddress.address)
    composeTestRule.onNodeWithTag(GuidanceTestTags.SEARCH_FIELD).performTextInput(typed)
    composeTestRule.onNodeWithTag(GuidanceTestTags.SEARCHING).assertIsDisplayed()
    found.complete(Result.success(listOf(foundAddress)))
    // The list shows the address; once chosen, the place is called what the patient typed
    waitFor(hasText(address))
    composeTestRule.onNodeWithText(address).performScrollTo().performClick()
    composeTestRule.onNodeWithText(string(R.string.guidanceConfirmTitle, typed)).assertIsDisplayed()
    composeTestRule
        .onNode(hasText(address) and hasAnyAncestor(hasTestTag(GuidanceTestTags.CONFIRM_DIALOG)))
        .assertIsDisplayed()
    composeTestRule.onNodeWithTag(PatientUtilsTestTags.DIALOG_DISMISS).performClick()

    search = placeSearchNear { _, _ -> Result.failure(IllegalStateException("offline")) }
    composeTestRule.onNodeWithTag(GuidanceTestTags.SEARCH_FIELD).performTextReplacement("Bourg-en")
    waitFor(hasTestTag(GuidanceTestTags.SEARCH_ERROR))
    composeTestRule
        .onNodeWithTag(GuidanceTestTags.SEARCH_ERROR)
        .assertTextEquals(string(R.string.guidanceSearchError))

    search = placeSearchNear { _, _ -> Result.success(emptyList()) }
    composeTestRule.onNodeWithTag(GuidanceTestTags.SEARCH_RETRY).performClick()
    composeTestRule.onNodeWithTag(GuidanceTestTags.NO_SEARCH_RESULTS).assertIsDisplayed()
    assertTrue(
        composeTestRule
            .onAllNodesWithTag(GuidanceTestTags.SEARCH_ERROR)
            .fetchSemanticsNodes()
            .isEmpty()
    )
  }

  @Test
  fun theTabOfTheScreenThatOpenedGuidance_isHighlighted() {
    assertEquals(PatientTab.Home, guidanceTabFor(PatientScreen.Home.route))
    assertEquals(PatientTab.Map, guidanceTabFor(PatientScreen.Map.route))
  }

  @Test
  @Config(qualifiers = "fr")
  fun theStep_isInFrench() {
    setScreen()
    choosePharmacyAndGo()

    val french = string(R.string.guidanceStepRight, LEG_METERS.toInt())
    val englishConfiguration =
        Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
    val english =
        context
            .createConfigurationContext(englishConfiguration)
            .getString(R.string.guidanceStepRight, LEG_METERS.toInt())
    composeTestRule.onNodeWithText(french).assertIsDisplayed()
    assertNotEquals(english, french)
  }

  private companion object {
    const val ROUTE_MAP = "test_route_map"
    const val SECONDS_PER_MINUTE = 60
  }
}
