# 1. 백엔드 빌드 (테스트는 PR Check에서 돈다). plugin/ 과 agent/ 는 이미지에 넣지 않는다.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /app
COPY backend/ ./
RUN ./gradlew --no-daemon bootJar -x test \
 && cp build/libs/g2translate-*.jar /app/app.jar

# 2. 실행
FROM eclipse-temurin:25-jre
# 서버 템플릿의 헬스체크가 컨테이너 안에서 wget을 쓴다
RUN apt-get update \
 && apt-get install -y --no-install-recommends wget \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 --no-create-home app
WORKDIR /app
COPY --from=build /app/app.jar /app/app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
