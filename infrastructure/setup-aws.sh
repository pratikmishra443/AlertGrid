#!/usr/bin/env bash
set -euo pipefail

REGION="${AWS_REGION:-us-east-1}"
command -v aws >/dev/null || { echo "AWS CLI v2 is required." >&2; exit 1; }
command -v mvn >/dev/null || { echo "Maven is required; run mvn clean test package in backend/ first." >&2; exit 1; }
ACCOUNT_ID="$(aws sts get-caller-identity --query Account --output text)"
TABLE_NAME="AlertGridNotices"
FUNCTION_NAME="alertgrid-handler"
TOPIC_NAME="alertgrid-notices"
EXECUTION_ROLE_NAME="AlertGridLambdaRole"
SCHEDULER_ROLE_NAME="AlertGridSchedulerRole"
BUCKET_NAME="alertgrid-notices-${ACCOUNT_ID}-${REGION}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
JAR_PATH="${PROJECT_DIR}/backend/target/alertgrid-backend-1.0.0.jar"
TEMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TEMP_DIR}"' EXIT

[[ -f "${JAR_PATH}" ]] || { echo "Shaded Lambda JAR not found at ${JAR_PATH}; package backend first." >&2; exit 1; }

echo "Provisioning AlertGrid in ${REGION} for account ${ACCOUNT_ID}"

if ! aws dynamodb describe-table --region "${REGION}" --table-name "${TABLE_NAME}" >/dev/null 2>&1; then
  aws dynamodb create-table --region "${REGION}" --table-name "${TABLE_NAME}" \
    --attribute-definitions AttributeName=noticeId,AttributeType=S \
    --key-schema AttributeName=noticeId,KeyType=HASH \
    --billing-mode PAY_PER_REQUEST >/dev/null
  aws dynamodb wait table-exists --region "${REGION}" --table-name "${TABLE_NAME}"
fi

if ! aws s3api head-bucket --region "${REGION}" --bucket "${BUCKET_NAME}" >/dev/null 2>&1; then
  if [[ "${REGION}" == "us-east-1" ]]; then
    aws s3api create-bucket --region "${REGION}" --bucket "${BUCKET_NAME}"
  else
    aws s3api create-bucket --region "${REGION}" --bucket "${BUCKET_NAME}" \
      --create-bucket-configuration "LocationConstraint=${REGION}"
  fi
fi
aws s3api put-public-access-block --region "${REGION}" --bucket "${BUCKET_NAME}" \
  --public-access-block-configuration BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
aws s3api put-bucket-encryption --region "${REGION}" --bucket "${BUCKET_NAME}" \
  --server-side-encryption-configuration '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'

TOPIC_ARN="$(aws sns create-topic --region "${REGION}" --name "${TOPIC_NAME}" --query TopicArn --output text)"

if ! aws iam get-role --role-name "${EXECUTION_ROLE_NAME}" >/dev/null 2>&1; then
  aws iam create-role --role-name "${EXECUTION_ROLE_NAME}" \
    --assume-role-policy-document "file://${SCRIPT_DIR}/trust-policy.json" >/dev/null
fi
if ! aws iam get-role --role-name "${SCHEDULER_ROLE_NAME}" >/dev/null 2>&1; then
  aws iam create-role --role-name "${SCHEDULER_ROLE_NAME}" \
    --assume-role-policy-document "file://${SCRIPT_DIR}/trust-policy.json" >/dev/null
fi

sed -e "s|__REGION__|${REGION}|g" \
    -e "s|__ACCOUNT_ID__|${ACCOUNT_ID}|g" \
    -e "s|__BUCKET_NAME__|${BUCKET_NAME}|g" \
    "${SCRIPT_DIR}/iam-policy.json" > "${TEMP_DIR}/lambda-policy.json"
aws iam put-role-policy --role-name "${EXECUTION_ROLE_NAME}" --policy-name AlertGridRuntime \
  --policy-document "file://${TEMP_DIR}/lambda-policy.json"
cat > "${TEMP_DIR}/scheduler-trust.json" <<'JSON'
{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"Service":"scheduler.amazonaws.com"},"Action":"sts:AssumeRole"}]}
JSON
aws iam update-assume-role-policy --role-name "${SCHEDULER_ROLE_NAME}" \
  --policy-document "file://${TEMP_DIR}/scheduler-trust.json"
cat > "${TEMP_DIR}/scheduler-policy.json" <<JSON
{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Action":"lambda:InvokeFunction","Resource":"arn:aws:lambda:${REGION}:${ACCOUNT_ID}:function:${FUNCTION_NAME}"}]}
JSON
aws iam put-role-policy --role-name "${SCHEDULER_ROLE_NAME}" --policy-name InvokeAlertGridLambda \
  --policy-document "file://${TEMP_DIR}/scheduler-policy.json"

EXECUTION_ROLE_ARN="$(aws iam get-role --role-name "${EXECUTION_ROLE_NAME}" --query Role.Arn --output text)"
SCHEDULER_ROLE_ARN="$(aws iam get-role --role-name "${SCHEDULER_ROLE_NAME}" --query Role.Arn --output text)"
LAMBDA_ARN="arn:aws:lambda:${REGION}:${ACCOUNT_ID}:function:${FUNCTION_NAME}"
sleep 10
if aws lambda get-function --region "${REGION}" --function-name "${FUNCTION_NAME}" >/dev/null 2>&1; then
  aws lambda update-function-code --region "${REGION}" --function-name "${FUNCTION_NAME}" \
    --zip-file "fileb://${JAR_PATH}" >/dev/null
else
  aws lambda create-function --region "${REGION}" --function-name "${FUNCTION_NAME}" \
    --runtime java17 --handler com.alertgrid.AlertGridHandler::handleRequest \
    --role "${EXECUTION_ROLE_ARN}" --memory-size 1024 --timeout 30 \
    --zip-file "fileb://${JAR_PATH}" >/dev/null
fi
aws lambda wait function-active-v2 --region "${REGION}" --function-name "${FUNCTION_NAME}"
cat > "${TEMP_DIR}/environment.json" <<JSON
{"Variables":{"BUCKET_NAME":"${BUCKET_NAME}","SNS_TOPIC_ARN":"${TOPIC_ARN}","SCHEDULER_ROLE_ARN":"${SCHEDULER_ROLE_ARN}","AWS_LAMBDA_FUNCTION_ARN":"${LAMBDA_ARN}"}}
JSON
aws lambda update-function-configuration --region "${REGION}" --function-name "${FUNCTION_NAME}" \
  --environment "file://${TEMP_DIR}/environment.json" >/dev/null

API_ID="$(aws apigatewayv2 get-apis --region "${REGION}" \
  --query "Items[?Name=='AlertGrid HTTP API'].ApiId | [0]" --output text)"
if [[ -z "${API_ID}" || "${API_ID}" == "None" ]]; then
  API_ID="$(aws apigatewayv2 create-api --region "${REGION}" --name "AlertGrid HTTP API" \
    --protocol-type HTTP --cors-configuration 'AllowOrigins=["*"],AllowHeaders=["Content-Type","Authorization"],AllowMethods=["GET","POST","PUT","OPTIONS"]' \
    --query ApiId --output text)"
fi
if ! aws lambda get-policy --region "${REGION}" --function-name "${FUNCTION_NAME}" >/dev/null 2>&1; then
  aws lambda add-permission --region "${REGION}" --function-name "${FUNCTION_NAME}" \
    --statement-id alertgrid-apigateway --action lambda:InvokeFunction \
    --principal apigateway.amazonaws.com \
    --source-arn "arn:aws:execute-api:${REGION}:${ACCOUNT_ID}:${API_ID}/*/*" >/dev/null
fi
INTEGRATION_ID="$(aws apigatewayv2 get-integrations --region "${REGION}" --api-id "${API_ID}" \
  --query "Items[?IntegrationUri=='arn:aws:apigateway:${REGION}:lambda:path/2015-03-31/functions/${LAMBDA_ARN}/invocations'].IntegrationId | [0]" --output text)"
if [[ -z "${INTEGRATION_ID}" || "${INTEGRATION_ID}" == "None" ]]; then
  INTEGRATION_ID="$(aws apigatewayv2 create-integration --region "${REGION}" --api-id "${API_ID}" \
    --integration-type AWS_PROXY --integration-uri "arn:aws:apigateway:${REGION}:lambda:path/2015-03-31/functions/${LAMBDA_ARN}/invocations" \
    --payload-format-version 2.0 --query IntegrationId --output text)"
fi

create_route() {
  local route_key="$1"
  local route_id
  route_id="$(aws apigatewayv2 get-routes --region "${REGION}" --api-id "${API_ID}" \
    --query "Items[?RouteKey=='${route_key}'].RouteId | [0]" --output text)"
  if [[ -z "${route_id}" || "${route_id}" == "None" ]]; then
    aws apigatewayv2 create-route --region "${REGION}" --api-id "${API_ID}" \
      --route-key "${route_key}" --target "integrations/${INTEGRATION_ID}" >/dev/null
  fi
}
create_route "GET /notices"
create_route "POST /extract"
create_route "POST /notices"
create_route "POST /notices/change"
create_route "POST /notices/seen"
if ! aws apigatewayv2 get-stages --region "${REGION}" --api-id "${API_ID}" \
  --query "Items[?StageName=='\$default'].StageName | [0]" --output text | grep -q '\$default'; then
  aws apigatewayv2 create-stage --region "${REGION}" --api-id "${API_ID}" \
    --stage-name '$default' --auto-deploy >/dev/null
fi

echo "Deployment complete: https://${API_ID}.execute-api.${REGION}.amazonaws.com"
echo "SNS alerts publish to ${TOPIC_ARN}; screenshot bucket is ${BUCKET_NAME}."
