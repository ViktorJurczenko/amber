// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.
const assert = require("node:assert/strict");
const test = require("node:test");
const {inspect} = require("node:util");
const {callableModule, resetState, state, storedFirestore} = require("./support/fakes");
const {expectHttpsError} = require("./support/assertions");

/**
 * The places the function returns, as the app reads them. The app's place search test should read
 * the same file once it calls the function, so both sides agree on the format.
 */
const {places: PLACES} = require("./fixtures/placeSearch.json");

/** Where the patient stands: Renens station. */
const NEAR = {lat: 46.5372, lng: 6.5788};
/** Towns at Switzerland's edges, which a search without a point must still look around. */
const GENEVA = {lat: 46.2044, lng: 6.1432};
const ZURICH = {lat: 47.3769, lng: 8.5417};
const ST_MORITZ = {lat: 46.4908, lng: 9.8355};
const REQUEST = {query: "Migros", near: NEAR, language: "fr"};
const SIGNED_IN = {uid: "caregiver-1"};

const {MAX_LATITUDE, MAX_LONGITUDE} = require("../src/points");

/** The fields the app reads. Any other one would cost more; a missing one would break the lists. */
const FIELD_MASK = ["places.displayName", "places.formattedAddress", "places.location"];

/** A place of PLACES as the Places API writes it. */
function apiPlace({name, address, lat, lng}) {
  const place = {displayName: {text: name, languageCode: "fr"}, location: {latitude: lat, longitude: lng}};
  if (address !== null) place.formattedAddress = address;
  return place;
}

/**
 * Makes the Places API answer with status and body, or throw when answer is an Error, until test t
 * ends. The calls of the returned mock are the requests sent to it.
 */
function placesApiAnswers(t, answer, status = 200) {
  return t.mock.method(globalThis, "fetch", async () => {
    if (answer instanceof Error) throw answer;
    return {ok: status >= 200 && status < 300, status, json: async () => answer};
  });
}

/**
 * The function and its module, with an in-memory Firestore for the counts of searches. Each
 * top-level test starts with an empty one, through resetState.
 */
function placeSearch() {
  state.store ??= new Map();
  const {searchPlaces} = callableModule({firestore: storedFirestore()});
  // the module callableModule just loaded with the fakes
  return {searchPlaces, ...require("../src/placeSearch")};
}

/** The body sent in the call number index to a mock made by placesApiAnswers. */
function sentBody(fetch, index = 0) {
  return JSON.parse(fetch.mock.calls[index].arguments[1].body);
}

test("rejects signed-out and malformed requests without calling the Places API", async (t) => {
  resetState();
  const fetch = placesApiAnswers(t, {places: PLACES.map(apiPlace)});
  const {searchPlaces, MAX_QUERY_LENGTH, MAX_RESULTS, DEFAULT_AREA} = placeSearch();
  const invalid = `A query of 1 to ${MAX_QUERY_LENGTH} characters is required`;
  await t.test("requires sign-in", async () => {
    await expectHttpsError(
      searchPlaces({data: REQUEST}),
      "unauthenticated",
      "Sign in before searching for a place",
    );
  });

  const cases = [
    ["no data", undefined],
    ["a list", [REQUEST.query]],
    ["no query", {near: NEAR}],
    ["a blank query", {query: "   "}],
    ["a query too long", {query: "M".repeat(MAX_QUERY_LENGTH + 1)}],
    ["a query that isn't text", {query: 42}],
    ["an extra field", {...REQUEST, radius: 50_000}],
    ["a point with an extra field", {query: "Migros", near: {...NEAR, alt: 0}}],
    ["a latitude out of range", {query: "Migros", near: {...NEAR, lat: MAX_LATITUDE + 0.5}}],
    ["a longitude out of range", {query: "Migros", near: {...NEAR, lng: -MAX_LONGITUDE - 1}}],
    ["a point as a list", {query: "Migros", near: [NEAR.lat, NEAR.lng]}],
    ["a language that isn't two letters", {query: "Migros", language: "french"}],
    ["a language in capitals", {query: "Migros", language: "FR"}],
    ["a language the app isn't in", {query: "Migros", language: "de"}],
    ["a language that isn't text", {query: "Migros", language: ["fr"]}],
  ];
  for (const [name, data] of cases) {
    await t.test(`rejects ${name}`, async () => {
      await expectHttpsError(searchPlaces({auth: SIGNED_IN, data}), "invalid-argument", invalid);
    });
  }
  assert.equal(fetch.mock.callCount(), 0);
  // a refused request costs nothing, so it isn't counted
  assert.deepEqual([...state.store.keys()], []);

  await t.test("accepts the longest query, a point on the limits, English, and no point nor language", async () => {
    await searchPlaces({
      auth: SIGNED_IN,
      data: {query: "M".repeat(MAX_QUERY_LENGTH), near: {lat: -MAX_LATITUDE, lng: MAX_LONGITUDE}, language: "en"},
    });
    await searchPlaces({auth: SIGNED_IN, data: {query: "Migros"}});
    assert.equal(fetch.mock.callCount(), 2);
  });

  await t.test("takes a point or language that is null as left out, as a Kotlin map sends it", async () => {
    await searchPlaces({auth: SIGNED_IN, data: {query: "Migros", near: null, language: null}});
    assert.deepEqual(sentBody(fetch, 2), {
      textQuery: "Migros",
      pageSize: MAX_RESULTS,
      locationBias: {rectangle: DEFAULT_AREA},
    });
  });
});

test("searches near the user with the server's key and returns the places as the app reads them", async (t) => {
  resetState();
  const fetch = placesApiAnswers(t, {places: PLACES.map(apiPlace)});
  // a spy: the real timeout still runs
  const timeout = t.mock.method(AbortSignal, "timeout");
  const {searchPlaces, MAX_RESULTS, DEFAULT_AREA} = placeSearch();

  const answer = await searchPlaces({auth: SIGNED_IN, data: {...REQUEST, query: "  Migros "}});

  const [url, init] = fetch.mock.calls[0].arguments;
  assert.equal(url, "https://places.googleapis.com/v1/places:searchText");
  const {"X-Goog-FieldMask": mask, ...headers} = init.headers;
  // its own key, not the Routes API's
  assert.deepEqual(headers, {"Content-Type": "application/json", "X-Goog-Api-Key": "test-PLACES_API_KEY"});
  assert.deepEqual(mask.split(",").sort(), [...FIELD_MASK].sort());
  const {locationBias, ...body} = sentBody(fetch);
  assert.deepEqual(body, {textQuery: "Migros", pageSize: MAX_RESULTS, languageCode: "fr"});
  // looks around the user first, within a town's reach
  assert.deepEqual(locationBias.circle.center, {latitude: NEAR.lat, longitude: NEAR.lng});
  assert.ok(locationBias.circle.radius > 0, `radius ${locationBias.circle.radius}`);
  assert.equal(timeout.mock.callCount(), 1);
  assert.ok(timeout.mock.calls[0].arguments[0] > 0);
  assert.equal(init.signal, timeout.mock.calls[0].result);
  // the name, the address or null without one, and the point
  assert.deepEqual(answer, {places: PLACES});

  await t.test("without a point, looks around Switzerland, not the server; without a language, sends none", async () => {
    await searchPlaces({auth: SIGNED_IN, data: {query: "EPFL"}});
    assert.deepEqual(sentBody(fetch, 1), {
      textQuery: "EPFL",
      pageSize: MAX_RESULTS,
      locationBias: {rectangle: DEFAULT_AREA},
    });
    // The box holds Switzerland's towns, from Geneva to the Grisons
    const inside = ({lat, lng}) =>
      lat > DEFAULT_AREA.low.latitude && lat < DEFAULT_AREA.high.latitude
      && lng > DEFAULT_AREA.low.longitude && lng < DEFAULT_AREA.high.longitude;
    for (const town of [NEAR, GENEVA, ZURICH, ST_MORITZ]) assert.ok(inside(town), JSON.stringify(town));
  });
});

test("leaves out the places the app couldn't show, and reads the zeros the API leaves out", async (t) => {
  resetState();
  const [migros, epfl] = PLACES;
  const onTheEquator = {...epfl, lat: 0};
  const onTheMeridian = {...migros, lng: 0};
  placesApiAnswers(t, {places: [
    apiPlace(migros),
    {...apiPlace(epfl), displayName: undefined},
    {...apiPlace(epfl), displayName: {text: "  "}},
    {...apiPlace(epfl), location: undefined},
    {...apiPlace(onTheEquator), location: {longitude: onTheEquator.lng}},
    {...apiPlace(onTheMeridian), location: {latitude: onTheMeridian.lat}},
    {...apiPlace(migros), formattedAddress: " "},
  ]});
  const {searchPlaces} = placeSearch();

  const {places} = await searchPlaces({auth: SIGNED_IN, data: REQUEST});

  assert.deepEqual(places, [migros, onTheEquator, onTheMeridian, {...migros, address: null}]);

  await t.test("nothing found is an empty list, not an error", async (t) => {
    placesApiAnswers(t, {});
    assert.deepEqual(await searchPlaces({auth: SIGNED_IN, data: REQUEST}), {places: []});
  });
});

test("reports the Places API failing as unavailable, without logging the query or the position", async (t) => {
  resetState();
  const consoleError = t.mock.method(console, "error", () => {});
  await t.test("unreachable or too slow", async (t) => {
    placesApiAnswers(t, new DOMException("The operation was aborted due to timeout", "TimeoutError"));
    const {searchPlaces} = placeSearch();
    await expectHttpsError(
      searchPlaces({auth: SIGNED_IN, data: REQUEST}),
      "unavailable",
      "The place search could not be reached",
    );
  });
  await t.test("refusing, with a message that repeats the request", async (t) => {
    const message = `Invalid textQuery ${REQUEST.query} near ${NEAR.lat},${NEAR.lng}`;
    placesApiAnswers(t, {error: {status: "PERMISSION_DENIED", message}}, 403);
    const {searchPlaces} = placeSearch();
    await expectHttpsError(
      searchPlaces({auth: SIGNED_IN, data: REQUEST}),
      "unavailable",
      "The place search could not answer",
    );
  });

  // inspect, not String: Cloud Logging prints a logged object whole, where String gives
  // "[object Object]" and would hide the request it repeats
  const logs = consoleError.mock.calls
    .map((call) => call.arguments.map((argument) => inspect(argument, {depth: null})).join(" "))
    .join("\n");
  assert.match(logs, /403 PERMISSION_DENIED/);
  for (const secret of [REQUEST.query, String(NEAR.lat), String(NEAR.lng)]) {
    assert.equal(logs.includes(secret), false, logs);
  }
});

test("refuses a user's searches past the daily limit, without calling the Places API", async (t) => {
  resetState();
  t.mock.timers.enable({apis: ["Date"], now: new Date("2026-12-04T10:00:00Z")});
  const fetch = placesApiAnswers(t, {places: PLACES.map(apiPlace)});
  const {searchPlaces, DAILY_SEARCH_LIMIT, searchCallsPath} = placeSearch();
  const search = (uid) => searchPlaces({auth: {uid}, data: REQUEST});
  const calls = (uid) => state.store.get(searchCallsPath(uid));
  const refused = ["resource-exhausted", "Too many place searches today", "DAILY_LIMIT"];
  // yesterday's searches don't count today
  state.store.set(searchCallsPath("searcher"), {day: "2026-12-03", count: DAILY_SEARCH_LIMIT});

  for (let call = 0; call < DAILY_SEARCH_LIMIT; call++) await search("searcher");
  assert.deepEqual(calls("searcher"), {day: "2026-12-04", count: DAILY_SEARCH_LIMIT});
  await expectHttpsError(search("searcher"), ...refused);
  // refused again, still without asking Google
  await expectHttpsError(search("searcher"), ...refused);
  assert.equal(fetch.mock.callCount(), DAILY_SEARCH_LIMIT);

  // another user has their own count, and searches don't use up routes
  await search("other");
  assert.deepEqual(calls("other"), {day: "2026-12-04", count: 1});
  assert.equal(state.store.has("walkingRouteCalls/searcher"), false);

  // the next day, the count starts again
  t.mock.timers.setTime(new Date("2026-12-05T00:00:00Z").getTime());
  await search("searcher");
  assert.deepEqual(calls("searcher"), {day: "2026-12-05", count: 1});
});
