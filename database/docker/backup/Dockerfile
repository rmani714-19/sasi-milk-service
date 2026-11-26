# Backup + restore tools. Same PostgreSQL major version as the server, so pg_dump / pg_restore always match.
ARG POSTGRES_VERSION=18
FROM postgres:${POSTGRES_VERSION}-alpine

RUN apk add --no-cache bash tzdata coreutils

COPY entrypoint.sh backup.sh restore.sh status.sh grant-app-privileges.sql /usr/local/bin/
RUN chmod +x /usr/local/bin/*.sh && mkdir -p /backups

ENV BACKUP_DIR=/backups
VOLUME ["/backups"]

# healthy while the newest successful backup is younger than 26 hours
HEALTHCHECK --interval=15m --timeout=10s --start-period=26h --retries=1 CMD ["/usr/local/bin/status.sh", "--check"]

ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
