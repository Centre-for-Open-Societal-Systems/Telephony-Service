// Image build for the develop branch: builds the three application images and pushes them to
// ap-south-1, where the leads-api Helm chart (subchart telephony, namespace `leads`) pulls them.
// Build only: this repository packages the application, so there is no deploy stage here.
//
//   eoan/leads-api/{lead-service,event-publisher,freeswitch}:<APP_VERSION>-develop.<BUILD_NUMBER>
//
// Naming per the OAN standard (oan-helm docs/release/naming-standard.md). 0.2.0 is the IVR
// application (Lua IVR, recording spool, inbound ESL); 0.1.0-develop.* tags are the older
// freeswitch-kubernetes builds, and the repositories have immutable tags, so the versions never clash.
pipeline {
    agent any

    options {
        disableConcurrentBuilds()
    }

    parameters {
        string(name: 'AWS_CREDENTIALS_ID', defaultValue: '',
               description: 'Optional Jenkins AWS credential (e.g. aws-credentials) for the ECR push; empty = this agent\'s identity')
    }

    environment {
        AWS_ACCOUNT_ID = '379220350808'
        AWS_REGION     = 'ap-south-1'
        ECR_REGISTRY   = "${AWS_ACCOUNT_ID}.dkr.ecr.${AWS_REGION}.amazonaws.com"
        REPO_PREFIX    = 'eoan/leads-api'
        APP_VERSION    = '0.2.0'
        IMAGE_TAG      = "${APP_VERSION}-develop.${BUILD_NUMBER}"
    }

    stages {
        stage('Checkout') {
            steps {
                checkout scm
            }
        }

        // The Dockerfiles are multi-stage (Maven inside), so the agent needs only Docker.
        // The FreeSWITCH image checks the IVR prompts listed in ivr/assets.json while it builds.
        stage('Docker Build') {
            steps {
                sh '''#!/usr/bin/env bash
                    set -euo pipefail
                    docker build --pull -t "$ECR_REGISTRY/$REPO_PREFIX/lead-service:$IMAGE_TAG"    service/lead-service
                    docker build --pull -t "$ECR_REGISTRY/$REPO_PREFIX/event-publisher:$IMAGE_TAG" service/event-publisher
                    docker build --pull -t "$ECR_REGISTRY/$REPO_PREFIX/freeswitch:$IMAGE_TAG"      freeswitch
                '''
            }
        }

        stage('ECR Push') {
            steps {
                script {
                    def push = {
                        sh '''#!/usr/bin/env bash
                            set -euo pipefail
                            IMAGES="lead-service event-publisher freeswitch"
                            # Create a missing repository with the eoan settings (immutable tags,
                            # scan on push, AES256, owner + naming tags).
                            for image in $IMAGES; do
                              repo="$REPO_PREFIX/$image"
                              aws ecr describe-repositories --region "$AWS_REGION" --repository-names "$repo" >/dev/null 2>&1 \\
                                || aws ecr create-repository --region "$AWS_REGION" --repository-name "$repo" \\
                                     --image-tag-mutability IMMUTABLE \\
                                     --image-scanning-configuration scanOnPush=true \\
                                     --encryption-configuration encryptionType=AES256 \\
                                     --tags Key=owner,Value=leads-api Key=naming,Value=eoan-standard >/dev/null
                            done
                            aws ecr get-login-password --region "$AWS_REGION" \\
                              | docker login --username AWS --password-stdin "$ECR_REGISTRY"
                            for image in $IMAGES; do
                              docker push "$ECR_REGISTRY/$REPO_PREFIX/$image:$IMAGE_TAG"
                            done
                            # Tag and digests for the leads-api chart (telephony.<component>.image),
                            # or pass the tag as the leads-api job's TELEPHONY_TAG.
                            echo "TELEPHONY_TAG=$IMAGE_TAG"
                            for image in $IMAGES; do
                              digest=$(docker inspect --format '{{range .RepoDigests}}{{println .}}{{end}}' \\
                                "$ECR_REGISTRY/$REPO_PREFIX/$image:$IMAGE_TAG" | grep "^$ECR_REGISTRY/$REPO_PREFIX/$image@" | cut -d@ -f2)
                              echo "$REPO_PREFIX/$image:$IMAGE_TAG $digest"
                            done
                        '''
                    }
                    def cred = params.AWS_CREDENTIALS_ID?.trim()
                    if (cred) {
                        withCredentials([[
                            $class: 'AmazonWebServicesCredentialsBinding',
                            credentialsId: cred,
                            accessKeyVariable: 'AWS_ACCESS_KEY_ID',
                            secretKeyVariable: 'AWS_SECRET_ACCESS_KEY'
                        ]]) { push() }
                    } else {
                        push()
                    }
                }
            }
        }
    }

    post {
        always {
            sh '''
                for image in lead-service event-publisher freeswitch; do
                  docker rmi "$ECR_REGISTRY/$REPO_PREFIX/$image:$IMAGE_TAG" >/dev/null 2>&1 || true
                done
            '''
        }
    }
}
