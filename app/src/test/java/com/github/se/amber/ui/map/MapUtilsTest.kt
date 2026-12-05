// Written by MeiliV, with assistance from OpenAI Codex.
// Modified by MeiliV, with assistance from OpenAI Codex.
// Modified by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.map

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.se.amber.R
import com.github.se.amber.model.location.DevicePosition
import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation
import com.github.se.amber.model.location.LAUSANNE_ADDRESS
import com.github.se.amber.model.location.found
import com.github.se.amber.ui.theme.AmberAppTheme
import com.github.se.amber.ui.theme.MIN_PLACE_QUERY_LENGTH
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapUtilsTest {
  @get:Rule val composeTestRule = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()

  /** English resources used to detect fallback in tests configured for French. */
  private val englishContext: Context
    get() {
      val configuration =
          Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
      return context.createConfigurationContext(configuration)
    }

  @Test
  @Config(qualifiers = "fr")
  fun recenterMessageShowsTheTranslatedReasonAsAnAndroidToast() {
    ShadowToast.reset()
    val reasons =
        listOf(
            R.string.patientMapSearching,
            R.string.patientMapLocationOff,
            R.string.patientMapLocationUnavailable,
        )
    reasons.forEach { reason ->
      showMapRecenterMessage(context, context.resources, reason)
      assertEquals(context.getString(reason), ShadowToast.getTextOfLatestToast())
      assertNotEquals(englishContext.getString(reason), ShadowToast.getTextOfLatestToast())
    }
    assertEquals(reasons.size, ShadowToast.shownToastCount())
  }

  @Test
  fun cameraCentersOnLastKnown_ThenFreshFix_ThenStopsFollowing() {
    assertEquals(AutoCenterStep(null, false), autoCenterStep(null, false))

    val lastKnown = DevicePosition(46.52, 6.63, isLastKnown = true)
    // Sends a last-known position and checks that the camera moves there
    val lastKnownStep = autoCenterStep(lastKnown, false)
    assertEquals(AutoCenterStep(lastKnown, false), lastKnownStep)

    // Sends a fresh position and checks that the camera moves there
    val fresh = DevicePosition(46.53, 6.64)
    val freshStep = autoCenterStep(fresh, lastKnownStep.centeredOnFresh)
    assertEquals(AutoCenterStep(fresh, true), freshStep)

    // Sends another position and checks that the camera stays at the first fresh position
    // The map does not move away when you drag it to see other locations
    val later = DevicePosition(46.54, 6.65)
    assertEquals(AutoCenterStep(null, true), autoCenterStep(later, freshStep.centeredOnFresh))
  }

  @Test
  fun searchField_displaysHintAndPassesUserActionsToCallbacks() {
    val query = mutableStateOf("")
    var searches = 0
    composeTestRule.setContent {
      AmberAppTheme {
        MapSearchField(
            state = MapPlaceSearchState(query = query.value),
            onQueryChange = { query.value = it },
            onSearch = { searches++ },
        )
      }
    }

    val field = composeTestRule.onNodeWithTag(MapTestTags.SEARCH)
    field.assertIsDisplayed()
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapSearchHint))
        .assertIsDisplayed()

    field.performTextInput("Lausanne")
    field.assertTextEquals("Lausanne")
    assertEquals("Lausanne", query.value)

    field.performImeAction()
    assertEquals(1, searches)
  }

  @Test
  fun searchField_reflectsQueryChangesFromItsParent() {
    val query = mutableStateOf("Lausanne")
    composeTestRule.setContent {
      AmberAppTheme { MapSearchField(state = MapPlaceSearchState(query = query.value)) }
    }

    val field = composeTestRule.onNodeWithTag(MapTestTags.SEARCH)
    field.assertTextEquals("Lausanne")

    query.value = "Geneva"
    field.assertTextEquals("Geneva")

    query.value = ""
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapSearchHint))
        .assertIsDisplayed()
  }

  @Test
  fun searchPopup_showsSuggestionsAndSelectionClosesIt() {
    val lausanne = GeoLocation(lat = 46.52, lng = 6.63, placeName = "Lausanne")
    val geneva = GeoLocation(lat = 46.20, lng = 6.14, placeName = "Geneva")
    val state = mutableStateOf(MapPlaceSearchState(query = "Lausanne", isSearching = true))
    var selected: GeoLocation? = null
    composeTestRule.setContent {
      AmberAppTheme {
        MapSearchField(
            state = state.value,
            onSuggestionClick = { selected = it },
        )
      }
    }

    composeTestRule.onNodeWithTag(MapTestTags.SEARCH_POPUP).assertIsDisplayed()
    composeTestRule
        .onNodeWithText(context.getString(R.string.locationSearching))
        .assertIsDisplayed()

    state.value =
        MapPlaceSearchState(
            query = "Lausanne",
            suggestions =
                listOf(FoundPlace(lausanne, address = LAUSANNE_ADDRESS), FoundPlace(geneva)),
            hasSearched = true,
        )
    composeTestRule
        .onNodeWithText(context.getString(R.string.locationSearching))
        .assertDoesNotExist()
    composeTestRule.onAllNodesWithTag(MapTestTags.SUGGESTION).assertCountEquals(2)
    // the address under the name tells places of the same name apart; without one, no empty line
    composeTestRule
        .onAllNodesWithTag(MapTestTags.SUGGESTION_ADDRESS, useUnmergedTree = true)
        .assertCountEquals(1)[0]
        .assertTextEquals(LAUSANNE_ADDRESS)
    composeTestRule.onAllNodesWithTag(MapTestTags.SUGGESTION)[1].performClick()
    assertEquals(geneva, selected)

    state.value = MapPlaceSearchState(query = geneva.placeName.orEmpty(), selectedPlace = geneva)
    composeTestRule.onNodeWithTag(MapTestTags.SEARCH_POPUP).assertDoesNotExist()
  }

  @Test
  fun suggestionWithoutPlaceNameCanStillBeSelected() {
    val place = GeoLocation(lat = 46.52, lng = 6.63)
    var selected = false
    composeTestRule.setContent {
      AmberAppTheme { MapPlaceSuggestion(place = FoundPlace(place), onClick = { selected = true }) }
    }

    composeTestRule.onNodeWithTag(MapTestTags.SUGGESTION).performClick()
    assertTrue(selected)
  }

  @Test
  fun searchPopup_showsGuidanceOnlyUntilSearchCompletes() {
    val state = mutableStateOf(MapPlaceSearchState(query = "La"))
    composeTestRule.setContent { AmberAppTheme { MapSearchField(state = state.value) } }

    val shortHint =
        context.resources.getQuantityString(
            R.plurals.locationQueryTooShort,
            MIN_PLACE_QUERY_LENGTH,
            MIN_PLACE_QUERY_LENGTH,
        )
    composeTestRule.onNodeWithText(shortHint).assertIsDisplayed()

    // Whitespace is not a search, while padded short text still shows query guidance.
    state.value = MapPlaceSearchState(query = "   ")
    composeTestRule.onNodeWithTag(MapTestTags.SEARCH_POPUP).assertDoesNotExist()

    state.value = MapPlaceSearchState(query = " La ")
    composeTestRule.onNodeWithText(shortHint).assertIsDisplayed()

    // A long query with no completed lookup should not claim that no place exists.
    state.value = MapPlaceSearchState(query = "Geneva")
    composeTestRule.onNodeWithTag(MapTestTags.SEARCH_POPUP).assertExists()
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapNoPlaceFound))
        .assertDoesNotExist()

    state.value = MapPlaceSearchState(query = "Geneva", hasSearched = true)
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapNoPlaceFound))
        .assertIsDisplayed()
    composeTestRule.onNodeWithText(shortHint).assertDoesNotExist()

    state.value = MapPlaceSearchState()
    composeTestRule.onNodeWithTag(MapTestTags.SEARCH_POPUP).assertDoesNotExist()
  }

  @Test
  fun searchPopup_failedSearchCanRetryAndLoadingHidesPriorFailure() {
    val state = mutableStateOf(MapPlaceSearchState())
    var retries = 0
    composeTestRule.setContent {
      AmberAppTheme { MapSearchField(state = state.value, onRetrySearch = { retries++ }) }
    }

    // A failed search takes priority over suggestions left from an earlier response.
    state.value =
        MapPlaceSearchState(
            query = "Geneva",
            suggestions =
                listOf(GeoLocation(lat = 46.52, lng = 6.63, placeName = "Lausanne")).found(),
            searchFailed = true,
        )
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapSearchFailed))
        .assertIsDisplayed()
    composeTestRule.onAllNodesWithTag(MapTestTags.SUGGESTION).assertCountEquals(0)
    composeTestRule.onNodeWithText(context.getString(R.string.locationTryAgain)).performClick()
    assertEquals(1, retries)

    // During retry, the loading status hides the prior failure and retry action.
    state.value = MapPlaceSearchState(query = "Geneva", isSearching = true, searchFailed = true)
    composeTestRule
        .onNodeWithText(context.getString(R.string.locationSearching))
        .assertIsDisplayed()
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapSearchFailed))
        .assertDoesNotExist()
    composeTestRule
        .onNodeWithText(context.getString(R.string.locationTryAgain))
        .assertDoesNotExist()

    state.value = MapPlaceSearchState()
    composeTestRule.onNodeWithTag(MapTestTags.SEARCH_POPUP).assertDoesNotExist()
  }

  @Test
  fun positionCard_displaysStatesAndAddress_andPassesClicks() {
    val location = mutableStateOf<MediaMapLocationState>(MediaMapLocationState.Searching)
    val address = mutableStateOf<String?>(null)
    var recenters = 0
    var goSomewheres = 0
    composeTestRule.setContent {
      AmberAppTheme {
        Column {
          MapRecenterButton(onRecenter = { recenters++ })
          MapPositionCard(
              locationState = location.value,
              address = address.value,
              onGoSomewhere = { goSomewheres++ },
          )
        }
      }
    }

    composeTestRule.onNodeWithTag(MapTestTags.POSITION_CARD).assertIsDisplayed()
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapOverview))
        .assertIsDisplayed()
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapYourPosition))
        .assertIsDisplayed()
    // Recenter is no longer a text button in the card, but an icon button named for screen readers
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapRecenter))
        .assertDoesNotExist()
    val recenterButton = composeTestRule.onNodeWithTag(MapTestTags.RECENTER)
    recenterButton.assertIsDisplayed()
    composeTestRule
        .onNodeWithContentDescription(context.getString(R.string.patientMapRecenter))
        .assertIsDisplayed()

    // Check status card while location is searching and turned off
    val statesAndMessages =
        listOf(
            MediaMapLocationState.Searching to R.string.patientMapSearching,
            MediaMapLocationState.NoPermission to R.string.patientMapPermissionNeeded,
            MediaMapLocationState.LocationOff to R.string.patientMapLocationOff,
            MediaMapLocationState.Unavailable to R.string.patientMapLocationUnavailable,
            MediaMapLocationState.Located(DevicePosition(46.52, 6.63)) to
                R.string.patientMapLocationFound,
            MediaMapLocationState.Located(DevicePosition(46.52, 6.63, isLastKnown = true)) to
                R.string.patientMapLastKnown,
        )
    var previousMessage: Int? = null
    statesAndMessages.forEachIndexed { index, (state, message) ->
      location.value = state
      composeTestRule.onNodeWithText(context.getString(message)).assertIsDisplayed()
      previousMessage?.let { oldMessage ->
        composeTestRule.onNodeWithText(context.getString(oldMessage)).assertDoesNotExist()
      }
      // The action stays available even before a fresh position is found.
      recenterButton.performClick()
      assertEquals(index + 1, recenters)
      previousMessage = message
    }

    composeTestRule
        .onNodeWithTag(MapTestTags.GO_SOMEWHERE)
        .assertTextEquals(context.getString(R.string.guidanceGoSomewhere))
        .performClick()
    assertEquals(statesAndMessages.size to 1, recenters to goSomewheres)

    // The address replaces the generic title, but only for a real position
    val genericTitle =
        composeTestRule.onNodeWithText(context.getString(R.string.patientMapYourPosition))
    // Located without an address: the generic title stays.
    genericTitle.assertIsDisplayed()

    // Located with an address: the address replaces the generic title
    location.value = MediaMapLocationState.Located(DevicePosition(46.52, 6.63))
    address.value = "Rue de Bourg 12"
    composeTestRule.onNodeWithText("Rue de Bourg 12").assertIsDisplayed()
    genericTitle.assertDoesNotExist()

    // Blank address: back to the generic title
    address.value = " "
    genericTitle.assertIsDisplayed()

    // Not located → generic title, even if an address is still there
    location.value = MediaMapLocationState.LocationOff
    address.value = "Rue de Bourg 12"
    genericTitle.assertIsDisplayed()
    composeTestRule.onNodeWithText("Rue de Bourg 12").assertDoesNotExist()
  }

  @Test
  @Config(qualifiers = "fr")
  fun mapHelpers_displayFrenchLabels() {
    composeTestRule.setContent {
      AmberAppTheme {
        Column {
          MapSearchField()
          MapPositionCard(locationState = MediaMapLocationState.NoPermission)
          MapRecenterButton()
        }
      }
    }

    val keys =
        listOf(
            R.string.patientMapSearchHint,
            R.string.patientMapPermissionNeeded,
            R.string.patientMapRecenter,
            R.string.patientMapOverview,
            R.string.patientMapYourPosition,
        )

    keys.forEach { id ->
      val frenchText = context.getString(id)
      // The recenter button shows its name to screen readers only
      val node =
          if (id == R.string.patientMapRecenter) {
            composeTestRule.onNodeWithContentDescription(frenchText)
          } else {
            composeTestRule.onNodeWithText(frenchText)
          }
      node.assertIsDisplayed()
      assertNotEquals(englishContext.getString(id), frenchText)
    }
  }

  @Test
  fun previews_renderDefaultSearchFieldSearchingPositionCardAndRecenterButton() {
    composeTestRule.setContent {
      Column {
        MapSearchFieldPreview()
        MapPositionCardPreview()
        MapRecenterButtonPreview()
      }
    }

    composeTestRule.onNodeWithTag(MapTestTags.RECENTER).assertIsDisplayed()

    composeTestRule.onNodeWithTag(MapTestTags.SEARCH).assertIsDisplayed()
    composeTestRule.onNodeWithTag(MapTestTags.POSITION_CARD).assertIsDisplayed()
    composeTestRule
        .onNodeWithText(context.getString(R.string.patientMapSearching))
        .assertIsDisplayed()
  }

  @Test
  fun mediaPopupPreviewRendersItsDefaultDialog() {
    composeTestRule.setContent { MapMediaPopupPreview() }
    composeTestRule.onNodeWithTag(MapMediaPopupTestTags.DIALOG).assertIsDisplayed()
  }
}
