pipeline {
    agent any

    options {
        timestamps()
        timeout(time: 10, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '10'))
    }

    environment {
        JAVA_HOME = "${env.APP_JAVA_HOME}"
        PATH = "${env.APP_JAVA_HOME}/bin:${env.PATH}"
    }

    stages {
        stage('Commit Info') {
            steps {
                sh 'git log -1 --oneline'
                sh 'mvn -version'
            }
        }

        stage('Secret Hygiene Check') {
            steps {
                sh '''
                    tracked=$(git ls-files .env 'logs/' || true)
                    if [ -n "$tracked" ]; then
                        echo "ERROR: Sensitive or log files are tracked in Git:"
                        echo "$tracked"
                        exit 1
                    fi
                    echo "OK: no .env or logs/ files tracked in Git"
                '''
            }
        }

        stage('Build & Test') {
            steps {
                sh 'mvn -B test'
            }
        }

        stage('Package') {
            steps {
                sh 'mvn -B package -DskipTests'
            }
        }
    }

    post {
        always {
            junit allowEmptyResults: true, testResults: 'target/surefire-reports/*.xml'
        }
        success {
            archiveArtifacts artifacts: 'target/*.jar', fingerprint: true
            echo "CI build #${env.BUILD_NUMBER} succeeded!"
        }
        failure {
            echo "CI build #${env.BUILD_NUMBER} failed — check Stage View and Console Output."
        }
    }
}