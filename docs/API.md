# API

Base address: `/api/v1`. JSON in and out. All calls except `health`, `setup`, `login` and `join` need
`Authorization: Bearer <token>`. An error is an HTTP status with `{"error": "text for a person"}`.
The exact fields are in [`Api.kt`](../shared/src/commonMain/kotlin/com/bookwatch/shared/sync/Api.kt).

| Call | |
|---|---|
| `GET /health` | Version, and whether the server still needs its first login |
| `POST /setup` | Makes the first login, with the setup code from the log |
| `POST /login` · `POST /logout` · `POST /password` | Changing the password signs out all other devices |
| `GET /sessions` · `POST /sessions/end` | Who is and was signed in (the server's owner: everyone; others: themselves), and ending sign-ins |
| `GET /me` | Who I am, and my companies with what I may do in each |
| `POST /join` · `POST /accept` | Use an invite: with a new login, or with the one I have |
| `POST /companies` | A new company (server owner only) |
| `POST /links` · `DELETE /links/{company}` | Link a login on another server |
| `POST /companies/{id}/invites` | Invite someone |
| `POST /companies/{id}/push` | Send changes |
| `POST /companies/{id}/pull` | Get changes since a version |
| `POST /companies/{id}/rows` | Get certain rows, such as an old invoice that is opened |
| `POST /companies/{id}/history` | Who changed what, newest first; needs “Company and people”. `session` asks for the changes of one sign-in |
| `GET` / `PUT /companies/{id}/files/{attachment}` | A picture or PDF. Its SHA-256 has to match |
| `PUT /companies/{id}/inbox?name=` | Hand in a receipt to be read |
| `POST /desk/{action}` | Used by the web page only; may change at any time |

**Push** sends up to 1000 rows. Each has `table`, `id`, `mutation` (unique for the change), `base` (the version it was
based on), `at` and the changed columns. The answer has a result per row: its new `version`, or `refused` with a reason.
Sending the same `mutation` again changes nothing.

**Pull** returns pages of rows after `since`; go on with `next` while `more` is true. The last page also has `old` (rows
from before the cut-off that are still active) and `carry` (totals of what was left out).

Column names never change meaning. Unknown fields are ignored, so older apps keep working with a newer server.
