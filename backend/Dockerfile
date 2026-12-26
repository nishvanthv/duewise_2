# Multi-stage build for DueWise Ktor Backend (Cloud Run compatible)
FROM gradle:9.3.1-jdk21 AS builder
WORKDIR /workspace

COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY shared/transaction-engine ./shared/transaction-engine
COPY backend ./backend

# The Android module is not copied into this image, and Gradle 9 rejects missing module folders.
RUN sed -i '/include(":app")/d' settings.gradle.kts
RUN gradle :backend:installDist --no-daemon

FROM eclipse-temurin:21-jre-alpine AS runtime
RUN addgroup -S duewise && adduser -S duewise -G duewise
WORKDIR /app

COPY --from=builder /workspace/backend/build/install/backend ./
RUN chown -R duewise:duewise /app

USER duewise
ENV PORT=8080
EXPOSE 8080

ENTRYPOINT ["./bin/backend"]
