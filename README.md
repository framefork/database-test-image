# database-test-image

database-test-image builds a container image of a MySQL or PostgreSQL database that holds a service's production schema, its Flyway migration history and selected reference rows, so the service's tests start from the real schema and apply only their new migrations.
It also tags the image by its content, writes that tag into the test code, and can move old migrations that production has already applied into an archive folder.

It is a Gradle plugin, `org.framefork.database-test-image`, over a plain Java library, `org.framefork:database-test-image`. It needs Java 21 and Gradle 9.0 or newer, and the `docker` program with buildx.
A third artifact, `org.framefork:database-test-image-manifest`, reads the manifest that each build writes, in tests and in build logic; it has no JSON dependency of its own.

## How it works

A build of one image runs these steps, and stops at the first failure:

1. It checks the configuration offline.
2. It opens a read-only session to each production database the image reads, and reads the migration histories, the schema and the rows of the data tables.
3. It writes the working directory: a Dockerfile, the init scripts and a few helper files. Commit this directory; `validate` compares it with the configuration. The init scripts with the production schema and rows are in its `init.d/`, which the directory's own `.gitignore` keeps out of git; they reach your colleagues only inside the image.
4. It hashes what decides the image: the init scripts without their header comments, the settings (the base image or the Dockerfile, the credentials, the platforms, the bake mode, the before and after files) and the version of the bake procedure. The text of the generated Dockerfile and helper scripts is not hashed. When the registry, or with `--no-push` the local Docker, already has an image whose tag holds the same hash, it reuses that tag. Otherwise it builds and pushes the image, tagged `<yyyyMMddHHmm>-<hash>`.
5. It writes the manifest `database-test-image.json` into the working directory, then the tag into the reference files, and moves the archived migrations.

The marker `.database-test-image` in the working directory records the library version, the bake procedure and a hash of the settings. `validate` fails when the bake procedure or the settings differ from what this version and the configuration give, and names both versions. It accepts the generated files of another library version with the same bake procedure; the next build rewrites them, and the tag stays. A release that changes what the generated files do raises the bake procedure, and every image is then built once more.

A failure in any step before the last leaves the reference files and the migrations as they were. When the last step fails or is cancelled, the image exists and the reference files hold its tag; only the moved migrations go back, and the error says so.

The init scripts are, in this order: your `before` files, `10-schema.sql`, `20-data.sql` with the rows of the data tables and histories, `30-triggers.sql` with triggers and PostgreSQL rules, and your `after` files. With the default bake mode, the image build starts the database once, runs the scripts, stops it, and keeps the finished data directory. A container of the image starts in about a second and runs no script.

## Quick start: MySQL

`settings.gradle.kts`. The plugin is published to Maven Central only:

```kotlin
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
```

`build.gradle.kts`:

```kotlin
plugins {
    java
    id("org.framefork.database-test-image") version "<version>"
}

repositories {
    mavenCentral() // the plugin's tasks resolve the library and the JDBC drivers from the project's repositories
}

databaseTestImages {
    connections {
        mysql("shopProduction") {
            jdbc {
                url = providers.environmentVariable("SHOP_DB_URL")          // jdbc:mysql://db.example.com:3306/
                username = "reader"
                password = providers.environmentVariable("SHOP_DB_PASSWORD")
            }
        }
    }
    images {
        register("shop") {
            databases {
                register("shop") {
                    connection = "shopProduction"
                    schema {
                        include("orders", "order_*", "currencies", "countries")
                        exclude("*_tmp_*")
                    }
                    data {
                        table("currencies")
                        table("countries") { where = "iso_code IN ('CZ', 'SK')"; maxRows = 50 }
                        table("flyway_schema_history") { migrationHistory = true }
                    }
                }
            }
            image {
                repository = "registry.example.com/team/shop-mysql"
                base = "mysql:8.4.10"
            }
            credentials { user = "test"; password = "test"; database = "shop" }
            workingDirectory = layout.projectDirectory.dir("src/test/docker/shop")
            references {
                constant("src/test/java/com/example/IntegrationTestBase.java", "MYSQL_IMAGE_TAG")
            }
        }
    }
}
```

Then:

```shell
SHOP_DB_URL=jdbc:mysql://db.example.com:3306/ SHOP_DB_PASSWORD=... ./gradlew buildShopTestImage --no-push
```

`--no-push` builds for the platform of your Docker server and loads the image into your local Docker. Without it, the image is built for every platform and pushed. Commit the working directory and the changed reference file.

With `--no-push`, the check for an image with the same content lists only the images of your local Docker (`docker image ls`), never the registry: after `docker rmi`, or on a machine that has not pulled the image, the same content is built again under a new timestamp tag, and the reference files and the manifest are rewritten with it.

Until that first build is committed, `check` fails with "holds no build yet", because `validateShopTestImage` has no working directory to compare. Run `buildShopTestImage` once, which needs production access, then commit the working directory; its `.gitignore` keeps `init.d/` out.

## Quick start: PostgreSQL

A PostgreSQL connection is to one database, so the database is in the URL. A database entry of the image is a schema of that database.

```kotlin
databaseTestImages {
    connections {
        postgres("billingProduction") {
            jdbc {
                url = providers.environmentVariable("BILLING_DB_URL")       // jdbc:postgresql://db.example.com:5432/billing
                username = "reader"
                password = providers.environmentVariable("BILLING_DB_PASSWORD")
            }
        }
    }
    images {
        register("billing") {
            databases {
                register("billing") {                                     // the schema billing
                    connection = "billingProduction"
                    schema { include("*") }
                    data {
                        table("currencies")
                        table("flyway_schema_history") { migrationHistory = true }
                    }
                }
            }
            image {
                repository = "registry.example.com/team/billing-postgres"
                base = "postgres:18.7"
            }
            credentials { user = "test"; password = "test"; database = "billing" }
            workingDirectory = layout.projectDirectory.dir("src/test/docker/billing")
            references {
                regex("compose.yaml", """^\s+image: registry\.example\.com/team/billing-postgres:(\S+)$""")
            }
        }
    }
}
```

The same in a Groovy build script. Containers take the entry name as a method, and blocks are closures:

```groovy
databaseTestImages {
    connections {
        postgres('billingProduction') {
            jdbc {
                url = providers.environmentVariable('BILLING_DB_URL')
                username = 'reader'
                password = providers.environmentVariable('BILLING_DB_PASSWORD')
            }
        }
    }
    images {
        billing {
            databases {
                billing {
                    connection = 'billingProduction'
                    schema { include('*') }
                    data {
                        table('currencies')
                        table('flyway_schema_history') { migrationHistory = true }
                    }
                }
            }
            image {
                repository = 'registry.example.com/team/billing-postgres'
                base = 'postgres:18.7'
            }
            credentials { user = 'test'; password = 'test'; database = 'billing' }
            workingDirectory = layout.projectDirectory.dir('src/test/docker/billing')
            references {
                regex('compose.yaml', '^\\s+image: registry\\.example\\.com/team/billing-postgres:(\\S+)$')
            }
        }
    }
}
```

As with MySQL, `check` fails with "holds no build yet" until you run `buildBillingTestImage` once and commit the working directory.

In Groovy, a misspelled block name inside a container, such as `tabel('x') { }`, can create an entry instead of failing. `validate` catches most such mistakes, but prefer the Kotlin DSL.

## Tasks

Each image `<name>` gets three tasks:

- `build<Name>TestImage` runs the whole build. When the image has archive rules, it moves the migrations last. `--no-push` builds for the local platform and loads the image into the local Docker.
- `archive<Name>Migrations` reads the migration histories and moves the migrations. It builds no image and changes no reference.
- `validate<Name>TestImage` checks the image without production and without Docker. `check` runs it, so CI catches a configuration or a working directory that does not match. It needs no JDBC driver and no database URL. Until the first build is committed, it fails with "holds no build yet" and names the build task to run. When the image is valid, it prints one line that says so, with the tag that the references hold.

`buildTestImages` and `validateTestImages` run the tasks of every image. `buildTestImages --no-push` passes `--no-push` to each image task.

All build and archive tasks of one Gradle build run one after another, even with `--parallel`. Two Gradle processes at once are not prevented. When the second image of `buildTestImages` fails, the first one is already pushed, and its references and migrations are already changed.

In the same project, every other task runs after the build and archive tasks, so compilers, Javadoc and linters see the new tag and the moved migrations. Delete tasks are the exception, so `gradle clean buildShopTestImage` still cleans first. A task that a build or archive task depends on would make a cycle, which Gradle reports. A task of another project that reads the reference file or the migrations is not ordered; run the image build on its own.

A build script reads the committed manifest of an image as a provider, `databaseTestImages.images["shop"].manifest`; see [The manifest](#the-manifest). Another project, such as a code generator module that starts the image, has no `databaseTestImages` block: add `org.framefork:database-test-image-manifest` and Gson or Jackson to its build logic and read the committed file through `providers.fileContents(...)` and `DatabaseTestImageManifest.parse(...)`. That read is not ordered after the image build either.

## Configuration

### Connections

`mysql("name") { }` and `postgres("name") { }` state the engine, because `validate` needs it without the URL. Each connection has exactly one of these blocks:

- `jdbc { url; username; password }`: the URL must not hold credentials, nor parameters that change timeouts or the session, such as `connectTimeout`, `socketTimeout`, `connectionTimeZone` or `options`.
- `cloudSql { }`, see [Cloud SQL](#cloud-sql).

Every connection also takes:

- `statementTimeout`: how long one statement may run. Default 15 seconds.
- `lockTimeout`: how long a statement may wait for a lock. Default 10 seconds.
- `connectTimeout`: how long opening the connection may take. Default 30 seconds.

All three are `java.time.Duration`, for example `statementTimeout = java.time.Duration.ofSeconds(30)`.

Set passwords from a provider, such as `providers.environmentVariable(...)`. Gradle then reads the password when the task runs, and it is in no configuration cache entry. A literal password is stored in the configuration cache, which Gradle encrypts.

A connection whose URL or user is not set still passes `validate`. A build or archive task fails when a connection that its image reads lacks one.

### Images

`images { register("name") { } }`. The name must match `[a-z][A-Za-z0-9]*`, because the task names hold it.

- `databases { register("name") { } }`: the MySQL databases or PostgreSQL schemas of the image, all from connections of one engine. Other blocks refer to an entry by its name.
  - `connection`: the name of a connection. Required.
  - `schemaName`: the MySQL database or PostgreSQL schema. Default: the entry name. The image keeps the name; it cannot rename a database.
  - `schema { include(...); exclude(...); kinds = setOf(...) }`: see [Selection](#selection).
  - `data { table("name") { where; maxRows; migrationHistory } }`: see [Data tables](#data-tables).
- `before.from(...)` and `after.from(...)`: SQL files that run before the schema and after everything else, at most 10 each, in the order of the `from` calls. Only `.sql` files: the scripts run without a network. A directory is refused; name each file.
- `image { }`:
  - `repository`: the repository without a tag. Required.
  - `base`: the base image, such as `mysql:8.4.10`. Pin an exact version: the tag does not change when the base image behind a moving tag does.
  - `dockerfile`: a Dockerfile whose stages are the base, instead of `base`. Exactly one of the two. Its last stage must not be named `seed` or `image`.
  - `platforms`: the platforms of a pushed image. Default `linux/amd64` and `linux/arm64`. `--no-push` builds only the platform of the Docker server.
- `bake`: `data-dir`, the default, bakes the finished data directory. `init-scripts` copies the scripts into the image, which then runs them at its first start.
- `definers`, MySQL only: `keep`, the default, keeps the production definers of views, routines and triggers, and creates each definer account that does not exist in the image, locked, with all rights on the image's databases. `rewrite` makes the credentials user the definer. Accounts that a `before` file creates win.
- `credentials { user; password; database; rootPassword }`: the account the tests sign in with, baked into the image, so it is no secret. `rootPassword` is MySQL only; default: `password`. On PostgreSQL, the user is the superuser and owns every object.
- `workingDirectory`: the directory that the plugin owns and rewrites on every build. It must be empty, new, or written by an earlier build; a directory with other files is never deleted. Commit it; its `.gitignore` keeps `init.d/`, which holds the production schema and rows, out of git. Each image needs a directory of its own, not nested in another image's, and no reference file or archive folder of any image may be inside it. Two images may not write their tags into the same place of a file.
- `references { constant(file, name); regex(file, regex) }`: files that hold the tag. `constant` matches `<name> = "<tag>"`, also with a type, as in Kotlin's `val NAME: String = "<tag>"`. `regex` is a multi-line regular expression with one group, which holds the tag. Each reference must match exactly once, or no file is changed.
- `archive { rule { } }`: see [Archiving](#archiving).

String options take the listed values only. An unknown value fails with the list of valid ones.

### Selection

- `include(...)`: names or globs (`*`, `?`, `[...]`, `[!...]`) of the tables and views to copy. At least one. A pattern that matches nothing fails the build.
- `exclude(...)`: globs of tables, views and other objects to leave out. A literal name in `include` beats an exclude.
- `kinds`: the object kinds to copy: `TABLE`, `VIEW`, `MATERIALIZED_VIEW`, `FUNCTION`, `PROCEDURE`, `TRIGGER`, `EVENT`, `SEQUENCE`, `TYPE`, `DOMAIN`, `EXTENSION`, `FOREIGN_DATA_WRAPPER`, `FOREIGN_SERVER`, `RULE`, `SCHEMA`. Default: every kind but `EVENT`.

The includes select tables and views only. Every other object of the database or schema comes along, unless `exclude` or `kinds` drops it. A trigger follows its table. A selected partitioned table brings its partitions, unless an exclude names them. On PostgreSQL, an extension comes along when a selected object uses it or when it is installed in a selected schema.

When a selected object depends on one that the image does not hold, the build fails with one line per missing dependency, `<object> -> <target>`. Include the target, or exclude the object.

On MySQL, a foreign key to a table that the image does not hold is a warning: the image builds, but an insert with a value in that column fails. On PostgreSQL, such a key fails the build.

On MySQL, a table keeps the primary key that the server generated for it, the invisible column `my_row_id`, even when `show_gipk_in_create_table_and_information_schema` hides it from the plugin's session.

### Data tables

A data table copies production rows into the image: reference data such as currencies or countries.

- `where`: a condition on the rows. It must be a plain filter: the plugin refuses statements, comments and most functions.
- `maxRows`: from 1 to 10,000. Default 1,000. A table with more rows fails the build; nothing is cut off. A table whose catalog estimate is over 100,000 rows fails before any row is read. The estimate comes from the database's statistics, which can be stale.

A data table must be selected by the includes. Rows are held in memory during the build, so keep data tables small.

**Do not copy personal data.** The rows end up in an image that every developer and CI job pulls. On the machine that builds it, they are also in `init.d/` of the working directory, which the directory's own `.gitignore` keeps out of git. Choose tables and `where` conditions that hold no data about people.

### Migration histories

A Flyway history table is a data table with `migrationHistory = true`. It is always selected, copied whole without a row limit, takes no `where` or `maxRows`, and an empty history fails the build. An image can mark several history tables, in any of its databases.

Because the image holds the production history, Flyway in the tests applies only the migrations that production does not have yet.

## Archiving

```kotlin
archive {
    rule {
        source = layout.projectDirectory.dir("src/main/resources/db/migration")
        target = layout.projectDirectory.dir("src/main/resources/db/archive")
        olderThan = "3 months"
        history("shop", "flyway_schema_history")     // optional when the image marks one history table
        appliedOn("shopProduction")                  // connection[, schema[, table]]
        appliedOn("shopSkProduction", "shop_sk")
    }
}
```

A rule moves a versioned SQL migration from `source` to `target` when all of these hold:

- its version starts with a timestamp, `yyyyMMddHHmm` or `yyyyMMddHHmmss`, which is older than `olderThan` in UTC. `olderThan` is `<number> <unit>`, with the unit day, week, month or year;
- the latest row of that version in each checked history is an `SQL` row that succeeded with the same checksum;
- it is not the newest migration of the folder, which always stays.

A `.sql.conf` file moves with its migration. Only files directly in `source` count; subfolders are not searched. Migrations must be UTF-8.

The histories that a rule checks:

- `history(database, table)` names a marked history table of the image. It is optional when the image marks exactly one.
- `appliedOn(connection[, schema[, table]])` names a production history that must have applied the migration. The schema and the table default to those of the rule's history. Naming any replaces the default, which is the image's own history; `validate` warns when the image's own database is not among them.

Rules run in the order they are written, so a second rule can move files from the first rule's target onward. Two images may not archive from the same folder. A failed or cancelled run puts every moved file back.

Tell Flyway to accept migrations that are in the history but not on the class path:

```properties
spring.flyway.ignore-migration-patterns=*:missing,*:future
```

`*:missing` covers the archived migrations. `*:future` covers a test database whose history is newer than the branch, such as an image built from a production that has applied a later migration.

## Connections and privileges

Every session is read-only, in UTC, with the statement and lock timeouts set, and the plugin sends only its own `SELECT` and `SHOW` statements. A read-only session refuses writes, but it is no sandbox: the user's rights still apply. Give the plugin a user that can only read.

- **MySQL:** `SELECT` and `SHOW VIEW` on the databases the images read, and the global `SHOW_ROUTINE`. Without `SHOW_ROUTINE` or the global `SELECT`, MySQL hides the functions and procedures, so the build fails when the kinds hold FUNCTION or PROCEDURE; grant `SHOW_ROUTINE`, or leave both kinds out. Without the `TRIGGER` privilege, MySQL hides the triggers of a table without an error; without `EVENT`, the events. Without the global `SELECT`, MySQL does not show what a view reads in a database the user cannot read, so the dependency check cannot find such gaps. The build warns about each missing privilege it can detect. It reads the privileges from `SHOW GRANTS`, so those of roles that are active at login count, and so do global and database grants, but not table grants. With `partial_revokes` on, a `REVOKE … ON db.*` takes a global privilege away on that database, even when another role grants it there, and MySQL reads `_`, `%` and `\` in a grant's database name as plain characters. Of several database grants that match a database, MySQL uses one only, so the check confirms a privilege when the grant that names the database exactly has it, or else when every matching grant has it. A grant names the database exactly when its name holds no `_`, `%` or `\`; an escaped name such as `` `my\_db` `` counts as one more pattern, because with an active role MySQL may use another matching pattern first.
- **PostgreSQL:** `USAGE` on the schemas and `SELECT` on the tables and views. The session turns row-level security off; a table whose rows the policies would hide fails the build, unless the user bypasses row-level security.

A statement takes the locks of a plain read, and can hold them for up to the statement timeout. On a busy table, a waiting schema change can then block other queries for that long.

## Cloud SQL

```kotlin
mysql("shopSkProduction") {
    cloudSql {
        instance = "example-project:europe-west1:shop-sk"
        username = "reader"                  // optional with IAM authentication, which is used unless a password is set
        ipType = "private"                   // public | private | psc; without it, the connector chooses
        // credentialsFile = file("..."), impersonateServiceAccount = "...", password = providers.environmentVariable("...")
        // database = "billing"              // required on postgres
    }
}
```

The plugin puts the Cloud SQL Java connector on the worker class path only when a connection uses it. Without `password`, the connector signs in with IAM authentication and a Google token: from `credentialsFile`, or from the application default credentials. The IAM user name is in lowercase and has the form that Cloud SQL gives it: on MySQL the part of the e-mail address before `@`; on PostgreSQL the e-mail address of a person, or that of a service account without `.gserviceaccount.com`. `validate` checks the form when it knows the sign-in mode, which is when the password is set; in CI without the password variable it cannot tell IAM authentication from a password connection, and skips this check. The build and archive tasks always check it. `impersonateServiceAccount` needs IAM authentication, and the user is then the impersonated account.

With IAM authentication, `username` is optional. Without it, the build and archive tasks take the user name of the Google account that signs in, in the form above, and log it once: the impersonated service account; else the account of `credentialsFile` or of the application default credentials, which are the file that `GOOGLE_APPLICATION_CREDENTIALS` names, else the file of `gcloud auth application-default login`. A service account key, and impersonated or external account credentials, name their account. A person's credentials do not, so the plugin asks Google for the account: it exchanges the refresh token for an access token and reads the e-mail from Google's OpenID Connect userinfo endpoint. Some credentials name no account, and the plugin then fails: `external_account_authorized_user`, and `external_account` without service account impersonation. The metadata server of a Google Cloud machine is not asked, and on Windows the gcloud folder under `%APPDATA%` is not read. In these cases, set `username`. When no account can be found, the task fails with what it tried; set `username` to avoid the lookup. `validate` never looks the account up, and accepts a missing `username` unless the connection has a password.

The Cloud SQL support is tested up to the connector's start; no test reaches a real instance.

## Using the image in tests

The image is the base image with your database inside, started with the credentials of the `credentials` block. Use it as you use the base image, with the tag from the reference file:

```java
static final String MYSQL_IMAGE_TAG = "202612181000-3f9a0c41b2de";

MySQLContainer mysql = new MySQLContainer(DockerImageName.parse("registry.example.com/team/shop-mysql:" + MYSQL_IMAGE_TAG).asCompatibleSubstituteFor("mysql"))
    .withDatabaseName("shop").withUsername("test").withPassword("test");
```

- **PostgreSQL with a baked data directory** logs "database system is ready" once, while Testcontainers' default wait strategy expects it twice. Wait for `pg_isready` instead: `Wait.forSuccessfulCommand("pg_isready --host=127.0.0.1")`.
- **A tmpfs data directory** works and is faster: mount it on `/var/lib/mysql` for MySQL, on `/var/lib/postgresql` for PostgreSQL 17 and 18. The image copies the baked data into an empty data directory when it starts. A tmpfs is empty after every restart, so the rows that a test wrote are gone.
- `POSTGRES_PASSWORD` and the other password variables are ignored at run time: the baked data directory already has its users.
- Run the container as the database's own user. Another `--user` fails.

### The manifest

Each build writes `database-test-image.json` into the working directory, so tests can learn what the image holds, for example which tables a cleanup between tests must leave alone. Commit it with the rest of the directory. The content hash leaves it out, because it holds the tag, and the tag holds the hash. `validate` fails when it is missing, when it does not match the configuration, or when its tag is not the one the references hold.

```json
{
  "formatVersion": 1,
  "engine": "mysql",
  "image": {
    "repository": "registry.example.com/team/shop-mysql",
    "tag": "202612181000-3f9a0c41b2de"
  },
  "credentials": {
    "user": "test",
    "password": "test",
    "database": "shop"
  },
  "databases": [
    {
      "name": "shop",
      "schemaName": "shop",
      "dataTables": [
        "countries",
        "currencies"
      ],
      "historyTables": [
        "flyway_schema_history"
      ]
    }
  ]
}
```

- `formatVersion`: the version of this format, now 1. A reader should refuse a version it does not know; within one version, fields may be added.
- `engine`: `mysql` or `postgres`.
- `image`: the repository and the tag of the image.
- `credentials`: the accounts of the image itself, from the image's `credentials { }`, so tests connect without repeating them: `user`, `password` and `database`, and for MySQL `rootPassword` when the configuration sets it (without it, root has `password`). These are the test image's own accounts, which the image bakes in. They are never the credentials of a connection. The file is committed in plain text, so do not give the image a password that is used anywhere else.
- `databases`: one entry per database entry of the image. `name` is the entry's name, which does not depend on the connection; `schemaName` is the MySQL database or PostgreSQL schema, the same in production and in the image. `dataTables` are the data tables that are no migration history, and `historyTables` the migration histories.
- Order: through the Gradle plugin, the databases and the tables in `dataTables` and `historyTables` are listed by name, as the plugin sorts every named block so that the generated files do not depend on the order of the build script. Through `DatabaseTestImages`, the order of the lists you pass is kept.

Read it with `org.framefork:database-test-image-manifest`, in the tests:

```kotlin
dependencies {
    testImplementation("org.framefork:database-test-image-manifest:<version>")
}
```

```java
DatabaseTestImageManifest manifest = DatabaseTestImageManifest.locate("shop", "src/test/docker/shop");

Credentials credentials = manifest.credentials();
MySQLContainer mysql = new MySQLContainer(DockerImageName.parse(manifest.image().reference()).asCompatibleSubstituteFor("mysql"))
    .withDatabaseName(credentials.database()).withUsername(credentials.user()).withPassword(credentials.password());

Set<String> keep = new HashSet<>();
for (Database database : manifest.databases()) {
    database.dataTables().forEach(table -> keep.add(database.schemaName() + "." + table));
    database.historyTables().forEach(table -> keep.add(database.schemaName() + "." + table));
}
// truncate every other table between tests
```

The example keeps both `dataTables` and `historyTables`. If your tests write to a history-like table, empty it between tests and keep only the `dataTables`.

- `locate("shop", ...)` reads the system property `database-test-image.manifest.shop` first, the absolute path of the manifest. The plugin sets it on every `Test` task of the project that applies it, one property per image, so the tests find the manifest whatever their working directory is. The manifest is also an input of those tasks, so a new build of the image runs the tests again. Tests in another project, or a run that Gradle does not start, such as an IDE's own runner, set the property themselves, for example `systemProperty("database-test-image.manifest.shop", rootProject.file("shop/src/test/docker/shop/database-test-image.json").absolutePath)` in the test task, or `-Ddatabase-test-image.manifest.shop=...` in the run configuration. When the property is set, it decides, and a path without a manifest fails.
- Where the property is not set, `locate` looks for the manifest under the relative path in the current directory and then in each of its parents, so the same line works when the tests run in the module's directory, as under Gradle, and in the repository's root. `locate("src/test/docker/shop")` does only this walk. `load(Path)` takes the manifest or its directory.
- The reader refuses a format version it does not know, a manifest that lacks a field, and text that is no valid JSON, with a `ManifestException` that names the file and, where it can, the field. It ignores fields it does not know.
- It binds the manifest with the first JSON library it finds on the class path: Jackson 2 (2.12 or newer), Jackson 3, or Gson (2.11 or newer). Where there is none, the exception names the artifacts to add.

In the build script of the project that has the image, the plugin gives the committed manifest as a provider, read with the Gson that the plugin brings onto the build script class path. The next build sees a changed file, with the configuration cache too. `manifest` is absent until the first build writes the file, so `orNull` and `isPresent` tell whether it exists. `requiredManifest` is the same manifest, but where the file does not exist yet, reading it fails with "The manifest of image shop does not exist yet; run buildShopTestImage (or buildTestImages) and commit the working directory", which is the message to use when the build cannot go on without it:

```kotlin
tasks.register("pullShopTestImage") {
    val image = databaseTestImages.images["shop"].requiredManifest.map { it.image().reference() }
    doLast {
        println("docker pull " + image.get())
    }
}
```

Read the provider into a `val` inside `register { }`, as here. A `doLast` or `map` lambda that captures a `val` declared at the top level of the script holds a reference to the script itself, and the configuration cache then fails with "cannot serialize Gradle script object references".

In the build logic of another project, such as a convention plugin in `buildSrc`, add the library and a JSON library to that build's dependencies:

```kotlin
dependencies {
    implementation("org.framefork:database-test-image-manifest:<version>")
    implementation("com.google.code.gson:gson:<version>")
}
```

Then read the committed file through `providers.fileContents(...)` and pass its text to `DatabaseTestImageManifest.parse(...)`, so that the configuration cache tracks the file in every setup and a rebuilt image is seen by the next build:

```kotlin
import org.framefork.database.test.image.manifest.DatabaseTestImageManifest

tasks.register("printShopTestImage") {
    val manifestFile = layout.settingsDirectory.file("shop/src/test/docker/shop/" + DatabaseTestImageManifest.FILE_NAME)
    val image = providers.fileContents(manifestFile).asText.map { DatabaseTestImageManifest.parse(it).image().reference() }
    doLast {
        println(image.get())
    }
}
```

`DatabaseTestImageManifest.load(Path)` is for tests and plain Java code.

## Registries and pushing

The plugin lists the tags of the repository through the registry's HTTP API, with the credentials of your Docker configuration: `auths`, `credHelpers` and `credsStore` of `~/.docker/config.json`, or of `DOCKER_CONFIG`. When it cannot list the tags, it logs why and builds. `docker` runs with the environment of the Gradle invocation, so `DOCKER_HOST` and `DOCKER_CONFIG` of your shell apply.

A push uses the buildx builder `framefork-database-test-image`, which the plugin creates when it is missing. buildx runs this `docker-container` builder as a privileged container. When a build for another platform fails with `exec format error`, register the emulators once:

```shell
docker run --privileged --rm tonistiigi/binfmt --install all
```

If the builder breaks, remove it with `docker buildx rm framefork-database-test-image`; the next push creates it again.

## Limits

- A MySQL database or PostgreSQL schema keeps its production name in the image. Two connections whose databases have the same name cannot go into one image.
- One PostgreSQL extension installed in two different schemas cannot be represented.
- On PostgreSQL, an extension's operators in a schema outside the tests' `search_path`, such as `citext` in a schema `ext`, behave as in production: set the `search_path` in the tests as production does.
- A collation that is not in `pg_catalog` is a warning; create it in a `before` file, or the image build fails.
- Rows of a partitioned table that fall into an excluded partition fail the image build.
- A materialized view that is `WITH NO DATA` in production is refreshed in the image.
- An event's text holds its production start time.
- Generated ids in the image continue after the highest value of the copied rows, or at the start value in a table without rows. Production's own counters, such as a MySQL `AUTO_INCREMENT` or a PostgreSQL sequence, are not copied.
- A push through the `docker-container` builder cannot reach a registry on `localhost`, because the builder runs in a container of its own.
- The tag listing uses plain HTTP only for a registry on a loopback address. A registry elsewhere that serves only HTTP never reuses tags.
- A checkout that turns the line endings of `before` or `after` files into CRLF changes the content hash, so the tag changes.
- Credential helpers are looked up without `.exe`, so Windows is not supported.
- Not covered by any test: a real Cloud SQL instance, a real private registry, Docker Desktop, and an arm64 host. Starting an arm64 image on an amd64 host was not tested either.
- The plugin is tested on Gradle 9.9.4, with a smoke test on 9.0.0; MySQL 8.4 and 9.7; PostgreSQL 17 and 18.

## Building from source

```shell
./gradlew build
```

The tests need Docker. They start MySQL and PostgreSQL containers with invented data, build images with `--no-push`, and push to throwaway registries on a Docker network.

## License

Apache-2.0
