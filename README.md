# database-test-image

database-test-image builds a container image of a MySQL or PostgreSQL database that holds a service's production schema, its Flyway migration history and selected reference rows, so the service's tests start from the real schema and apply only their new migrations.
It also tags the image by its content, writes that tag into the test code, and can move old migrations that production has already applied into an archive folder.
