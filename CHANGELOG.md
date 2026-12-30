# Changes

## 0.5.0

- Statistics are on Home now: income, spending, profit, hours and the charts, per month or year. The Summary page is gone
- Settings explains what cash and accrual accounting mean, with an example
- Closed years only lists finished years that have something in them, instead of always the last seven
- The Time page on the web shows a calendar for the week and the year too, like the app. Click a month to open it
- A switch to turn off checking for new versions, in the app's settings and on the web page
- The update message explains how to update on TrueNAS so that it really gets the new version

Update the server first, then the app.

## 0.4.0

- BookWatch tells you when a newer version is out: the app when you open it, the web page on Home for whoever is in charge of the server. It asks GitHub at most once a day and can be turned off
- After an update, the app shows what's new
- What changed in every version so far, under Settings, About

## 0.3.0

- Imperial or metric units for each company: miles and gallons, or kilometers and liters. What is already recorded keeps the units it was entered in

Update the server first, then the app.

## 0.2.0

- Sales taxes say what they apply to: materials, labor, purchases charged on, mileage. A customer can have their own sales tax, for work in another state
- Lines typed by hand can be marked as labor
- An invoice keeps its tax when the percentage changes later
- Years can be closed against changes, and unlocked to correct a mistake
- Cash or accrual accounting for each company, with a warning before it changes
- History: everything anyone changed in a company, who did it, when, and what it was before
- The server's log says which address to open. Set `SERVER_URL` to have it show the real one
- When the server can't reach its database or the password is wrong, its log says so in plain words
- Fixed: a phone keeping only recent years counted the sales tax in a late payment as income
- Fixed: the app's pickers still offered archived customers, items and accounts

Update the server first, then the app. An older app keeps working, but doesn't know about closed years until it is updated.

## 0.1.0

The first version: Android app, server with web page, and sync between them.

- Time on work orders, calendar, overtime, timer notification
- Quotes, work orders, invoices and payments, PDF and printing
- Purchase orders, goods receipts and purchase invoices
- Income, expenses, transfers, accounts and categories
- Receipts read from pictures and PDFs, to be approved
- Inventory with prices per supplier
- Vehicles, property and other assets, with service reminders
- Projects, summary with charts
- Several companies and servers, permissions, invites, linked servers
- Import from Timewatch
