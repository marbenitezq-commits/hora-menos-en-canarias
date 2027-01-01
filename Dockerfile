FROM node:22-alpine AS frontend-build
WORKDIR /workspace/frontend
COPY frontend/package*.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-21 AS backend-build
WORKDIR /workspace
COPY backend/pom.xml backend/pom.xml
COPY backend/src backend/src
COPY --from=frontend-build /workspace/frontend/dist frontend/dist
RUN mvn -f backend/pom.xml -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=backend-build /workspace/backend/target/hora-menos-en-canarias-0.1.0.jar /app/app.jar

# Aquí se guarda el catálogo de transporte actualizado. Las cuentas y los
# viajes se guardan en MySQL.
RUN mkdir -p /app/data \
    && useradd --system --uid 10001 --home-dir /app --no-create-home appuser \
    && chown -R appuser:appuser /app
ENV APP_PERSISTENCE=mysql
ENV PORT=8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0"
EXPOSE 8080
USER appuser
ENTRYPOINT ["sh", "-c", "exec java -jar /app/app.jar --server.address=0.0.0.0 --server.port=${PORT}"]
