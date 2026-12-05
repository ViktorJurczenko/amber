// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.

const MAX_LATITUDE = 90;
const MAX_LONGITUDE = 180;

/**
 * @param {unknown} point what the app sent
 * @returns {boolean} whether it is exactly `{lat, lng}`, two numbers in range
 */
function isValidPoint(point) {
  return point !== null
    && typeof point === "object"
    && !Array.isArray(point)
    && Object.keys(point).length === 2
    && Number.isFinite(point.lat) && Math.abs(point.lat) <= MAX_LATITUDE
    && Number.isFinite(point.lng) && Math.abs(point.lng) <= MAX_LONGITUDE;
}

module.exports = { MAX_LATITUDE, MAX_LONGITUDE, isValidPoint };
