FROM eclipse-temurin:17-jdk-alpine
WORKDIR /app
COPY . .
RUN javac -cp ".:mysql-connector-j-26.10.0.jar" ExpenseTrackerServer.java
EXPOSE 8086
CMD ["java", "-cp", ".:mysql-connector-j-26.10.0.jar", "ExpenseTrackerServer"]