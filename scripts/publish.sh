#!/usr/bin/env bash
# Reads deploy/deploy.env, syncs the CI settings to GitHub, runs the tests, commits and pushes.
# Usage: scripts/publish.sh "commit message"   (message optional; skip tests with SKIP_TESTS=1)
set -euo pipefail

cd "$(dirname "$0")/.."
ENV_FILE="deploy/deploy.env"
[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE. Copy deploy/deploy.env.example and fill it in." >&2; exit 1; }

set -a
# shellcheck disable=SC1090
. "$ENV_FILE"
set +a

for var in DOCKERHUB_USERNAME DOCKERHUB_TOKEN IMAGE_NAME GITHUB_REPO GIT_BRANCH; do
  [ -n "${!var:-}" ] || { echo "$var is empty in $ENV_FILE" >&2; exit 1; }
done

if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
  echo "Syncing GitHub secrets and variables for $GITHUB_REPO"
  gh secret set DOCKERHUB_USERNAME --repo "$GITHUB_REPO" --body "$DOCKERHUB_USERNAME"
  gh secret set DOCKERHUB_TOKEN --repo "$GITHUB_REPO" --body "$DOCKERHUB_TOKEN"
  gh variable set IMAGE_NAME --repo "$GITHUB_REPO" --body "$IMAGE_NAME"
  gh variable set DEPLOY_TO_EC2 --repo "$GITHUB_REPO" --body "${DEPLOY_TO_EC2:-false}"
  if [ "${DEPLOY_TO_EC2:-false}" = "true" ]; then
    [ -n "${EC2_HOST:-}" ] && [ -f "${EC2_SSH_KEY_FILE:-}" ] || { echo "DEPLOY_TO_EC2=true needs EC2_HOST and a valid EC2_SSH_KEY_FILE" >&2; exit 1; }
    gh secret set EC2_HOST --repo "$GITHUB_REPO" --body "$EC2_HOST"
    gh secret set EC2_USER --repo "$GITHUB_REPO" --body "${EC2_USER:-ec2-user}"
    gh secret set EC2_SSH_KEY --repo "$GITHUB_REPO" < "$EC2_SSH_KEY_FILE"
  fi
else
  echo "GitHub CLI (gh) not installed or not logged in: add DOCKERHUB_USERNAME and DOCKERHUB_TOKEN" >&2
  echo "manually under the repository's Settings > Secrets and variables > Actions." >&2
fi

if [ "${SKIP_TESTS:-0}" != "1" ]; then
  mvn -B -q verify
fi

git add -A
if git diff --cached --quiet; then
  echo "Nothing to commit."
else
  MESSAGE="${1:-Update Cloud Monitor}"
  git commit -m "$MESSAGE" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
fi
git push origin "$GIT_BRANCH"
echo "Pushed. CI will build and push $DOCKERHUB_USERNAME/$IMAGE_NAME to Docker Hub."
