// Written by MeiliV, with assistance from OpenAI Codex.
// Modified by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.
// Modified by MeiliV, with assistance from OpenAI Codex.
// Modified by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

package com.github.se.amber.ui.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import com.github.se.amber.R
import com.github.se.amber.model.circle.CareCircle
import com.github.se.amber.model.location.DevicePosition
import com.github.se.amber.model.location.FoundPlace
import com.github.se.amber.model.location.GeoLocation
import com.github.se.amber.model.location.MediaMarker
import com.github.se.amber.model.media.MediaItem
import com.github.se.amber.ui.media.MediaCard
import com.github.se.amber.ui.media.MediaImage
import com.github.se.amber.ui.media.aspectRatioOf
import com.github.se.amber.ui.media.audio.AudioPlaybackState
import com.github.se.amber.ui.media.audio.DisplayAudioPlayback
import com.github.se.amber.ui.media.geoLocationIntoString
import com.github.se.amber.ui.media.pinchToZoom
import com.github.se.amber.ui.media.rememberPictureZoomState
import com.github.se.amber.ui.patient.DisplayPatientButton
import com.github.se.amber.ui.patient.DisplayPatientIconButton
import com.github.se.amber.ui.patient.DisplayPatientTextField
import com.github.se.amber.ui.theme.AmberAppTheme
import com.github.se.amber.ui.theme.DIVIDER_THICKNESS
import com.github.se.amber.ui.theme.MAX_CHAR_PLACE_SEARCH
import com.github.se.amber.ui.theme.MIN_PLACE_QUERY_LENGTH
import com.github.se.amber.ui.theme.PATIENT_BUTTON_HEIGHT_SMALL
import com.github.se.amber.ui.theme.PATIENT_PADDING_MEDIUM
import com.github.se.amber.ui.theme.PATIENT_PADDING_MINI
import com.github.se.amber.ui.theme.PATIENT_PADDING_SMALL
import com.github.se.amber.ui.theme.ROUND_CORNER
import com.github.se.amber.ui.theme.TEXT_FIELD_BIG
import com.github.se.amber.ui.theme.WEIGHT_ONE
import com.github.se.amber.ui.utils.PopupDialog

/** Stable tags for the place popup and each media/card pair. */
object MapMediaPopupTestTags {
  const val DIALOG = "map_media_popup"
  const val TITLE = "map_media_popup_title"

  /** Tag of the rendered item with [id]. */
  fun media(id: String = "") = "map_media_popup_media_$id"

  /** Tag of the information card belonging to the item with [id]. */
  fun card(id: String = "") = "map_media_popup_card_$id"
}

/**
 * Renders every memory of one place and its matching information card. [PopupDialog] provides the
 * bounded scroll area; picture height follows its aspect ratio inside that area, so tall pictures
 * can be reached from top to bottom by scrolling.
 *
 * @param marker selected place group, including its display name and newest-first media.
 * @param circle active circle used by the picture loader to find the media files.
 * @param playbackStates current playback state indexed by audio ID.
 * @param onPlayPause called with the selected audio when its play, pause, or retry control is used.
 * @param onRestart called with the selected audio when its restart control is used.
 * @param onDismiss closes the popup from the close icon or system back action.
 */
@Composable
@NonRestartableComposable
fun MapMediaPopup(
    marker: MediaMarker = MediaMarker("", 0.0, 0.0, null, emptyList()),
    circle: CareCircle = CareCircle(),
    playbackStates: Map<String, AudioPlaybackState> = emptyMap(),
    onPlayPause: (MediaItem.Audio) -> Unit = {},
    onRestart: (MediaItem.Audio) -> Unit = {},
    onDismiss: () -> Unit = {},
) {
  val address =
      marker.placeName?.takeIf { it.isNotBlank() }
          // Map pins always have both coordinates, so this formatter cannot return null here.
          ?: geoLocationIntoString(GeoLocation(lat = marker.lat, lng = marker.lng))!!
  PopupDialog(
      title = address,
      onDismiss = onDismiss,
      dialogTestTag = MapMediaPopupTestTags.DIALOG,
      titleTestTag = MapMediaPopupTestTags.TITLE,
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(PATIENT_PADDING_MEDIUM)) {
      marker.media.forEach { media ->
        key(media.id) {
          // The media and its card share a column, preserving the pin's newest-first order
          Surface(
              modifier = Modifier.fillMaxWidth(),
              shape = RoundedCornerShape(ROUND_CORNER),
              color = MaterialTheme.colorScheme.surface,
              contentColor = MaterialTheme.colorScheme.onSurface,
              border = BorderStroke(DIVIDER_THICKNESS, MaterialTheme.colorScheme.outline),
          ) {
            Column(
                modifier = Modifier.padding(PATIENT_PADDING_SMALL),
                verticalArrangement = Arrangement.spacedBy(PATIENT_PADDING_SMALL),
            ) {
              when (media) {
                is MediaItem.Picture ->
                    MediaImage(
                        circle = circle,
                        picture = media,
                        modifier =
                            Modifier.fillMaxWidth()
                                .aspectRatioOf(media)
                                .pinchToZoom(rememberPictureZoomState())
                                .testTag(MapMediaPopupTestTags.media(media.id)),
                        contentScale = ContentScale.Fit,
                        loading = { CircularProgressIndicator() },
                    )
                is MediaItem.Audio ->
                    DisplayAudioPlayback(
                        modifier = Modifier.testTag(MapMediaPopupTestTags.media(media.id)),
                        state =
                            playbackStates[media.id]
                                ?: AudioPlaybackState.Idle(durationMs = media.durationMs),
                        waveform = media.waveform,
                        onPlayPause = { onPlayPause(media) },
                        onRestart = { onRestart(media) },
                        onRetry = { onPlayPause(media) },
                    )

                // FIXME call the see text helper when the corresponding PR will be merged
                is MediaItem.Text ->
                    Column(
                        modifier =
                            Modifier.fillMaxWidth().testTag(MapMediaPopupTestTags.media(media.id)),
                        verticalArrangement = Arrangement.spacedBy(PATIENT_PADDING_SMALL),
                    ) {
                      if (media.title.isNotBlank()) {
                        Text(text = media.title, style = MaterialTheme.typography.titleMedium)
                      }
                      Text(text = media.text, style = MaterialTheme.typography.bodyMedium)
                    }
              }
              MediaCard(
                  modifier = Modifier.fillMaxWidth(),
                  media = media,
                  testTag = MapMediaPopupTestTags.card(media.id),
              )
            }
          }
        }
      }
    }
  }
}

/**
 * Decision produced for one location update.
 *
 * @property moveTo Position to center the camera on, or null when it should stay where it is.
 * @property centeredOnFresh Whether the first fresh position has already centered the camera.
 */
internal data class AutoCenterStep(val moveTo: DevicePosition?, val centeredOnFresh: Boolean)

/**
 * Decides whether a location update should automatically move the map camera.
 *
 * Last-known positions may center the camera while GPS searches. The first fresh position centers
 * it once more and sets [AutoCenterStep.centeredOnFresh]. Later updates leave the camera alone so
 * map gestures are not overridden. A null [position] never requests a camera move.
 *
 * @param position Latest device position, if available.
 * @param centeredOnFresh Whether a fresh position has already centered the camera.
 * @return The requested camera move and the flag to retain for the next update.
 */
internal fun autoCenterStep(position: DevicePosition?, centeredOnFresh: Boolean): AutoCenterStep =
    if (position == null || centeredOnFresh) AutoCenterStep(null, centeredOnFresh)
    else AutoCenterStep(position, centeredOnFresh = !position.isLastKnown)

/** Stable identifiers for the search controls and position card in UI tests. */
object MapTestTags {
  const val SEARCH = "map_search"
  const val SEARCH_POPUP = "map_search_popup"
  const val SUGGESTION = "map_search_suggestion"
  const val SUGGESTION_ADDRESS = "map_search_suggestion_address"
  const val POSITION_CARD = "map_position_card"
  const val RECENTER = "map_recenter"
  const val GO_SOMEWHERE = "map_go_somewhere"
}

/**
 * Search field and floating suggestions placed over the map.
 *
 * The parent owns [state] and handles every event. The popup appears for a nonblank query until a
 * place is selected; it shows query guidance, loading, failure, empty, or suggestion content.
 *
 * @param modifier Positions the search field and popup over the map.
 * @param state Current query, suggestions, selection, and search status supplied by the ViewModel.
 * @param onQueryChange Called whenever the user edits the search text.
 * @param onSuggestionClick Called with the place the user taps in the popup.
 * @param onRetrySearch Called when the user retries a failed place search.
 * @param onSearch Called when the user presses Search on the keyboard.
 */
@NonRestartableComposable
@Composable
internal fun MapSearchField(
    modifier: Modifier = Modifier,
    state: MapPlaceSearchState = MapPlaceSearchState(),
    onQueryChange: (String) -> Unit = {},
    onSuggestionClick: (GeoLocation) -> Unit = {},
    onRetrySearch: () -> Unit = {},
    onSearch: () -> Unit = {},
) {
  Column(modifier = modifier.fillMaxWidth()) {
    DisplayPatientTextField(
        value = state.query,
        onValueChange = onQueryChange,
        modifier =
            Modifier.background(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(ROUND_CORNER),
            ),
        placeholder = stringResource(R.string.patientMapSearchHint),
        leadingIcon = Icons.Outlined.Search,
        maxChar = MAX_CHAR_PLACE_SEARCH,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        testTag = MapTestTags.SEARCH,
    )
    // Selecting a place leaves its name in the field and closes the popup.
    if (state.query.isNotBlank() && state.selectedPlace == null) {
      Surface(
          modifier =
              Modifier.fillMaxWidth()
                  .padding(top = PATIENT_PADDING_MINI)
                  .testTag(MapTestTags.SEARCH_POPUP),
          shape = RoundedCornerShape(ROUND_CORNER),
          color = MaterialTheme.colorScheme.surface,
          shadowElevation = PATIENT_PADDING_MINI,
      ) {
        Column(
            modifier = Modifier.heightIn(max = TEXT_FIELD_BIG).verticalScroll(rememberScrollState())
        ) {

          // Loading and error messages take priority over suggestions from an earlier search
          when {
            state.query.trim().length < MIN_PLACE_QUERY_LENGTH ->
                MapSearchHint(
                    pluralStringResource(
                        R.plurals.locationQueryTooShort,
                        MIN_PLACE_QUERY_LENGTH,
                        MIN_PLACE_QUERY_LENGTH,
                    )
                )
            state.isSearching -> MapSearchHint(stringResource(R.string.locationSearching))
            state.searchFailed -> {
              MapSearchHint(stringResource(R.string.patientMapSearchFailed))
              DisplayPatientButton(
                  modifier =
                      Modifier.align(Alignment.CenterHorizontally).padding(PATIENT_PADDING_SMALL),
                  onClick = onRetrySearch,
                  text = stringResource(R.string.locationTryAgain),
                  textStyle = MaterialTheme.typography.bodyMedium,
                  buttonHeight = PATIENT_BUTTON_HEIGHT_SMALL,
                  fillWidth = false,
              )
            }
            state.hasSearched && state.suggestions.isEmpty() ->
                MapSearchHint(stringResource(R.string.patientMapNoPlaceFound))
            else ->
                state.suggestions.forEachIndexed { index, place ->
                  if (index > 0) HorizontalDivider(thickness = DIVIDER_THICKNESS)
                  MapPlaceSuggestion(place = place, onClick = { onSuggestionClick(place.location) })
                }
          }
        }
      }
    }
  }
}

/**
 * One tappable place returned by the search repository.
 *
 * [onClick] leaves selection and camera movement to the parent screen.
 *
 * @param place Suggestion whose name is shown in the row, with its address under it to tell apart
 *   places of the same name.
 * @param onClick Called when the user taps this suggestion.
 */
@NonRestartableComposable
@Composable
internal fun MapPlaceSuggestion(
    place: FoundPlace = FoundPlace(GeoLocation()),
    onClick: () -> Unit = {},
) {
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .clickable(onClick = onClick)
              .padding(PATIENT_PADDING_SMALL)
              .testTag(MapTestTags.SUGGESTION),
      horizontalArrangement = Arrangement.spacedBy(PATIENT_PADDING_MINI),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(Icons.Outlined.Place, contentDescription = null)
    Column {
      Text(place.location.placeName.orEmpty(), style = MaterialTheme.typography.bodyMedium)
      place.address?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(MapTestTags.SUGGESTION_ADDRESS),
        )
      }
    }
  }
}

/**
 * A translated search status inside the suggestion popup.
 *
 * @param text Localized hint, loading message, failure, or empty result message.
 */
@NonRestartableComposable
@Composable
private fun MapSearchHint(text: String = "") {
  Text(
      text,
      modifier = Modifier.padding(PATIENT_PADDING_SMALL),
      style = MaterialTheme.typography.bodyMedium,
  )
}

/**
 * Recenter button on the side of the map, like the one of Google Maps: a square with the patient
 * button color. The parent handles [onRecenter], including permission requests and camera movement.
 *
 * @param modifier Positions the button on the map.
 * @param onRecenter Called when the user taps the button.
 */
@Composable
internal fun MapRecenterButton(modifier: Modifier = Modifier, onRecenter: () -> Unit = {}) {
  DisplayPatientIconButton(
      modifier = modifier,
      icon = Icons.Outlined.MyLocation,
      description = stringResource(R.string.patientMapRecenter),
      shape = RoundedCornerShape(ROUND_CORNER),
      onClick = onRecenter,
      testTag = MapTestTags.RECENTER,
  )
}

/**
 * Position card that reflects the live GPS state, with the button to be guided somewhere. A
 * resolved [address] replaces the generic title when available; the smaller line still describes
 * the GPS state.
 *
 * @param modifier Positions the card at the bottom of the map.
 * @param locationState Current permission, GPS, or position state supplied by the ViewModel.
 * @param address Street address resolved for the current position, if available.
 * @param onGoSomewhere Called when the user taps the Go somewhere button.
 */
@Composable
internal fun MapPositionCard(
    modifier: Modifier = Modifier,
    locationState: MediaMapLocationState = MediaMapLocationState.Searching,
    address: String? = null,
    onGoSomewhere: () -> Unit = {},
) {
  val detail =
      when (locationState) {
        MediaMapLocationState.NoPermission -> R.string.patientMapPermissionNeeded
        MediaMapLocationState.LocationOff -> R.string.patientMapLocationOff
        MediaMapLocationState.Searching -> R.string.patientMapSearching
        MediaMapLocationState.Unavailable -> R.string.patientMapLocationUnavailable
        is MediaMapLocationState.Located ->
            if (locationState.position.isLastKnown) R.string.patientMapLastKnown
            else R.string.patientMapLocationFound
      }
  Card(
      modifier = modifier.fillMaxWidth().testTag(MapTestTags.POSITION_CARD),
      shape = RoundedCornerShape(ROUND_CORNER),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
      elevation = CardDefaults.cardElevation(defaultElevation = PATIENT_PADDING_MINI),
  ) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(PATIENT_PADDING_SMALL),
        horizontalArrangement = Arrangement.spacedBy(PATIENT_PADDING_SMALL),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      // Give the status text the space left beside the Go somewhere button
      Column(
          modifier = Modifier.weight(WEIGHT_ONE),
          verticalArrangement = Arrangement.spacedBy(PATIENT_PADDING_MINI),
      ) {
        Text(
            text = stringResource(R.string.patientMapOverview),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text =
                if (locationState is MediaMapLocationState.Located) {
                  address?.takeIf { it.isNotBlank() }
                      ?: stringResource(R.string.patientMapYourPosition)
                } else {
                  stringResource(R.string.patientMapYourPosition)
                },
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(detail),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      DisplayPatientButton(
          onClick = onGoSomewhere,
          text = stringResource(R.string.guidanceGoSomewhere),
          textStyle = MaterialTheme.typography.labelLarge,
          buttonHeight = PATIENT_BUTTON_HEIGHT_SMALL,
          fillWidth = false,
          icon = Icons.AutoMirrored.Outlined.DirectionsWalk,
          testTag = MapTestTags.GO_SOMEWHERE,
      )
    }
  }
}

/** Preview of the search field with its default empty query. */
@Preview(showBackground = true)
@Composable
internal fun MapSearchFieldPreview() {
  AmberAppTheme { MapSearchField() }
}

/** Preview of the position card while the device is searching for a location. */
@Preview(showBackground = true)
@Composable
internal fun MapPositionCardPreview() {
  AmberAppTheme { MapPositionCard() }
}

/** Preview of the recenter button. */
@Preview(showBackground = true)
@Composable
internal fun MapRecenterButtonPreview() {
  AmberAppTheme { MapRecenterButton() }
}

/** Preview of the media popup with its default empty place. */
@Preview(showBackground = true)
@Composable
internal fun MapMediaPopupPreview() {
  AmberAppTheme { MapMediaPopup() }
}
