# Database Migrations Runbook

- Migrations live in `conf/evolutions/default/{1,2,3}.sql`.
- Never edit an applied evolution file; add a new sequentially numbered `.sql` file.
- In local dev, `docker-compose.yml` sets `DB_EVOLUTIONS_AUTO_APPLY=true` for convenience.
- In staging/production, run evolutions in a single pre-deployment Kubernetes `Job` before rolling out new application replicas.
