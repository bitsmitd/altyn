#!/bin/sh
# Запуск без Docker: нужны Java 17+ и Node.js 18+. База данных — встроенный файл, PostgreSQL не требуется.
set -e
cd "$(dirname "$0")"
(cd frontend && npm install --no-audit --no-fund && npm run build)
rm -rf backend/src/main/resources/static
cp -R frontend/dist backend/src/main/resources/static
(cd backend && ./mvnw -q -B -DskipTests package)
echo "Откройте http://localhost:8080"
(cd backend && exec java -jar target/camp.jar)
