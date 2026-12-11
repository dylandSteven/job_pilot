
#!/usr/bin/env bash
set -e

docker exec jobpilot-db psql -U jobpilot -d jobpilot -c "DELETE FROM offer; DELETE FROM processed_email;"

echo "JobPilot data cleaned (offer, processed_email)."