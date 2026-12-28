# Updating, backing up and restoring

Everything BookWatch knows is in two places:

- the **database** (invoices, time, money, logins)
- the **files** folder (`/data` in the container): pictures, PDFs, and the key that protects saved logins of linked servers

Back up both. The commands below use `docker compose` in the BookWatch folder. On TrueNAS, open a shell and use
`docker exec -i <name of the db container>` in place of `docker compose exec -T db`; `docker ps` lists the names.

## Back up

```sh
docker compose exec -T db pg_dump -U bookwatch -Fc bookwatch > bookwatch.dump
tar czf bookwatch-files.tgz -C data files
```

Back up the database first and the files after it. Then every file the database knows about is in the backup. Both can
run while BookWatch is in use. Run them every night, and keep a copy on another machine.

A snapshot of the `db` folder is a fine extra, but the dump is what restores reliably, also into a newer PostgreSQL.

## Restore

```sh
docker compose up -d db
docker compose stop bookwatch
docker compose exec -T db dropdb -U bookwatch --if-exists bookwatch
docker compose exec -T db createdb -U bookwatch bookwatch
docker compose exec -T db pg_restore -U bookwatch -d bookwatch < bookwatch.dump
tar xzf bookwatch-files.tgz -C data
docker compose up -d
```

`dropdb` erases what is in the database now, so make a dump of that first if there is anything in it.

Changes made after the backup are not in it, but the phones still have them. At their next sync they notice that the
server went back, compare, and send again what it lacks, pictures included. What was only entered on the web page since
the backup is lost.

This procedure is run on every change to BookWatch (see `docs/smoke-test.sh`).

## Update

Make a backup, then:

```sh
docker compose pull
docker compose up -d
```

New tables and columns are added at the start. Update the server before the apps. Don't change the PostgreSQL version
(`postgres:17`) in place: a new major version needs a dump and a restore.
