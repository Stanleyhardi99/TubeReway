/**
 * TubeReway token relay — a Google Apps Script web app.
 *
 * 720p on YouTube needs a proof-of-origin token, and YouTube refuses a token whose last step
 * (GenerateIT) was requested from an Iranian address: playback then stops after about a minute.
 * This script makes ONLY that one request, from Google's own servers. Everything else (the BotGuard
 * challenge, the video itself) still runs on the viewer's device.
 *
 * It forwards nothing but GenerateIT and keeps no logs or data.
 *
 * Deploy: Deploy → New deployment → Web app · Execute as: Me · Who has access: Anyone.
 */
function doPost(e) {
  var req = JSON.parse(e.postData.contents);          // { body: "<json+protobuf>", key: "<api key>" }
  if (typeof req.body !== 'string' || req.body.length > 20000) return out({ code: 400, body: '' });
  var r = UrlFetchApp.fetch('https://www.youtube.com/api/jnn/v1/GenerateIT', {
    method: 'post',
    contentType: 'application/json+protobuf',
    payload: req.body,
    headers: { 'x-goog-api-key': String(req.key || ''), 'x-user-agent': 'grpc-web-javascript/0.1' },
    muteHttpExceptions: true,
  });
  return out({ code: r.getResponseCode(), body: r.getContentText() });
}

function out(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

/** Run this once from the editor (▶ Run) to grant the script permission to make the request. */
function authorize() {
  UrlFetchApp.fetch('https://www.google.com/generate_204', { muteHttpExceptions: true });
}
