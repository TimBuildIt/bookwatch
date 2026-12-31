# Changes

## 0.7.0

- Work orders can be sorted into groups, such as Electrical and Mechanical. Time, materials and purchases stand in one list, and each group can be folded, and shows its hours and what it comes to. Quotes and invoices can have groups too
- An invoice made from a work order with groups lists them one by one with their totals, also when printed
- A group can have its own hourly rate, and can be marked as finished. Deleting a group keeps what is in it, unless that is selected too
- Time always goes on a work order now. The customer and project come from the work order. Older time without one stays as it is and can still be changed
- A new work order or group can be started right from the menu while punching in: type its name and press the plus
- On the web page, long menus have a search box with a plus to add something new. The blue plus buttons beside them are gone
- There is a Windows app. It works completely by itself, without a server, and can connect to one or more servers to sync. Mac and Linux come later
- Work orders, quotes, invoices, receipts and other records save by themselves while you work, on the phone and on the web page. Only small windows where Cancel is useful, such as a payment, still have a Save button
- On the web page, a document shows its lines with the amounts and details beside them. In a narrow window the details and amounts are on top. A button switches between the two
- On the web page, lines have checkboxes. Selected lines can be cut, copied, pasted (also into another document), duplicated, moved to a group, moved up or down, taxed or not, and deleted. A line can be added or pasted between any two others
- When a customer pays more than they owe, BookWatch keeps track of the credit. It can pay another invoice or be paid back
- Credit notes: take back all or part of an invoice. The credit can be used on another invoice or paid back
- Refunds count as less income instead of as spending
- The green bars and colored edges that didn't mean anything are gone
- Save is greyed out on the web page while something that is needed is still empty
- On the web page, the lines of a document look like a sheet: lower rows, thin lines between the columns and no boxes. Enter adds a line below the one you are in
- Start typing in a line's Item field and matching items from the inventory are offered, with their price, unit and part number. Pick one with the arrow keys and Enter, or keep what you typed
- The Unit of a line offers the usual ones and those you used before, while anything else can still be typed
- A work order can be printed or sent as a PDF with prices, time and totals, or without prices for the job
- Every line can have a note, which is also printed under the item
- On the web page, the bar for selected rows floats at the bottom, so selecting something no longer moves the list
- On the web page, the arrow that turns the order around is part of the Sort box
- Sign-ins: the settings show every phone, computer and browser that is or was signed in, with when it was last used and from which address. A sign-in can be ended there. The owner of the server sees everyone's, others their own
- The history shows which sign-in made a change, and can be filtered by sign-in and by app or web page. Changes from before this version don't have it
- Changing the password on the web page no longer keeps later changes there from reaching the server until it restarts
- Bringing in Timewatch turns its projects into work orders and its tasks into groups

Update the server first, then the app on every phone. An older server doesn't know groups and customer credit and refuses them, and an older app doesn't show them.

## 0.6.0

- Receipts: checks are recognized, and BookWatch works out whether the money came in or went out. When a check is not clear about it, it asks
- Receipts: a check from a customer is matched with the invoice it pays, and a bill you paid with the purchase invoice
- Receipts: the items on an invoice or receipt are listed with part number, quantity and price, added up against the total, and linked to your inventory where they match. Every line can be changed before you approve
- Receipts and invoices get a title that says what is on them instead of just the name of the shop
- PO number, vehicle, miles and part number can be set for a whole invoice, quote or work order, or for each line. They are printed too
- Vehicles can belong to a customer. A vehicle's page shows the invoices and work done on it, and its miles go up with them
- Customers and suppliers are one page now, called People, with a filter for either. Which of the two someone is gets ticked by itself with the first sale or purchase
- People can be shared as a contact file, one or several at a time
- Every list on the web page has a search, filters that let you pick several things, a Sort box, and checkboxes to select rows. Shift-click selects everything in between
- On the phone, accounts, categories, vehicles and projects can be selected with a long press like everything else, and lists have more filters and ways to sort
- The timer at the top shows what you are working on. Tap it for the details, or use the buttons to start, pause, stop, and stop and edit
- The year calendar shows every day, on the phone and on the web page
- A long swipe on the calendar moves one month or year, not two
- Work orders show their title and customer first in lists and menus, and their number last
- The app has its own icon

Update the server first, then the app. Update the app on every phone: an older one would book a check you received as an expense.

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
