// Written by Neha Chakraborty, with assistance from Claude (Anthropic) via Claude Code.
const { HttpsError } = require("firebase-functions/v2/https");
const { db } = require("./firebase");

/**
 * Counts one more call of today in the document at `path`, or refuses it once `limit` calls were
 * made today. The count starts again each day (UTC). The functions that call a billed Google API
 * use it, so a client calling them in a loop stops at the limit.
 * @param {string} path the document that counts one user's calls of one function. The security
 *   rules give clients no access to it; deleteAccount deletes it with the account.
 * @param {number} limit how many calls a day are allowed
 * @param {string} message what the refusal says
 * @throws {HttpsError} resource-exhausted with reason DAILY_LIMIT once the limit is reached
 */
async function countDailyCall(path, limit, message) {
  // "2026-11-25": the day in UTC
  const today = new Date().toISOString().split("T")[0];
  const reference = db.doc(path);
  await db.runTransaction(async (transaction) => {
    const calls = (await transaction.get(reference)).data();
    const count = calls?.day === today ? calls.count : 0;
    if (count >= limit) {
      throw new HttpsError("resource-exhausted", message, { reason: "DAILY_LIMIT" });
    }
    transaction.set(reference, { day: today, count: count + 1 });
  });
}

module.exports = { countDailyCall };
