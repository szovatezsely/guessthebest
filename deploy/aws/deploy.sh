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
#   ROOMS_RCU     read capacity of the rooms table (default: 5)
#   ROOMS_WCU     write capacity of the rooms table (default: 5)
#                 The free tier covers 25 RCU + 25 WCU summed over every provisioned DynamoDB table
#                 in the account; the deploy stops if this stack would push the total past that.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
HERE="$ROOT/deploy/aws"
BUILD="$HERE/build"
STACK_NAME="${STACK_NAME:-guessthebest}"
REGION="${AWS_REGION:-eu-central-1}"
ROOMS_RCU="${ROOMS_RCU:-5}"
ROOMS_WCU="${ROOMS_WCU:-5}"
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

  check_dynamodb_free_tier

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
    --parameter-overrides "CodeBucket=$bucket" "CodeKey=lambda.zip" "CodeVersion=$version" "MaxConcurrency=$concurrency" \
      "RoomsReadCapacity=$ROOMS_RCU" "RoomsWriteCapacity=$ROOMS_WCU"

  url="$(aws_ cloudformation describe-stacks --stack-name "$STACK_NAME" \
    --query "Stacks[0].Outputs[?OutputKey=='Url'].OutputValue" --output text)"
  echo "==> Deployed: $url"
  echo "    (a newly created CloudFront distribution can take a few minutes to answer)"
}

# The DynamoDB free tier (25 RCU, 25 WCU) is shared by all provisioned tables of the account, in
# every region. Sums the capacity of the other tables and refuses to deploy past the allowance.
check_dynamodb_free_tier() {
  local own others rcu=0 wcu=0 r w region table
  own="$(aws_ cloudformation describe-stack-resource --stack-name "$STACK_NAME" --logical-resource-id RoomsTable \
    --query StackResourceDetail.PhysicalResourceId --output text 2>/dev/null || true)"
  for region in $(aws_ ec2 describe-regions --query 'Regions[].RegionName' --output text); do
    for table in $("${AWS_CMD[@]}" --region "$region" dynamodb list-tables --query TableNames --output text 2>/dev/null); do
      [[ "$region" == "$REGION" && "$table" == "$own" ]] && continue
      read -r r w < <("${AWS_CMD[@]}" --region "$region" dynamodb describe-table --table-name "$table" \
        --query '[Table.ProvisionedThroughput.ReadCapacityUnits, Table.ProvisionedThroughput.WriteCapacityUnits]' --output text)
      others+="    $region/$table: $r RCU, $w WCU"$'\n'
      rcu=$((rcu + r)); wcu=$((wcu + w))
    done
  done
  echo "==> DynamoDB capacity: other tables $rcu RCU / $wcu WCU, rooms table $ROOMS_RCU RCU / $ROOMS_WCU WCU (free: 25 / 25)"
  [[ -n "${others:-}" ]] && printf '%s' "$others"
  if (( rcu + ROOMS_RCU > 25 || wcu + ROOMS_WCU > 25 )); then
    echo "Stopping: that is past the free tier. Lower ROOMS_RCU / ROOMS_WCU or the other tables' capacity." >&2
    exit 1
  fi
}

build
if [[ "${1:-}" == "--build-only" ]]; then exit 0; fi
deploy
