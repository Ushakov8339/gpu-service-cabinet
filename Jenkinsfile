// Jenkinsfile — декларативный pipeline CI для gpu-service-cabinet.
// Лежит в корне репозитория; Jenkins берёт его оттуда сам (Pipeline script from SCM).
pipeline {
    agent any

    options {
        disableConcurrentBuilds()                 // две сборки одновременно не запускаются
        buildDiscarder(logRotator(numToKeepStr: '10', artifactNumToKeepStr: '5'))
        timeout(time: 30, unit: 'MINUTES')        // страховка от зависшей сборки
    }

    // Триггер без вебхуков: Jenkins раз в минуту сам опрашивает git-репозиторий
    // (git poll) и запускает сборку, если появился новый коммит.
    triggers {
        pollSCM('* * * * *')
    }

    stages {
        stage('Checkout') {
            steps {
                checkout scm
                sh 'git log -1 --pretty="Коммит: %h %s (%an, %ad)" --date=iso'
            }
        }

        stage('Build (Maven)') {
            steps {
                // -B batch mode, -ntp без прогресс-бара, тесты отдельным этапом ниже
                sh 'mvn -B -ntp clean package -DskipTests'
            }
        }

        stage('Test') {
            steps {
                sh 'mvn -B -ntp test'
            }
        }

        stage('Archive') {
            steps {
                archiveArtifacts artifacts: '**/target/*.jar', fingerprint: true
            }
        }
    }

    post {
        always {
            junit testResults: '**/target/surefire-reports/TEST-*.xml', allowEmptyResults: true
            echo "Результат сборки: ${currentBuild.currentResult}"
        }
        success {
            echo 'Проект успешно пересобран: Maven-сборка и тесты прошли'
        }
        failure {
            echo 'Сборка упала — подробности в Console Output'
        }
    }
}
