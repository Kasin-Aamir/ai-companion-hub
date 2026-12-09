FROM eclipse-temurin:17-jre

WORKDIR /app

# 构建产物：mvn package 之后把 jar 与 lib 放到 deploy/app/（已在 .gitignore 里）
COPY app/QQbot.jar /app/QQbot.jar
COPY app/lib /app/lib

EXPOSE 8080

# 默认构建带 ProGuard + ClassFinal，需要 -javaagent；
# 如果你在 pom.xml 里注释掉了这三个插件、构建的是普通 jar，把 -javaagent 参数删掉
ENTRYPOINT ["java", "-Xmx384m", "-Dfile.encoding=UTF-8", "-Duser.timezone=Asia/Shanghai", \
            "-javaagent:/app/QQbot.jar", \
            "-cp", "/app/QQbot.jar:/app/lib/*", \
            "com.zh.SpringBootQQbotApplication"]