# Backup & Restore Runbook

## PostgreSQL Logical Backup
```bash
pg_dump -h "$DB_HOST" -U "$DB_USER" -Fc -f "scala_platform_$(date +%Y%m%d_%H%M%S).dump" "$DB_NAME"
```

## Restore
```bash
pg_restore -h "$DB_HOST" -U "$DB_USER" -d "$DB_NAME" --clean --if-exists scala_platform_backup.dump
```

## Object Storage
Enable S3 Bucket Versioning and cross-region replication for production upload buckets.
