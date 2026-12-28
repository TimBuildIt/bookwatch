# Changes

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
