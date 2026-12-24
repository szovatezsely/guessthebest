#!/usr/bin/env bash
# Builds the Lambda package (Ktor backend + built Vue frontend) and deploys it with CloudFormation.
#
#   ./deploy/aws/deploy.sh               build, upload and deploy
#   ./deploy/aws/deploy.sh --build-only  only build deploy/aws/build/lambda.zip
#
# Needs Docker (the builds reuse the Dockerfiles' build stages), zip, and the AWS CLI.
# Settings, all optional, as environment variables:
#   AWS_PROFILE   AWS CLI profile to use
#   AWS_REGION    region to deploy to (default: eu-central-1)
#   STACK_NAME    CloudFormation stack and Lambda function name (default: guessthebest)
#   AWS_CLI       AWS CLI command (default: aws), e.g. "mise x aqua:aws/aws-cli -- aws"
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
HERE="$ROOT/deploy/aws"
BUILD="$HERE/build"
STACK_NAME="${STACK_NAME:-guessthebest}"
REGION="${AWS_REGION:-eu-central-1}"
read -r -a AWS_CMD <<< "${AWS_CLI:-aws}"

aws_() { "${AWS_CMD[@]}" --region "$REGION" "$@"; }

# Copies a path out of a built Docker image.
copy_out() { # <image> <path in image> <destination>
  local cid
  cid="$(docker create "$1")"
  docker cp "$cid:$2" "$3"
  docker rm "$cid" >/dev/null
}

build() {
  echo "==> Building backend and frontend"
  docker build --target build -t guessthebest-backend-build "$ROOT/backend"
  docker build --target build -t guessthebest-frontend-build "$ROOT/frontend"

  echo "==> Assembling the Lambda package"
  rm -rf "$BUILD"
  mkdir -p "$BUILD/package"
  copy_out guessthebest-backend-build /app/build/install/guessthebest-backend/lib "$BUILD/package/lib"
  copy_out guessthebest-frontend-build /app/dist "$BUILD/package/static"
  install -m 755 "$HERE/run.sh" "$BUILD/package/run.sh"
  (cd "$BUILD/package" && zip -qr -X ../lambda.zip .)
  echo "    $BUILD/lambda.zip ($(du -h "$BUILD/lambda.zip" | cut -f1))"
}

deploy() {
  local account bucket version limit concurrency url
  account="$(aws_ sts get-caller-identity --query Account --output text)"
  bucket="guessthebest-deploy-$account-$REGION"

  # CloudFormation can only create a Java Lambda from S3. The bucket is versioned so a failed update
  # can roll back to the previous package; older packages are deleted automatically.
  if ! aws_ s3api head-bucket --bucket "$bucket" >/dev/null 2>&1; then
    echo "==> Creating deployment bucket $bucket"
    if [[ "$REGION" == "us-east-1" ]]; then
      aws_ s3api create-bucket --bucket "$bucket" >/dev/null
    else
      aws_ s3api create-bucket --bucket "$bucket" --create-bucket-configuration "LocationConstraint=$REGION" >/dev/null
    fi
    aws_ s3api put-bucket-versioning --bucket "$bucket" --versioning-configuration Status=Enabled
    aws_ s3api put-bucket-lifecycle-configuration --bucket "$bucket" --lifecycle-configuration \
      '{"Rules":[{"ID":"keep-recent-packages","Status":"Enabled","Filter":{},"NoncurrentVersionExpiration":{"NoncurrentDays":1,"NewerNoncurrentVersions":2}}]}'
  fi

  echo "==> Uploading the package"
  version="$(aws_ s3api put-object --bucket "$bucket" --key lambda.zip --body "$BUILD/lambda.zip" --query VersionId --output text)"

  # Reserving concurrency caps how far a flood of requests can scale the function, but Lambda
  # requires 100 unreserved executions to remain, which accounts with a low limit don't have.
  limit="$(aws_ lambda get-account-settings --query AccountLimit.ConcurrentExecutions --output text)"
  concurrency=0
  if (( limit >= 110 )); then concurrency=10; fi

  echo "==> Deploying stack $STACK_NAME to $REGION"
  aws_ cloudformation deploy \
    --stack-name "$STACK_NAME" \
    --template-file "$HERE/template.yaml" \
    --capabilities CAPABILITY_IAM \
    --no-fail-on-empty-changeset \
    --parameter-overrides "CodeBucket=$bucket" "CodeKey=lambda.zip" "CodeVersion=$version" "MaxConcurrency=$concurrency"

  url="$(aws_ cloudformation describe-stacks --stack-name "$STACK_NAME" \
    --query "Stacks[0].Outputs[?OutputKey=='Url'].OutputValue" --output text)"
  echo "==> Deployed: $url"
  echo "    (a newly created CloudFront distribution can take a few minutes to answer)"
}

build
if [[ "${1:-}" == "--build-only" ]]; then exit 0; fi
deploy
