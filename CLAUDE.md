# CLAUDE.md

## Project Overview

Build a long-term, self-hosted business management system, starting with a time-tracking application.

The architecture should support future expansion into features such as:
- Employees, companies, customers, and projects
- Time tracking and timesheets
- Expenses, receipts, and invoicing
- Equipment, materials, and weight tickets
- Financial reporting and document management

Do not build all these features upfront. Build a solid foundation and expand incrementally.

## Technology Direction

Preferred stack:

| Component | Technology |
|---|---|
| Shared application logic | Kotlin Multiplatform |
| Mobile UI | Compose Multiplatform |
| Desktop UI | Compose Multiplatform |
| Web UI | Evaluate Compose Web or React/TypeScript |
| Local database | SQLite |
| Backend | Kotlin/Ktor preferred |
| Server database | PostgreSQL |
| API | REST |

Android is the initial development priority, but the architecture must support Android, iOS, Windows, and web.

Do not force every component to use Kotlin if another technology is a better fit. Keep the backend and frontend independent.

## Architecture

Use a modular, API-first, offline-first architecture.

- Keep business logic separate from UI and platform-specific code.
- Use shared Kotlin modules for domain logic, data models, validation, and synchronization.
- All clients communicate with the backend through a documented API.
- Each client maintains its own local database.
- Each company operates an independent server installation.
- The system must be self-hostable using Docker on Linux/TrueNAS.

## Offline-First Requirements

Offline operation is fundamental.

- Core functionality must work without an internet connection.
- Use local SQLite storage as the normal source for client reads and writes.
- Time tracking must work completely offline.
- Retain historical data locally for a configurable amount of time probably the current year and a specified number of previous years
- Queue changes for synchronization when connectivity returns.
- Failed synchronization must never lose data.
- Retrying synchronization must not create duplicates.
-syncronization must be optimized to avoid draining battery when there is no internet or connection to the server

Use UUIDs generated on the client for record IDs.

Include appropriate creation, modification, and deletion metadata. Use UTC timestamps internally.

Use soft deletion/tombstones so deletions can synchronize across devices.

Plan for synchronization conflicts rather than blindly overwriting records.

## Multiple Companies and Servers

A single application installation must support multiple independent company servers.

For example, one user may work for three companies, each with its own server and database.

- Support multiple server accounts in one client.
- Each account stores its server URL, employee identity, and authentication information.
- Store credentials securely using platform facilities such as Android Keystore and iOS Keychain.
- Every local record must be associated with the correct server account.
- Data must never accidentally synchronize to another company's server.
- Allow local combined views across companies without merging their underlying data.
- Each company must be able to operate independently without a central cloud service.

## Data Design

Use a conventional relational data model with clear relationships.

Initial entities will likely include:

- ServerAccount
- Employee
- Customer
- Project
- Task
- TimeEntry

Use UUID primary keys, foreign keys, timestamps, and appropriate constraints.

Design for future expansion, but avoid premature abstractions or overly generic data models.

Important business and financial records should eventually support audit history.

## Backend

Use a versioned REST API backed by PostgreSQL.

The backend must handle:
- Authentication and authorization
- Company data isolation
- Data validation
- Synchronization
- Database migrations
- Multiple client devices

The server must independently enforce access permissions. Never rely on the client for data isolation.

The backend must be independently deployable by each company using Docker, with persistent storage and documented backup/restore procedures.

## Cross-Platform Considerations

- Prioritize Android initially.
- Keep shared logic platform-independent.
- Plan for iOS and Windows desktop support.
- Evaluate Compose Multiplatform for desktop.
- Use a separate React/TypeScript web frontend if Compose Web is not sufficiently mature.
- All platforms must use the same backend API.

A browser application may initially be sufficient for Windows access.

## Development Priorities

Build incrementally:

1. Establish the Kotlin Multiplatform project and shared architecture.
2. Implement local SQLite storage.
3. Build functional offline time tracking.
4. Add multiple server accounts and company isolation.
5. Implement the backend and PostgreSQL.
6. Implement synchronization.
7. Expand to iOS, desktop, and web.
8. Add further business management features.

Do not build the backend or complex synchronization before the basic local application works.

## Development Guidelines

- Prioritize data integrity, offline reliability, and maintainability.
- Avoid unnecessary dependencies and abstractions.
- Keep business logic out of UI components.
- Use database migrations; never casually destroy existing user data.
- Handle errors explicitly and never silently discard data.
- Document significant architectural decisions.
- Discuss major technology or architecture changes before implementing them.
- Do not overengineer hypothetical future features, but avoid choices that unnecessarily restrict future expansion.


## Saving Tokens

Use cheaper models for simpler work automatically, without being asked. This is standing permission to start subagents for it.

- **Haiku:** searching and reading many files, running builds or tests and summarizing the output, simple lookups.
- **Sonnet:** routine, well-described edits, clicking through the app on the emulator, writing docs or release notes.
- **Main model:** anything touching money, saved data, migrations or sync, hard bugs, design decisions, and the final check of what a subagent did.
- Only hand work off when it saves tokens. A subagent starts without this conversation, so do small jobs (a few tool calls) directly, and give it a short, complete brief.

## UI Rules

-Prioritize squared off elements
-Use brighter colors for buttons and things i don't like pastels
-Support material colors and things

### Lists

Every list of items (clients, rates, invoices, entries, …) follows the same layout:

On the web page (desktop) every list has its search, filter and Sort boxes in a row at the top, showing only what makes sense for that list, and a checkbox on each row for selecting several (Shift-click picks everything in between). A bar then shows the count, Select all and the list's actions. The rules below are for the phone; the filters, sorting and actions are the same on both.

- **Search and filters:** pulling the list down at its top reveals a search bar with filter/sort chips under it. The chips are styled like the calendar (Records) page's: date range, Sort, Company and multi-select chips such as Client, Project, Task and Status, with an X to clear. Each list uses the chips that make sense for it. A filter menu that lists things to pick from (clients, projects, tasks, …) has its own search box at the top; short fixed lists like Status don't. Filter menus only offer options that occur in the items being filtered (e.g. with a date range picked on the calendar, only the clients with entries in that range), narrowed by the filters before them; anything already picked stays listed so it can be unpicked. A chip row that is wider than the screen scrolls sideways; swiping a chip sideways steps through its choices only while its row fits on screen. Chips have no side arrows. The Sort chip shows the sort type and an up/down arrow: tapping the arrow flips ascending/descending, tapping the rest of the chip picks the sort type (each type starts in its usual direction, e.g. Date newest first, Name A–Z).
- **Web page:** the Sort box has the up/down arrow inside it and no arrow for opening. The bar for selected rows floats at the bottom of the window, so selecting never moves the list.
- **Exceptions:** Home has no search bar. On the calendar tab the search bar would sit above the calendar, so a search icon beside the Sort chip opens it instead.
- **Selection:** a long press starts selecting. Then tapping the left side of a row picks or unpicks that row, and the right side picks every row from the last one tapped to this one. A bar at the top shows the count, Select all and the list's actions. When time entries are selected, that bar also has an Invoice button.
- **Adding:** the square + button at the bottom right (FAB). It wears the Santa hat at Christmas.
- **Trees** (clients › projects › tasks): a small arrow sits right after the row's counts text, under its name, and points down while the row's details are showing; the arrow at the end of the row points down while its children are showing. Tapping the left side of a row opens its details, and the right side opens its children.
- **Tabs:** wherever a page has tabs across the top, swiping sideways also moves between them.
- **Swipeable totals:** summary boxes for a period (Statistics, Home's Today / This week / This year) can be swiped sideways to step through periods.
- **Fast scroll:** a long list shows a slider at its right edge while it scrolls. Holding it makes it bigger and shows a popup of where the top of the view is, following the list's sort (a date when sorted by date, a name, an amount); dragging it jumps through the list.
- **Paging animation:** swiping between periods (calendar weeks, months, years) works like a pager: as the current period slides away, the next one is already there sliding in with the finger. Letting go never snaps: a quick flick moves on even if it was short, a slow release moves on past a fifth of the way and otherwise glides back, and quick swipes in a row each count. This glide plays even when the phone has animations turned off. The title changes as soon as the next period is more than halfway in.
- **Delete:** every selection bar's pencil (or bar) offers Delete, always with a confirmation.
- **Pickers:** a menu for picking a record has a search box at its top with a plus beside it: type to search, and the plus adds what was typed when it isn't there. Never put a separate plus button next to a field.
- **Saving:** pages save by themselves: a moment after a change, when they are left, and when the app goes to the background. No Save button on a work order, invoice, receipt or any other record. Only a popup or page where cancelling is useful has one (a payment, a time entry, a count, someone's permissions, creating an invoice from work). What can't be saved yet says so and asks before it is left.
- **Color means something:** no colored bars or edges just for looks. A colored edge says a state (late, running low, paid).
- **Dialogs:** Save always closes the dialog. If what is typed can't be saved, Save is greyed out rather than doing nothing.

**Core priorities:** Reliable data, offline operation, independent company servers, self-hosting, cross-platform support, and long-term maintainability.


---

# BookWatch

Everything above is the general direction. This part says what BookWatch is. **Where the two differ, this part wins** (for example: one server can run several companies, and the first version was built with the server and sync included rather than one step at a time).

**Goal:** the easiest possible way to keep track of personal and business finances, time, invoices, purchases, vehicles (gas, maintenance, insurance, registration, inspection), property, taxes and revenue. It should work the way these things work in the real world.

## Structure

- A server can run several companies. The app can connect to several servers and companies at once, and can also keep companies that only live on the phone.
- Permissions are set per person, per company and per area (time, work orders, sales, money, purchasing, inventory, assets, projects, contacts). Someone can join another person's server as an employee who can only record their own time.
- **Every app works fully on its own.** Someone can run a real business on just the phone app or just the desktop app, without ever setting up a server. A server is an option that adds sync, several people and the web page; nothing may require one. A company made on a device can be moved to a server later.
- Time recorded for someone else's company can also be kept in your own company, so your own server has all your hours.
- The server keeps everything forever. Phones keep what their settings say, plus anything still active.

## How the parts fit together

- **Work orders are the center.** Time, materials and expenses go onto a work order. A work order becomes one or more invoices. A project is only a way to group work orders and costs to see what something cost.
- **Time always goes on a work order** (`TimeBook.problem`), which brings its own customer and project. Only older time, imports and copies kept for another company may lack one. Never add a way to record time without one.
- **Groups are light categories in a work order** (Electrical, Mechanical, …), not separate parts. The table and the code call them `task`, which older apps sync with; everything a person reads says "Group". "Task" is kept free for the to-do list. Everything on a work order (lines, time, purchases) stands in **one table**, first what is in no task, then each task as a foldable row with its items indented. Never give each task its own box. Work that really has to be kept apart is several work orders on one project. Time, lines, purchases and receipts can name a task; quotes and invoices can have tasks as well (`Documents.shownTasks`, `Billing.tasks`, `byTask`). A task's rate goes before the work order's. Deleting a task keeps what was on it.
- **Quote → work order → invoice**, and **purchase order → goods receipt → purchase invoice**, are all rows in `document`, and any of them can be converted to the next. What is left to invoice or receive is worked out from the lines, never stored.
- **All money movement is a `txn`**: income, expense or a transfer between accounts. An invoice payment is an income `txn` that points at the invoice. Never record money anywhere else, or it gets counted twice.
- **Customer credit is worked out, never stored:** what was paid on an invoice beyond its total (`Document.leftOver`). A `credit` row moves some of it to another invoice of the same customer; no money moves, so it is not a `txn`. A **credit note** is an invoice (or purchase invoice) with a total below zero. A refund is an expense `txn` on the invoice and counts as less income, not as spending.
- **Balances and stock on hand are worked out, not stored.** When a phone drops old rows, the server sends their total (the "carry") so balances stay right.
- **Receipts** from the server's inbox folder or the phone become suggestions. Nothing reaches the books until a person approves it, and the picture stays linked.

- **A receipt can be money in or out** (a check from a customer, or a bill). `Receipts.kt` decides from what is on it and in the books, for the app and the server alike; when it isn't clear, a person has to say. Never guess it anywhere else.
- **Vehicles can belong to a customer** (`Asset.partyId`; empty means ours). Vehicle, PO number and meter are set on a document, and on a line only where it differs from the document.
- **People** are customers and suppliers in one list. The two boxes start off and get ticked by the first sale or purchase (`People.role`).
- **A document's page** (web and desktop) has its lines on the left and the amounts and details in a bar on the right when there is room, otherwise the details and amounts on top. A button switches by hand, remembered for wide and narrow windows apart.
- **The lines of a document** look like a sheet on the web page: low rows, thin vertical lines, no boxes. Item (`description`) offers inventory items while typing, `note` is printed under it, and Enter adds a line below. Order: Qty, Unit, Price each, Markup, Taxed, Amount.
- **Lists and pickers show a work order by its title and customer**, with the number last (`Document.label`).

- **Sales tax** is a rate plus what it applies to (materials, labor, purchases charged on, mileage), because states differ. The rate comes from the customer, otherwise the company. `Documents.taxed` decides for each line, and a person can overrule it.
- **Cash or accrual** is a setting per company that only changes how `Reports.flows` counts. Never store anything that depends on it. Under accrual an invoice counts on its date and its payments don't count again.
- **Units** (`Units.kt`): imperial or metric is a setting per company (`Company.units`). **Every field measured in a unit follows it**: distance and fuel today, and anything added later, such as weight (weight tickets), length, area, volume or temperature. For a new one:
  - Add the imperial and metric unit to `Units`, with its names and its conversion. All conversions live there, in whole numbers.
  - Store the unit beside the amount, in a column of its own (like `mileage_unit`, `fuel_unit`, `meter_unit`), whose default is the imperial unit. New records take the unit from the company's setting.
  - Switching only affects new records. Never convert or relabel stored amounts; convert only to calculate or compare. A usual price per unit in the settings is converted when switching (`Books.setUnits`).
  - Labels in the app, web page, prints and history take the unit's name from the record. Never write "miles", "pounds" or "gallons" into a label.
  - Never add up amounts in different units, on an invoice either.
  - Test both settings, a switch between them, and an older app that doesn't send the unit.
  - The unit of an inventory item or a document line ("ea", "sheet", "ft") is typed by a person and stays as typed.
- **Closed years** (`ClosedYears.kt`) can't be changed until someone in charge unlocks them. What belongs to a later year still works: paying an old invoice, invoicing old hours, ticking off a bank line. A new table with money, time or stock in it needs a line there.
- **History** comes from the server's `_log`, which records every change to a company's records. Anything that writes to the server's tables must go through `Books.write`, or the change is missing from it. Pass the sign-in (`Seat.session`) along, so the history can say which device or browser it was.
- **Sign-ins** are rows in the server's `_session` and are kept after they end, because the history points at them. `_token` only has the ones that work. The web page's own copy of the books has a token without a session, and nothing that ends sign-ins may remove it.

## Planned, not built yet

- **To-do list**, like an issue tracker: items with people assigned and an importance, linked to a project, work order, customer, vehicle and so on; a kanban board to manage how far each is; and notes for every step of finishing one.

## Technical rules

- `shared/.../schema/Tables.kt` is the only definition of the data. The phone's SQLite tables, the server's PostgreSQL tables and the sync format all come from it.
- Adding a table or column there is enough; both databases add it when they start. Anything else (renaming, removing, changing what a value means) needs a numbered migration.
- Never rename or reuse a column name. Older apps still sync with it.
- Money is whole cents. Unit prices are ten-thousandths of a dollar, quantities are thousandths, percentages are thousandths of a percent. Never use floating point for money.
- Access rules live in `shared/.../access/Access.kt`. The app uses them to hide things; the server uses the same rules to refuse things.
- Every sync rule needs a test that runs against a real PostgreSQL (`server/src/test`).
- Nothing on the phone may poll. Sync runs when something changed, when the app opens, and a few times a day, and only when there is a network.
- Bump `versionCode` and `versionName` for each APK and `VERSION` in the server's `Main.kt` and the desktop app's `Service.kt`, all to the same version, and add the changes to `CHANGELOG.md`. The app and the web page show that file to people (`Updates.kt`): a `## version` heading, then one `- ` line per change, each on a single line and in plain words. The GitHub release gets the same text, and the APK must be attached to it, because the update alert links to it.

## Building and releasing

- JDK 17 and the Android SDK are in `%USERPROFILE%\devtools`. There is no Docker on this PC; GitHub Actions builds and tests the container.
- `./gradlew :shared:jvmTest :server:test :desktop:test` runs the tests, `./gradlew :androidApp:assembleRelease` builds the APK.
- `./gradlew :server:demo` starts a server with made-up data on http://localhost:8099, for trying the web page or the app (the emulator reaches it at http://10.0.2.2:8099).
- `./gradlew :desktop:run` starts the desktop app (set `BOOKWATCH_HOME` to a scratch folder first, or it opens the real books of whoever uses this computer), `:desktop:trial` runs it without its window for a browser, `:desktop:windowsApp` packs a folder that runs as it is. `:desktop:windowsInstaller` makes the setup file; it needs WiX 3, so GitHub Actions builds it.
- The web page (`desk/`: `src/main/resources/web` and `Desk.kt`) is used by the server and by the desktop app alike, and runs the same shared code as the phone. Anything that calculates belongs in `shared`, never in JavaScript.
- `docs/smoke-test.sh` runs the container for real, including a backup and a restore. Keep the commands in it and in `docs/BACKUP.md` the same.
- `keystore.properties` and the keystore are never committed. The same key must sign every release or updates won't install.

## Which model for which work

The "Saving Tokens" section above applies here. In this repository:

| Work | Model |
|---|---|
| Finding things, reading many files, running builds and tests, checking CI | Haiku |
| New list columns, form fields, labels, docs, clicking through the emulator | Sonnet |
| `schema/`, `access/`, `sync/`, `domain/`, the server's sync and login code, migrations | Main model |
