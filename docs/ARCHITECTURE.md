# How BookWatch is built

```
Android app ── its own SQLite ─┐
Android app ── its own SQLite ─┼── REST /api/v1 ── server ── PostgreSQL
Web page ──── server keeps a ──┘                    ├── files folder (pictures, PDFs)
              SQLite per person                     ├── inbox folder (receipts)
                                                    └── linked servers of other companies
```

## Decisions

**One definition of the data.** `shared/.../schema/Tables.kt` describes every table once. SQLite tables on the phone,
PostgreSQL tables on the server and the sync format come from it. A new table or column is added there and appears
everywhere on the next start. Everything else needs a numbered migration.

**The app reads and writes its own database.** Screens never wait for the network. Every changed column is marked, and
sync sends the marked ones.

**Sync is per column.** A change carries an id, so sending it twice has no effect, and the version it was based on. When
two devices changed the same column, the later change is kept and the other one is stored in `conflict` for a person to
look at. Something the server refuses stays on the phone with the reason. Deleted rows stay as markers.

**A restored server is noticed.** With each sync a device names the last change it saw. If the server doesn't know that
change, a backup was put back: the device compares its rows and queues what the server lacks.

**Sync runs on events, not on a clock.** After a change, when the app opens, and a few times a day through WorkManager,
which only starts it when there is a network. Without one, nothing runs.

**Phones keep a part, the server keeps everything.** Each phone says from which date it wants rows. The server adds what
is still active (open work orders, unpaid invoices, and what hangs on them). For what a phone drops, the server sends a
total, the "carry", so that balances and stock still come out right.

**Balances, stock and what is left to invoice are worked out, never stored.** They can't disagree with the rows.

**Documents are one table.** Quotes, work orders, invoices, purchase orders, goods receipts and purchase invoices differ
in type, not in shape. A line remembers the line it came from; that is how partial invoicing and receiving work.

**All money movement is one table, `txn`.** A payment is an income `txn` that points at its invoice.

**Money is whole numbers.** Cents; unit prices in ten-thousandths of a dollar; quantities in thousandths.

**Permissions are a level per area.** `Access.kt` holds the rules. The app uses them to hide things, the server to refuse.

**Cash or accrual is only a way of counting.** Each company has the setting, and `Reports.flows` follows it. Nothing that
depends on it is stored, so a company can switch at any time without its records changing.

**Closed years are checked twice.** `ClosedYears.kt` decides. The app asks it before saving and the server before
accepting. What belongs to a later year still works, such as paying an old invoice.

**The history is the log that sync needs anyway.** The server writes every change to `_log`, with the old and new value.
Companies that only live on a phone have no history.

**The web page is a client like the phone.** The server keeps a small SQLite store for each person who is signed in to it
and runs the same shared code on it. Web and app can't calculate differently, and permissions apply to it the same way.

**Servers can be linked.** A login on another company's server is saved, encrypted, on your own. Requests for that company
are passed on to it. Its data isn't copied into your database, and its server still decides what you may see.

**Reading receipts happens at home.** Tesseract on the server and ML Kit on the phone, both without a cloud service.

**A receipt is any paper about money.** `ReceiptParser` reads the text and `Receipts` compares it with the books: which way
the money went, who the other side is, which open invoice it pays and which inventory items are on it. The app and the server
run the same code, with their own way of looking things up (`ReceiptFacts`). When a check doesn't show which way it went, it
is left empty and a person has to say.

**A vehicle's history is its documents.** `document.asset_id` says what a document as a whole is for, `line.asset_id` only
what differs from that. An asset with a `party_id` belongs to that customer, without one it is ours. The work done on it and
its meter are worked out from there (`Vehicles.kt`).

**Customer and supplier are ticked by use.** `People.role` says what a row makes someone. The store does it when saving, and
the server does it for people who may not change contacts.

**Two containers.** Server and PostgreSQL, so the database can be updated, backed up and inspected with its own tools.

## Not there yet

- iOS and desktop apps. `shared/` has no Android code in it, so they can be added. Computers use the web page.
- Matching bank statements, tax forms, payroll.
