// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.
const { HttpsError, onCall } = require("firebase-functions/v2/https");
const { defineSecret } = require("firebase-functions/params");
const { countDailyCall } = require("./dailyLimit");
const { isValidPoint } = require("./points");

/** The Places API key. It stays on the server, so the app never holds it. */
const placesApiKey = defineSecret("PLACES_API_KEY");

const PLACES_URL = "https://places.googleapis.com/v1/places:searchText";

/**
 * How long the Places API may take. Shorter than the app's own wait for the function, so the app
 * gets "unavailable" and can offer to try again.
 */
const PLACES_TIMEOUT_MS = 10_000;

/** At most this many copies of the function run at once: each call is billed. */
const MAX_INSTANCES = 10;

/**
 * How many searches one user may make in a day (UTC). Each call is billed. The app searches once
 * typing pauses for 300 ms (PLACE_SEARCH_DEBOUNCE and the like in the app), so one address takes a
 * few searches, not one per letter: the limit is higher than the routes' one, and a client calling
 * it in a loop still stops.
 */
const DAILY_SEARCH_LIMIT = 200;

/** The longest text searched: PLACE_QUERY_MAX_LENGTH in the app's InputValidation. */
const MAX_QUERY_LENGTH = 100;

/** How many places one search returns: as many as the app's lists show. */
const MAX_RESULTS = 5;

/**
 * How far around `near` the search looks first, in meters: a town and its surroundings. Places
 * further away can still come, after the nearer ones.
 */
const NEAR_RADIUS_METERS = 10_000;

/**
 * Where the search looks first without `near`: a box around Switzerland, where Amber's families
 * live. Without it, Google looks around the server asking, in the United States, so "Migros" finds
 * none; a region code alone didn't change that. Places outside can still come, after these.
 */
const DEFAULT_AREA = {
  low: { latitude: 45.8, longitude: 5.9 },
  high: { latitude: 47.9, longitude: 10.6 },
};

/**
 * The languages the app is in. Any other would be counted, then refused by Google as unavailable,
 * so it is refused here as invalid instead.
 */
const LANGUAGES = ["en", "fr"];

/** Only what the app shows: the API bills and sends less with a narrow mask. */
const FIELD_MASK = ["places.displayName", "places.formattedAddress", "places.location"].join(",");

/**
 * @param {string} uid the user
 * @returns {string} the document that counts their searches of the day. Only this function and
 *   deleteAccount use it: the security rules give clients no access.
 */
function searchCallsPath(uid) {
  return `placeSearchCalls/${uid}`;
}

/**
 * @param {unknown} data what the app sent
 * @returns {boolean} whether it is `{query}`, with optionally `near` and `language`, and nothing
 *   else: a query that isn't blank nor too long, a valid point, one of LANGUAGES. A `near` or
 *   `language` that is null counts as left out: a Kotlin map sends a missing value as null.
 */
function isValidRequest(data) {
  if (!data || typeof data !== "object" || Array.isArray(data)) return false;
  const { query, near, language, ...others } = data;
  return Object.keys(others).length === 0
    && typeof query === "string"
    && query.trim().length > 0
    && query.length <= MAX_QUERY_LENGTH
    && (near == null || isValidPoint(near))
    && (language == null || LANGUAGES.includes(language));
}

/**
 * A place of the Places API as the app reads it, or null when it has no name or no location: the
 * app couldn't show it, or couldn't put it on the map. The API leaves out a coordinate that is 0,
 * so a missing one is 0.
 * @param {object} place a place of the Places API's answer
 * @returns {{name: string, address: string | null, lat: number, lng: number} | null}
 */
function toPlace(place) {
  const name = place.displayName?.text?.trim();
  if (!name || !place.location) return null;
  return {
    name,
    address: place.formattedAddress?.trim() || null,
    lat: place.location.latitude ?? 0,
    lng: place.location.longitude ?? 0,
  };
}

/**
 * Asks the Places API for the places matching `query`, with the server's key.
 * @param {{query: string, near?: {lat: number, lng: number}, language?: "en" | "fr"}} request
 * @returns {Promise<object[]>} the places of the answer, as the API writes them
 * @throws {HttpsError} unavailable when the Places API can't be reached, is too slow or refuses
 */
async function fetchPlaces({ query, near, language }) {
  const body = { textQuery: query.trim(), pageSize: MAX_RESULTS };
  if (language) body.languageCode = language;
  if (near) {
    body.locationBias = {
      circle: { center: { latitude: near.lat, longitude: near.lng }, radius: NEAR_RADIUS_METERS },
    };
  } else {
    body.locationBias = { rectangle: DEFAULT_AREA };
  }
  let response;
  try {
    response = await fetch(PLACES_URL, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Goog-Api-Key": placesApiKey.value(),
        "X-Goog-FieldMask": FIELD_MASK,
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(PLACES_TIMEOUT_MS),
    });
  } catch (error) {
    // a network error or the timeout: neither names the query nor the position
    console.error("Could not reach the Places API", error);
    throw new HttpsError("unavailable", "The place search could not be reached");
  }
  if (!response.ok) {
    // Only the status: the message of the answer may repeat the request, and so the position
    const answer = await response.json().catch(() => null);
    console.error(`The Places API refused: ${response.status} ${answer?.error?.status ?? ""}`);
    throw new HttpsError("unavailable", "The place search could not answer");
  }
  return (await response.json()).places ?? [];
}

/**
 * The places matching what the user typed, from Google's Places API: shops, buildings, streets and
 * towns, named by their own name ("EPFL", "Migros"), with their address to tell them apart.
 *
 * The query and the position are never stored nor logged: the patient's position only passes
 * through. Only a count of the user's searches of the day is stored, to stop a client calling it
 * in a loop.
 * @param {CallableRequest} request whose data is `{query: string}`, with optionally
 *   `near: {lat, lng}` to look around first and `language: "en" | "fr"` for the names
 * @returns {Promise<{places: {name: string, address: string | null, lat: number, lng: number}[]}>}
 *   at most MAX_RESULTS places, nearest to `near` first when it is given; none when nothing matches
 * @throws {HttpsError} unauthenticated, invalid-argument for any other data, resource-exhausted
 *   with reason DAILY_LIMIT after DAILY_SEARCH_LIMIT searches today, or unavailable when the Places
 *   API can't answer in PLACES_TIMEOUT_MS
 */
const options = { secrets: [placesApiKey], maxInstances: MAX_INSTANCES };
const searchPlaces = onCall(options, async (request) => {
  if (!request.auth) {
    throw new HttpsError("unauthenticated", "Sign in before searching for a place");
  }
  if (!isValidRequest(request.data)) {
    throw new HttpsError("invalid-argument", `A query of 1 to ${MAX_QUERY_LENGTH} characters is required`);
  }
  // after the checks: a refused request costs nothing, so it doesn't count
  await countDailyCall(
    searchCallsPath(request.auth.uid),
    DAILY_SEARCH_LIMIT,
    "Too many place searches today",
  );
  const places = await fetchPlaces(request.data);
  return { places: places.map(toPlace).filter(Boolean) };
});

module.exports = {
  DAILY_SEARCH_LIMIT,
  DEFAULT_AREA,
  MAX_QUERY_LENGTH,
  MAX_RESULTS,
  searchCallsPath,
  searchPlaces,
};
