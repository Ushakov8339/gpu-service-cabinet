# syntax=docker/dockerfile:1
# Образ Jenkins для сборки gpu-service-cabinet: Jenkins LTS + JDK 21 + Maven + Docker CLI.

# --- стадии-источники: берём готовые бинарники из официальных образов ---
FROM maven:3.9-eclipse-temurin-21 AS maven
FROM docker:cli AS dockercli

# --- итоговый образ ---
FROM jenkins/jenkins:lts-jdk21

USER root

# Maven (скрипт mvn сам возьмёт JDK 21, который уже есть в образе Jenkins)
COPY --from=maven /usr/share/maven /usr/share/maven
ENV MAVEN_HOME=/usr/share/maven
ENV PATH="$MAVEN_HOME/bin:$PATH"

# Docker CLI + плагины docker compose / buildx (нужны, чтобы pipeline мог собирать образы)
COPY --from=dockercli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=dockercli /usr/local/libexec/docker/cli-plugins /usr/local/libexec/docker/cli-plugins

# Плагины Jenkins ставим в образ при сборке — тогда при старте нет мастера настройки
COPY plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt

# Init-скрипты Jenkins (выполняются при каждом старте):
#   01-… создаёт job из Jenkinsfile, 02-… ставит сборку в очередь после перезапуска
COPY init.groovy.d/ /usr/share/jenkins/ref/init.groovy.d/

# Git не должен ругаться на владельца bind-mount каталога (Windows-хосты)
RUN git config --system --add safe.directory '*'

USER jenkins
