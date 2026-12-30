# BookWatch

Time, jobs, invoices, money, purchases, vehicles, property and receipts in one place, for a small company, for
yourself, or for both. Android app, Windows app, web page and your own server. The apps work completely by themselves;
a server adds syncing, several people and the web page.

This is still young. Keep backups, and try it out before you rely on it.

## What it does

| Area | |
|---|---|
| **Time** | Punch in on a work order and one of its groups, breaks, week/month/year calendar, overtime, a notification while the timer runs |
| **Jobs** | Quote → work order → invoice, each made from the one before. Work orders can be sorted into groups, such as Electrical and Mechanical, each with its own time, materials and total. Invoices collect the time, materials and expenses of a work order on one page. Payments, PDF, printing |
| **Money** | Income, expenses, split expenses, transfers, any number of bank accounts and cards, categories |
| **Receipts** | Take a picture, share one to the app, or drop pictures and PDFs in a folder on the server or phone. BookWatch reads who it's from, the date, total, tax and the items with their part numbers, and links them to your inventory; you approve it. Checks work too, coming in or going out, and pay the invoice they are for. The picture stays with the entry |
| **People** | Customers and suppliers in one list, with their vehicles, projects and work orders. Share them as contact files |
| **Purchasing** | Purchase order → goods receipt → purchase invoice |
| **Inventory** | Items with sizes, weights, part numbers, price and part number per supplier, markup, stock on hand |
| **Vehicles and assets** | Your own and your customers': the invoices and work for each, with its miles. Fuel and mpg (or liters per 100 km), service intervals by distance or date, repairs, insurance, registration, inspection, property tax, warranties, pictures |
| **Projects** | Group work orders and expenses to see what something really cost |
| **Statistics** | On Home: income, spending, profit, sales tax and hours per month and year, with charts and CSV |
| **Companies** | Several companies on one server, several servers in one app, and what each person may see or change |

Time you record for someone else's company can be copied into your own as well. If you link their server to yours, one
login on your own server shows both.

## Install the server

You need something that runs Docker. BookWatch is two containers in one file: the server and its PostgreSQL database.

### TrueNAS (24.10 or newer)

1. Make a dataset for it, for example `/mnt/tank/bookwatch`, with the folders `files`, `db` and `inbox` in it.
2. Apps → Discover Apps → ⋮ → **Install via YAML**. Name it `bookwatch` and paste this, with your own password (twice the
   same) and paths:

   ```yaml
   services:
     bookwatch:
       image: ghcr.io/timbuildit/bookwatch:latest
       pull_policy: always   # so that saving this again fetches the newest version
       restart: unless-stopped
       depends_on:
         db: { condition: service_healthy }
       ports: ["8080:8080"]
       environment:
         DB_PASSWORD: put-a-long-random-text-here
         TZ: America/New_York
         SERVER_URL: http://192.168.1.20:8080   # your server's address; it is only shown in the log
       volumes:
         - /mnt/tank/bookwatch/files:/data
         - /mnt/tank/bookwatch/inbox:/inbox
     db:
       image: postgres:17-alpine
       restart: unless-stopped
       environment:
         POSTGRES_DB: bookwatch
         POSTGRES_USER: bookwatch
         POSTGRES_PASSWORD: put-a-long-random-text-here
       volumes: ["/mnt/tank/bookwatch/db:/var/lib/postgresql/data"]
       healthcheck: { test: ["CMD-SHELL", "pg_isready -U bookwatch"], interval: 5s, retries: 20 }
   ```

   The paths must start with `/mnt/`, then the name of your pool. Without it the app fails with “mkdir … read-only file
   system”.

3. Open the log of the `bookwatch` container. It shows a **setup code**.
4. Open `http://<your server>:8080`, enter the code and make your login.

If it stays on “starting”, that log says why. Most often the two passwords differ: `DB_PASSWORD` and `POSTGRES_PASSWORD`
must be the same. PostgreSQL only takes over its password the first time it starts, so later on correct `DB_PASSWORD`.

**To update:** Apps → bookwatch → Edit → Save. Because of `pull_policy: always`, TrueNAS then fetches the newest version;
without that line it starts the old one again. TrueNAS always shows version 1.0.0 for an app installed from YAML. The real
version is on the web page under Settings → About BookWatch.

To scan receipts from the network, share the `inbox` folder over SMB. BookWatch makes a folder in it for each company.

### Any other computer with Docker

```sh
git clone https://github.com/TimBuildIt/bookwatch && cd bookwatch
cp .env.example .env      # then set DB_PASSWORD in it
docker compose up -d
docker compose logs bookwatch    # shows the setup code
```

### Reaching it from outside

Port 8080 speaks plain HTTP, which is fine at home. Don't open it to the internet like that. Use a VPN (such as
WireGuard or Tailscale), or put a reverse proxy with HTTPS in front (Caddy, Nginx Proxy Manager, a Cloudflare tunnel).
The app refuses to sign in to an address outside your home that isn't HTTPS.

### Updating, backing up, restoring

The web page says when a newer version is out. It asks GitHub once a day. You can turn that off in its settings, or
for good with `UPDATE_CHECK: "off"` under `environment`. To update, pull the newest image and restart the app.

See [docs/BACKUP.md](docs/BACKUP.md). Snapshots alone are not a safe backup of a running database.

## Install the app

Open the newest `bookwatch-<version>.apk` from [Releases](https://github.com/TimBuildIt/bookwatch/releases) on a phone
with Android 8 or newer. Start on the phone alone, or connect to a server: its address, user name and password, or an
invite code. Updates install over the old version and keep your data.

**On Windows:** run `BookWatch-<version>.exe` from the same page. It installs for you alone and needs nothing else. Windows
may warn that it doesn't know the publisher, because the setup file isn't signed. Your books are in
`%LOCALAPPDATA%\BookWatch`, with a copy of each of the last days in `backups`.

Coming from Timewatch: export its database there, then pick that file under Settings → Bring in Timewatch.

## Development

| Module | |
|---|---|
| `shared/` | Kotlin Multiplatform: the tables, money and time rules, access rules, local store, sync |
| `desk/` | The web page and the Kotlin behind it, used by the server and the desktop app |
| `server/` | Ktor server, PostgreSQL, receipt reading |
| `desktop/` | Desktop app: the web page in a window of its own, with its own database |
| `androidApp/` | Android app in Jetpack Compose |

JDK 17, and the Android SDK (platform 35) for the app.

```sh
./gradlew :shared:jvmTest :server:test :desktop:test   # tests; these start a real PostgreSQL by themselves
./gradlew :server:demo                     # a server with made-up data on http://localhost:8099
./gradlew :androidApp:assembleDebug        # the Android app
./gradlew :desktop:windowsApp              # the Windows app as a folder that runs as it is
```

[How it is built](docs/ARCHITECTURE.md) · [API](docs/API.md) · [Changes](CHANGELOG.md)

## License

[MIT](LICENSE)
