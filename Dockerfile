# Сборка в три шага: интерфейс → сервер → лёгкий образ для запуска.
# Интернет нужен только во время сборки. Готовый образ работает в локальной сети без него.

FROM node:20-alpine AS web
WORKDIR /web
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-17 AS app
WORKDIR /src
COPY backend/pom.xml ./
RUN mvn -q -B dependency:go-offline
COPY backend/src ./src
COPY --from=web /web/dist ./src/main/resources/static
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=app /src/target/camp.jar ./camp.jar
COPY data ./data
ENV APP_DATA_DIR=/app/data
# Имена файлов данных на кириллице: кодировка задана явно, чтобы запуск не зависел от настроек базового образа.
ENV LANG=C.UTF-8 LC_ALL=C.UTF-8
EXPOSE 8080 8443
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8", "-jar", "/app/camp.jar"]
