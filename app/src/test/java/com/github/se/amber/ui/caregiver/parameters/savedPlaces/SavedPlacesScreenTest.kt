// Written by Yuhan YANG, with assistance from Cursor.
// Modified by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.caregiver.parameters.savedPlaces

import android.Manifest
import android.content.Context
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.github.se.amber.R
import com.github.se.amber.data.circle.ActiveCircleRepository
import com.github.se.amber.data.circle.ActiveCircleRepositoryProvider
import com.github.se.amber.data.circle.FakePlacesRepository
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
import com.github.se.amber.model.location.Place
import com.github.se.amber.model.location.TestPositions.GPS_ACCURACY_METERS
import com.github.se.amber.model.location.TestPositions.LAUSANNE_FLON
import com.github.se.amber.model.location.found
import com.github.se.amber.model.user.Person
import com.github.se.amber.model.user.Role
import com.github.se.amber.model.user.UserProfile
import com.github.se.amber.ui.caregiver.DisplayTextFieldTestTags
import com.github.se.amber.ui.navigation.TopNavigationMenuTestTags
import com.github.se.amber.ui.theme.AmberAppTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Compose tests for [SavedPlacesScreen]: its states, add / rename / delete dialogs and wiring. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SavedPlacesScreenTest {
  @get:Rule val composeTestRule = createComposeRule()

  private val dispatcher = UnconfinedTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun string(id: Int, vararg args: Any): String =
      ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

  private fun plural(id: Int, quantity: Int): String =
      ApplicationProvider.getApplicationContext<Context>()
          .resources
          .getQuantityString(id, quantity, quantity)

  private val samplePlaces =
      listOf(
          Place(
              id = "home",
              name = "Home",
              location = GeoLocation(lat = 46.52, lng = 6.63, placeName = "Avenue de la Gare 1"),
          ),
          Place(
              id = "doctor",
              name = "Dr. Martin",
              location = GeoLocation(lat = 46.53, lng = 6.64, placeName = "Rue du Midi 12"),
          ),
      )

  private val lausanne =
      GeoLocation(lat = 46.5197, lng = 6.6323, placeName = "Rue du Midi 12, Lausanne")

  private fun setScreen(
      state: SavedPlacesUIState,
      onBackClick: () -> Unit = {},
      viewModel: SavedPlacesViewModel = SavedPlacesViewModel(initialState = state),
      permissionRegistry: ActivityResultRegistryOwner? = null,
  ) {
    composeTestRule.setContent {
      AmberAppTheme(dynamicColor = false) {
        val registryProviders =
            listOfNotNull(permissionRegistry?.let { LocalActivityResultRegistryOwner provides it })
        CompositionLocalProvider(*registryProviders.toTypedArray()) {
          SavedPlacesScreen(viewModel = viewModel, onBackClick = onBackClick)
        }
      }
    }
  }

  /** ViewModel over in-memory fakes, with an instant search debounce. */
  private fun createViewModel(
      places: FakePlacesRepository = FakePlacesRepository(),
      location: FakeLocationUpdatesRepository = FakeLocationUpdatesRepository(permission = true),
      searchResults: List<FoundPlace> = listOf(lausanne).found(),
  ): SavedPlacesViewModel {
    val profile =
        UserProfile(
            uid = "u1",
            role = Role.CAREGIVER,
            person = Person(firstName = "Caregiver"),
            circleIds = listOf("c1"),
        )
    val profiles = mockk<ProfileRepository>()
    coEvery { profiles.getCurrentProfile() } returns Result.success(profile)
    coEvery { profiles.getProfile(any()) } returns Result.success(profile)

    val active = mockk<ActiveCircleRepository>()
    every { active.activeCircleId(any(), any()) } returns flowOf("c1")

    val search = mockk<PlaceSearchRepository>()
    coEvery { search.searchNear(any(), any()) } coAnswers
        {
          Result.success(if ((args[0] as String).isBlank()) emptyList() else searchResults)
        }

    return SavedPlacesViewModel(
        placesRepository = places,
        profileRepository = profiles,
        activeCircleRepository = active,
        placeSearchRepository = search,
        locationUpdatesRepository = location,
        placeSearchDebounce = Duration.ZERO,
    )
  }

  private fun locationWithPosition() =
      FakeLocationUpdatesRepository(permission = true).apply {
        updates.value =
            LocationUpdate.Position(LAUSANNE_FLON.copy(accuracyMeters = GPS_ACCURACY_METERS))
      }

  private fun waitUntilContent(
      viewModel: SavedPlacesViewModel,
      condition: (SavedPlacesUIState.Content) -> Boolean = { true },
  ) {
    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      (viewModel.uiState.value as? SavedPlacesUIState.Content)?.let(condition) == true
    }
  }

  private fun field(sectionTag: String) =
      composeTestRule.onNode(
          hasTestTag(DisplayTextFieldTestTags.TEXT) and hasAnyAncestor(hasTestTag(sectionTag)),
          useUnmergedTree = true,
      )

  private fun ComposeContentTestRule.onNodeWithTextContaining(text: String) =
      onNode(hasText(text, substring = true), useUnmergedTree = true)

  /** Opens Add on a content screen whose location and search fields are the given ones. */
  private fun openAddDialog(
      here: HereState = HereState.Idle,
      isSearching: Boolean = false,
      searchResults: List<GeoLocation> = emptyList(),
  ): MutableStateFlow<SavedPlacesUIState> {
    val viewModel = mockk<SavedPlacesViewModel>(relaxed = true)
    val state =
        MutableStateFlow<SavedPlacesUIState>(
            SavedPlacesUIState.Content(
                places = samplePlaces,
                here = here,
                isSearching = isSearching,
                searchResults = searchResults.found(),
            )
        )
    // The address typed so far, kept in the state shown as the real ViewModel does, whatever state
    // the test shows next
    val typed = MutableStateFlow(SavedPlacesUIState.Content(places = emptyList()))
    every { viewModel.setAddressQuery(any()) } answers
        {
          typed.update { it.copy(addQuery = firstArg()) }
        }
    every { viewModel.pickSuggestion(any()) } answers
        {
          typed.update { it.copy(addQuery = firstArg<FoundPlace>().location.placeName.orEmpty()) }
        }
    every { viewModel.uiState } returns
        combine(state, typed) { shown, text ->
              (shown as? SavedPlacesUIState.Content)?.copy(addQuery = text.addQuery) ?: shown
            }
            .stateIn(CoroutineScope(Dispatchers.Unconfined), SharingStarted.Eagerly, state.value)
    setScreen(state.value, viewModel = viewModel)
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_BUTTON).performClick()
    return state
  }

  @Test
  fun loading_showsTheIndicator() {
    setScreen(SavedPlacesUIState.Loading)
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.LOADING).assertIsDisplayed()
  }

  @Test
  fun blockingError_showsTheLoadMessageAndRetry() {
    setScreen(SavedPlacesUIState.BlockingError(R.string.savedPlacesErrorLoad))
    composeTestRule
        .onNodeWithTag(SavedPlacesTestTags.ERROR)
        .assertIsDisplayed()
        .assertTextEquals(string(R.string.savedPlacesErrorLoad))
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RETRY).assertIsDisplayed()
  }

  @Test
  fun emptyContent_showsTheEmptyMessage() {
    setScreen(SavedPlacesUIState.Content(places = emptyList()))
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.EMPTY).assertIsDisplayed()
    composeTestRule.onNodeWithText(string(R.string.savedPlacesEmpty)).assertIsDisplayed()
  }

  @Test
  fun screenPreview_showsTheSamplePlaces() {
    composeTestRule.setContent { SavedPlacesScreenPreview() }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.placeRow("home")).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.placeRow("doctor")).assertIsDisplayed()
  }

  @Test
  fun omittedParameters_showAnEmptyRowAndDisabledDialogs() {
    composeTestRule.setContent { SavedPlacesDefaultsPreview() }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.placeRow()).assertExists()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RENAME_SAVE).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.DELETE_DIALOG).assertExists()
  }

  @Test
  @Config(qualifiers = "fr")
  fun screenIsShownInFrench() {
    setScreen(SavedPlacesUIState.Content(places = emptyList()))
    composeTestRule
        .onNodeWithTag(SavedPlacesTestTags.TITLE)
        .assertTextEquals(string(R.string.savedPlacesTitle))
    composeTestRule.onNodeWithText(string(R.string.savedPlacesEmpty)).assertIsDisplayed()
  }

  @Test
  fun contentShowsPlaceNamesAndAddresses() {
    val noAddress = Place(id = "no-address", name = "No address")
    // Its address only repeats its name, so it isn't shown a second time.
    val sameAsName =
        Place(id = "station", name = "Gare", location = GeoLocation(placeName = "Gare"))
    setScreen(SavedPlacesUIState.Content(places = samplePlaces + noAddress + sameAsName))

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.LIST).assertIsDisplayed()
    samplePlaces.forEach { place ->
      composeTestRule.onNodeWithTag(SavedPlacesTestTags.placeRow(place.id)).assertIsDisplayed()
      composeTestRule.onNodeWithText(place.name).assertIsDisplayed()
      composeTestRule.onNodeWithText(checkNotNull(place.location.placeName)).assertIsDisplayed()
    }
    composeTestRule.onNodeWithText(noAddress.name).assertIsDisplayed()
    composeTestRule.onAllNodesWithText(sameAsName.name).assertCountEquals(1)
  }

  @Test
  fun feedLostShowsBannerKeepsPlacesAndBlocksEdits() {
    setScreen(SavedPlacesUIState.Content(places = samplePlaces, feedLost = true))

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.FEED_LOST).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.placeRow("home")).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RETRY).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_BUTTON).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.renameButton("home")).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.deleteButton("home")).assertIsNotEnabled()
  }

  @Test
  fun bothRetryButtonsCallRetry() {
    val viewModel = mockk<SavedPlacesViewModel>(relaxed = true)
    val state =
        MutableStateFlow<SavedPlacesUIState>(
            SavedPlacesUIState.BlockingError(R.string.savedPlacesErrorLoad)
        )
    every { viewModel.uiState } returns state
    setScreen(state.value, viewModel = viewModel)

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RETRY).performClick()
    composeTestRule.runOnIdle {
      state.value = SavedPlacesUIState.Content(places = samplePlaces, feedLost = true)
    }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RETRY).performClick()

    verify(exactly = 2) { viewModel.retry() }
  }

  @Test
  fun screenShowsTitleAndBackCallsCallback() {
    var backs = 0
    setScreen(
        state = SavedPlacesUIState.Content(places = emptyList()),
        onBackClick = { backs++ },
    )

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.TITLE).assertIsDisplayed()
    composeTestRule.onNodeWithTag(TopNavigationMenuTestTags.BACK_BUTTON).performClick()
    assertEquals(1, backs)
  }

  @Test
  fun contentErrorToastIsCleared() {
    val initial =
        SavedPlacesUIState.Content(
            places = samplePlaces,
            errorMsgRes = R.string.savedPlacesErrorSave,
        )
    val viewModel = SavedPlacesViewModel(initialState = initial)
    setScreen(state = initial, viewModel = viewModel)

    composeTestRule.waitForIdle()
    assertEquals(string(R.string.savedPlacesErrorSave), ShadowToast.getTextOfLatestToast())
    assertNull((viewModel.uiState.value as SavedPlacesUIState.Content).errorMsgRes)
  }

  @Test
  fun addDialog_showsEachHereStatusMessage() {
    val state = openAddDialog()
    val cases =
        listOf(
            HereState.Locating to R.string.savedPlacesHereLocating,
            HereState.Found(lausanne) to R.string.savedPlacesHereFound,
            HereState.NoPermission to R.string.savedPlacesHereNoPermission,
            HereState.LocationOff to R.string.savedPlacesHereLocationOff,
            HereState.NotFound to R.string.savedPlacesHereNotFound,
        )
    cases.forEach { (here, messageRes) ->
      composeTestRule.runOnIdle {
        state.value = SavedPlacesUIState.Content(places = samplePlaces, here = here)
      }
      composeTestRule
          .onNodeWithTag(SavedPlacesTestTags.ADD_HERE_STATUS)
          .assertTextEquals(string(messageRes))
    }
  }

  @Test
  fun addDialog_showsAddressSearchFeedbackAndSuggestions() {
    val state = openAddDialog()

    field(SavedPlacesTestTags.ADD_ADDRESS).performTextInput("ab")
    composeTestRule
        .onNodeWithTextContaining(plural(R.plurals.savedPlacesSearchTooShort, 3))
        .assertIsDisplayed()

    field(SavedPlacesTestTags.ADD_ADDRESS).performTextClearance()
    field(SavedPlacesTestTags.ADD_ADDRESS).performTextInput("abcde")
    composeTestRule.runOnIdle {
      state.value = SavedPlacesUIState.Content(places = samplePlaces, isSearching = true)
    }
    composeTestRule.onNodeWithTextContaining(string(R.string.locationSearching)).assertIsDisplayed()

    composeTestRule.runOnIdle { state.value = SavedPlacesUIState.Content(places = samplePlaces) }
    composeTestRule
        .onNodeWithTextContaining(string(R.string.savedPlacesSearchNoResults))
        .assertIsDisplayed()

    composeTestRule.runOnIdle {
      state.value =
          SavedPlacesUIState.Content(
              places = samplePlaces,
              searchResults = listOf(lausanne, GeoLocation(placeName = "Geneva")).found(),
          )
    }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.suggestion(0)).assertIsDisplayed()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.suggestion(1)).assertIsDisplayed()
  }

  @Test
  fun chosenSuggestion_hidesTheNoResultsMessage() {
    val viewModel = createViewModel()
    setScreen(state = SavedPlacesUIState.Loading, viewModel = viewModel)
    waitUntilContent(viewModel)

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_BUTTON).performClick()
    field(SavedPlacesTestTags.ADD_ADDRESS).performTextInput("Rue du Midi")
    waitUntilContent(viewModel) { it.searchResults.isNotEmpty() }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.suggestion(0)).performClick()
    composeTestRule.waitForIdle()

    composeTestRule
        .onNodeWithTextContaining(string(R.string.savedPlacesSearchNoResults))
        .assertDoesNotExist()
    composeTestRule
        .onNodeWithTextContaining(string(R.string.locationNoPlaceFound))
        .assertDoesNotExist()
  }

  @Test
  fun add_dismissClosesWithoutANewPlace() {
    val repo = FakePlacesRepository(listOf(samplePlaces.first()))
    val viewModel = createViewModel(places = repo)
    setScreen(state = SavedPlacesUIState.Loading, viewModel = viewModel)
    waitUntilContent(viewModel)

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_BUTTON).performClick()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_CLOSE).performClick()

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_DIALOG).assertDoesNotExist()
    assertEquals(listOf("Home"), repo.saved().map { it.name })
  }

  @Test
  fun add_chosenSuggestionShowsItsName_andSavesItsAddressUnderTheFamilysName() {
    val migros = GeoLocation(lat = 46.5377, lng = 6.5773, placeName = "MIGROS")
    val address = "Av. d'Epenex 4c, 1020 Renens"
    val repo = FakePlacesRepository(listOf(samplePlaces.first()))
    val viewModel =
        createViewModel(places = repo, searchResults = listOf(FoundPlace(migros, address)))
    setScreen(state = SavedPlacesUIState.Loading, viewModel = viewModel)
    waitUntilContent(viewModel)

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_BUTTON).performClick()
    field(SavedPlacesTestTags.ADD_NAME).performTextInput("Pharmacy")
    field(SavedPlacesTestTags.ADD_ADDRESS).performTextInput("Rue du Midi")
    waitUntilContent(viewModel) { it.searchResults.isNotEmpty() }
    // the place found shows its own name, and its address under it to tell it apart
    composeTestRule
        .onNodeWithTag(SavedPlacesTestTags.suggestion(0), useUnmergedTree = true)
        .assert(hasAnyDescendant(hasText("MIGROS")))
    composeTestRule
        .onNodeWithTag(SavedPlacesTestTags.SUGGESTION_ADDRESS, useUnmergedTree = true)
        .assertTextEquals(address)
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.suggestion(0)).performClick()
    // the field shows the place found, but the saved place keeps its own name: its location keeps
    // the address, which the list of saved places shows under that name
    field(SavedPlacesTestTags.ADD_ADDRESS).assertTextEquals("MIGROS")
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).performClick()
    composeTestRule.waitForIdle()

    assertEquals(
        migros.copy(placeName = address),
        repo.saved().single { it.name == "Pharmacy" }.location,
    )
  }

  @Test
  fun rename_blankOrUnchangedNameCannotBeSaved_newNameIsSaved() {
    val repo = FakePlacesRepository(listOf(samplePlaces.first()))
    val viewModel = createViewModel(places = repo)
    setScreen(state = SavedPlacesUIState.Loading, viewModel = viewModel)
    waitUntilContent(viewModel)

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.renameButton("home")).performClick()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RENAME_SAVE).assertIsNotEnabled()
    field(SavedPlacesTestTags.RENAME_NAME).performTextClearance()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RENAME_SAVE).assertIsNotEnabled()
    field(SavedPlacesTestTags.RENAME_NAME).performTextInput("My home")
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RENAME_SAVE).assertIsEnabled().performClick()
    composeTestRule.waitForIdle()

    assertEquals("My home", repo.saved().single().name)
  }

  @Test
  fun delete_dismissKeepsThePlace() {
    val repo = FakePlacesRepository(listOf(samplePlaces.first()))
    val viewModel = createViewModel(places = repo)
    setScreen(state = SavedPlacesUIState.Loading, viewModel = viewModel)
    waitUntilContent(viewModel)

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.deleteButton("home")).performClick()
    composeTestRule
        .onNodeWithTextContaining(string(R.string.savedPlacesDeleteMessage, "Home"))
        .assertIsDisplayed()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.DELETE_CLOSE).performClick()

    assertEquals(listOf("Home"), repo.saved().map { it.name })
  }

  @Test
  fun addDialog_closesWhenTheListGoesBackToLoading() {
    val state = openAddDialog()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_DIALOG).assertIsDisplayed()

    composeTestRule.runOnIdle { state.value = SavedPlacesUIState.Loading }

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_DIALOG).assertDoesNotExist()
  }

  @Test
  fun feedLost_whileAddOrRenameIsOpen_disablesSave() {
    val state = openAddDialog(searchResults = listOf(lausanne))
    field(SavedPlacesTestTags.ADD_NAME).performTextInput("Pharmacy")
    field(SavedPlacesTestTags.ADD_ADDRESS).performTextInput("Rue")
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.suggestion(0)).performClick()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).assertIsEnabled()
    composeTestRule.runOnIdle {
      state.value = SavedPlacesUIState.Content(places = samplePlaces, feedLost = true)
    }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).assertIsNotEnabled()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_CLOSE).performClick()

    // Same composition: restore an editable list, then open rename (no second setContent).
    composeTestRule.runOnIdle { state.value = SavedPlacesUIState.Content(places = samplePlaces) }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.renameButton("home")).performClick()
    field(SavedPlacesTestTags.RENAME_NAME).performTextClearance()
    field(SavedPlacesTestTags.RENAME_NAME).performTextInput("My home")
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RENAME_SAVE).assertIsEnabled()
    composeTestRule.runOnIdle {
      state.value = SavedPlacesUIState.Content(places = samplePlaces, feedLost = true)
    }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.RENAME_SAVE).assertIsNotEnabled()
  }

  @Test
  fun suggestionWithoutPlaceName_savesItsCoordinates() {
    val unnamed = GeoLocation(lat = 46.5, lng = 6.6, placeName = null)
    val repo = FakePlacesRepository(listOf(samplePlaces.first()))
    val viewModel = createViewModel(places = repo, searchResults = listOf(unnamed).found())
    setScreen(state = SavedPlacesUIState.Loading, viewModel = viewModel)
    waitUntilContent(viewModel)

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_BUTTON).performClick()
    field(SavedPlacesTestTags.ADD_NAME).performTextInput("Pharmacy")
    field(SavedPlacesTestTags.ADD_ADDRESS).performTextInput("Rue du Midi")
    waitUntilContent(viewModel) { it.searchResults.isNotEmpty() }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.suggestion(0)).performClick()
    field(SavedPlacesTestTags.ADD_ADDRESS).assertTextEquals("")
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).performClick()
    composeTestRule.waitForIdle()

    assertEquals(unnamed, repo.saved().single { it.name == "Pharmacy" }.location)
  }

  @Test
  fun screen_withoutAViewModel_showsTheActiveCirclePlaces() {
    val places = FakePlacesRepository(samplePlaces)
    val profiles = mockk<ProfileRepository>()
    val profile =
        UserProfile(
            uid = "u1",
            role = Role.CAREGIVER,
            person = Person(firstName = "Caregiver"),
            circleIds = listOf("c1"),
        )
    coEvery { profiles.getCurrentProfile() } returns Result.success(profile)
    val active = mockk<ActiveCircleRepository>()
    every { active.activeCircleId(any(), any()) } returns flowOf("c1")
    val search = mockk<PlaceSearchRepository>(relaxed = true)
    val location = FakeLocationUpdatesRepository(permission = true)
    mockkObject(SavedPlacesRepositoryProvider.Companion)
    mockkObject(ProfileRepositoryProvider.Companion)
    mockkObject(ActiveCircleRepositoryProvider.Companion)
    mockkObject(PlaceSearchRepositoryProvider.Companion)
    mockkObject(LocationUpdatesRepositoryProvider.Companion)
    every { SavedPlacesRepositoryProvider.default } returns SavedPlacesRepositoryProvider { places }
    every { ProfileRepositoryProvider.default } returns ProfileRepositoryProvider { profiles }
    every { ActiveCircleRepositoryProvider.default } returns
        ActiveCircleRepositoryProvider { active }
    every { PlaceSearchRepositoryProvider.default } returns PlaceSearchRepositoryProvider { search }
    every { LocationUpdatesRepositoryProvider.default } returns
        LocationUpdatesRepositoryProvider { location }
    try {
      composeTestRule.setContent { AmberAppTheme(dynamicColor = false) { SavedPlacesScreen() } }
      composeTestRule.onNodeWithTag(SavedPlacesTestTags.placeRow("home")).assertIsDisplayed()
      composeTestRule.onNodeWithTag(SavedPlacesTestTags.placeRow("doctor")).assertIsDisplayed()
    } finally {
      unmockkObject(SavedPlacesRepositoryProvider.Companion)
      unmockkObject(ProfileRepositoryProvider.Companion)
      unmockkObject(ActiveCircleRepositoryProvider.Companion)
      unmockkObject(PlaceSearchRepositoryProvider.Companion)
      unmockkObject(LocationUpdatesRepositoryProvider.Companion)
    }
  }

  @Test
  fun delete_confirmRemovesThePlace() {
    val repo = FakePlacesRepository(listOf(samplePlaces.first()))
    val viewModel = createViewModel(places = repo)
    setScreen(state = SavedPlacesUIState.Loading, viewModel = viewModel)
    waitUntilContent(viewModel)

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.deleteButton("home")).performClick()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.DELETE_CONFIRM).performClick()
    composeTestRule.waitForIdle()

    assertTrue(repo.saved().isEmpty())
  }

  @Test
  fun addDialog_keepsOneSelectedLocationWhenSwitchingModes() {
    val repo = FakePlacesRepository()
    val viewModel = createViewModel(places = repo, location = locationWithPosition())
    setScreen(state = SavedPlacesUIState.Loading, viewModel = viewModel)
    waitUntilContent(viewModel)

    // Here first, then a suggestion: Save must store the suggestion coordinates.
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_BUTTON).performClick()
    field(SavedPlacesTestTags.ADD_NAME).performTextInput("From search")
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_USE_HERE).performClick()
    waitUntilContent(viewModel) { it.here is HereState.Found }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).assertIsEnabled()
    field(SavedPlacesTestTags.ADD_ADDRESS).performTextInput("Rue du Midi")
    waitUntilContent(viewModel) { it.here is HereState.Idle }
    // Typing clears the GPS pick; Save stays off until a suggestion is chosen.
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).assertIsNotEnabled()
    waitUntilContent(viewModel) { it.searchResults.isNotEmpty() }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.suggestion(0)).performClick()
    waitUntilContent(viewModel) { it.searchResults.isEmpty() }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).assertIsEnabled().performClick()
    composeTestRule.waitForIdle()
    val fromSearch = repo.saved().single { it.name == "From search" }
    assertEquals(lausanne.lat, fromSearch.location.lat)
    assertEquals(lausanne.lng, fromSearch.location.lng)

    // Suggestion first, then I'm here: Save must store the GPS coordinates.
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_BUTTON).performClick()
    field(SavedPlacesTestTags.ADD_NAME).performTextInput("From here")
    field(SavedPlacesTestTags.ADD_ADDRESS).performTextInput("Rue du Midi")
    waitUntilContent(viewModel) { it.searchResults.isNotEmpty() }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.suggestion(0)).performClick()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_USE_HERE).performClick()
    waitUntilContent(viewModel) { it.here is HereState.Found }
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).assertIsEnabled().performClick()
    composeTestRule.waitForIdle()
    val fromHere = repo.saved().single { it.name == "From here" }
    assertEquals(LAUSANNE_FLON.lat, fromHere.location.lat)
    assertEquals(LAUSANNE_FLON.lng, fromHere.location.lng)
  }

  @Test
  fun addDialog_permissionGranted_locatesHereAfterRequest() {
    val location = FakeLocationUpdatesRepository(permission = false)
    val registry = FakePermissionRegistryOwner(grantedPermissions)
    val viewModel = createViewModel(location = location)
    requestPermissionFromAddDialog(viewModel, registry)

    // The system grant arrives with the answer: the screen must locate again.
    location.permission = true
    location.updates.value =
        LocationUpdate.Position(LAUSANNE_FLON.copy(accuracyMeters = GPS_ACCURACY_METERS))
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_USE_HERE).performClick()

    assertEquals(1, registry.requestCount.get())
    waitUntilContent(viewModel) { it.here is HereState.Found }
  }

  @Test
  fun addDialog_permissionDenied_keepsNoPermissionStatus() {
    val registry = FakePermissionRegistryOwner(deniedPermissions)
    val viewModel = createViewModel(location = FakeLocationUpdatesRepository(permission = false))
    requestPermissionFromAddDialog(viewModel, registry)

    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_USE_HERE).performClick()
    composeTestRule.waitForIdle()

    assertEquals(1, registry.requestCount.get())
    assertTrue(
        (viewModel.uiState.value as SavedPlacesUIState.Content).here is HereState.NoPermission
    )
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_SAVE).assertIsNotEnabled()
  }

  /** Opens the add dialog and taps "I'm here" once, which ends in [HereState.NoPermission]. */
  private fun requestPermissionFromAddDialog(
      viewModel: SavedPlacesViewModel,
      registry: FakePermissionRegistryOwner,
  ) {
    setScreen(
        state = SavedPlacesUIState.Loading,
        viewModel = viewModel,
        permissionRegistry = registry,
    )
    waitUntilContent(viewModel)
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_BUTTON).performClick()
    composeTestRule.onNodeWithTag(SavedPlacesTestTags.ADD_USE_HERE).performClick()
    waitUntilContent(viewModel) { it.here is HereState.NoPermission }
  }

  /** Answers every permission request with [result] and counts launches. */
  private class FakePermissionRegistryOwner(private val result: Map<String, Boolean>) :
      ActivityResultRegistryOwner {
    val requestCount = AtomicInteger(0)

    override val activityResultRegistry =
        object : ActivityResultRegistry() {
          override fun <I, O> onLaunch(
              requestCode: Int,
              contract: ActivityResultContract<I, O>,
              input: I,
              options: ActivityOptionsCompat?,
          ) {
            requestCount.incrementAndGet()
            @Suppress("UNCHECKED_CAST") dispatchResult(requestCode, result as O)
          }
        }
  }

  private val grantedPermissions =
      mapOf(
          Manifest.permission.ACCESS_FINE_LOCATION to true,
          Manifest.permission.ACCESS_COARSE_LOCATION to true,
      )

  private val deniedPermissions =
      mapOf(
          Manifest.permission.ACCESS_FINE_LOCATION to false,
          Manifest.permission.ACCESS_COARSE_LOCATION to false,
      )
}
